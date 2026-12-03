package com.wardrobe.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.wardrobe.common.BusinessException;
import com.wardrobe.common.ErrorCode;
import com.wardrobe.common.JsonUtils;
import com.wardrobe.mapper.WardrobeItemMapper;
import com.wardrobe.model.dto.AiConfigDto;
import com.wardrobe.model.dto.OutfitDto;
import com.wardrobe.model.dto.VisionDto;
import com.wardrobe.model.dto.WardrobeDto;
import com.wardrobe.model.entity.WardrobeItem;
import com.wardrobe.service.client.DashScopeVtonClient;
import com.wardrobe.service.client.MultimodalLlmClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.util.*;
import java.util.function.BiConsumer;

@Slf4j
@Service
@RequiredArgsConstructor
public class VisionRecognitionService {
    private final StorageService storageService;
    private final AiConfigService aiConfigService;
    private final MultimodalLlmClient llmClient;
    private final DashScopeVtonClient dashScopeVtonClient;
    private final WardrobeService wardrobeService;
    private final WardrobeItemMapper wardrobeItemMapper;
    private final CommerceMatchService commerceMatchService;
    private final JsonUtils jsonUtils;

    public VisionDto.ItemRecognitionVo recognizeItem(Long userId, MultipartFile file, MultipartFile cutoutFile, String sourceType) {
        StorageService.StoredImage original = storageService.validateAndStoreImage(userId, file, "orig");

        String processedUrl = original.url();
        boolean cutoutFallback = true;
        if (cutoutFile != null && !cutoutFile.isEmpty()) {
            try {
                StorageService.StoredImage cutout = storageService.validateAndStoreImage(userId, cutoutFile, "cutout");
                processedUrl = cutout.url();
                cutoutFallback = false;
            } catch (Exception e) {
                log.warn("Client cutout file ignored, falling back to original image: {}", e.getMessage());
            }
        }

        AiConfigService.ResolvedAiCredentials creds = aiConfigService.resolveForUser(userId);
        if (creds.visionActive()) {
            String dataUri = storageService.toDataUri(original.bytes(), original.mimeType());
            JsonNode json = llmClient.recognizeClothingItem(creds, dataUri, sourceType);
            if (!json.path("isClothing").asBoolean(true)) {
                throw new BusinessException(ErrorCode.NOT_CLOTHING);
            }
            String name = json.path("name").asText("识别单品");
            String subCategory = json.path("subCategory").asText(name);
            List<String> tags = new ArrayList<>();
            if (json.path("styleTags").isArray()) {
                json.path("styleTags").forEach(n -> tags.add(n.asText()));
            }
            if (tags.isEmpty()) tags.add("极简通勤");
            String category = wardrobeService.refineCategory(
                    json.path("category").asText("top"), subCategory, name, String.join(" ", tags));
            String color = json.path("color").asText("米白");
            String colorHex = json.path("colorHex").asText(resolveColorHex(color));
            List<String> seasons = wardrobeService.decodeSeasonsToCn(json.path("season").asText("spring,autumn"));

            return VisionDto.ItemRecognitionVo.builder()
                    .isClothing(true)
                    .name(name)
                    .category(category)
                    .subCategory(subCategory)
                    .color(color)
                    .colorHex(colorHex)
                    .seasons(seasons)
                    .thickness(json.path("thickness").asInt(2))
                    .styleTags(tags)
                    .material(json.path("material").asText("精选混纺"))
                    .svgType(wardrobeService.inferSvgType(category, name))
                    .originalImageUrl(original.url())
                    .processedImageUrl(processedUrl)
                    .cutoutFallback(cutoutFallback)
                    .aiRawResult(json.toString())
                    .confidence(96.4)
                    .usedRealLlm(true)
                    .notice("已通过服务端配置的多模态模型 (" + creds.visionModel() + ") 完成实时语义解析")
                    .build();
        }

        // Local intelligent fallback when no API Key has been configured yet
        String filename = Objects.toString(file.getOriginalFilename(), "").toLowerCase();
        String guessedCategory = guessCategoryFromFilename(filename);
        String guessedName = guessNameFromFilename(filename, guessedCategory);
        String guessedColor = guessColorFromFilename(filename);
        String guessedHex = resolveColorHex(guessedColor);
        List<String> tags = List.of("极简通勤", "日常百搭");

        Map<String, Object> rawMock = Map.of(
                "mode", "local_fallback",
                "filename", filename,
                "category", guessedCategory,
                "color", guessedColor
        );

        return VisionDto.ItemRecognitionVo.builder()
                .isClothing(true)
                .name(guessedName)
                .category(guessedCategory)
                .subCategory(guessedName)
                .color(guessedColor)
                .colorHex(guessedHex)
                .seasons(List.of("春", "秋"))
                .thickness(2)
                .styleTags(tags)
                .material("精选混纺")
                .svgType(wardrobeService.inferSvgType(guessedCategory, guessedName))
                .originalImageUrl(original.url())
                .processedImageUrl(processedUrl)
                .cutoutFallback(cutoutFallback)
                .aiRawResult(jsonUtils.toJson(rawMock))
                .confidence(92.0)
                .usedRealLlm(false)
                .notice("未配置模型 API Key，已使用本地基础模板解析；前往「风格偏好」填写 API Key 即可在服务端实时启用多模态视觉识别")
                .build();
    }

    private static final int MAX_DETECTED_ITEMS = 8;

    /**
     * Multi-garment detection for wardrobe ingestion. Returns one structured item per visible garment together with
     * a normalized bounding box so the browser can crop + cut out each piece. Without an active model nothing is
     * stored and an empty list is returned (the client then falls back to the single-item pipeline).
     */
    public VisionDto.ItemsDetectionVo detectItems(Long userId, MultipartFile file, String sourceType) {
        AiConfigService.ResolvedAiCredentials creds = aiConfigService.resolveForUser(userId);
        if (!creds.visionActive()) {
            storageService.validateImageOnly(file);
            return VisionDto.ItemsDetectionVo.builder()
                    .items(List.of())
                    .usedRealLlm(false)
                    .notice("未配置模型 API Key，无法自动识别多件单品")
                    .build();
        }

        StorageService.StoredImage original = storageService.validateAndStoreImage(userId, file, "orig");
        String dataUri = storageService.toDataUri(original.bytes(), original.mimeType());
        JsonNode json = llmClient.detectClothingItems(creds, dataUri, sourceType);
        if (!json.path("isClothing").asBoolean(true)) {
            throw new BusinessException(ErrorCode.NOT_CLOTHING);
        }

        List<WardrobeItem> userWardrobe = wardrobeItemMapper.selectList(
                new LambdaQueryWrapper<WardrobeItem>()
                        .eq(WardrobeItem::getUserId, userId)
                        .and(w -> w.isNull(WardrobeItem::getSourceType)
                                .or()
                                .ne(WardrobeItem::getSourceType, WardrobeService.SOURCE_REMIX_DRAFT)));
        List<VisionDto.DetectedItem> items = new ArrayList<>();
        JsonNode arr = json.path("items");
        if (arr.isArray()) {
            for (JsonNode n : arr) {
                if (items.size() >= MAX_DETECTED_ITEMS) break;
                items.add(toDetectedItem(n, userWardrobe));
            }
        }
        if (items.isEmpty()) {
            throw new BusinessException(ErrorCode.NOT_CLOTHING);
        }

        return VisionDto.ItemsDetectionVo.builder()
                .originalImageUrl(original.url())
                .items(items)
                .usedRealLlm(true)
                .notice("已通过服务端配置的多模态模型 (" + creds.visionModel() + ") 识别出 " + items.size() + " 件单品")
                .build();
    }

    private VisionDto.DetectedItem toDetectedItem(JsonNode n, List<WardrobeItem> userWardrobe) {
        String name = n.path("name").asText("识别单品");
        String subCategory = n.path("subCategory").asText(name);
        String color = n.path("color").asText("米白");
        String colorHex = n.path("colorHex").asText(resolveColorHex(color));
        List<String> tags = new ArrayList<>();
        if (n.path("styleTags").isArray()) {
            n.path("styleTags").forEach(t -> {
                String v = t.asText("").trim();
                if (!v.isEmpty() && !tags.contains(v)) tags.add(v);
            });
        }
        if (tags.isEmpty()) tags.add("极简通勤");
        String category = wardrobeService.refineCategory(
                n.path("category").asText("top"), subCategory, name, String.join(" ", tags));
        String seasonRaw = n.path("season").isArray()
                ? String.join(",", jsonUtils.toStringList(n.path("season").toString()))
                : n.path("season").asText("spring,autumn");
        String svgType = wardrobeService.inferSvgType(category, name);

        MatchResult dup = findBestWardrobeMatch(userWardrobe,
                new RawDetectedPiece(categoryToLabel(category), name, category, subCategory, color, colorHex, svgType,
                        tags, name + " " + color, 50, 50, null));
        // For wardrobe ingestion, only treat as a near-duplicate when silhouette AND color genuinely match (>= 92)
        if (dup != null && dup.similarity < 92) {
            dup = null;
        }

        return VisionDto.DetectedItem.builder()
                .name(name)
                .category(category)
                .subCategory(n.path("subCategory").asText(name))
                .color(color)
                .colorHex(colorHex)
                .seasons(wardrobeService.decodeSeasonsToCn(seasonRaw))
                .thickness(n.path("thickness").asInt(2))
                .styleTags(tags)
                .material(n.path("material").asText("精选混纺"))
                .svgType(svgType)
                .bbox(normalizeBoundingBox(n.path("bbox")))
                .similarWardrobeName(dup != null ? dup.item.getName() : null)
                .similarity(dup != null ? dup.similarity : 0)
                .aiRawResult(n.toString())
                .build();
    }

    /**
     * Normalizes whatever box format a vision model returns into fractions of the image ([0,1], top-left origin):
     * [x, y, w, h] or {x,y,w,h}; 0..1 fractions, 0..100 percentages or 0..1000 grids; and corner boxes
     * [x1, y1, x2, y2] (detected when x+w would overflow the image). Returns null when the box is unusable.
     */
    static VisionDto.BoundingBox normalizeBoundingBox(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) return null;
        double a;
        double b;
        double c;
        double d;
        if (node.isArray() && node.size() == 4) {
            a = node.get(0).asDouble(Double.NaN);
            b = node.get(1).asDouble(Double.NaN);
            c = node.get(2).asDouble(Double.NaN);
            d = node.get(3).asDouble(Double.NaN);
        } else if (node.isObject()) {
            a = node.path("x").asDouble(Double.NaN);
            b = node.path("y").asDouble(Double.NaN);
            c = node.has("w") ? node.path("w").asDouble(Double.NaN) : node.path("width").asDouble(Double.NaN);
            d = node.has("h") ? node.path("h").asDouble(Double.NaN) : node.path("height").asDouble(Double.NaN);
        } else {
            return null;
        }
        if (Double.isNaN(a) || Double.isNaN(b) || Double.isNaN(c) || Double.isNaN(d)) return null;
        if (a < 0 || b < 0 || c <= 0 || d <= 0) return null;

        double max = Math.max(Math.max(a, b), Math.max(c, d));
        double scale;
        if (max <= 1.0) scale = 1.0;
        else if (max <= 100.0) scale = 100.0;
        else if (max <= 1000.0) scale = 1000.0;
        else return null;
        double x = a / scale;
        double y = b / scale;
        double w = c / scale;
        double h = d / scale;

        // Corner format [x1, y1, x2, y2]: the "width" would push the box outside the image.
        if ((x + w > 1.02 || y + h > 1.02) && w > x && h > y) {
            w = w - x;
            h = h - y;
        }

        x = Math.min(x, 1.0);
        y = Math.min(y, 1.0);
        w = Math.min(w, 1.0 - x);
        h = Math.min(h, 1.0 - y);
        if (w < 0.04 || h < 0.04) return null;
        return VisionDto.BoundingBox.builder()
                .x(round4(x)).y(round4(y)).w(round4(w)).h(round4(h))
                .build();
    }

    private static double round4(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }

    /**
     * Stores one client-side crop (and its optional browser cutout) of a detected garment into the caller's
     * per-user upload folder after magic-byte validation.
     */
    public VisionDto.StoredItemImageVo storeItemImage(Long userId, MultipartFile file, MultipartFile cutoutFile) {
        StorageService.StoredImage original = storageService.validateAndStoreImage(userId, file, "crop");
        String processedUrl = original.url();
        boolean cutoutFallback = true;
        if (cutoutFile != null && !cutoutFile.isEmpty()) {
            try {
                StorageService.StoredImage cutout = storageService.validateAndStoreImage(userId, cutoutFile, "cutout");
                processedUrl = cutout.url();
                cutoutFallback = false;
            } catch (Exception e) {
                log.warn("Client cutout file ignored, falling back to crop image: {}", e.getMessage());
            }
        }
        return VisionDto.StoredItemImageVo.builder()
                .originalImageUrl(original.url())
                .processedImageUrl(processedUrl)
                .cutoutFallback(cutoutFallback)
                .build();
    }

    /**
     * 4th-Gen Try-Off Studio Flat-Lay Reconstruction: extracts a single target garment from a worn outfit photo
     * (reconstructing occluded/folded parts cleanly onto pure #FFFFFF studio backdrop) via the caller's configured
     * Bailian multimodal image model or OpenAI-compatible image-edit endpoint, then applies pure-JDK border
     * flood-fill matting to produce a crisp transparent PNG ready for Alta gallery cards & flat-lay collage.
     */
    public VisionDto.FlatLayReconstructVo reconstructGarmentFlatLay(Long userId,
                                                                    MultipartFile file,
                                                                    MultipartFile cropFile,
                                                                    String name,
                                                                    String category,
                                                                    String color,
                                                                    String material,
                                                                    String styleTags,
                                                                    boolean removeWhiteBg) {
        return reconstructGarmentFlatLay(userId, file, cropFile, null, name, category, color, material, styleTags, removeWhiteBg);
    }

    /**
     * 4th-Gen Try-Off Studio Flat-Lay Reconstruction: prioritizes the clean browser cutout (`cutoutFile`)
     * as the sole primary visual reference (`refs=1`) so surrounding human skin, necklaces, bags, or
     * adjacent garments cannot leak into generation. Uses VLM visual anchoring to lock neckline, cut,
     * seams, and fabric before calling Bailian / OpenAI image-edit, then applies border flood-fill matting.
     */
    public VisionDto.FlatLayReconstructVo reconstructGarmentFlatLay(Long userId,
                                                                    MultipartFile file,
                                                                    MultipartFile cropFile,
                                                                    MultipartFile cutoutFile,
                                                                    String name,
                                                                    String category,
                                                                    String color,
                                                                    String material,
                                                                    String styleTags,
                                                                    boolean removeWhiteBg) {
        return reconstructGarmentFlatLay(userId, file, cropFile, cutoutFile, name, category, null, color, material, styleTags, removeWhiteBg);
    }

    public VisionDto.FlatLayReconstructVo reconstructGarmentFlatLay(Long userId,
                                                                    MultipartFile file,
                                                                    MultipartFile cropFile,
                                                                    MultipartFile cutoutFile,
                                                                    String name,
                                                                    String category,
                                                                    String subCategory,
                                                                    String color,
                                                                    String material,
                                                                    String styleTags,
                                                                    boolean removeWhiteBg) {
        StorageService.StoredImage validatedSource = storageService.validateImageOnly(file);
        StorageService.StoredImage validatedCutout = null;
        if (cutoutFile != null && !cutoutFile.isEmpty()) {
            try {
                validatedCutout = storageService.validateImageOnly(cutoutFile);
            } catch (Exception e) {
                log.warn("Optional cutoutFile ignored during flat-lay reconstruction: {}", e.getMessage());
            }
        }
        StorageService.StoredImage validatedCrop = null;
        if (cropFile != null && !cropFile.isEmpty()) {
            try {
                validatedCrop = storageService.validateImageOnly(cropFile);
            } catch (Exception e) {
                log.warn("Optional cropFile ignored during flat-lay reconstruction: {}", e.getMessage());
            }
        }
        return reconstructGarmentFlatLayValidated(userId, validatedSource, validatedCrop, validatedCutout,
                name, category, subCategory, color, material, styleTags, removeWhiteBg, null);
    }

    /**
     * Thread-safe validated-bytes entrypoint shared by sync and async flat-lay reconstruction.
     * Callers on HTTP threads must validate MultipartFile into StoredImage before invoking on worker threads.
     */
    public VisionDto.FlatLayReconstructVo reconstructGarmentFlatLayValidated(Long userId,
                                                                             StorageService.StoredImage validatedSource,
                                                                             StorageService.StoredImage validatedCrop,
                                                                             StorageService.StoredImage validatedCutout,
                                                                             String name,
                                                                             String category,
                                                                             String color,
                                                                             String material,
                                                                             String styleTags,
                                                                             boolean removeWhiteBg,
                                                                             BiConsumer<String, Integer> stageReporter) {
        return reconstructGarmentFlatLayValidated(userId, validatedSource, validatedCrop, validatedCutout,
                name, category, null, color, material, styleTags, removeWhiteBg, stageReporter);
    }

    public VisionDto.FlatLayReconstructVo reconstructGarmentFlatLayValidated(Long userId,
                                                                             StorageService.StoredImage validatedSource,
                                                                             StorageService.StoredImage validatedCrop,
                                                                             StorageService.StoredImage validatedCutout,
                                                                             String name,
                                                                             String category,
                                                                             String subCategory,
                                                                             String color,
                                                                             String material,
                                                                             String styleTags,
                                                                             boolean removeWhiteBg,
                                                                             BiConsumer<String, Integer> stageReporter) {
        if (validatedSource == null || validatedSource.bytes() == null || validatedSource.bytes().length == 0) {
            throw new BusinessException(ErrorCode.IMAGE_INVALID, "请上传有效服装图片后再进行棚拍重建");
        }
        AiConfigService.ResolvedAiCredentials creds = aiConfigService.resolveForUser(userId);
        if (!creds.vtonActive() && !creds.imageActive()) {
            throw new BusinessException(ErrorCode.PARAM_INVALID,
                    "尚未配置云端生图或百炼多图编辑通道，请前往「我的 → 偏好与设置 → AI 模型配置」填写后使用棚拍重建");
        }

        String safeName = (name != null && !name.isBlank()) ? name.trim() : "目标服装单品";
        String normCat = wardrobeService.refineCategory(category != null ? category : "top", subCategory, safeName, styleTags);
        String catLabel = categoryToLabel(normCat);
        String safeSubCategory = inferSubCategoryLabel(normCat, safeName, subCategory);
        String safeColor = (color != null && !color.isBlank()) ? color.trim() : "";
        String safeMaterial = (material != null && !material.isBlank()) ? material.trim() : "";
        String safeStyles = (styleTags != null && !styleTags.isBlank()) ? styleTags.trim() : "";

        // Single-target-first conditioning (refs=1): cutoutFile > cropFile > full photo
        final String refMode;
        final StorageService.ConditioningJpeg primaryCond;
        if (validatedCutout != null) {
            refMode = "cutout_only";
            primaryCond = storageService.toCutoutConditioningJpeg(validatedCutout.bytes());
        } else if (validatedCrop != null) {
            refMode = "crop_only";
            primaryCond = storageService.toCutoutConditioningJpeg(validatedCrop.bytes());
        } else {
            refMode = "full_photo";
            primaryCond = storageService.toCutoutConditioningJpeg(validatedSource.bytes());
        }
        String primaryDataUri = storageService.toDataUri(primaryCond.bytes(), "image/jpeg");

        if (stageReporter != null) stageReporter.accept("正在提取服装视觉锚点…", 22);
        MultimodalLlmClient.FlatLayVisualAnchor anchor = llmClient.describeGarmentForFlatLay(
                creds, primaryDataUri, safeName, catLabel, safeSubCategory, safeColor, "cutout_only".equals(refMode));
        log.info("Starting flat-lay reconstruction: item={}, category={}, subCategory={}, refMode={}, grayBg={}, grounded={}",
                safeName, normCat, safeSubCategory, refMode, primaryCond.usedGrayBackdrop(), anchor != null);

        String zhPrompt = buildFlatLayPromptZh(
                safeName, normCat, catLabel, safeSubCategory, safeColor, safeMaterial, safeStyles, refMode, primaryCond.usedGrayBackdrop(), anchor);
        String generalPrompt = buildFlatLayPromptBilingual(
                safeName, normCat, catLabel, safeSubCategory, safeColor, safeMaterial, safeStyles, refMode, primaryCond.usedGrayBackdrop(), anchor);

        if (stageReporter != null) stageReporter.accept("正在调用 AI 重绘平整棚拍图…", 52);
        byte[] generatedBytes = null;
        String engineUsed = null;
        Exception lastErr = null;

        // Channel 1: Alibaba Bailian multimodal image edit (single-target conditioning)
        if (creds.vtonActive()) {
            try {
                DashScopeVtonClient.VtonResult res = dashScopeVtonClient.runGarmentFlatLayExtraction(
                        creds.vtonApiKey(), creds.vtonModel(), List.of(primaryDataUri), zhPrompt, safeName, refMode);
                if (res != null && res.imageBytes() != null && res.imageBytes().length >= 64) {
                    generatedBytes = res.imageBytes();
                    engineUsed = "dashscope/" + res.modelUsed();
                }
            } catch (Exception ex) {
                lastErr = ex;
                log.warn("Bailian flat-lay reconstruction failed ({}), checking general image channel fallback", ex.getMessage());
            }
        }

        // Channel 2: OpenAI-compatible general image edit (/images/edits -> /chat/completions stream)
        if (generatedBytes == null && creds.imageActive()) {
            try {
                List<MultimodalLlmClient.ReferenceImageInput> refs = List.of(
                        new MultimodalLlmClient.ReferenceImageInput("garment_target.jpg", "image/jpeg", primaryCond.bytes())
                );
                MultimodalLlmClient.GeneratedImageResult gen = llmClient.generateFlatLayGarment(creds, generalPrompt, refs);
                if (gen != null && gen.imageBytes() != null && gen.imageBytes().length >= 64) {
                    generatedBytes = gen.imageBytes();
                    String modelName = (creds.imageModel() != null && !creds.imageModel().isBlank())
                            ? creds.imageModel().trim() : "gpt-image-1";
                    engineUsed = "image/" + modelName;
                }
            } catch (Exception ex) {
                lastErr = ex;
                log.warn("General image flat-lay reconstruction failed: {}", ex.getMessage());
            }
        }

        if (generatedBytes == null || generatedBytes.length < 64) {
            String reason = lastErr != null && lastErr.getMessage() != null ? lastErr.getMessage() : "上游未返回有效图片";
            throw new BusinessException(ErrorCode.AI_UPSTREAM_ERROR, "AI 棚拍单品重建失败：" + reason);
        }

        if (stageReporter != null) stageReporter.accept("正在执行棚拍去白底与存档…", 86);
        StorageService.StoredImage whiteBgStored = storageService.storeGeneratedImageBytes(userId, generatedBytes, "flatlay_bg");
        String studioUrl = whiteBgStored.url();
        boolean transparentCutout = false;

        if (removeWhiteBg) {
            StorageService.StudioMattingResult matte = storageService.removePureWhiteStudioBackground(generatedBytes);
            if (matte.succeeded() && matte.pngBytes() != null) {
                StorageService.StoredImage cutoutStored = storageService.storeGeneratedImageBytes(userId, matte.pngBytes(), "flatlay");
                studioUrl = cutoutStored.url();
                transparentCutout = true;
            }
        }

        String notice = transparentCutout
                ? "已通过 " + engineUsed + " 重建为平整电商棚拍图并完成透明去底"
                : "已通过 " + engineUsed + " 重建为纯白底平整棚拍图";

        return VisionDto.FlatLayReconstructVo.builder()
                .studioImageUrl(studioUrl)
                .whiteBgImageUrl(whiteBgStored.url())
                .transparentCutout(transparentCutout)
                .engineUsed(engineUsed)
                .notice(notice)
                .build();
    }

    private String buildFlatLayPromptZh(String name, String normCat, String catLabel, String subCategory,
                                        String color, String material,
                                        String styleTags, String refMode, boolean usedGrayBackdrop,
                                        MultimodalLlmClient.FlatLayVisualAnchor anchor) {
        StringBuilder sb = new StringBuilder();
        sb.append("电商级服装单品高保真棚拍平铺修复（Studio Flat-Lay Restoration）。\n");
        String targetDesc = catLabel + (subCategory != null && !subCategory.isBlank() ? "（" + subCategory + "）" : "") + "「" + name + "」";
        if ("cutout_only".equals(refMode)) {
            sb.append("图1中已经是独立抠出的唯一目标单品，请严格以图1中的单品本体为基准，进行商业棚拍平铺修复。目标单品：")
                    .append(targetDesc);
        } else if ("crop_only".equals(refMode)) {
            sb.append("请仅从图1局部截图中提取出这唯一一件目标单品：")
                    .append(targetDesc)
                    .append("，彻底剔除截图边缘的皮肤、背景及其他多余单品。");
        } else {
            sb.append("请仅从图1全身穿搭照中提取出这唯一一件目标单品：")
                    .append(targetDesc)
                    .append("，彻底去除模特人体（头、发、颈、手臂、腿）、背景与其他衣物配饰。");
        }
        if (!color.isBlank()) sb.append("，参考色系：").append(color);
        if (!material.isBlank()) sb.append("，材质：").append(material);
        if (!styleTags.isBlank()) sb.append("，风格：").append(styleTags);
        sb.append("。\n");

        if ("accessory".equals(normCat)) {
            String subType = resolveItemSubType(normCat, name, subCategory);
            if ("hosiery".equals(subType)) {
                sb.append("配饰专项棚拍规则（丝袜/过膝袜）：必须平铺摆拍为一双完整对称的袜子/过膝丝袜，清晰展示完整袜筒长度、袜口蕾丝或收口细节以及图1真实的薄透感与色调；严禁出现大腿、小腿、脚部皮肤、高跟鞋或短裙。\n");
            } else if ("earring".equals(subType) || "hair".equals(subType) || "necklace".equals(subType)
                    || "bracelet".equals(subType) || "ring".equals(subType) || "brooch".equals(subType)) {
                sb.append("配饰专项棚拍规则（首饰/发饰）：必须以微距静物商业棚拍视角居中呈现该独立饰品本体（如成对耳环/蝴蝶结发夹/项链/手链），清晰还原珍珠/金属/丝带光泽与扣饰结构；严禁出现头发、耳朵、面部、手部、手机或衣物。\n");
            }
        }

        if (usedGrayBackdrop) {
            sb.append("图1当前置于浅灰纯色底上以清晰展示浅色轮廓，输出时请将背景替换为100%纯白（#FFFFFF）并忠实保留该单品原本的浅色调与边缘轮廓。\n");
        }
        if (anchor != null) {
            if (anchor.exactItem() != null && !anchor.exactItem().isBlank()) {
                sb.append("精确款式：").append(anchor.exactItem()).append("。\n");
            }
            if (anchor.silhouetteAndCut() != null && !anchor.silhouetteAndCut().isBlank()) {
                sb.append("版型与领袖结构：").append(anchor.silhouetteAndCut()).append("。\n");
            }
            if (anchor.fabricAndColor() != null && !anchor.fabricAndColor().isBlank()) {
                sb.append("真实色系与面料：").append(anchor.fabricAndColor()).append("。\n");
            }
            if (anchor.keyDetails() != null && !anchor.keyDetails().isBlank()) {
                sb.append("关键细节：").append(anchor.keyDetails()).append("。\n");
            }
            if (anchor.mustExclude() != null && !anchor.mustExclude().isBlank()) {
                sb.append("严格禁止项：").append(anchor.mustExclude()).append("。\n");
            }
        }

        sb.append("硬性保真约束：\n");
        sb.append("1. 严格锁定图1原单品的真实款式：绝对禁止更改领型（例如一字肩严禁改成圆领）、禁止改变袖型与衣长廓形、禁止凭空添加图1中不存在的竖向中缝/压褶/纽扣/拉链/口袋/图案或文字；\n");
        sb.append("2. 仅将图1中被折叠、透视倾斜或因遮挡缺失的边缘自然展平并对称补全，还原为一件平整熨烫好的正面平铺商品图；\n");
        sb.append("3. 画面中只能保留这一件独立单品，严禁混入任何其他衣物、项链、包袋、衣架、人体部位或阴影杂物；\n");
        sb.append("4. 单品居中完整展示（四周留约 10% 洁净留白），柔和均匀商业棚拍漫射光，100% 纯白无杂质背景（#FFFFFF），无水印文字。");
        return sb.toString();
    }

    private String buildFlatLayPromptBilingual(String name, String normCat, String catLabel, String subCategory,
                                               String color, String material,
                                               String styleTags, String refMode, boolean usedGrayBackdrop,
                                               MultimodalLlmClient.FlatLayVisualAnchor anchor) {
        StringBuilder sb = new StringBuilder();
        sb.append("High-fidelity commercial e-commerce studio flat-lay restoration. ");
        String targetDesc = catLabel + (subCategory != null && !subCategory.isBlank() ? " (" + subCategory + ")" : "") + " \"" + name + "\"";
        if ("cutout_only".equals(refMode)) {
            sb.append("Image 1 already contains ONLY the isolated target item: ").append(targetDesc).append(". ")
                    .append("Keep the exact garment pixels, silhouette, neckline, color, and construction of Image 1 intact, ");
        } else {
            sb.append("From Image 1, isolate ONLY this single target item: ").append(targetDesc).append(", ")
                    .append("and completely remove any human skin, hair, neck, arms, legs, other garments, necklaces, bags, hangers, and backgrounds. ");
        }
        if ("accessory".equals(normCat)) {
            String subType = resolveItemSubType(normCat, name, subCategory);
            if ("hosiery".equals(subType)) {
                sb.append("Accessory rule (hosiery/stockings): render as a complete, neatly laid-flat matched pair of stockings or over-the-knee socks showing full length, top cuff/lace edge, and exact color/sheerness from Image 1, with ZERO legs, feet, shoes, or skin. ");
            } else if ("earring".equals(subType) || "hair".equals(subType) || "necklace".equals(subType)
                    || "bracelet".equals(subType) || "ring".equals(subType) || "brooch".equals(subType)) {
                sb.append("Accessory rule (jewelry/hair accessory): render as a crisp centered macro product still-life of ONLY this accessory piece(s) on #FFFFFF, with ZERO hair, face, ears, hands, phone, or clothing. ");
            }
        }
        if (!color.isBlank()) sb.append("(color: ").append(color).append(") ");
        if (!material.isBlank()) sb.append("(material: ").append(material).append(") ");
        if (!styleTags.isBlank()) sb.append("(style: ").append(styleTags).append(") ");
        if (usedGrayBackdrop) {
            sb.append("Image 1 uses a light neutral gray backdrop strictly to preserve light-colored edges; replace the background with 100% solid pure white (#FFFFFF) while preserving the light shade of the garment. ");
        }
        if (anchor != null) {
            if (anchor.silhouetteAndCut() != null && !anchor.silhouetteAndCut().isBlank()) {
                sb.append("Locked cut & neckline: ").append(anchor.silhouetteAndCut()).append(". ");
            }
            if (anchor.fabricAndColor() != null && !anchor.fabricAndColor().isBlank()) {
                sb.append("Locked color & fabric: ").append(anchor.fabricAndColor()).append(". ");
            }
            if (anchor.keyDetails() != null && !anchor.keyDetails().isBlank()) {
                sb.append("Key details to keep: ").append(anchor.keyDetails()).append(". ");
            }
            if (anchor.mustExclude() != null && !anchor.mustExclude().isBlank()) {
                sb.append("Strictly forbidden: ").append(anchor.mustExclude()).append(". ");
            }
        }
        sb.append("Only unfold creases, fix perspective tilt, and symmetrically complete occluded edges into a neatly steamed front-facing studio flat-lay shot. ");
        sb.append("Do NOT alter the neckline (never turn off-shoulder into crew neck), do NOT invent nonexistent center seams, pleats, buttons, pockets, prints, or unrelated accessories. ");
        sb.append("Center the single item with ~10% clean margin on a 100% solid pure white (#FFFFFF) studio background, soft even commercial lighting, zero edge shadows, no text or watermarks.");
        return sb.toString();
    }

    private record ModelArchetypeSpec(
            String key,
            String label,
            String shortTag,
            String gender,
            String faceVibe,
            String fitFor,
            String zhPromptDesc,
            String enPromptDesc
    ) {}

    private static final Map<String, ModelArchetypeSpec> MODEL_ARCHETYPES = buildModelArchetypes();

    private static Map<String, ModelArchetypeSpec> buildModelArchetypes() {
        Map<String, ModelArchetypeSpec> map = new LinkedHashMap<>();
        map.put("sweet_pure", new ModelArchetypeSpec(
                "sweet_pure", "纯欲甜妹", "甜美软萌 · 162cm", "female",
                "软萌杏眼 · 梨涡浅笑 · 氛围感黑长卷", "适合甜美少女、学院风、软糯针织与连衣裙",
                "21岁中国甜美少女模特，身高162cm纤细比例，经典纯欲甜妹脸型：圆润清澈的杏眼、饱满幼态胶原苹果肌、淡淡粉嫩唇色与温柔梨涡浅笑、自然空气碎刘海与柔顺黑棕色长微卷发，穿着极简贴身奶白色圆领短袖T恤、浅蓝修身直筒牛仔裤和纯白小白鞋",
                "21yo petite-slender Chinese woman (162cm), sweet soft Chinese Tianmei face with large round luminous eyes, youthful soft cheeks, gentle dimple smile, soft airy wispy bangs and glossy dark-brown slightly wavy long hair, wearing plain fitted cream-white short-sleeve tee, slim light-blue straight jeans, and clean white sneakers"
        ));
        map.put("sweet_campus", new ModelArchetypeSpec(
                "sweet_campus", "元气甜妹", "校花初恋 · 160cm", "female",
                "无辜鹿眼 · 空气刘海高马尾 · 青春校花感", "适合学院百褶裙、针织开衫、元气短裙与日常休闲",
                "20岁中国元气校园甜妹模特，身高160cm娇小纤细比例，清纯初恋脸型：明亮圆润的无辜鹿眼、精致小巧鼻梁、元气甜美微笑、轻盈空气刘海配利落蓬松高马尾黑棕发，穿着极简贴身纯白短袖棉质T恤、浅灰修身休闲直筒裤和白色运动板鞋",
                "20yo petite Chinese campus sweet girl (160cm), innocent sparkling deer eyes, fresh youthful sweet smile, delicate nose, light airy bangs with neat fluffy high ponytail in dark brown hair, wearing plain fitted white cotton tee, slim light-gray trousers, and clean white sneakers"
        ));
        map.put("sweet_doll", new ModelArchetypeSpec(
                "sweet_doll", "软萌幼态", "甜系齐刘海 · 159cm", "female",
                "圆润鹅蛋脸 · 日系漫画齐刘海 · 奶油甜感", "适合日系甜美、洛丽塔/JK学院、泡泡袖与马卡龙色系",
                "19岁中国软萌甜系幼态少女模特，身高159cm精致娇小比例，圆润饱满的鹅蛋小脸、大而柔和的水灵圆眼、自然卧蚕与甜甜软萌浅笑、精致日系漫画感齐刘海配顺滑黑长直发，穿着极简贴身浅米白短袖针织T恤、浅蓝直筒牛仔裤和极简浅色平底单鞋",
                "19yo petite cute Chinese doll-like sweet girl (159cm), soft round oval face, big watery sweet eyes, gentle cute smile, neat Japanese-style straight bangs with sleek long dark straight hair, wearing plain fitted cream short-sleeve knit tee, straight light-blue jeans, and minimal light-colored flat shoes"
        ));
        map.put("gentle_firstlove", new ModelArchetypeSpec(
                "gentle_firstlove", "温柔初恋", "鹅蛋脸浅笑 · 166cm", "female",
                "柔美弯眉 · 锁骨中长微卷 · 温婉邻家", "适合温柔韩系、法式松弛、针织半裙与温柔通勤",
                "24岁中国温柔邻家初恋感女模特，身高166cm匀称纤细比例，柔和精致的鹅蛋脸、弯弯笑眼与温婉气质、浅栗棕色法式锁骨中长层叠微卷发，穿着极简贴身燕麦米色短袖针织上衣、直筒浅卡其西装裤和极简裸色平底单鞋",
                "24yo graceful Chinese gentle sister model (166cm), harmonious soft oval face, warm gentle crescent eyes and serene soft smile, chestnut collarbone-length layered soft waves, wearing plain fitted oatmeal knit short-sleeve top, straight light-beige trousers, and minimal nude flats"
        ));
        map.put("cool_minimal", new ModelArchetypeSpec(
                "cool_minimal", "清冷淡颜", "高智骨相 · 170cm", "female",
                "清冷骨相 · 齐肩黑直发 · 疏离高级感", "适合极简静奢、Clean Fit、黑白灰大衣与智感通勤",
                "24岁中国清冷高级感淡颜女模特，身高170cm修长高挑比例，清晰立体骨相、疏离淡然的清冷气质、低饱和极简淡妆、利落中分齐肩黑长直发，穿着极简贴身浅花灰圆领短袖T恤、炭黑修身直筒西装裤和黑色极简乐福鞋",
                "24yo tall lean Chinese minimalist model (170cm), aloof intellectual Qingleng refined bone structure, calm serene neutral expression, low-saturation natural makeup, sleek shoulder-length straight jet-black hair, wearing plain fitted heather-gray tee, slim charcoal trousers, and minimalist black loafers"
        ));
        map.put("yujie_kusa", new ModelArchetypeSpec(
                "yujie_kusa", "酷飒御姐", "英气短发 · 172cm", "female",
                "立体浓颜 · 利落飒爽短发 · 大女主气场", "适合大女主风衣、皮衣牛仔、利落西装与中性街拍",
                "26岁中国酷飒短发御姐女模特，身高172cm高挑修长比例，立体英气的精致浓颜五官、飒爽清晰眉眼与自信从容气场、利落层次感齐耳黑色短发，穿着极简贴身纯白修身T恤、黑色高腰直筒裤和极简黑色切尔西短靴",
                "26yo tall athletic-slim Chinese cool chic Yujie model (172cm), sharp sculpted features, confident poised gaze, chic short layered black bob/wolf haircut, wearing plain fitted crisp white tee, straight black trousers, and minimal black ankle boots"
        ));
        map.put("male_salt", new ModelArchetypeSpec(
                "male_salt", "盐系男模", "清爽少年 · 182cm", "male",
                "干净清俊 · 顺毛短发 · 日韩少年感", "适合清爽少年感、Clean Fit、衬衫夹克与休闲通勤",
                "23岁中国盐系清爽男模特，身高182cm修长比例，干净清俊的东亚少年脸型、温和清爽神态、自然顺毛黑色层次短发，穿着极简贴身纯白圆领棉T恤、炭灰色修身直筒长裤和干净纯白板鞋",
                "23yo tall lean handsome Chinese Yanxi young male model (182cm), clean clear East Asian features, calm pleasant expression, soft natural dark layered short hair, wearing plain fitted crisp white crew-neck tee, slim charcoal trousers, and minimal white sneakers"
        ));
        return Collections.unmodifiableMap(map);
    }

    public AiConfigDto.CustomModelVo generateCustomStudioModel(Long userId, AiConfigDto.GenerateModelRequest req) {
        AiConfigService.ResolvedAiCredentials creds = aiConfigService.resolveForUser(userId);
        if (!creds.vtonActive() && !creds.imageActive()) {
            throw new BusinessException(ErrorCode.PARAM_INVALID,
                    "尚未配置云端生图或百炼多图通道，请先前往「我的 → 偏好与设置 → AI 模型配置」填写后再生成专属模特");
        }

        String rawKey = (req != null && req.getArchetype() != null && !req.getArchetype().isBlank())
                ? req.getArchetype().trim().toLowerCase(Locale.ROOT)
                : "sweet_pure";
        ModelArchetypeSpec spec = MODEL_ARCHETYPES.getOrDefault(rawKey, MODEL_ARCHETYPES.get("sweet_pure"));
        String extra = (req != null && req.getCustomPrompt() != null) ? req.getCustomPrompt().trim() : "";

        String zhPrompt = "商业服装虚拟试穿专用全身棚拍基础模特照（3:4竖构图）。"
                + spec.zhPromptDesc() + "。"
                + (extra.isBlank() ? "" : "用户定制细节：" + extra + "。")
                + "正面直视镜头自然端正站立，双手自然垂放略微离身，从头顶到双脚鞋底完整全身入镜（上下留白充足），"
                + "100% 纯白无杂质无缝棚拍背景（#FFFFFF），柔和均匀商业漫射光，皮肤与五官真实自然高清摄影质感，无包包道具、无地面深色阴影、无文字水印。";

        String enPrompt = "Commercial fashion virtual try-on full-body studio base model portrait (3:4 vertical). "
                + spec.enPromptDesc() + ". "
                + (extra.isBlank() ? "" : "Additional user preference: " + extra + ". ")
                + "Standing straight facing directly toward the camera in a natural relaxed pose from head to toe with both shoes fully visible, "
                + "arms relaxed slightly away from torso, 100% solid pure white (#FFFFFF) seamless studio backdrop, even diffused commercial studio lighting, "
                + "photorealistic crisp portrait, zero bags or props, zero dark floor shadows, zero text or watermarks.";

        byte[] bytes = null;
        String engineUsed = null;
        Exception lastErr = null;

        if (creds.vtonActive()) {
            try {
                DashScopeVtonClient.VtonResult res = dashScopeVtonClient.generateStudioModelPortrait(
                        creds.vtonApiKey(), creds.vtonModel(), zhPrompt);
                if (res != null && res.imageBytes() != null && res.imageBytes().length >= 64) {
                    bytes = res.imageBytes();
                    engineUsed = "dashscope/" + res.modelUsed();
                }
            } catch (Exception ex) {
                lastErr = ex;
                log.warn("Bailian studio model generation failed ({}), trying general image fallback", ex.getMessage());
            }
        }

        if (bytes == null && creds.imageActive()) {
            try {
                MultimodalLlmClient.GeneratedImageResult gen = llmClient.generateEditorialTryOn(
                        creds, enPrompt, Collections.emptyList(), "auto");
                if (gen != null && gen.imageBytes() != null && gen.imageBytes().length >= 64) {
                    bytes = gen.imageBytes();
                    String modelName = (creds.imageModel() != null && !creds.imageModel().isBlank())
                            ? creds.imageModel().trim() : "gpt-image-1";
                    engineUsed = "image/" + modelName;
                }
            } catch (Exception ex) {
                lastErr = ex;
                log.warn("General image studio model generation failed: {}", ex.getMessage());
            }
        }

        if (bytes == null || bytes.length < 64) {
            String reason = lastErr != null && lastErr.getMessage() != null ? lastErr.getMessage() : "上游未返回有效图片";
            throw new BusinessException(ErrorCode.AI_UPSTREAM_ERROR, "AI 生成定制模特失败：" + reason);
        }

        StorageService.StoredImage stored = storageService.storeGeneratedImageBytes(userId, bytes, "custom_model_" + spec.key());
        String filename = stored.url().substring(stored.url().lastIndexOf('/') + 1);
        return toCustomModelVo(userId, filename, spec, engineUsed);
    }

    public List<AiConfigDto.CustomModelVo> listCustomStudioModels(Long userId) {
        List<String> files = storageService.listUserCustomModelFilenames(userId);
        List<AiConfigDto.CustomModelVo> out = new ArrayList<>();
        for (String filename : files) {
            ModelArchetypeSpec spec = resolveArchetypeFromFilename(filename);
            out.add(toCustomModelVo(userId, filename, spec, "custom"));
        }
        return out;
    }

    public void deleteCustomStudioModel(Long userId, String filename) {
        storageService.deleteUserCustomModel(userId, filename);
    }

    private ModelArchetypeSpec resolveArchetypeFromFilename(String filename) {
        String lower = filename != null ? filename.toLowerCase(Locale.ROOT) : "";
        for (ModelArchetypeSpec spec : MODEL_ARCHETYPES.values()) {
            if (lower.startsWith("custom_model_" + spec.key() + "_")) {
                return spec;
            }
        }
        return MODEL_ARCHETYPES.get("sweet_pure");
    }

    public String resolveArchetypeLabel(String rawArchetype) {
        String key = (rawArchetype != null && !rawArchetype.isBlank())
                ? rawArchetype.trim().toLowerCase(Locale.ROOT)
                : "sweet_pure";
        return MODEL_ARCHETYPES.getOrDefault(key, MODEL_ARCHETYPES.get("sweet_pure")).label();
    }

    private AiConfigDto.CustomModelVo toCustomModelVo(Long userId, String filename, ModelArchetypeSpec spec, String engineUsed) {
        String url = "/uploads/user_" + userId + "/" + filename;
        return AiConfigDto.CustomModelVo.builder()
                .id(url)
                .filename(filename)
                .archetype(spec.key())
                .label(spec.label())
                .shortTag(spec.shortTag())
                .gender(spec.gender())
                .faceVibe(spec.faceVibe())
                .fitFor(spec.fitFor())
                .imageUrl(url)
                .engineUsed(engineUsed)
                .build();
    }

    /**
     * Breaks down an already-stored community or street-snap image on demand (lazy VLM + smart keyword fallback),
     * matching extracted garments against the caller's personal wardrobe and building 5-platform search links.
     */
    public VisionDto.InspirationAnalyzeVo breakdownStoredImage(Long userId,
                                                               StorageService.StoredImage stored,
                                                               String contextHint,
                                                               BigDecimal budgetLimit) {
        BigDecimal budget = budgetLimit != null ? budgetLimit : new BigDecimal("300");
        List<WardrobeItem> userWardrobe = wardrobeItemMapper.selectList(
                new LambdaQueryWrapper<WardrobeItem>()
                        .eq(WardrobeItem::getUserId, userId)
                        .and(w -> w.isNull(WardrobeItem::getSourceType)
                                .or()
                                .ne(WardrobeItem::getSourceType, WardrobeService.SOURCE_REMIX_DRAFT)));

        boolean usedRealLlm = false;
        String overallStyle = "日常氛围穿搭";
        String notice;
        List<RawDetectedPiece> pieces = new ArrayList<>();

        AiConfigService.ResolvedAiCredentials creds = aiConfigService.resolveForUser(userId);
        if (stored != null && creds.visionActive()) {
            try {
                String dataUri = storageService.toDataUri(stored.bytes(), stored.mimeType());
                JsonNode json = llmClient.analyzeStreetInspiration(creds, dataUri, contextHint, budget.toPlainString());
                overallStyle = json.path("overallStyle").asText("日常实拍穿搭");
                pieces = parseStreetDetectedItems(json);
                if (!pieces.isEmpty()) {
                    usedRealLlm = true;
                    notice = "已调用多模态模型 (" + creds.visionModel() + ") 识别同款单品并完成个人衣橱比对";
                } else {
                    pieces = inferPiecesFromTextHint(contextHint);
                    notice = "模型未检出清晰单品边界，已结合图文关键词完成单品拆解与衣橱比对";
                }
            } catch (Exception e) {
                log.warn("VLM breakdown failed for community image, falling back to text hints: {}", e.getMessage());
                pieces = inferPiecesFromTextHint(contextHint);
                notice = "视觉模型调用超时或受限，已根据标题与标签智能拆解同款并检索衣橱";
            }
        } else {
            pieces = inferPiecesFromTextHint(contextHint);
            notice = "已结合图片主题标签拆解推荐单品，点击各平台即可搜同款或平替（配置视觉模型 Key 后支持像素级识图）";
        }

        List<VisionDto.InspirationItemMatch> matches = buildInspirationMatches(userWardrobe, pieces, budget);
        return VisionDto.InspirationAnalyzeVo.builder()
                .overallStyle(overallStyle)
                .inspirationImageUrl(stored != null ? stored.url() : null)
                .items(matches)
                .usedRealLlm(usedRealLlm)
                .notice(notice)
                .build();
    }

    /**
     * Public helper for CommunityService to dynamically match a post's objective worn item against the viewer's wardrobe.
     */
    public MatchScoreResult matchWornItemToWardrobe(List<WardrobeItem> viewerWardrobe,
                                                    String category,
                                                    String name,
                                                    String color,
                                                    String svgType) {
        return matchWornItemToWardrobe(viewerWardrobe, category, null, name, color, svgType);
    }

    public MatchScoreResult matchWornItemToWardrobe(List<WardrobeItem> viewerWardrobe,
                                                    String category,
                                                    String subCategory,
                                                    String name,
                                                    String color,
                                                    String svgType) {
        if (viewerWardrobe == null || viewerWardrobe.isEmpty()) {
            return null;
        }
        String normCat = wardrobeService.refineCategory(category != null ? category : "top", subCategory, name, null);
        String resolvedSub = inferSubCategoryLabel(normCat, name, subCategory);
        String normSvg = (svgType != null && !svgType.isBlank())
                ? svgType
                : wardrobeService.inferSvgType(normCat, name != null ? name : "");
        RawDetectedPiece piece = new RawDetectedPiece(
                categoryToLabel(normCat),
                name != null ? name : "单品",
                normCat,
                resolvedSub,
                color != null ? color : "米白",
                resolveColorHex(color),
                normSvg,
                Collections.emptyList(),
                Objects.toString(name, ""),
                50, 50, null
        );
        MatchResult res = findBestWardrobeMatch(viewerWardrobe, piece);
        return res != null ? new MatchScoreResult(res.item.getId(), res.item.getName(), res.similarity) : null;
    }

    public record MatchScoreResult(Long itemId, String itemName, int similarity) {}

    public VisionDto.InspirationAnalyzeVo analyzeInspiration(Long userId, MultipartFile file, String presetId,
                                                             String userQuery, BigDecimal budgetLimit) {
        BigDecimal budget = budgetLimit != null ? budgetLimit : new BigDecimal("300");
        List<WardrobeItem> userWardrobe = wardrobeItemMapper.selectList(
                new LambdaQueryWrapper<WardrobeItem>()
                        .eq(WardrobeItem::getUserId, userId)
                        .and(w -> w.isNull(WardrobeItem::getSourceType)
                                .or()
                                .ne(WardrobeItem::getSourceType, WardrobeService.SOURCE_REMIX_DRAFT)));

        String inspirationUrl = null;
        boolean usedRealLlm = false;
        String notice;
        String overallStyle = "韩系松弛通勤";
        List<RawDetectedPiece> pieces = new ArrayList<>();

        if (file != null && !file.isEmpty()) {
            StorageService.StoredImage stored = storageService.validateAndStoreImage(userId, file, "insp");
            inspirationUrl = stored.url();
            AiConfigService.ResolvedAiCredentials creds = aiConfigService.resolveForUser(userId);
            if (creds.visionActive()) {
                String dataUri = storageService.toDataUri(stored.bytes(), stored.mimeType());
                JsonNode json = llmClient.analyzeStreetInspiration(creds, dataUri, userQuery, budget.toPlainString());
                overallStyle = json.path("overallStyle").asText("个性化街拍穿搭");
                pieces = parseStreetDetectedItems(json);
                usedRealLlm = true;
                notice = "已调用服务端多模态模型 (" + creds.visionModel() + ") 完成街拍单品拆解与个人衣橱检索";
            } else {
                pieces = buildPresetPieces("insp-1");
                notice = "街拍图片已保存；未配置模型 API Key，已使用默认街拍拆解结构结合你的个人衣橱进行匹配";
            }
        } else {
            String pid = (presetId != null && !presetId.isBlank()) ? presetId : "insp-1";
            overallStyle = "insp-2".equals(pid) ? "美拉德复古学院风" : "韩系松弛通勤";
            pieces = buildPresetPieces(pid);
            notice = "已完成灵感拆解，仅检索当前登录用户的个人衣橱并按预算 ≤ ¥" + budget.stripTrailingZeros().toPlainString() + " 召回平替";
        }

        List<VisionDto.InspirationItemMatch> matches = buildInspirationMatches(userWardrobe, pieces, budget);

        return VisionDto.InspirationAnalyzeVo.builder()
                .overallStyle(overallStyle)
                .inspirationImageUrl(inspirationUrl)
                .items(matches)
                .usedRealLlm(usedRealLlm)
                .notice(notice)
                .build();
    }

    private List<RawDetectedPiece> parseStreetDetectedItems(JsonNode json) {
        List<RawDetectedPiece> pieces = new ArrayList<>();
        JsonNode arr = json.path("detectedItems");
        int idx = 0;
        int[][] defaultCoords = {{26, 26}, {74, 24}, {30, 68}, {75, 74}, {50, 48}};
        if (arr.isArray()) {
            for (JsonNode n : arr) {
                String name = n.path("name").asText("拆解单品");
                String rawSubCat = n.path("subCategory").asText("");
                List<String> tags = new ArrayList<>();
                if (n.path("styleTags").isArray()) n.path("styleTags").forEach(t -> tags.add(t.asText()));
                String cat = wardrobeService.refineCategory(
                        n.path("category").asText("top"), rawSubCat, name, String.join(" ", tags));
                String subCat = inferSubCategoryLabel(cat, name, rawSubCat);
                String color = n.path("color").asText("燕麦");
                String hex = n.path("colorHex").asText(resolveColorHex(color));
                int px = n.path("posX").asInt(defaultCoords[idx % defaultCoords.length][0]);
                int py = n.path("posY").asInt(defaultCoords[idx % defaultCoords.length][1]);
                String defaultSlot = ("accessory".equals(cat) && subCat != null && subCat.contains("丝袜"))
                        ? "袜饰" : categoryToLabel(cat);
                String rawSlot = n.path("slotLabel").asText(defaultSlot);
                if ("accessory".equals(cat) && ("下装".equals(rawSlot) || "上衣".equals(rawSlot))) {
                    rawSlot = defaultSlot;
                }
                pieces.add(new RawDetectedPiece(
                        rawSlot,
                        name, cat, subCat, color, hex,
                        wardrobeService.inferSvgType(cat, name),
                        tags, n.path("keywords").asText(name + " " + color), px, py,
                        normalizeBoundingBox(n.path("bbox"))
                ));
                idx++;
            }
        }
        return pieces;
    }

    private List<VisionDto.InspirationItemMatch> buildInspirationMatches(List<WardrobeItem> userWardrobe,
                                                                       List<RawDetectedPiece> pieces,
                                                                       BigDecimal budget) {
        List<VisionDto.InspirationItemMatch> matches = new ArrayList<>();
        for (RawDetectedPiece p : pieces) {
            MatchResult best = findBestWardrobeMatch(userWardrobe, p);
            String cleanQuery = com.wardrobe.common.ExternalSearchLinkBuilder.buildCleanQuery(p.color, p.name, p.keywords);
            List<OutfitDto.ProductVo> products = best == null
                    ? commerceMatchService.matchProductsStrict(p.category, p.keywords, p.color, budget, 2)
                    : Collections.emptyList();
            List<com.wardrobe.common.ExternalSearchLinkBuilder.ExternalSearchLink> externalLinks =
                    com.wardrobe.common.ExternalSearchLinkBuilder.buildLinks(cleanQuery, p.category, budget);
            String matchSource = best != null ? "wardrobe" : (!products.isEmpty() ? "catalog" : "external_fallback");
            matches.add(VisionDto.InspirationItemMatch.builder()
                    .slotLabel(p.slotLabel)
                    .name(p.name)
                    .category(p.category)
                    .subCategory(p.subCategory)
                    .color(p.color)
                    .colorHex(p.colorHex)
                    .svgType(p.svgType)
                    .styleTags(p.styleTags)
                    .keywords(p.keywords)
                    .searchQuery(cleanQuery)
                    .matchSource(matchSource)
                    .bbox(p.bbox)
                    .posX(p.posX)
                    .posY(p.posY)
                    .matchedWardrobe(best != null ? wardrobeService.toVo(best.item) : null)
                    .similarity(best != null ? best.similarity : 0)
                    .products(products)
                    .externalLinks(externalLinks)
                    .build());
        }
        return matches;
    }

    private List<RawDetectedPiece> inferPiecesFromTextHint(String contextHint) {
        String text = Objects.toString(contextHint, "").toLowerCase(Locale.ROOT);
        List<RawDetectedPiece> out = new ArrayList<>();

        if (text.contains("西装") || text.contains("大衣") || text.contains("风衣") || text.contains("开衫") || text.contains("夹克")) {
            String name = text.contains("大衣") ? "修身显瘦毛呢大衣"
                    : text.contains("风衣") ? "气质翻领系带长风衣"
                    : text.contains("开衫") ? "软糯修身针织开衫"
                    : text.contains("夹克") ? "利落短款修身夹克"
                    : "极简微廓形西装外套";
            String color = text.contains("黑") ? "炭黑" : (text.contains("灰") ? "花灰" : "燕麦");
            out.add(new RawDetectedPiece("外套", name, "outerwear", inferSubCategoryLabel("outerwear", name, null),
                    color, resolveColorHex(color),
                    wardrobeService.inferSvgType("outerwear", name),
                    List.of("氛围感", "日常百搭"), color + " " + name, 26, 26, null));
        }

        if (text.contains("连衣裙") || text.contains("吊带裙") || text.contains("包臀裙") || text.contains("碎花裙")) {
            String name = text.contains("吊带") ? "纯欲修身吊带连衣裙"
                    : text.contains("包臀") ? "纯欲修身显瘦包臀短裙"
                    : "温柔氛围感收腰连衣裙";
            String color = text.contains("粉") ? "柔粉" : (text.contains("黑") ? "炭黑" : "米白");
            out.add(new RawDetectedPiece("连衣裙", name, "dress", inferSubCategoryLabel("dress", name, null),
                    color, resolveColorHex(color),
                    "pleated_skirt", List.of("纯欲约会", "温柔显瘦"), color + " " + name, 50, 44, null));
        } else {
            String topName = text.contains("一字肩") ? "法式露锁骨一字肩针织上衣"
                    : text.contains("蕾丝") ? "微透蕾丝花边修身上衣"
                    : text.contains("衬衫") ? "垂感光泽缎面衬衫"
                    : "修身显瘦针织打底衫";
            String topColor = text.contains("红") ? "酒红" : (text.contains("黑") ? "炭黑" : "米白");
            out.add(new RawDetectedPiece("上衣", topName, "top", inferSubCategoryLabel("top", topName, null),
                    topColor, resolveColorHex(topColor),
                    "cardigan", List.of("显瘦修身", "氛围感"), topColor + " " + topName, 52, 28, null));

            if (text.contains("百褶") || text.contains("短裙") || text.contains("半身裙") || text.contains("jk") || text.contains("裙")) {
                String skName = text.contains("百褶") ? "高腰显腿长A字百褶短裙"
                        : text.contains("开叉") ? "暗纹蕾丝高开叉半身裙"
                        : "高腰A字显瘦短裙";
                String skColor = text.contains("格纹") ? "燕麦" : "炭黑";
                out.add(new RawDetectedPiece("下装", skName, "bottom", inferSubCategoryLabel("bottom", skName, null),
                        skColor, resolveColorHex(skColor),
                        "pleated_skirt", List.of("甜酷百褶", "显腿长"), skColor + " " + skName, 50, 56, null));
            } else if (text.contains("牛仔") || text.contains("阔腿") || text.contains("微喇") || text.contains("裤")) {
                String ptName = text.contains("微喇") ? "高腰显腿直微喇长裤"
                        : text.contains("阔腿") ? "高腰垂感直筒阔腿裤"
                        : "高腰显瘦直筒牛仔裤";
                String ptColor = text.contains("黑") ? "炭黑" : "牛仔蓝";
                out.add(new RawDetectedPiece("下装", ptName, "bottom", inferSubCategoryLabel("bottom", ptName, null),
                        ptColor, resolveColorHex(ptColor),
                        text.contains("牛仔") ? "jeans" : "trousers",
                        List.of("显腿长", "日常通勤"), ptColor + " " + ptName, 50, 58, null));
            }
        }

        if (text.contains("黑丝") || text.contains("丝袜") || text.contains("过膝袜") || text.contains("渔网")) {
            String sockName = text.contains("过膝") ? "防滑蕾丝边显瘦过膝袜"
                    : text.contains("渔网") ? "细腻小格网纹透肤丝袜"
                    : "超薄透肤哑光防勾黑丝袜";
            String sockColor = text.contains("薄荷") ? "薄荷绿" : (text.contains("白") ? "纯白" : "炭黑");
            out.add(new RawDetectedPiece("袜饰", sockName, "accessory", "丝袜/过膝袜", sockColor, resolveColorHex(sockColor),
                    "tote_bag", List.of("过膝袜显腿长", "黑丝穿搭"), sockColor + " 显瘦 " + sockName, 44, 72, null));
        }

        if (text.contains("高跟") || text.contains("细跟") || text.contains("猫跟") || text.contains("长靴") || text.contains("乐福") || text.contains("靴")) {
            String shoeName = text.contains("长靴") ? "弹力贴腿瘦瘦过膝长靴"
                    : text.contains("乐福") ? "复古亮面厚底乐福鞋"
                    : text.contains("猫跟") ? "法式珍珠绊带低猫跟高跟鞋"
                    : "漆皮尖头露跟细高跟鞋";
            String shoeColor = text.contains("酒红") ? "酒红" : (text.contains("白") ? "米白" : "炭黑");
            out.add(new RawDetectedPiece("鞋履", shoeName, "shoes", inferSubCategoryLabel("shoes", shoeName, null),
                    shoeColor, resolveColorHex(shoeColor),
                    "loafers", List.of("显腿长", "约会穿搭"), shoeColor + " " + shoeName, 62, 84, null));
        } else if (out.size() < 3) {
            out.add(new RawDetectedPiece("鞋履", "极简尖头细跟高跟鞋", "shoes", "高跟鞋", "炭黑", "#1C1C1E",
                    "loafers", List.of("百搭显高"), "黑色 尖头 高跟鞋", 62, 84, null));
        }

        if (text.contains("包") || text.contains("腋下") || text.contains("托特")) {
            String bagName = text.contains("托特") ? "通勤大容量荔枝纹托特包" : "极简法式小众腋下肩背包";
            out.add(new RawDetectedPiece("包袋", bagName, "bag", inferSubCategoryLabel("bag", bagName, null),
                    "炭黑", "#262628",
                    "crossbody_bag", List.of("氛围感配件"), bagName, 76, 62, null));
        }

        return out.size() > 5 ? out.subList(0, 5) : out;
    }

    public static String resolveItemSubType(String category, String name, String subCategory) {
        String cat = Objects.toString(category, "").trim().toLowerCase(Locale.ROOT);
        String hay = (Objects.toString(name, "") + " " + Objects.toString(subCategory, "")).toLowerCase(Locale.ROOT);
        if ("accessory".equals(cat)) {
            if (containsAny(hay, "丝袜", "黑丝", "白丝", "过膝袜", "长筒袜", "连裤袜", "打底袜", "渔网", "吊带袜", "堆堆袜", "中筒袜", "袜")) {
                return "hosiery";
            }
            if (containsAny(hay, "耳环", "耳钉", "耳饰", "耳夹", "耳坠")) {
                return "earring";
            }
            if (containsAny(hay, "发夹", "发卡", "发饰", "发箍", "发圈", "发带", "头饰", "抓夹", "鲨鱼夹", "蝴蝶结发")) {
                return "hair";
            }
            if (containsAny(hay, "项链", "颈链", "锁骨链", "吊坠", "choker")) {
                return "necklace";
            }
            if (containsAny(hay, "手链", "手镯", "手串", "腕表", "手表")) {
                return "bracelet";
            }
            if (containsAny(hay, "戒指", "指环")) {
                return "ring";
            }
            if (containsAny(hay, "帽")) {
                return "hat";
            }
            if (containsAny(hay, "围巾", "丝巾", "披肩")) {
                return "scarf";
            }
            if (containsAny(hay, "墨镜", "太阳镜", "眼镜")) {
                return "eyewear";
            }
            if (containsAny(hay, "腰带", "皮带")) {
                return "belt";
            }
            if (containsAny(hay, "胸针", "别针", "挂饰")) {
                return "brooch";
            }
            return null;
        }
        if ("bottom".equals(cat)) {
            if (hay.contains("裙")) return "skirt";
            if (containsAny(hay, "短裤", "热裤", "五分裤")) return "shorts";
            if (hay.contains("裤")) return "pants";
            return null;
        }
        if ("shoes".equals(cat)) {
            if (containsAny(hay, "高跟", "细跟", "猫跟", "粗跟高跟")) return "heels";
            if (hay.contains("靴")) return "boots";
            if (containsAny(hay, "运动", "德训", "板鞋", "帆布", "老爹鞋", "球鞋")) return "sneakers";
            if (containsAny(hay, "凉鞋", "拖鞋")) return "sandals";
            if (containsAny(hay, "乐福", "玛丽珍", "单鞋", "平底", "芭蕾")) return "flats";
            return null;
        }
        return null;
    }

    public static String inferSubCategoryLabel(String category, String name, String rawSubCategory) {
        if (rawSubCategory != null && !rawSubCategory.isBlank()) {
            return rawSubCategory.trim();
        }
        String cat = Objects.toString(category, "").trim().toLowerCase(Locale.ROOT);
        String subType = resolveItemSubType(cat, name, null);
        if ("accessory".equals(cat)) {
            if (subType == null) return "其他配饰";
            return switch (subType) {
                case "hosiery" -> "丝袜/过膝袜";
                case "earring" -> "耳环/耳饰";
                case "hair" -> "发饰/发夹";
                case "necklace" -> "项链/颈饰";
                case "bracelet" -> "手链/手镯";
                case "ring" -> "戒指";
                case "hat" -> "帽子";
                case "scarf" -> "围巾/丝巾";
                case "eyewear" -> "眼镜/墨镜";
                case "belt" -> "腰带";
                case "brooch" -> "胸针/挂饰";
                default -> "其他配饰";
            };
        }
        if ("bottom".equals(cat)) {
            if ("skirt".equals(subType)) return "半身裙";
            if ("shorts".equals(subType)) return "短裤";
            if ("pants".equals(subType)) return "长裤";
        }
        if ("shoes".equals(cat) && subType != null) {
            return switch (subType) {
                case "heels" -> "高跟鞋";
                case "boots" -> "靴子";
                case "sneakers" -> "运动/德训鞋";
                case "sandals" -> "凉鞋";
                case "flats" -> "乐福/单鞋";
                default -> null;
            };
        }
        return null;
    }

    public static int colorSimilarityBonus(String colorA, String colorB) {
        String a = Objects.toString(colorA, "").trim();
        String b = Objects.toString(colorB, "").trim();
        if (a.isEmpty() || b.isEmpty()) return 0;
        if (a.equalsIgnoreCase(b) || a.contains(b) || b.contains(a)) {
            return 14;
        }
        String famA = colorFamily(a);
        String famB = colorFamily(b);
        if (famA != null && famA.equals(famB)) {
            return 9;
        }
        if (famA != null && famB != null && !famA.equals(famB) && isVividOrDistinctColor(famA) && isVividOrDistinctColor(famB)) {
            return -10;
        }
        return 0;
    }

    private static String colorFamily(String color) {
        String c = color.toLowerCase(Locale.ROOT);
        if (containsAny(c, "黑", "炭黑", "墨黑")) return "black";
        if (containsAny(c, "白", "米白", "纯白", "奶白", "象牙")) return "white";
        if (containsAny(c, "灰", "银")) return "gray";
        if (containsAny(c, "薄荷", "绿", "青", "牛油果", "橄榄", "军绿")) return "green";
        if (containsAny(c, "蓝", "牛仔", "藏蓝", "雾霾蓝", "天蓝", "湖蓝")) return "blue";
        if (containsAny(c, "粉", "藕粉", "玫", "桃")) return "pink";
        if (containsAny(c, "红", "酒红", "砖红", "枣红", "橘", "橙")) return "red";
        if (containsAny(c, "黄", "鹅黄", "奶黄", "金")) return "yellow";
        if (containsAny(c, "紫", "香芋", "薰衣草")) return "purple";
        if (containsAny(c, "棕", "咖", "焦糖", "卡其", "燕麦", "驼", "大地", "杏")) return "brown";
        return null;
    }

    private static boolean isVividOrDistinctColor(String family) {
        return "green".equals(family) || "blue".equals(family) || "pink".equals(family)
                || "red".equals(family) || "purple".equals(family) || "yellow".equals(family)
                || "black".equals(family);
    }

    private static boolean containsAny(String hay, String... needles) {
        for (String n : needles) {
            if (hay.contains(n)) return true;
        }
        return false;
    }

    private MatchResult findBestWardrobeMatch(List<WardrobeItem> wardrobe, RawDetectedPiece piece) {
        WardrobeItem bestItem = null;
        int bestScore = 0;
        String pieceSubType = resolveItemSubType(piece.category, piece.name, piece.subCategory);

        for (WardrobeItem item : wardrobe) {
            if (!piece.category.equalsIgnoreCase(item.getCategory())) continue;
            String itemSubType = resolveItemSubType(item.getCategory(), item.getName(), item.getSubCategory());
            if (pieceSubType != null && itemSubType != null && !pieceSubType.equals(itemSubType)) {
                continue;
            }

            int score = 60;
            if ("accessory".equalsIgnoreCase(piece.category)) {
                if (pieceSubType != null && pieceSubType.equals(itemSubType)) {
                    score += 24;
                } else if (hasSharedKeyword(piece.name, item.getName())) {
                    score += 18;
                }
            } else {
                String itemSvg = item.getSvgType() != null ? item.getSvgType() : wardrobeService.inferSvgType(item.getCategory(), item.getName());
                if (piece.svgType.equalsIgnoreCase(itemSvg)) {
                    score += 24;
                } else if (pieceSubType != null && pieceSubType.equals(itemSubType)) {
                    score += 18;
                }
            }

            score += colorSimilarityBonus(piece.color, item.getColor());

            List<String> itemTags = jsonUtils.toStringList(item.getStyleTags());
            for (String t : piece.styleTags) {
                if (itemTags.contains(t)) {
                    score += 3;
                }
            }
            score = Math.max(0, Math.min(98, score));
            // Require strong match (>= 82) so missing outerwear/signature items trigger commerce dupes
            if (score >= 82 && score > bestScore) {
                bestScore = score;
                bestItem = item;
            }
        }
        return bestItem != null ? new MatchResult(bestItem, bestScore) : null;
    }

    private static boolean hasSharedKeyword(String a, String b) {
        if (a == null || b == null) return false;
        String ca = a.replaceAll("\\s+", "");
        String cb = b.replaceAll("\\s+", "");
        for (int i = 0; i <= ca.length() - 2; i++) {
            String sub = ca.substring(i, i + 2);
            if (cb.contains(sub)) return true;
        }
        return false;
    }

    private List<RawDetectedPiece> buildPresetPieces(String presetId) {
        if ("insp-2".equals(presetId)) {
            return List.of(
                    new RawDetectedPiece("外套", "复古美拉德翻毛麂皮夹克", "outerwear", "夹克", "焦糖棕", "#8A5230", "suede_jacket",
                            List.of("美拉德复古", "工装休闲"), "美拉德 麂皮 夹克 外套", 26, 26, null),
                    new RawDetectedPiece("上衣", "法式藏蓝条纹海魂衫", "top", "T恤/长袖", "牛仔蓝", "#3B5372", "striped_shirt",
                            List.of("法式松弛", "Clean Fit"), "条纹 海魂衫 打底", 74, 24, null),
                    new RawDetectedPiece("下装", "黑色高腰垂感阔腿裤", "bottom", "阔腿裤", "炭黑", "#262628", "trousers",
                            List.of("极简通勤", "干练面试"), "黑色 垂感 阔腿裤", 30, 68, null),
                    new RawDetectedPiece("鞋履", "米灰复古德训鞋", "shoes", "运动/德训鞋", "燕麦", "#DFD3C3", "sneakers",
                            List.of("Clean Fit", "日常休闲"), "米灰 复古 德训鞋", 75, 74, null)
            );
        }
        return List.of(
                new RawDetectedPiece("外套", "米色双排扣短款风衣", "outerwear", "风衣", "燕麦", "#DFD3C3", "trench",
                        List.of("极简通勤", "英伦风"), "米色 双排扣 短款 风衣", 26, 26, null),
                new RawDetectedPiece("上衣", "纯白宽松圆领内搭T", "top", "T恤", "纯白", "#FFFFFF", "tshirt",
                        List.of("Clean Fit", "百搭"), "白色 基础 T恤", 74, 24, null),
                new RawDetectedPiece("下装", "高腰深蓝直筒牛仔裤", "bottom", "牛仔裤", "牛仔蓝", "#3B5372", "jeans",
                        List.of("Clean Fit", "日常休闲"), "深蓝 直筒 牛仔裤", 30, 68, null),
                new RawDetectedPiece("鞋履", "复古焦糖棕乐福鞋", "shoes", "乐福/单鞋", "焦糖棕", "#8A5230", "loafers",
                        List.of("极简通勤", "美拉德复古"), "焦糖棕 皮质 乐福鞋", 75, 74, null)
        );
    }

    private String resolveColorHex(String color) {
        if (color == null) return "#F3EDE2";
        if (color.contains("纯白") || color.equals("白") || color.contains("白色")) return "#FFFFFF";
        if (color.contains("米白")) return "#F3EDE2";
        if (color.contains("燕麦")) return "#DFD3C3";
        if (color.contains("卡其")) return "#C7B299";
        if (color.contains("棕") || color.contains("咖")) return "#8A5230";
        if (color.contains("薄荷")) return "#7FD8BE";
        if (color.contains("浅绿") || color.contains("牛油果")) return "#9BC49B";
        if (color.contains("绿")) return "#6E7F52";
        if (color.contains("粉")) return "#F4C2CE";
        if (color.contains("酒红")) return "#5E182E";
        if (color.contains("红")) return "#B83B3B";
        if (color.contains("紫")) return "#C8B8E0";
        if (color.contains("黄")) return "#F2DF9B";
        if (color.contains("银")) return "#D4D7DC";
        if (color.contains("金")) return "#D8B56C";
        if (color.contains("灰")) return "#8E9299";
        if (color.contains("牛仔") || color.contains("藏蓝") || color.contains("深蓝")) return "#3B5372";
        if (color.contains("雾霾蓝") || color.contains("浅蓝") || color.contains("蓝")) return "#6F869C";
        if (color.contains("黑")) return "#262628";
        return "#DFD3C3";
    }

    private String guessCategoryFromFilename(String name) {
        if (name.contains("coat") || name.contains("jacket") || name.contains("blazer") || name.contains("trench") || name.contains("外套") || name.contains("风衣") || name.contains("开衫")) return "outerwear";
        if (name.contains("dress") || name.contains("连衣裙") || name.contains("礼服")) return "dress";
        if (name.contains("pant") || name.contains("jean") || name.contains("skirt") || name.contains("裤") || name.contains("裙")) return "bottom";
        if (name.contains("shoe") || name.contains("sneaker") || name.contains("loafer") || name.contains("鞋")) return "shoes";
        if (name.contains("bag") || name.contains("tote") || name.contains("包")) return "bag";
        if (name.contains("sock") || name.contains("stocking") || name.contains("丝袜") || name.contains("堆堆袜")
                || name.contains("necklace") || name.contains("earring") || name.contains("hat") || name.contains("scarf")
                || name.contains("项链") || name.contains("耳环") || name.contains("帽") || name.contains("围巾")) return "accessory";
        return "top";
    }

    private String guessNameFromFilename(String filename, String category) {
        return switch (category) {
            case "outerwear" -> "燕麦通勤外套（待复核）";
            case "dress" -> "优雅质感连衣裙（待复核）";
            case "bottom" -> "高腰垂感长裤（待复核）";
            case "shoes" -> "极简百搭鞋履（待复核）";
            case "bag" -> "极简通勤手袋（待复核）";
            case "accessory" -> "质感时尚配饰（待复核）";
            default -> "简约百搭上衣（待复核）";
        };
    }

    private String guessColorFromFilename(String filename) {
        if (filename.contains("black") || filename.contains("黑")) return "炭黑";
        if (filename.contains("blue") || filename.contains("jean") || filename.contains("蓝")) return "牛仔蓝";
        if (filename.contains("brown") || filename.contains("棕")) return "焦糖棕";
        if (filename.contains("white") || filename.contains("白")) return "米白";
        return "燕麦";
    }

    private String categoryToLabel(String cat) {
        return switch (cat) {
            case "outerwear" -> "外套";
            case "top" -> "上衣";
            case "dress" -> "连衣裙";
            case "bottom" -> "下装";
            case "shoes" -> "鞋履";
            case "bag" -> "包袋";
            case "accessory" -> "配饰";
            default -> "单品";
        };
    }

    private record RawDetectedPiece(String slotLabel, String name, String category, String subCategory,
                                    String color, String colorHex,
                                    String svgType, List<String> styleTags, String keywords, int posX, int posY,
                                    VisionDto.BoundingBox bbox) {}

    private record MatchResult(WardrobeItem item, int similarity) {}
}
