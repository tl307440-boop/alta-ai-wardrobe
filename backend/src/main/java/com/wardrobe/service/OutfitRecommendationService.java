package com.wardrobe.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.wardrobe.common.BusinessException;
import com.wardrobe.common.ErrorCode;
import com.wardrobe.common.JsonUtils;
import com.wardrobe.mapper.OutfitHistoryMapper;
import com.wardrobe.mapper.OutfitPlanMapper;
import com.wardrobe.mapper.WardrobeItemMapper;
import com.wardrobe.model.dto.OutfitDto;
import com.wardrobe.model.dto.WardrobeDto;
import com.wardrobe.model.dto.WeatherVo;
import com.wardrobe.model.entity.OutfitHistory;
import com.wardrobe.model.entity.OutfitPlan;
import com.wardrobe.model.entity.UserPreference;
import com.wardrobe.model.entity.WardrobeItem;
import com.wardrobe.service.client.DashScopeVtonClient;
import com.wardrobe.service.client.MultimodalLlmClient;
import com.wardrobe.service.client.WeatherApiClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class OutfitRecommendationService {
    private static final List<String> SLOT_ORDER = List.of("outerwear", "top", "dress", "bottom", "shoes", "bag", "accessory");
    private static final Map<String, String> SLOT_LABELS = Map.of(
            "outerwear", "外套",
            "top", "上衣",
            "dress", "连衣裙",
            "bottom", "下装",
            "shoes", "鞋履",
            "bag", "包袋",
            "accessory", "配饰"
    );

    private record StyleCluster(
            String key,
            String displayTitle,
            List<String> triggers,
            List<String> positives,
            List<String> negatives
    ) {}

    private static final List<StyleCluster> STYLE_CLUSTERS = List.of(
            new StyleCluster(
                    "sweet_lolita",
                    "甜美少女 · 可爱萝莉",
                    List.of("可爱", "萝莉", "甜妹", "甜美", "洛丽塔", "lolita", "公主", "蝴蝶结", "蓬蓬", "芭蕾", "少女", "jsk", "千金", "草莓"),
                    List.of("甜美", "洛丽塔", "lolita", "萝莉", "草莓", "蕾丝", "蝴蝶结", "芭蕾", "蓬蓬", "仙女", "柔粉", "娃娃领", "千金", "毛领", "玛丽珍", "甜心", "粉"),
                    List.of("暗黑", "哥特", "辣妹", "细条纹", "微喇", "西装", "通勤", "职场", "西裤", "机车", "工装", "漆皮", "鱼骨", "束腰性感", "冷淡")
            ),
            new StyleCluster(
                    "dark_gothic",
                    "暗黑哥特 · 氛围美学",
                    List.of("暗黑", "哥特", "暗夜", "废土", "y2k", "暗黑系"),
                    List.of("暗黑", "哥特", "银黑", "提花", "暗夜", "漆皮", "黑丝绒", "金属", "银链", "暗纹", "冷峻", "酷"),
                    List.of("草莓", "柔粉", "清新", "田园", "碎花", "可爱", "芭蕾", "甜妹")
            ),
            new StyleCluster(
                    "hot_girl",
                    "高街甜酷 · 辣妹出街",
                    List.of("辣妹", "甜辣", "性感", "夜店", "派对", "蹦迪", "炸街", "纯欲", "暴露", "撩人", "骚", "丝袜", "黑丝", "渔网", "过膝袜", "露背", "镂空", "深v", "超短裙"),
                    List.of("辣妹", "性感", "纯欲", "束腰", "包臀", "微喇", "细条纹", "漆皮", "鱼骨", "露背", "镂空", "超短裙", "短裙", "高跟", "礼服", "吊带", "挂脖", "绑带", "深v", "方领", "显瘦", "丝袜", "黑丝", "渔网", "过膝丝袜", "蕾丝", "堆堆袜"),
                    List.of("宽松", "老干部", "职场西装", "奶奶", "田园", "娃娃领", "草莓", "洛丽塔")
            ),
            new StyleCluster(
                    "jk_uniform",
                    "日系甜欲 · JK制服",
                    List.of("jk", "水手服", "校服", "堆堆袜", "格裙", "百褶短裙"),
                    List.of("jk", "水手服", "百褶", "格裙", "格纹", "堆堆袜", "黑丝", "丝袜", "过膝丝袜", "领结", "乐福", "玛丽珍", "学院", "日系", "纯欲"),
                    List.of("拖地", "阔腿裤", "长款礼服", "西装大衣", "过膝长靴", "工装", "老干部")
            ),
            new StyleCluster(
                    "interview_office",
                    "利落松弛 · 职场通勤",
                    List.of("面试", "职场", "通勤", "上班", "会议", "商务", "精神", "干练", "ol"),
                    List.of("西装", "衬衫", "通勤", "面试", "阔腿", "乐福", "托特", "风衣", "利落", "极简", "知性", "直筒", "醋酸"),
                    List.of("洛丽塔", "lolita", "哥特", "暗黑", "亮片", "漆皮", "鱼骨", "露背", "蓬蓬", "草莓")
            ),
            new StyleCluster(
                    "gentle_date",
                    "温柔氛围 · 轻熟约会",
                    List.of("约会", "温柔", "韩系", "法式", "初恋", "下午茶", "看展", "画廊", "千金"),
                    List.of("温柔", "约会", "开衫", "连衣裙", "半身裙", "针织", "燕麦", "米", "珍珠", "千金", "法式", "韩系", "仙女", "裸杏", "软糯", "马鞍"),
                    List.of("工装", "冲锋衣", "机车", "暗黑", "哥特", "漆皮")
            ),
            new StyleCluster(
                    "casual_retro",
                    "周末松弛 · 复古休闲",
                    List.of("咖啡", "周末", "休闲", "松弛", "日常", "美拉德", "复古", "逛街", "clean"),
                    List.of("休闲", "clean", "牛仔", "德训", "复古", "美拉德", "卫衣", "针织", "白t", "帆布", "直筒", "松弛", "麂皮"),
                    List.of("礼服", "重工亮片", "漆皮鱼骨", "哥特", "洛丽塔")
            )
    );

    public static boolean isOnePieceEntity(WardrobeItem item) {
        if (item == null) return false;
        return isOnePieceMeta(item.getCategory(), item.getSubCategory(), item.getName(), item.getStyleTags());
    }

    public static boolean isOnePieceMeta(String category, String subCategory, String name, String styleTags) {
        String cat = Objects.toString(category, "").trim().toLowerCase(Locale.ROOT);
        if ("dress".equals(cat)) {
            return true;
        }
        String sub = Objects.toString(subCategory, "").toLowerCase(Locale.ROOT);
        String nm = Objects.toString(name, "").toLowerCase(Locale.ROOT);
        String tags = Objects.toString(styleTags, "").toLowerCase(Locale.ROOT);
        String combined = sub + " " + nm + " " + tags;
        // Half-skirts belong to bottom slot and pair with tops, never treated as one-piece dresses
        if ((sub.contains("半身裙") || sub.contains("半裙") || nm.contains("半身裙") || nm.contains("半裙"))
                && !nm.contains("连衣裙") && !nm.contains("连体") && !nm.contains("背带裙") && !nm.contains("jsk")) {
            return false;
        }
        if ("bottom".equals(cat) && !nm.contains("连衣裙") && !nm.contains("背带裤") && !nm.contains("连体")) {
            return false;
        }
        if (combined.contains("连衣裙") || combined.contains("jsk") || combined.contains("连体裤")
                || combined.contains("连体衣") || combined.contains("背带裤") || combined.contains("背带裙")
                || combined.contains("礼服裙") || combined.contains("洛丽塔裙") || combined.contains("lolita裙")
                || sub.contains("连衣裙")) {
            return true;
        }
        // Seeded or user-uploaded full dresses stored under category="top" whose name/subCategory identifies a dress/skirt silhouette
        return "top".equals(cat) && (nm.endsWith("裙") || sub.endsWith("裙")
                || nm.contains("短裙") || nm.contains("长裙") || nm.contains("礼服"));
    }

    public static boolean isHosieryEntity(WardrobeItem item) {
        if (item == null) return false;
        String txt = (Objects.toString(item.getName(), "") + " " + Objects.toString(item.getSubCategory(), "")).toLowerCase(Locale.ROOT);
        return txt.contains("丝袜") || txt.contains("黑丝") || txt.contains("渔网")
                || txt.contains("过膝袜") || txt.contains("吊带袜") || txt.contains("堆堆袜")
                || txt.contains("连裤袜") || txt.contains("长筒袜") || txt.contains("袜");
    }

    private static boolean isLongTrousers(WardrobeItem item) {
        if (item == null) return false;
        String txt = (Objects.toString(item.getName(), "") + " " + Objects.toString(item.getSubCategory(), "")).toLowerCase(Locale.ROOT);
        return txt.contains("裤") && !txt.contains("短裤") && !txt.contains("裙");
    }

    private boolean isRestyleRequest(OutfitDto.RecommendRequest req) {
        if (req == null) return false;
        if ("inspiration_restyle".equalsIgnoreCase(req.getTriggerType())) return true;
        if (req.getReferencePieces() != null && !req.getReferencePieces().isEmpty()) return true;
        return req.getInspirationImageUrl() != null && !req.getInspirationImageUrl().isBlank();
    }

    private List<StyleCluster> detectActiveClusters(String scene, String userQuery) {
        String combined = (Objects.toString(scene, "") + " " + Objects.toString(userQuery, "")).toLowerCase(Locale.ROOT).trim();
        if (combined.isBlank()) {
            return Collections.emptyList();
        }
        String qTrim = Objects.toString(userQuery, "").trim();
        boolean isRestylePrompt = qTrim.startsWith("复刻「") || qTrim.startsWith("参考「") || scene.contains("灵感复刻");
        List<StyleCluster> matched = new ArrayList<>();
        for (StyleCluster cluster : STYLE_CLUSTERS) {
            if (isRestylePrompt && "casual_retro".equals(cluster.key())) {
                continue;
            }
            if (cluster.triggers().stream().anyMatch(combined::contains)) {
                matched.add(cluster);
            }
        }
        return matched;
    }

    private List<String> extractQueryTokens(String text) {
        String raw = Objects.toString(text, "").toLowerCase(Locale.ROOT).trim();
        if (raw.isBlank()) return Collections.emptyList();
        Set<String> tokens = new LinkedHashSet<>();
        for (String part : raw.split("[\\s,，。、·/|]+")) {
            String p = part.trim();
            if (p.length() >= 2) {
                tokens.add(p);
                // Extract 2-char CJK bigrams for fine-grained matching (e.g. "可爱萝莉" -> "可爱", "爱萝", "萝莉")
                if (p.length() > 2 && p.length() <= 8) {
                    for (int i = 0; i <= p.length() - 2; i++) {
                        tokens.add(p.substring(i, i + 2));
                    }
                }
            }
        }
        return new ArrayList<>(tokens);
    }

    private String buildItemSearchHaystack(WardrobeItem item) {
        return (Objects.toString(item.getName(), "") + " "
                + Objects.toString(item.getSubCategory(), "") + " "
                + Objects.toString(item.getColor(), "") + " "
                + Objects.toString(item.getMaterial(), "") + " "
                + Objects.toString(item.getStyleTags(), "")).toLowerCase(Locale.ROOT);
    }

    private final WardrobeItemMapper wardrobeItemMapper;
    private final OutfitPlanMapper outfitPlanMapper;
    private final OutfitHistoryMapper outfitHistoryMapper;
    private final PreferenceService preferenceService;
    private final WardrobeService wardrobeService;
    private final CommerceMatchService commerceMatchService;
    private final WeatherApiClient weatherApiClient;
    private final AiConfigService aiConfigService;
    private final MultimodalLlmClient llmClient;
    private final DashScopeVtonClient dashScopeVtonClient;
    private final StorageService storageService;
    private final OutfitContactSheetService contactSheetService;
    private final JsonUtils jsonUtils;

    @Value("${app.public-base-url:}")
    private String configuredPublicBaseUrl;

    public OutfitDto.PlanVo recommend(Long userId, OutfitDto.RecommendRequest req) {
        RecommendationContext ctx = prepareRecommendationContext(userId, req);

        StylistOutput output = null;
        boolean usedRealLlm = false;
        if ((ctx.creds.active() || ctx.creds.visionActive()) && !ctx.wardrobe.isEmpty()) {
            try {
                output = callLlmStylist(userId, ctx.creds, ctx.scored, ctx.weather, ctx.scene,
                        req, ctx.anchor, ctx.basePlan, ctx.pref, ctx.budget);
                usedRealLlm = (output != null);
            } catch (Exception e) {
                log.warn("LLM stylist failed, degrading gracefully to weighted deterministic engine: {}", e.getMessage());
            }
        }
        if (output == null) {
            output = deterministicStylist(ctx.wardrobe, ctx.scored, ctx.weather, ctx.triggerType,
                    ctx.scene, req, ctx.anchor, ctx.basePlan, ctx.budget);
        }
        return persistStylistPlan(userId, req, ctx, output, usedRealLlm);
    }

    /**
     * Generates up to 3 distinct outfit candidates in a single batch call so frontend "换一换 / 换一套"
     * can switch instantaneously without waiting on upstream LLMs or hitting client timeouts.
     */
    public List<OutfitDto.PlanVo> recommendBatch(Long userId, OutfitDto.RecommendRequest req) {
        OutfitDto.RecommendRequest safeReq = req != null ? req : new OutfitDto.RecommendRequest();
        int targetCount = Math.max(1, Math.min(3,
                safeReq.getCandidateCount() != null ? safeReq.getCandidateCount() : 3));

        RecommendationContext ctx = prepareRecommendationContext(userId, safeReq);
        List<StylistOutput> outputs = new ArrayList<>();
        boolean usedRealLlm = false;

        if ((ctx.creds.active() || ctx.creds.visionActive()) && !ctx.wardrobe.isEmpty()
                && (safeReq.getRefineInstruction() == null || safeReq.getRefineInstruction().isBlank())) {
            try {
                outputs.addAll(callLlmStylistBatch(userId, ctx.creds, ctx.scored, ctx.weather, ctx.scene,
                        safeReq, ctx.anchor, ctx.basePlan, ctx.pref, ctx.budget, targetCount));
                usedRealLlm = !outputs.isEmpty();
            } catch (Exception e) {
                log.warn("LLM batch stylist failed, falling back to deterministic multi-plan fill: {}", e.getMessage());
            }
        }

        List<OutfitDto.PlanVo> plans = new ArrayList<>();
        Set<String> seenSignatures = new LinkedHashSet<>();
        Set<Long> workingExclude = new LinkedHashSet<>(
                safeReq.getExcludeItemIds() != null ? safeReq.getExcludeItemIds() : Collections.emptySet());
        Long anchorId = ctx.anchor != null ? ctx.anchor.getId() : null;

        for (StylistOutput out : outputs) {
            if (plans.size() >= targetCount) break;
            String sig = itemSignature(out.selectedItemIds);
            if (sig.isEmpty() || !seenSignatures.add(sig)) continue;
            plans.add(persistStylistPlan(userId, safeReq, ctx, out, usedRealLlm));
            for (Long id : out.selectedItemIds) {
                if (!Objects.equals(id, anchorId)) {
                    workingExclude.add(id);
                }
            }
        }

        // Fill remaining candidate slots cleanly via fast deterministic scoring
        boolean restyleMode = isRestyleRequest(safeReq);
        int safety = 0;
        while (plans.size() < targetCount && safety++ < targetCount + 2) {
            List<ScoredItem> roundScored = restyleMode
                    ? scoreWardrobeForRestyle(ctx.wardrobe, ctx.pref, safeReq.getReferencePieces(), safeReq.getUserQuery(), workingExclude)
                    : scoreWardrobeItems(
                            ctx.wardrobe, ctx.pref, ctx.weather.getTemp(), ctx.scene,
                            safeReq.getUserQuery(), ctx.recentWearCounts, ctx.reviveIdle, workingExclude);
            OutfitDto.RecommendRequest roundReq = copyRecommendRequestWithExcludes(safeReq, workingExclude);
            StylistOutput det = deterministicStylist(
                    ctx.wardrobe, roundScored, ctx.weather, ctx.triggerType,
                    ctx.scene, roundReq, ctx.anchor, ctx.basePlan, ctx.budget);
            String sig = itemSignature(det.selectedItemIds);

            if ((sig.isEmpty() || seenSignatures.contains(sig)) && !plans.isEmpty()) {
                Set<Long> altExclude = buildMixMatchExcludeSet(plans, safeReq.getExcludeItemIds(), anchorId);
                List<ScoredItem> altScored = restyleMode
                        ? scoreWardrobeForRestyle(ctx.wardrobe, ctx.pref, safeReq.getReferencePieces(), safeReq.getUserQuery(), altExclude)
                        : scoreWardrobeItems(
                                ctx.wardrobe, ctx.pref, ctx.weather.getTemp(), ctx.scene,
                                safeReq.getUserQuery(), ctx.recentWearCounts, ctx.reviveIdle, altExclude);
                OutfitDto.RecommendRequest altReq = copyRecommendRequestWithExcludes(safeReq, altExclude);
                StylistOutput altDet = deterministicStylist(
                        ctx.wardrobe, altScored, ctx.weather, ctx.triggerType,
                        ctx.scene, altReq, ctx.anchor, ctx.basePlan, ctx.budget);
                String altSig = itemSignature(altDet.selectedItemIds);
                if (!altSig.isEmpty() && !seenSignatures.contains(altSig)) {
                    det = altDet;
                    sig = altSig;
                }
            }

            if (!sig.isEmpty() && seenSignatures.add(sig)) {
                plans.add(persistStylistPlan(userId, safeReq, ctx, det, false));
                for (Long id : det.selectedItemIds) {
                    if (!Objects.equals(id, anchorId)) {
                        workingExclude.add(id);
                    }
                }
            } else if (!plans.isEmpty()) {
                // Wardrobe exhausted distinct combinations; avoid creating duplicate DB rows
                break;
            } else {
                plans.add(persistStylistPlan(userId, safeReq, ctx, det, false));
                break;
            }
        }
        return plans;
    }

    private OutfitDto.RecommendRequest copyRecommendRequestWithExcludes(
            OutfitDto.RecommendRequest src, Set<Long> excludes) {
        OutfitDto.RecommendRequest copy = new OutfitDto.RecommendRequest();
        copy.setTriggerType(src.getTriggerType());
        copy.setSceneTag(src.getSceneTag());
        copy.setUserQuery(src.getUserQuery());
        copy.setAnchorItemId(src.getAnchorItemId());
        copy.setBudgetLimit(src.getBudgetLimit());
        copy.setRefineInstruction(src.getRefineInstruction());
        copy.setBasePlanId(src.getBasePlanId());
        copy.setWeatherTemp(src.getWeatherTemp());
        copy.setWeatherCondition(src.getWeatherCondition());
        copy.setWeatherIcon(src.getWeatherIcon());
        copy.setWeatherCity(src.getWeatherCity());
        copy.setReviveIdle(src.getReviveIdle());
        copy.setCandidateCount(src.getCandidateCount());
        copy.setSourcePostId(src.getSourcePostId());
        copy.setInspirationImageUrl(src.getInspirationImageUrl());
        copy.setReferencePieces(src.getReferencePieces());
        copy.setExcludeItemIds(new ArrayList<>(excludes));
        return copy;
    }

    private Set<Long> buildMixMatchExcludeSet(
            List<OutfitDto.PlanVo> plans, List<Long> baseExcludes, Long anchorId) {
        Set<Long> altExclude = new LinkedHashSet<>(baseExcludes != null ? baseExcludes : Collections.emptyList());
        OutfitDto.PlanVo first = plans.get(0);
        if (first.getSlots() != null) {
            for (OutfitDto.PlanSlotVo slot : first.getSlots()) {
                if (slot.getItem() != null && slot.getItem().getId() != null
                        && !Objects.equals(slot.getItem().getId(), anchorId)
                        && ("top".equalsIgnoreCase(slot.getSlotKey()) || "outerwear".equalsIgnoreCase(slot.getSlotKey()))) {
                    altExclude.add(slot.getItem().getId());
                }
            }
        }
        OutfitDto.PlanVo latest = plans.get(plans.size() - 1);
        if (latest.getSlots() != null) {
            for (OutfitDto.PlanSlotVo slot : latest.getSlots()) {
                if (slot.getItem() != null && slot.getItem().getId() != null
                        && !Objects.equals(slot.getItem().getId(), anchorId)
                        && ("bottom".equalsIgnoreCase(slot.getSlotKey()) || "shoes".equalsIgnoreCase(slot.getSlotKey()))) {
                    altExclude.add(slot.getItem().getId());
                }
            }
        }
        return altExclude;
    }

    private record RecommendationContext(
            UserPreference pref,
            List<WardrobeItem> wardrobe,
            BigDecimal budget,
            WeatherVo weather,
            String triggerType,
            String scene,
            Map<Long, Integer> recentWearCounts,
            boolean reviveIdle,
            List<ScoredItem> scored,
            OutfitPlan basePlan,
            WardrobeItem anchor,
            AiConfigService.ResolvedAiCredentials creds
    ) {}

    private RecommendationContext prepareRecommendationContext(Long userId, OutfitDto.RecommendRequest req) {
        UserPreference pref = preferenceService.getOrCreateEntity(userId);
        List<WardrobeItem> wardrobe = wardrobeItemMapper.selectList(
                new LambdaQueryWrapper<WardrobeItem>()
                        .eq(WardrobeItem::getUserId, userId)
                        .and(w -> w.isNull(WardrobeItem::getSourceType)
                                .or()
                                .ne(WardrobeItem::getSourceType, WardrobeService.SOURCE_REMIX_DRAFT)));
        BigDecimal budget = req.getBudgetLimit() != null ? req.getBudgetLimit() : pref.getBudgetLimit();

        WeatherVo weather = resolveWeather(pref, req);
        String triggerType = req.getTriggerType() != null && !req.getTriggerType().isBlank()
                ? req.getTriggerType() : "daily_weather";
        String scene = resolveScene(triggerType, req, weather);

        LocalDate sevenDaysAgo = LocalDate.now().minusDays(7);
        List<OutfitHistory> recentHistory = outfitHistoryMapper.selectList(
                new LambdaQueryWrapper<OutfitHistory>()
                        .eq(OutfitHistory::getUserId, userId)
                        .ge(OutfitHistory::getWearDate, sevenDaysAgo));
        Map<Long, Integer> recentWearCounts = new HashMap<>();
        for (OutfitHistory h : recentHistory) {
            for (Long id : jsonUtils.toLongList(h.getItemIds())) {
                recentWearCounts.merge(id, 1, Integer::sum);
            }
        }

        boolean reviveIdle = Boolean.TRUE.equals(req.getReviveIdle());
        Set<Long> excludeSet = req.getExcludeItemIds() != null
                ? new HashSet<>(req.getExcludeItemIds()) : Collections.emptySet();
        List<ScoredItem> scored = isRestyleRequest(req)
                ? scoreWardrobeForRestyle(wardrobe, pref, req.getReferencePieces(), req.getUserQuery(), excludeSet)
                : scoreWardrobeItems(
                        wardrobe, pref, weather.getTemp(), scene, req.getUserQuery(), recentWearCounts, reviveIdle, excludeSet);

        OutfitPlan basePlan = null;
        if (req.getBasePlanId() != null) {
            OutfitPlan found = outfitPlanMapper.selectById(req.getBasePlanId());
            if (found != null && Objects.equals(found.getUserId(), userId)) {
                basePlan = found;
            }
        }

        WardrobeItem anchor = null;
        if (req.getAnchorItemId() != null) {
            anchor = wardrobe.stream()
                    .filter(w -> Objects.equals(w.getId(), req.getAnchorItemId()))
                    .findFirst().orElse(null);
        }

        AiConfigService.ResolvedAiCredentials creds = aiConfigService.resolveForUser(userId);
        return new RecommendationContext(pref, wardrobe, budget, weather, triggerType, scene,
                recentWearCounts, reviveIdle, scored, basePlan, anchor, creds);
    }

    private OutfitDto.PlanVo persistStylistPlan(Long userId,
                                                OutfitDto.RecommendRequest req,
                                                RecommendationContext ctx,
                                                StylistOutput output,
                                                boolean usedRealLlm) {
        List<OutfitDto.ProductVo> recommendedProducts = new ArrayList<>();
        Set<Long> seenProductIds = new LinkedHashSet<>();
        for (OutfitDto.MissingSlotVo m : output.missingItems) {
            List<OutfitDto.ProductVo> found = commerceMatchService.matchProducts(
                    m.getCategory(), m.getKeywords(), m.getColor(), ctx.budget, 3);
            for (OutfitDto.ProductVo p : found) {
                if (seenProductIds.add(p.getId())) {
                    recommendedProducts.add(p);
                }
            }
        }
        if (recommendedProducts.isEmpty()) {
            recommendedProducts.addAll(commerceMatchService.matchProducts(null, ctx.scene, null, ctx.budget, 3));
        }

        OutfitPlan plan = new OutfitPlan();
        plan.setUserId(userId);
        plan.setThemeTitle(output.themeTitle);
        plan.setTriggerType(ctx.triggerType);
        plan.setSceneTag(ctx.scene);
        plan.setWeatherSnapshot(jsonUtils.toJson(ctx.weather));
        plan.setUserQuery(req.getRefineInstruction() != null && !req.getRefineInstruction().isBlank()
                ? req.getRefineInstruction() : req.getUserQuery());
        String safeInspoUrl = sanitizeSafeInspirationUrl(req.getInspirationImageUrl());
        if (safeInspoUrl != null) {
            plan.setInspirationImageUrl(safeInspoUrl);
        }
        plan.setItemIds(jsonUtils.toJson(output.selectedItemIds));
        plan.setMissingItems(jsonUtils.toJson(output.missingItems));
        plan.setRecommendedProductIds(jsonUtils.toJson(
                recommendedProducts.stream().map(OutfitDto.ProductVo::getId).collect(Collectors.toList())));
        plan.setAiReasoning(output.aiReasoning);
        plan.setMatchScore(BigDecimal.valueOf(output.matchScore).setScale(1, RoundingMode.HALF_UP));
        plan.setIsFavorite(0);
        plan.setCreatedAt(LocalDateTime.now());
        outfitPlanMapper.insert(plan);

        return buildPlanVo(plan, ctx.wardrobe, ctx.anchor != null ? ctx.anchor.getId() : null,
                recommendedProducts, usedRealLlm, output.usedVisualReview);
    }

    private String itemSignature(List<Long> ids) {
        if (ids == null || ids.isEmpty()) return "";
        return ids.stream().filter(Objects::nonNull).sorted().map(String::valueOf).collect(Collectors.joining(","));
    }

    /**
     * Exact PRD §4.3 weighted personalized scoring formula enhanced with Seasonal Color,
     * Body Shape silhouette matching, Revive Idle Mode, and Dislike exclusion:
     * S(i) = 0.30*TempMatch + 0.25*StylePref + 0.15*ColorPref + 0.30*SceneMatch - 0.15*RecentWearPenalty
     *        + SeasonColorBonus + BodyShapeBonus + IdleRevivalBonus - ExcludePenalty
     */
    public List<ScoredItem> scoreWardrobeItems(List<WardrobeItem> wardrobe, UserPreference pref, int temp,
                                               String scene, Map<Long, Integer> recentWearCounts) {
        return scoreWardrobeItems(wardrobe, pref, temp, scene, recentWearCounts, false, Collections.emptySet());
    }

    public List<ScoredItem> scoreWardrobeItems(List<WardrobeItem> wardrobe, UserPreference pref, int temp,
                                               String scene, Map<Long, Integer> recentWearCounts,
                                               boolean reviveIdle, Set<Long> excludeItemIds) {
        return scoreWardrobeItems(wardrobe, pref, temp, scene, null, recentWearCounts, reviveIdle, excludeItemIds);
    }

    public List<ScoredItem> scoreWardrobeItems(List<WardrobeItem> wardrobe, UserPreference pref, int temp,
                                               String scene, String userQuery, Map<Long, Integer> recentWearCounts,
                                               boolean reviveIdle, Set<Long> excludeItemIds) {
        List<StyleCluster> activeClusters = detectActiveClusters(scene, userQuery);
        List<String> queryTokens = extractQueryTokens(userQuery);
        List<String> favStyles = jsonUtils.toStringList(pref.getFavoriteStyles());
        List<String> favColors = jsonUtils.toStringList(pref.getFavoriteColors());
        List<String> dislikedColors = jsonUtils.toStringList(pref.getDislikedColors());
        Map<String, Double> styleWeights = jsonUtils.toDoubleMap(pref.getStyleWeights());
        Map<String, Double> learnedColorScores = jsonUtils.toDoubleMap(pref.getLearnedColorScores());
        Map<String, Double> learnedPairScores = jsonUtils.toDoubleMap(pref.getLearnedPairScores());
        List<String> seasonPalette = PreferenceService.getSeasonRecommendedColors(pref.getColorSeason());
        List<String> shapeKeywords = PreferenceService.getBodyShapeKeywords(pref.getBodyShape());
        double medianWear = computeMedianWear(wardrobe);

        List<ScoredItem> result = new ArrayList<>();
        for (WardrobeItem item : wardrobe) {
            int thickness = item.getThickness() != null ? item.getThickness() : 2;
            String season = Objects.toString(item.getSeason(), "spring,autumn").toLowerCase(Locale.ROOT);

            // Stage 1: Hard temperature skips
            if (temp >= 25 && thickness >= 3) continue;
            if (temp <= 10 && thickness == 1 && !season.contains("autumn") && !season.contains("winter")) continue;

            // Multiplicative hard-constraint gates (prevents high style/scene score from masking seasonal mismatch)
            double weatherFactor = computeWeatherFactor(temp, thickness, season, item.getCategory());
            double seasonFactor = computeSeasonFactor(temp, season);
            int recentCount = recentWearCounts.getOrDefault(item.getId(), 0);
            double recencyFactor = recentCount <= 0 ? 1.0 : Math.max(0.25, 1.0 - recentCount * 0.30);
            double colorGate = dislikedColors.contains(item.getColor()) ? 0.15 : 1.0;

            double stylePref = computeStylePref(item, favStyles, styleWeights);
            double baseColorPref = computeColorPref(item.getColor(), favColors, dislikedColors);
            double learnedColorDelta = item.getColor() != null
                    ? learnedColorScores.getOrDefault(item.getColor().trim(), 0.0) : 0.0;
            double colorPref = Math.max(0.10, Math.min(1.15, baseColorPref + learnedColorDelta));
            double sceneMatch = computeSceneMatch(item, scene, userQuery, activeClusters, queryTokens);
            double aestheticGate = computeAestheticGate(item, activeClusters, queryTokens);

            boolean hasIntent = (activeClusters != null && !activeClusters.isEmpty())
                    || (queryTokens != null && !queryTokens.isEmpty());
            double affinity = hasIntent
                    ? (0.20 * stylePref + 0.16 * colorPref + 0.64 * sceneMatch)
                    : (0.35 * stylePref + 0.25 * colorPref + 0.40 * sceneMatch);
            // Seasonal Color Analysis harmony bonus
            if (item.getColor() != null && seasonPalette.contains(item.getColor())) {
                affinity += 0.08;
            }
            // Body Shape flattering silhouette bonus
            String itemHay = Objects.toString(item.getName(), "") + " " + Objects.toString(item.getStyleTags(), "");
            if (shapeKeywords.stream().anyMatch(itemHay::contains)) {
                affinity += 0.06;
            }
            // New-Arrival Exposure Boost: recently added formal wardrobe pieces shine in gacha unless clashing with active mood
            if (colorGate >= 0.5 && aestheticGate >= 0.80 && item.getCreatedAt() != null) {
                LocalDateTime now = LocalDateTime.now();
                if (item.getCreatedAt().isAfter(now.minusDays(7))) {
                    affinity += 0.22;
                } else if (item.getCreatedAt().isAfter(now.minusDays(14))) {
                    affinity += 0.10;
                }
            }
            // Revive Idle Mode & gentle underused fairness boost
            int wears = item.getWearCount() != null ? item.getWearCount() : 0;
            if (reviveIdle && wears <= 2) {
                affinity += 0.25;
            } else if (medianWear > 1.0 && wears <= medianWear * 0.4) {
                affinity += 0.06;
            }
            // Soft session/rotation cooldown for previously shown items
            if (excludeItemIds != null && excludeItemIds.contains(item.getId())) {
                affinity -= 0.30;
            }

            double total = weatherFactor * seasonFactor * recencyFactor * colorGate * aestheticGate * Math.max(0.05, affinity);
            result.add(new ScoredItem(item, Math.max(0.0, Math.min(2.0, total))));
        }

        result.sort((a, b) -> Double.compare(b.score, a.score));

        // Top-20 learned pair co-occurrence bonus re-ranking
        if (!learnedPairScores.isEmpty() && result.size() > 1) {
            int topLimit = Math.min(20, result.size());
            double[] adjusted = new double[topLimit];
            for (int i = 0; i < topLimit; i++) {
                WardrobeItem a = result.get(i).item;
                double sum = 0.0;
                int hits = 0;
                for (int j = 0; j < topLimit; j++) {
                    if (i == j) continue;
                    String key = PreferenceService.pairKey(a.getId(), result.get(j).item.getId());
                    if (key == null) continue;
                    Double val = learnedPairScores.get(key);
                    if (val != null && Math.abs(val) > 1e-6) {
                        sum += val;
                        hits++;
                    }
                }
                double pairBonus = hits > 0 ? Math.max(-0.12, Math.min(0.18, sum / hits)) : 0.0;
                adjusted[i] = Math.max(0.0, Math.min(1.0, result.get(i).score + pairBonus));
            }
            for (int i = 0; i < topLimit; i++) {
                result.set(i, new ScoredItem(result.get(i).item, adjusted[i]));
            }
            result.sort((a, b) -> Double.compare(b.score, a.score));
        }

        return result;
    }

    private double computeMedianWear(List<WardrobeItem> wardrobe) {
        if (wardrobe == null || wardrobe.isEmpty()) return 0.0;
        int[] wears = wardrobe.stream()
                .mapToInt(w -> w.getWearCount() != null ? w.getWearCount() : 0)
                .sorted()
                .toArray();
        int n = wears.length;
        return (n % 2 == 1) ? wears[n / 2] : (wears[n / 2 - 1] + wears[n / 2]) / 2.0;
    }

    private double computeWeatherFactor(int temp, int thickness, String season, String category) {
        String cat = Objects.toString(category, "").toLowerCase(Locale.ROOT);
        if (("accessory".equals(cat) || "shoes".equals(cat) || "bag".equals(cat)) && temp > 10 && temp < 26) {
            return 0.96;
        }
        double base = computeTempMatch(temp, thickness, season);
        if (temp >= 23 && thickness >= 3) {
            return 0.15;
        }
        if (temp >= 22 && "outerwear".equals(cat) && thickness >= 2) {
            return Math.min(base, 0.55);
        }
        if (temp <= 12 && thickness == 1 && !season.contains("winter") && !season.contains("autumn")) {
            return 0.20;
        }
        return base;
    }

    private double computeSeasonFactor(int temp, String season) {
        if (season == null || season.isBlank() || season.contains("all")) {
            return 1.0;
        }
        if (temp >= 25) {
            if (season.contains("summer")) return 1.0;
            if (season.contains("spring") || season.contains("autumn")) return 0.72;
            return 0.25;
        } else if (temp <= 11) {
            if (season.contains("winter")) return 1.0;
            if (season.contains("autumn") || season.contains("spring")) return 0.78;
            return 0.30;
        } else {
            if (season.contains("spring") || season.contains("autumn")) return 1.0;
            return 0.90;
        }
    }

    private double computeTempMatch(int temp, int thickness, String season) {
        if (temp >= 25) {
            if (thickness == 1 || season.contains("summer")) return 1.0;
            return 0.45;
        } else if (temp <= 11) {
            if (thickness == 3 || season.contains("winter")) return 1.0;
            if (thickness == 2) return 0.78;
            return 0.35;
        } else {
            if (thickness == 2 || season.contains("spring") || season.contains("autumn")) return 1.0;
            return 0.86;
        }
    }

    private double computeStylePref(WardrobeItem item, List<String> favStyles, Map<String, Double> styleWeights) {
        List<String> tags = jsonUtils.toStringList(item.getStyleTags());
        if (tags.isEmpty()) return 0.5;
        double best = 0.45;
        for (String tag : tags) {
            double w = styleWeights.getOrDefault(tag, favStyles.contains(tag) ? 0.85 : 0.55);
            if (favStyles.contains(tag)) w = Math.min(1.0, w + 0.10);
            if (w > best) best = w;
        }
        return best;
    }

    private double computeColorPref(String color, List<String> favColors, List<String> dislikedColors) {
        if (color == null) return 0.5;
        if (dislikedColors.contains(color)) return 0.0;
        if (favColors.contains(color)) return 1.0;
        return 0.65;
    }

    private double computeSceneMatch(WardrobeItem item, String scene) {
        return computeSceneMatch(item, scene, scene, detectActiveClusters(scene, null), extractQueryTokens(scene));
    }

    private double computeSceneMatch(WardrobeItem item, String scene, String userQuery,
                                   List<StyleCluster> activeClusters, List<String> queryTokens) {
        String hay = buildItemSearchHaystack(item);
        if (activeClusters != null && !activeClusters.isEmpty()) {
            long posHits = activeClusters.stream()
                    .flatMap(c -> c.positives().stream())
                    .distinct()
                    .filter(hay::contains)
                    .count();
            long negHits = activeClusters.stream()
                    .flatMap(c -> c.negatives().stream())
                    .distinct()
                    .filter(hay::contains)
                    .count();
            long tokenHits = queryTokens != null
                    ? queryTokens.stream().filter(hay::contains).count() : 0;
            if (negHits > 0) {
                return Math.max(0.15, 0.40 - negHits * 0.08);
            }
            if (posHits > 0 || tokenHits > 0) {
                return Math.min(1.15, 0.85 + posHits * 0.08 + tokenHits * 0.06);
            }
            return 0.62;
        }
        String q = Objects.toString(userQuery, "").trim();
        if (!q.isBlank() && queryTokens != null && !queryTokens.isEmpty()) {
            long hits = queryTokens.stream().filter(hay::contains).count();
            if (hits > 0) return Math.min(1.10, 0.85 + hits * 0.08);
            return 0.65;
        }
        return 0.80;
    }

    private double computeAestheticGate(WardrobeItem item, List<StyleCluster> activeClusters, List<String> queryTokens) {
        String hay = buildItemSearchHaystack(item);
        double gate = 1.0;
        if (activeClusters != null && !activeClusters.isEmpty()) {
            long posHits = activeClusters.stream()
                    .flatMap(c -> c.positives().stream())
                    .distinct()
                    .filter(hay::contains)
                    .count();
            long negHits = activeClusters.stream()
                    .flatMap(c -> c.negatives().stream())
                    .distinct()
                    .filter(hay::contains)
                    .count();
            if (negHits > 0) {
                // Explicit sub-aesthetic clash (e.g. gothic/hot-girl item under sweet Lolita query)
                gate = negHits >= 2 ? 0.22 : 0.36;
            } else if (posHits >= 4) {
                gate = Math.min(1.85, 1.62 + (posHits - 4) * 0.06);
            } else if (posHits >= 2) {
                gate = 1.32 + (posHits - 2) * 0.12;
            } else if (posHits == 1) {
                gate = 1.12;
            } else {
                gate = 0.78;
            }
        }
        if (queryTokens != null && !queryTokens.isEmpty()) {
            long tokenHits = queryTokens.stream().filter(hay::contains).count();
            if (tokenHits > 0 && gate >= 0.78) {
                gate = Math.min(1.95, gate + Math.min(0.24, tokenHits * 0.08));
            }
        }
        return gate;
    }

    private StylistOutput callLlmStylist(Long userId, AiConfigService.ResolvedAiCredentials creds, List<ScoredItem> scored,
                                         WeatherVo weather, String scene, OutfitDto.RecommendRequest req,
                                         WardrobeItem anchor, OutfitPlan basePlan, UserPreference pref, BigDecimal budget) {
        LlmPromptPrep prep = prepareLlmPromptAndSheet(userId, scored, weather, scene, req, anchor, basePlan, pref, budget);

        JsonNode json = null;
        boolean usedVisualReview = false;
        boolean restyleMode = isRestyleRequest(req);
        String inspoDataUri = restyleMode ? loadInspirationDataUri(userId, req.getInspirationImageUrl()) : null;

        if (creds.visionActive() && creds.visionModel() != null && !creds.visionModel().isBlank()
                && (inspoDataUri != null || (prep.sheet != null && prep.sheet.dataUri() != null))) {
            try {
                String sheetUri = prep.sheet != null ? prep.sheet.dataUri() : null;
                json = restyleMode && inspoDataUri != null
                        ? llmClient.curateRestyleWithVision(creds, prep.prompt, inspoDataUri, sheetUri)
                        : (sheetUri != null ? llmClient.curateOutfitPlanWithContactSheet(creds, prep.prompt, sheetUri) : null);
                if (json != null && json.path("selectedItemIds").isArray() && !json.path("selectedItemIds").isEmpty()) {
                    usedVisualReview = true;
                } else {
                    json = null;
                }
            } catch (Exception ve) {
                log.warn("VLM contact-sheet review unavailable ({}), falling back to text stylist", ve.getMessage());
            }
        }
        if (json == null) {
            if (!creds.active()) {
                return null;
            }
            json = llmClient.curateOutfitPlan(creds, prep.prompt);
        }

        return parseSingleStylistJson(json, prep.itemById, anchor, usedVisualReview);
    }

    private List<StylistOutput> callLlmStylistBatch(Long userId, AiConfigService.ResolvedAiCredentials creds, List<ScoredItem> scored,
                                                    WeatherVo weather, String scene, OutfitDto.RecommendRequest req,
                                                    WardrobeItem anchor, OutfitPlan basePlan, UserPreference pref,
                                                    BigDecimal budget, int targetCount) {
        LlmPromptPrep prep = prepareLlmPromptAndSheet(userId, scored, weather, scene, req, anchor, basePlan, pref, budget);
        JsonNode json = null;
        boolean usedVisualReview = false;
        boolean restyleMode = isRestyleRequest(req);
        String inspoDataUri = restyleMode ? loadInspirationDataUri(userId, req.getInspirationImageUrl()) : null;

        if (creds.visionActive() && creds.visionModel() != null && !creds.visionModel().isBlank()
                && (inspoDataUri != null || (prep.sheet != null && prep.sheet.dataUri() != null))) {
            try {
                String sheetUri = prep.sheet != null ? prep.sheet.dataUri() : null;
                json = restyleMode && inspoDataUri != null
                        ? llmClient.curateRestyleBatchWithVision(creds, prep.prompt, inspoDataUri, sheetUri, targetCount)
                        : (sheetUri != null ? llmClient.curateOutfitBatchWithContactSheet(creds, prep.prompt, sheetUri, targetCount) : null);
                if (json != null && ((json.path("plans").isArray() && !json.path("plans").isEmpty())
                        || (json.path("selectedItemIds").isArray() && !json.path("selectedItemIds").isEmpty()))) {
                    usedVisualReview = true;
                } else {
                    json = null;
                }
            } catch (Exception ve) {
                log.warn("VLM contact-sheet batch curation unavailable ({}), falling back to text batch stylist", ve.getMessage());
            }
        }
        if (json == null) {
            if (!creds.active()) {
                return Collections.emptyList();
            }
            json = llmClient.curateOutfitBatch(creds, prep.prompt, targetCount);
        }

        List<StylistOutput> out = new ArrayList<>();
        if (json != null && json.path("plans").isArray()) {
            for (JsonNode planNode : json.path("plans")) {
                StylistOutput parsed = parseSingleStylistJson(planNode, prep.itemById, anchor, usedVisualReview);
                if (parsed != null) {
                    out.add(parsed);
                }
                if (out.size() >= targetCount) break;
            }
        } else if (json != null && json.path("selectedItemIds").isArray()) {
            StylistOutput parsed = parseSingleStylistJson(json, prep.itemById, anchor, usedVisualReview);
            if (parsed != null) out.add(parsed);
        }
        return out;
    }

    private record LlmPromptPrep(
            OutfitContactSheetService.ContactSheet sheet,
            String prompt,
            Map<Long, WardrobeItem> itemById
    ) {}

    private LlmPromptPrep prepareLlmPromptAndSheet(Long userId, List<ScoredItem> scored, WeatherVo weather,
                                                   String scene, OutfitDto.RecommendRequest req, WardrobeItem anchor,
                                                   OutfitPlan basePlan, UserPreference pref, BigDecimal budget) {
        boolean restyleMode = isRestyleRequest(req);
        Set<Long> excludeSet = req.getExcludeItemIds() != null
                ? new HashSet<>(req.getExcludeItemIds()) : Collections.emptySet();
        List<WardrobeItem> sheetItems = restyleMode
                ? selectRestyleContactSheetItems(scored, req.getReferencePieces(), 12)
                : selectDiverseContactSheetItems(scored, anchor, weather.getTemp(), req.getUserQuery(), excludeSet, 12);
        OutfitContactSheetService.ContactSheet sheet = contactSheetService.buildContactSheet(userId, sheetItems);
        Map<Long, String> idToSheetTag = new HashMap<>();
        if (sheet != null && sheet.tagToItemId() != null) {
            for (Map.Entry<Integer, Long> entry : sheet.tagToItemId().entrySet()) {
                idToSheetTag.put(entry.getValue(), "#" + entry.getKey());
            }
        }

        int candidateLimit = 36;
        List<Map<String, Object>> candidates = scored.stream().limit(candidateLimit).map(si -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", si.item.getId());
            if (idToSheetTag.containsKey(si.item.getId())) {
                m.put("sheetTag", idToSheetTag.get(si.item.getId()));
            }
            m.put("name", si.item.getName());
            m.put("category", si.item.getCategory());
            if (si.item.getSubCategory() != null && !si.item.getSubCategory().isBlank()) {
                m.put("subCategory", si.item.getSubCategory());
            }
            m.put("one_piece_dress", isOnePieceEntity(si.item));
            m.put("color", si.item.getColor());
            m.put("material", Objects.toString(si.item.getMaterial(), ""));
            m.put("styleTags", jsonUtils.toStringList(si.item.getStyleTags()));
            m.put("score", Math.min(100L, Math.round(si.score * 100)));
            return m;
        }).collect(Collectors.toList());

        StringBuilder prompt = new StringBuilder();
        prompt.append("天气：").append(weather.getCity()).append(" ").append(weather.getCondition())
                .append(" ").append(weather.getTemp()).append("℃（").append(weather.getTip()).append("）\n");
        prompt.append("场景：").append(scene).append("\n");
        prompt.append("用户偏好风格：").append(pref.getFavoriteStyles()).append("，避雷色系：").append(pref.getDislikedColors()).append("\n");
        prompt.append("用户身形与四季色彩：").append(Objects.toString(pref.getBodyShape(), "H型直筒"))
                .append("（身高 ").append(pref.getHeightCm() != null ? pref.getHeightCm() : 165).append("cm），")
                .append("色彩季型：").append(Objects.toString(pref.getColorSeason(), "中性百搭"))
                .append("（修饰建议：").append(PreferenceService.getBodyShapeAdvice(pref.getBodyShape())).append("）\n");
        if (Boolean.TRUE.equals(req.getReviveIdle())) {
            prompt.append("特别模式：已开启「盘活闲置模式」，请优先把穿戴次数少（wearCount<=2）的冷宫单品搭成高级感造型！\n");
        }
        prompt.append("预算上限：¥").append(budget.stripTrailingZeros().toPlainString()).append("\n");
        if (anchor != null) {
            prompt.append("必须包含的锁定锚点单品 ID=").append(anchor.getId()).append("（").append(anchor.getName()).append("）\n");
        }
        if (req.getUserQuery() != null && !req.getUserQuery().isBlank()) {
            prompt.append("用户自然语言诉求：").append(req.getUserQuery()).append("\n");
        }
        if (restyleMode && req.getReferencePieces() != null && !req.getReferencePieces().isEmpty()) {
            prompt.append("【原灵感图拆解目标单品清单（请逐件对照复刻，颜色与版型优先贴合，找不到相近款则列入 missingItems）】：\n");
            for (OutfitDto.ReferencePieceInput rp : req.getReferencePieces()) {
                if (rp == null) continue;
                prompt.append("- 品类=").append(Objects.toString(rp.getCategory(), "top"));
                if (rp.getSubCategory() != null && !rp.getSubCategory().isBlank()) {
                    prompt.append("（子类=").append(rp.getSubCategory()).append("）");
                }
                prompt.append("，名称=").append(Objects.toString(rp.getName(), "单品"));
                if (rp.getColor() != null && !rp.getColor().isBlank()) {
                    prompt.append("，色系=").append(rp.getColor());
                }
                if (rp.getMatchedWardrobeItemId() != null && rp.getMatchedWardrobeItemId() > 0) {
                    prompt.append("，高相似衣橱参考ID=").append(rp.getMatchedWardrobeItemId());
                }
                prompt.append("\n");
            }
        }
        if (basePlan != null && req.getRefineInstruction() != null && !req.getRefineInstruction().isBlank()) {
            prompt.append("上一轮方案已选单品ID：").append(basePlan.getItemIds())
                    .append("，当前微调指令：").append(req.getRefineInstruction()).append("\n");
        }
        prompt.append("按个性化公式打分排序后的候选衣橱 JSON（其中 sheetTag 对应附图的 #编号）：\n")
                .append(jsonUtils.toJson(candidates));

        Map<Long, WardrobeItem> itemById = scored.stream()
                .collect(Collectors.toMap(s -> s.item.getId(), s -> s.item, (a, b) -> a));
        if (anchor != null) {
            itemById.put(anchor.getId(), anchor);
        }
        return new LlmPromptPrep(sheet, prompt.toString(), itemById);
    }

    private StylistOutput parseSingleStylistJson(JsonNode json, Map<Long, WardrobeItem> itemById,
                                                WardrobeItem anchor, boolean usedVisualReview) {
        if (json == null || json.isMissingNode() || json.isNull()) return null;
        List<Long> selectedIds = new ArrayList<>();
        if (json.path("selectedItemIds").isArray()) {
            for (JsonNode idNode : json.path("selectedItemIds")) {
                long id = idNode.asLong(-1);
                if (itemById.containsKey(id) && !selectedIds.contains(id)) {
                    selectedIds.add(id);
                }
            }
        }
        if (anchor != null && !selectedIds.contains(anchor.getId())) {
            selectedIds.add(0, anchor.getId());
        }
        selectedIds = sanitizeSelectedIds(selectedIds, itemById, anchor != null ? anchor.getId() : null);
        if (selectedIds.isEmpty()) return null;

        List<OutfitDto.MissingSlotVo> missing = new ArrayList<>();
        if (json.path("missingItems").isArray()) {
            for (JsonNode m : json.path("missingItems")) {
                String cat = wardrobeService.normalizeCategory(m.path("category").asText("outerwear"));
                String name = m.path("name").asText("建议补充单品");
                String color = m.path("color").asText("燕麦");
                missing.add(OutfitDto.MissingSlotVo.builder()
                        .category(cat)
                        .name(name)
                        .color(color)
                        .colorHex(m.path("colorHex").asText("#DFD3C3"))
                        .svgType(wardrobeService.inferSvgType(cat, name))
                        .keywords(m.path("keywords").asText(name + " " + color))
                        .reason(m.path("reason").asText("补全整套视觉层次"))
                        .build());
            }
        }
        String title = json.path("themeTitle").asText("AI 定制 · 杂志级穿搭");
        String reasoning = json.path("aiReasoning").asText("已结合实时天气与个人风格权重从衣橱中优先挑选高匹配单品完成协同搭配。");
        double score = Math.max(82.0, Math.min(99.0, json.path("matchScore").asDouble(95.0)));
        return new StylistOutput(title, selectedIds, missing, reasoning, score, usedVisualReview);
    }

    private List<Long> sanitizeSelectedIds(List<Long> rawIds, Map<Long, WardrobeItem> itemById, Long anchorId) {
        Map<String, Long> bySlot = new LinkedHashMap<>();
        Long dressId = null;
        for (Long id : rawIds) {
            WardrobeItem item = itemById.get(id);
            if (item == null) continue;
            boolean onePiece = isOnePieceEntity(item);
            String slot = onePiece ? "dress" : Objects.toString(item.getCategory(), "top");
            if (onePiece) {
                if (dressId == null || Objects.equals(id, anchorId)) {
                    dressId = id;
                    bySlot.put("dress", id);
                }
                continue;
            }
            if (!bySlot.containsKey(slot) || Objects.equals(id, anchorId)) {
                bySlot.put(slot, id);
            }
        }
        if (dressId != null) {
            Long topId = bySlot.get("top");
            Long bottomId = bySlot.get("bottom");
            boolean anchorIsBottomOrTop = (bottomId != null && Objects.equals(bottomId, anchorId))
                    || (topId != null && Objects.equals(topId, anchorId));
            if (anchorIsBottomOrTop && !Objects.equals(dressId, anchorId)) {
                bySlot.remove("dress");
            } else {
                bySlot.remove("top");
                bySlot.remove("bottom");
            }
        }
        return orderedSlotIdsFromMap(bySlot);
    }

    private List<Long> orderedSlotIdsFromMap(Map<String, Long> bySlot) {
        List<Long> ordered = new ArrayList<>();
        for (String slot : SLOT_ORDER) {
            if (bySlot.containsKey(slot)) {
                ordered.add(bySlot.get(slot));
            }
        }
        return ordered;
    }

    private StylistOutput deterministicStylist(List<WardrobeItem> wardrobe, List<ScoredItem> scored, WeatherVo weather,
                                               String triggerType, String scene, OutfitDto.RecommendRequest req,
                                               WardrobeItem anchor, OutfitPlan basePlan, BigDecimal budget) {
        Map<String, WardrobeItem> chosen = new LinkedHashMap<>();

        // If refining an existing plan, start from its items
        if (basePlan != null && req.getRefineInstruction() != null && !req.getRefineInstruction().isBlank()) {
            List<Long> baseIds = jsonUtils.toLongList(basePlan.getItemIds());
            for (Long id : baseIds) {
                wardrobe.stream().filter(w -> Objects.equals(w.getId(), id)).findFirst()
                        .ifPresent(it -> chosen.put(it.getCategory(), it));
            }
            String cmd = req.getRefineInstruction().trim();
            if (cmd.contains("黑") && (cmd.contains("裤") || cmd.contains("阔腿"))) {
                findMatch(wardrobe, "bottom", "黑", "阔腿").ifPresent(it -> chosen.put("bottom", it));
                return new StylistOutput(basePlan.getThemeTitle(),
                        orderedIds(chosen),
                        parseMissing(basePlan.getMissingItems()),
                        "已按微调指令将下装换为「" + chosen.get("bottom").getName() + "」，纵向线条更利落显瘦，通勤气场更足。",
                        96.0);
            }
            if (cmd.contains("休闲") || cmd.contains("鞋") || cmd.contains("德训")) {
                findMatch(wardrobe, "shoes", "德训", "休闲").ifPresent(it -> chosen.put("shoes", it));
                return new StylistOutput(basePlan.getThemeTitle(),
                        orderedIds(chosen),
                        parseMissing(basePlan.getMissingItems()),
                        "已将鞋履替换为「" + chosen.get("shoes").getName() + "」，削弱拘谨感，更适合日常步行与轻松出街。",
                        95.0);
            }
            if (cmd.contains("预算")) {
                return new StylistOutput(basePlan.getThemeTitle(),
                        orderedIds(chosen),
                        parseMissing(basePlan.getMissingItems()),
                        "已将缺品导购预算调整至 ¥" + budget.stripTrailingZeros().toPlainString() + " 以内，并重新召回高性价比平替商品。",
                        95.0);
            }
        }

        if ("anchor_item".equals(triggerType) && anchor != null) {
            boolean anchorOnePiece = isOnePieceEntity(anchor);
            String anchorSlot = anchorOnePiece ? "dress" : Objects.toString(anchor.getCategory(), "top");
            chosen.put(anchorSlot, anchor);

            boolean preferDress = "dress".equals(anchorSlot);
            if (!preferDress && !"top".equals(anchorSlot) && !"bottom".equals(anchorSlot)) {
                ScoredItem bestTop = scored.stream()
                        .filter(s -> "top".equalsIgnoreCase(s.item.getCategory()) && !isOnePieceEntity(s.item))
                        .findFirst().orElse(null);
                ScoredItem bestDress = scored.stream()
                        .filter(s -> isOnePieceEntity(s.item))
                        .findFirst().orElse(null);
                preferDress = bestDress != null && (bestTop == null || bestDress.score >= bestTop.score);
            }

            for (String cat : SLOT_ORDER) {
                if (chosen.containsKey(cat)) continue;
                if ("dress".equals(cat) && !preferDress) continue;
                if (("top".equals(cat) || "bottom".equals(cat)) && preferDress) continue;
                if ("accessory".equals(cat) && !"accessory".equals(anchorSlot)) {
                    // Only attach optional accessory if compatible (skip hosiery when bottom is long trousers)
                    WardrobeItem pickedBottom = chosen.get("bottom");
                    scored.stream().map(s -> s.item)
                            .filter(i -> !Objects.equals(i.getId(), anchor.getId()))
                            .filter(i -> "accessory".equalsIgnoreCase(i.getCategory()) && !isOnePieceEntity(i))
                            .filter(i -> !isLongTrousers(pickedBottom) || !isHosieryEntity(i))
                            .findFirst()
                            .ifPresent(it -> chosen.put(cat, it));
                    continue;
                }
                scored.stream().map(s -> s.item)
                        .filter(i -> {
                            if (Objects.equals(i.getId(), anchor.getId())) return false;
                            String effCat = isOnePieceEntity(i) ? "dress" : i.getCategory();
                            return cat.equals(effCat);
                        })
                        .findFirst().ifPresent(it -> chosen.put(cat, it));
            }
            return new StylistOutput(
                    "一衣多搭 · 围绕「" + anchor.getName() + "」",
                    orderedIds(chosen),
                    Collections.emptyList(),
                    "已锁定「" + anchor.getName() + "」（" + anchor.getColor() + "）为核心视觉锚点，基于风格与色系和谐度自动补全其余高分衣橱单品。",
                    95.5
            );
        }

        Set<Long> excludeSet = req.getExcludeItemIds() != null
                ? new HashSet<>(req.getExcludeItemIds()) : Collections.emptySet();

        if (isRestyleRequest(req) && (req.getRefineInstruction() == null || req.getRefineInstruction().isBlank())) {
            return deterministicRestyleStylist(wardrobe, scored, req, excludeSet);
        }

        String q = Objects.toString(req.getUserQuery(), "").trim();
        if ("nl_query".equals(triggerType) && !q.isBlank()) {
            List<StyleCluster> activeClusters = detectActiveClusters(scene, q);
            if (!activeClusters.isEmpty()) {
                StyleCluster primary = activeClusters.get(0);
                if ("interview_office".equals(primary.key())) {
                    pickBest(scored, wardrobe, chosen, "outerwear", "西装", "风衣", excludeSet);
                    pickBest(scored, wardrobe, chosen, "top", "衬衫", "白T", excludeSet);
                    if (!chosen.containsKey("dress") && !isOnePieceEntity(chosen.get("top"))) {
                        pickBest(scored, wardrobe, chosen, "bottom", "西装", "阔腿", excludeSet);
                    }
                    pickBest(scored, wardrobe, chosen, "shoes", "乐福", "皮鞋", excludeSet);
                    pickBest(scored, wardrobe, chosen, "bag", "托特", "通勤", excludeSet);
                    List<OutfitDto.MissingSlotVo> missing = chosen.containsKey("outerwear") ? Collections.emptyList() : List.of(trenchMissing());
                    return new StylistOutput("利落松弛 · 互联网面试", orderedIds(chosen), missing,
                            "针对「" + q + "」诉求，选用柔和廓形外套内搭极简上装与垂感阔腿裤，干练克制又具审美松弛感。", 97.0);
                }
                if ("casual_retro".equals(primary.key())) {
                    pickBest(scored, wardrobe, chosen, "top", "白T", "条纹", excludeSet);
                    if (!chosen.containsKey("dress") && !isOnePieceEntity(chosen.get("top"))) {
                        pickBest(scored, wardrobe, chosen, "bottom", "牛仔", "阔腿", excludeSet);
                    }
                    pickBest(scored, wardrobe, chosen, "shoes", "德训", "运动", excludeSet);
                    pickBest(scored, wardrobe, chosen, "bag", "马鞍", "托特", excludeSet);
                    return new StylistOutput("周末咖啡馆 · 复古松弛", orderedIds(chosen), List.of(suedeMissing()),
                            "围绕「" + q + "」松弛复古氛围，用直筒牛仔与德训鞋打底，整体干净克制。", 94.5);
                }
                // Dynamic style-cluster selection (deciding dress vs top+bottom, plus independent bag & accessory)
                pickDynamicOutfitSlots(scored, chosen, weather.getTemp(), q, activeClusters);
                WardrobeItem chosenOuter = chosen.get("outerwear");
                if (chosenOuter != null && countClusterNegativeHits(chosenOuter, activeClusters) > 0) {
                    chosen.remove("outerwear");
                }
                WardrobeItem mainDress = chosen.get("dress");
                String reasoning = mainDress != null
                        ? "已精准捕捉「" + q + "」风格诉求，挑选连衣裙/连体主角「" + mainDress.getName()
                          + "」单穿定调（自动过滤半身裤装与违和暗黑单品），配以呼应鞋包与配饰完成整套造型。"
                        : "已精准捕捉「" + q + "」风格诉求，按氛围美学优先挑选高契合单品并抑制风格冲突单品。";
                return new StylistOutput(primary.displayTitle(), orderedIds(chosen), Collections.emptyList(), reasoning, 96.0);
            }

            // Generic keyword fallback for queries outside predefined clusters
            pickDynamicOutfitSlots(scored, chosen, weather.getTemp(), q, Collections.emptyList());
            return new StylistOutput("专属定制 · " + (q.length() > 8 ? q.substring(0, 8) : q), orderedIds(chosen),
                    Collections.emptyList(), "已围绕你的场景诉求「" + q + "」在衣橱内检索最契合的单品完成搭配。", 94.5);
        }

        // Default daily_weather driven recommendation: draw across the whole scored wardrobe + active mood clusters
        int temp = weather.getTemp();
        List<StyleCluster> moodClusters = detectActiveClusters(scene, req.getUserQuery());
        pickDynamicOutfitSlots(scored, chosen, temp, Objects.toString(req.getUserQuery(), ""), moodClusters, excludeSet);
        WardrobeItem chosenOuter = chosen.get("outerwear");
        if (chosenOuter != null && countClusterNegativeHits(chosenOuter, moodClusters) > 0) {
            chosen.remove("outerwear");
        }
        WardrobeItem heroDress = chosen.get("dress");
        WardrobeItem heroTop = chosen.get("top");
        String heroName = heroDress != null
                ? heroDress.getName()
                : (heroTop != null ? heroTop.getName() : (chosen.get("bottom") != null ? chosen.get("bottom").getName() : "精选造型"));
        String moodPrefix = !moodClusters.isEmpty()
                ? moodClusters.get(0).displayTitle()
                : (temp >= 25 ? "清透晴暖" : temp <= 11 ? "秋冬暖调" : (weather.getCondition() + "松弛感"));
        String themeTitle = moodPrefix + " · " + (heroName.length() > 8 ? heroName.substring(0, 8) : heroName);
        List<OutfitDto.MissingSlotVo> missing = Collections.emptyList();
        if (chosen.isEmpty()) {
            missing = List.of(stripedTeeMissing());
        } else if (temp <= 11 && !chosen.containsKey("outerwear")) {
            missing = List.of(suedeMissing());
        } else if (temp <= 20 && !chosen.containsKey("outerwear") && !chosen.containsKey("dress")) {
            missing = List.of(trenchMissing());
        }
        String reasoning = heroDress != null
                ? weather.getCity() + "当前 " + temp + "℃ " + weather.getCondition()
                  + "，结合全衣橱新品与风格权重为你抽选「" + heroDress.getName() + "」为主角单品，搭配鞋包与协调配饰成套。"
                : weather.getCity() + "当前 " + temp + "℃ " + weather.getCondition()
                  + "，已综合衣橱全量单品与新品曝光权重搭配「" + heroName + "」整套造型。";
        return new StylistOutput(themeTitle, orderedIds(chosen), missing, reasoning, 95.5);
    }

    public OutfitDto.PlanVo swapSlot(Long userId, Long planId, OutfitDto.SwapSlotRequest req) {
        OutfitPlan plan = requireOwnedPlan(userId, planId);
        List<WardrobeItem> wardrobe = wardrobeItemMapper.selectList(
                new LambdaQueryWrapper<WardrobeItem>().eq(WardrobeItem::getUserId, userId));
        String targetCat = wardrobeService.normalizeCategory(req.getCategory());
        List<WardrobeItem> sameCat = wardrobe.stream()
                .filter(w -> !WardrobeService.isRemixDraft(w))
                .filter(w -> targetCat.equals(w.getCategory()))
                .collect(Collectors.toList());
        if (sameCat.isEmpty()) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "当前衣橱中没有可替换的同品类单品");
        }

        List<Long> currentIds = new ArrayList<>(jsonUtils.toLongList(plan.getItemIds()));
        Set<Long> exclude = new HashSet<>(req.getExcludeItemIds() != null ? req.getExcludeItemIds() : Collections.emptyList());

        WardrobeItem currentInCat = currentIds.stream()
                .map(id -> wardrobe.stream().filter(w -> Objects.equals(w.getId(), id)).findFirst().orElse(null))
                .filter(Objects::nonNull)
                .filter(w -> targetCat.equals(w.getCategory()))
                .findFirst().orElse(null);

        WardrobeItem nextItem = null;
        if (currentInCat != null) {
            int idx = sameCat.indexOf(currentInCat);
            for (int step = 1; step <= sameCat.size(); step++) {
                WardrobeItem cand = sameCat.get((idx + step) % sameCat.size());
                if (!exclude.contains(cand.getId())) {
                    nextItem = cand;
                    break;
                }
            }
            if (nextItem == null) nextItem = sameCat.get((idx + 1) % sameCat.size());
            currentIds.remove(currentInCat.getId());
            currentIds.add(nextItem.getId());
        } else {
            nextItem = sameCat.get(0);
            currentIds.add(nextItem.getId());
        }

        // Remove missing item of same category since user swapped in an owned item
        List<OutfitDto.MissingSlotVo> missing = parseMissing(plan.getMissingItems()).stream()
                .filter(m -> !targetCat.equalsIgnoreCase(m.getCategory()))
                .collect(Collectors.toList());

        plan.setItemIds(jsonUtils.toJson(currentIds));
        plan.setMissingItems(jsonUtils.toJson(missing));
        plan.setAiReasoning("已将「" + SLOT_LABELS.getOrDefault(targetCat, "单品") + "」局部替换为衣橱已有单品「"
                + nextItem.getName() + "」（" + nextItem.getColor() + "），实穿复用率进一步提升。");
        outfitPlanMapper.updateById(plan);

        if (currentInCat != null && nextItem != null && !Objects.equals(currentInCat.getId(), nextItem.getId())) {
            Set<Long> finalIds = new HashSet<>(currentIds);
            finalIds.remove(nextItem.getId());
            List<WardrobeItem> keptContext = wardrobe.stream()
                    .filter(w -> finalIds.contains(w.getId()))
                    .collect(Collectors.toList());
            preferenceService.recordSlotSwapFeedback(userId, currentInCat, nextItem, keptContext);
        }

        List<OutfitDto.ProductVo> products = commerceMatchService.findByIds(jsonUtils.toLongList(plan.getRecommendedProductIds()));
        return buildPlanVo(plan, wardrobe, null, products, false);
    }

    public List<OutfitDto.PlanVo> listPlans(Long userId, boolean favoriteOnly) {
        LambdaQueryWrapper<OutfitPlan> qw = new LambdaQueryWrapper<OutfitPlan>()
                .eq(OutfitPlan::getUserId, userId)
                .orderByDesc(OutfitPlan::getCreatedAt);
        if (favoriteOnly) {
            qw.eq(OutfitPlan::getIsFavorite, 1);
        }
        List<OutfitPlan> plans = outfitPlanMapper.selectList(qw);
        List<WardrobeItem> wardrobe = wardrobeItemMapper.selectList(
                new LambdaQueryWrapper<WardrobeItem>().eq(WardrobeItem::getUserId, userId));
        return plans.stream().map(p -> {
            List<OutfitDto.ProductVo> products = commerceMatchService.findByIds(jsonUtils.toLongList(p.getRecommendedProductIds()));
            return buildPlanVo(p, wardrobe, null, products, false);
        }).collect(Collectors.toList());
    }

    public OutfitDto.PlanVo toggleFavorite(Long userId, Long planId) {
        OutfitPlan plan = requireOwnedPlan(userId, planId);
        int nextFav = (plan.getIsFavorite() != null && plan.getIsFavorite() == 1) ? 0 : 1;
        plan.setIsFavorite(nextFav);
        outfitPlanMapper.updateById(plan);

        List<WardrobeItem> wardrobe = wardrobeItemMapper.selectList(
                new LambdaQueryWrapper<WardrobeItem>().eq(WardrobeItem::getUserId, userId));
        List<Long> ids = jsonUtils.toLongList(plan.getItemIds());
        List<WardrobeItem> involved = wardrobe.stream().filter(w -> ids.contains(w.getId())).collect(Collectors.toList());
        if (nextFav == 1) {
            preferenceService.recordOutfitFeedback(userId, involved, null, 0.05, 0.06, 0.08);
        } else {
            preferenceService.recordOutfitFeedback(userId, null, involved, 0.02, 0.03, 0.04);
        }

        List<OutfitDto.ProductVo> products = commerceMatchService.findByIds(jsonUtils.toLongList(plan.getRecommendedProductIds()));
        return buildPlanVo(plan, wardrobe, null, products, false);
    }

    public void recordDislikeFeedback(Long userId, Long planId) {
        OutfitPlan plan = requireOwnedPlan(userId, planId);
        List<WardrobeItem> wardrobe = wardrobeItemMapper.selectList(
                new LambdaQueryWrapper<WardrobeItem>().eq(WardrobeItem::getUserId, userId));
        List<Long> rejectedIds = jsonUtils.toLongList(plan.getItemIds());
        List<WardrobeItem> involved = wardrobe.stream()
                .filter(w -> rejectedIds.contains(w.getId()))
                .collect(Collectors.toList());
        preferenceService.recordOutfitFeedback(userId, null, involved, 0.05, 0.06, 0.08);
    }

    public OutfitDto.PlanVo dislikePlan(Long userId, Long planId) {
        OutfitPlan plan = requireOwnedPlan(userId, planId);
        List<WardrobeItem> wardrobe = wardrobeItemMapper.selectList(
                new LambdaQueryWrapper<WardrobeItem>().eq(WardrobeItem::getUserId, userId));
        List<Long> rejectedIds = jsonUtils.toLongList(plan.getItemIds());
        List<WardrobeItem> involved = wardrobe.stream()
                .filter(w -> rejectedIds.contains(w.getId()))
                .collect(Collectors.toList());

        // Negative behavioral feedback loop: decay style, color, and pair affinities
        preferenceService.recordOutfitFeedback(userId, null, involved, 0.05, 0.06, 0.08);

        OutfitDto.RecommendRequest regenReq = new OutfitDto.RecommendRequest();
        regenReq.setTriggerType(plan.getTriggerType() != null ? plan.getTriggerType() : "daily_weather");
        regenReq.setSceneTag(plan.getSceneTag());
        regenReq.setUserQuery(plan.getUserQuery());
        regenReq.setExcludeItemIds(rejectedIds);
        return recommend(userId, regenReq);
    }

    public void deletePlan(Long userId, Long planId) {
        OutfitPlan plan = requireOwnedPlan(userId, planId);
        outfitPlanMapper.deleteById(plan.getId());
    }

    public List<OutfitDto.HistoryVo> listHistory(Long userId, String month) {
        LambdaQueryWrapper<OutfitHistory> qw = new LambdaQueryWrapper<OutfitHistory>()
                .eq(OutfitHistory::getUserId, userId)
                .orderByDesc(OutfitHistory::getWearDate);
        if (month != null && month.matches("\\d{4}-\\d{2}")) {
            YearMonth ym = YearMonth.parse(month);
            qw.ge(OutfitHistory::getWearDate, ym.atDay(1))
                    .le(OutfitHistory::getWearDate, ym.atEndOfMonth());
        }
        List<OutfitHistory> list = outfitHistoryMapper.selectList(qw);
        List<WardrobeItem> wardrobe = wardrobeItemMapper.selectList(
                new LambdaQueryWrapper<WardrobeItem>().eq(WardrobeItem::getUserId, userId));
        Map<Long, WardrobeItem> itemMap = wardrobe.stream().collect(Collectors.toMap(WardrobeItem::getId, i -> i));

        return list.stream().map(h -> toHistoryVo(h, itemMap)).collect(Collectors.toList());
    }

    @Transactional
    public OutfitDto.HistoryVo recordHistory(Long userId, OutfitDto.RecordHistoryRequest req) {
        LocalDate date = req.getWearDate() != null ? req.getWearDate() : LocalDate.now();
        List<Long> ownedIds = new ArrayList<>();
        List<WardrobeItem> wornItems = new ArrayList<>();
        if (req.getItemIds() != null) {
            for (Long id : req.getItemIds()) {
                WardrobeItem item = wardrobeItemMapper.selectById(id);
                if (item != null && Objects.equals(item.getUserId(), userId)) {
                    ownedIds.add(id);
                    wornItems.add(item);
                }
            }
        }

        OutfitHistory existing = outfitHistoryMapper.selectOne(
                new LambdaQueryWrapper<OutfitHistory>()
                        .eq(OutfitHistory::getUserId, userId)
                        .eq(OutfitHistory::getWearDate, date));

        boolean isNewRecord = (existing == null);
        OutfitHistory entity = isNewRecord ? new OutfitHistory() : existing;
        entity.setUserId(userId);
        entity.setPlanId(req.getPlanId());
        entity.setThemeTitle(req.getThemeTitle() != null && !req.getThemeTitle().isBlank() ? req.getThemeTitle() : "今日精选穿搭");
        entity.setWearDate(date);
        entity.setSceneTag(req.getSceneTag() != null ? req.getSceneTag() : "日常穿搭");
        entity.setWeatherInfo(req.getWeatherInfo() != null ? req.getWeatherInfo() : "多云 18℃");
        entity.setWeatherTemp(req.getWeatherTemp() != null ? req.getWeatherTemp() : 18);
        entity.setWeatherIcon(req.getWeatherIcon() != null ? req.getWeatherIcon() : "cloud-sun");
        entity.setItemIds(jsonUtils.toJson(ownedIds));
        entity.setAiReasoning(req.getAiReasoning());
        if (req.getOotdPhotoUrl() != null && !req.getOotdPhotoUrl().isBlank()
                && req.getOotdPhotoUrl().startsWith("/uploads/user_" + userId + "/")) {
            entity.setOotdPhotoUrl(req.getOotdPhotoUrl().trim());
        }
        entity.setFeedbackScore(req.getFeedbackScore() != null ? req.getFeedbackScore() : 5);
        entity.setNotes(req.getNotes() != null ? req.getNotes() : "今日通过 AI 智能搭配画板一键采用。");
        if (isNewRecord) {
            entity.setCreatedAt(LocalDateTime.now());
            outfitHistoryMapper.insert(entity);
        } else {
            outfitHistoryMapper.updateById(entity);
        }

        // Increment wear_count and update last_worn_date for every worn item
        for (WardrobeItem it : wornItems) {
            it.setWearCount((it.getWearCount() == null ? 0 : it.getWearCount()) + 1);
            it.setLastWornDate(date);
            it.setUpdatedAt(LocalDateTime.now());
            wardrobeItemMapper.updateById(it);
        }
        int fbScore = entity.getFeedbackScore() != null ? entity.getFeedbackScore() : 5;
        if (fbScore >= 5) {
            preferenceService.recordOutfitFeedback(userId, wornItems, null, 0.06, 0.06, 0.10);
        } else if (fbScore == 4) {
            preferenceService.recordOutfitFeedback(userId, wornItems, null, 0.03, 0.03, 0.05);
        } else if (fbScore <= 2) {
            preferenceService.recordOutfitFeedback(userId, null, wornItems, 0.04, 0.05, 0.06);
        } else {
            preferenceService.recordOutfitFeedback(userId, wornItems, null, 0.01, 0.01, 0.02);
        }

        Map<Long, WardrobeItem> itemMap = wornItems.stream().collect(Collectors.toMap(WardrobeItem::getId, i -> i));
        return toHistoryVo(entity, itemMap);
    }

    public OutfitDto.HistoryVo uploadHistoryPhoto(Long userId, Long historyId, MultipartFile file) {
        OutfitHistory h = requireOwnedHistory(userId, historyId);
        StorageService.StoredImage stored = storageService.validateAndStoreImage(userId, file, "ootd");
        h.setOotdPhotoUrl(stored.url());
        outfitHistoryMapper.updateById(h);
        return toHistoryVoForUser(userId, h);
    }

    public OutfitDto.HistoryVo deleteHistoryPhoto(Long userId, Long historyId) {
        OutfitHistory h = requireOwnedHistory(userId, historyId);
        h.setOotdPhotoUrl(null);
        outfitHistoryMapper.updateById(h);
        return toHistoryVoForUser(userId, h);
    }

    @Transactional
    public OutfitDto.HistoryVo checkinOotd(Long userId, MultipartFile file, LocalDate wearDate, String themeTitle,
                                           String sceneTag, String weatherInfo, Integer weatherTemp, String weatherIcon,
                                           String itemIdsJson, String notes, Integer feedbackScore) {
        StorageService.StoredImage stored = storageService.validateAndStoreImage(userId, file, "ootd");
        List<Long> parsedIds = parseFlexibleItemIds(itemIdsJson);

        OutfitDto.RecordHistoryRequest req = new OutfitDto.RecordHistoryRequest();
        req.setWearDate(wearDate != null ? wearDate : LocalDate.now());
        req.setThemeTitle(themeTitle != null && !themeTitle.isBlank() ? themeTitle.trim() : "实拍 OOTD 打卡");
        req.setSceneTag(sceneTag != null && !sceneTag.isBlank() ? sceneTag.trim() : "日常实拍");
        req.setWeatherInfo(weatherInfo != null && !weatherInfo.isBlank() ? weatherInfo.trim() : "实拍记录");
        req.setWeatherTemp(weatherTemp != null ? weatherTemp : 18);
        req.setWeatherIcon(weatherIcon != null && !weatherIcon.isBlank() ? weatherIcon.trim() : "sun");
        req.setItemIds(parsedIds);
        req.setOotdPhotoUrl(stored.url());
        req.setNotes(notes != null && !notes.isBlank() ? notes.trim() : "通过穿搭日历上传真人实拍 OOTD。");
        req.setFeedbackScore(feedbackScore != null ? Math.max(1, Math.min(5, feedbackScore)) : 5);
        return recordHistory(userId, req);
    }

    /**
     * AI Outfit Visual Critique ("AI 搭配体检"): evaluates a flat-lay canvas export or real mirror OOTD photo
     * using the user's configured Vision model, with a smart deterministic closet-aware fallback when no key is set.
     */
    public OutfitDto.OutfitCritiqueVo critiqueOutfit(Long userId, MultipartFile file, String sceneTag,
                                                     String weatherInfo, String itemIdsJson, String source) {
        StorageService.StoredImage validated = storageService.validateImageOnly(file);
        UserPreference pref = preferenceService.getOrCreateEntity(userId);
        List<WardrobeItem> wardrobe = wardrobeItemMapper.selectList(
                new LambdaQueryWrapper<WardrobeItem>().eq(WardrobeItem::getUserId, userId));
        Map<Long, WardrobeItem> wardrobeById = wardrobe.stream()
                .collect(Collectors.toMap(WardrobeItem::getId, i -> i));

        List<Long> usedIds = parseFlexibleItemIds(itemIdsJson).stream()
                .filter(wardrobeById::containsKey)
                .distinct()
                .collect(Collectors.toList());
        List<WardrobeItem> usedItems = usedIds.stream().map(wardrobeById::get).collect(Collectors.toList());
        Set<Long> usedIdSet = new HashSet<>(usedIds);

        List<Map<String, Object>> swapCandidates = wardrobe.stream()
                .filter(w -> !usedIdSet.contains(w.getId()))
                .limit(16)
                .map(w -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", w.getId());
                    m.put("name", w.getName());
                    m.put("category", w.getCategory());
                    m.put("color", w.getColor());
                    m.put("styleTags", jsonUtils.toStringList(w.getStyleTags()));
                    return m;
                })
                .collect(Collectors.toList());

        AiConfigService.ResolvedAiCredentials creds = aiConfigService.resolveForUser(userId);
        if (creds.visionActive() && creds.visionModel() != null && !creds.visionModel().isBlank()) {
            try {
                StringBuilder prompt = new StringBuilder();
                prompt.append("图片类型：").append("ootd_photo".equalsIgnoreCase(source)
                        ? "真人对镜/出街实拍 OOTD 照片" : "衣橱无限画布平铺拼贴搭配图").append("\n");
                if (sceneTag != null && !sceneTag.isBlank()) {
                    prompt.append("目标场合：").append(sceneTag.trim()).append("\n");
                }
                if (weatherInfo != null && !weatherInfo.isBlank()) {
                    prompt.append("天气信息：").append(weatherInfo.trim()).append("\n");
                }
                prompt.append("用户身形：").append(Objects.toString(pref.getBodyShape(), "H型直筒"))
                        .append("（身高 ").append(pref.getHeightCm() != null ? pref.getHeightCm() : 165).append("cm），")
                        .append("色彩季型：").append(Objects.toString(pref.getColorSeason(), "中性百搭")).append("\n");
                prompt.append("偏好风格：").append(Objects.toString(pref.getFavoriteStyles(), "[]"))
                        .append("，避雷色：").append(Objects.toString(pref.getDislikedColors(), "[]")).append("\n");
                if (!usedItems.isEmpty()) {
                    String usedSummary = usedItems.stream()
                            .map(i -> i.getName() + "(" + SLOT_LABELS.getOrDefault(i.getCategory(), i.getCategory()) + "/" + i.getColor() + ")")
                            .collect(Collectors.joining("、"));
                    prompt.append("已知包含单品：").append(usedSummary).append("\n");
                }
                prompt.append("用户衣橱可替换候选列表 JSON：\n").append(jsonUtils.toJson(swapCandidates));

                String dataUri = storageService.toDataUri(validated.bytes(), validated.mimeType());
                JsonNode json = llmClient.critiqueOutfitVisual(creds, dataUri, prompt.toString());
                if (json != null) {
                    int colorScore = clampScore(json.path("colorScore").asInt(86));
                    int proportionScore = clampScore(json.path("proportionScore").asInt(84));
                    int sceneScore = clampScore(json.path("sceneScore").asInt(87));
                    int overall = json.has("overallScore")
                            ? clampScore(json.path("overallScore").asInt((colorScore + proportionScore + sceneScore) / 3))
                            : Math.round((colorScore + proportionScore + sceneScore) / 3.0f);

                    List<String> highlights = readStringArray(json.path("highlights"), 3);
                    List<String> improvements = readStringArray(json.path("improvements"), 3);
                    if (highlights.isEmpty()) highlights = List.of("整体视觉调性克制耐看，主次层次分明");
                    if (improvements.isEmpty()) improvements = List.of("可通过塞衣角或增加金属/皮质小配饰进一步拉升精致度");

                    OutfitDto.SuggestedSwapVo swapVo = null;
                    JsonNode swapNode = json.path("suggestedSwap");
                    if (swapNode != null && swapNode.isObject() && !swapNode.isNull()) {
                        long swapId = swapNode.path("itemId").asLong(-1);
                        WardrobeItem ownedSwap = wardrobeById.get(swapId);
                        if (ownedSwap != null) {
                            swapVo = OutfitDto.SuggestedSwapVo.builder()
                                    .itemId(ownedSwap.getId())
                                    .itemName(ownedSwap.getName())
                                    .category(ownedSwap.getCategory())
                                    .reason(swapNode.path("reason").asText("替换后整体色彩与比例会更协调"))
                                    .build();
                        }
                    }

                    String headline = json.path("headline").asText("").trim();
                    if (headline.isBlank()) {
                        headline = overall >= 88 ? "色彩与廓形协调度很高，可直接出门" : "基础框架稳妥，微调比例会更出片";
                    }

                    return OutfitDto.OutfitCritiqueVo.builder()
                            .overallScore(overall)
                            .colorScore(colorScore)
                            .proportionScore(proportionScore)
                            .sceneScore(sceneScore)
                            .headline(headline)
                            .highlights(highlights)
                            .improvements(improvements)
                            .suggestedSwap(swapVo)
                            .usedRealVlm(true)
                            .modelUsed(creds.visionModel())
                            .notice("已由多模态视觉模型（" + creds.visionModel() + "）完成审图体检")
                            .build();
                }
            } catch (Exception e) {
                log.warn("VLM outfit critique failed ({}), degrading to local stylist critique", e.getMessage());
            }
        }

        return buildLocalCritiqueFallback(pref, wardrobe, usedItems, sceneTag, weatherInfo, source);
    }

    private OutfitDto.OutfitCritiqueVo buildLocalCritiqueFallback(UserPreference pref, List<WardrobeItem> wardrobe,
                                                                  List<WardrobeItem> usedItems, String sceneTag,
                                                                  String weatherInfo, String source) {
        List<String> dislikedColors = jsonUtils.toStringList(pref.getDislikedColors());
        List<String> seasonPalette = PreferenceService.getSeasonRecommendedColors(pref.getColorSeason());

        Set<String> distinctColors = usedItems.stream()
                .map(WardrobeItem::getColor)
                .filter(Objects::nonNull)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Set<String> cats = usedItems.stream()
                .map(WardrobeItem::getCategory)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());

        int colorScore = 86;
        if (distinctColors.size() >= 2 && distinctColors.size() <= 3) colorScore += 5;
        else if (distinctColors.size() > 4) colorScore -= 8;
        if (usedItems.stream().anyMatch(i -> dislikedColors.contains(i.getColor()))) colorScore -= 12;
        if (usedItems.stream().anyMatch(i -> seasonPalette.contains(i.getColor()))) colorScore += 3;

        int proportionScore = 82;
        if (cats.contains("dress") || (cats.contains("top") && cats.contains("bottom"))) proportionScore += 5;
        if (cats.contains("outerwear")) proportionScore += 3;
        if (cats.contains("shoes")) proportionScore += 2;
        if (cats.contains("bag") || cats.contains("accessory")) proportionScore += 2;
        if (usedItems.size() <= 2) proportionScore -= 6;

        int sceneScore = 85;
        if (sceneTag != null && !sceneTag.isBlank()) {
            double avgScene = usedItems.isEmpty() ? 0.80 :
                    usedItems.stream().mapToDouble(i -> computeSceneMatch(i, sceneTag)).average().orElse(0.80);
            sceneScore = clampScore((int) Math.round(70 + avgScene * 26));
        }

        colorScore = clampScore(colorScore);
        proportionScore = clampScore(proportionScore);
        sceneScore = clampScore(sceneScore);
        int overall = Math.round((colorScore + proportionScore + sceneScore) / 3.0f);

        List<String> highlights = new ArrayList<>();
        if (!distinctColors.isEmpty()) {
            highlights.add("色系控制在 " + String.join(" / ", distinctColors) + "（共 " + distinctColors.size() + " 色），视觉节奏克制清爽");
        } else {
            highlights.add("画布整体构图简洁干净，保留了 Alta 极简画廊留白感");
        }
        if (cats.contains("outerwear") && (cats.contains("top") || cats.contains("dress"))) {
            highlights.add("内外叠穿层次清晰，早晚温差切换实用度高");
        } else {
            highlights.add("符合「" + Objects.toString(pref.getBodyShape(), "H型直筒") + "」日常轻盈穿搭框架");
        }

        List<String> improvements = new ArrayList<>();
        if (!cats.contains("bag")) {
            improvements.add("目前缺少包袋收尾，加入一只焦糖或燕麦色小包能让整套完成度显著拉升");
        } else if (!cats.contains("outerwear")) {
            improvements.add("可尝试外搭一件微廓形外套或针织开衫披肩，增加纵向立体感与防风余量");
        } else {
            improvements.add(PreferenceService.getBodyShapeAdvice(pref.getBodyShape()) + "；实穿时建议注意内搭下摆与腰线比例");
        }
        if (distinctColors.size() > 3) {
            improvements.add("全身色块偏多，建议把鞋包统一回同一大地色系以收束视觉重心");
        }

        // Suggest 1 real item from the user's own wardrobe that isn't currently used
        Set<Long> usedIdSet = usedItems.stream().map(WardrobeItem::getId).collect(Collectors.toSet());
        String preferMissingCat = !cats.contains("bag") ? "bag"
                : (!cats.contains("outerwear") ? "outerwear"
                : (!cats.contains("shoes") ? "shoes" : "bottom"));
        WardrobeItem swapItem = wardrobe.stream()
                .filter(w -> !usedIdSet.contains(w.getId()))
                .sorted(Comparator.comparingInt((WardrobeItem w) -> preferMissingCat.equals(w.getCategory()) ? 0 : 1)
                        .thenComparingInt(w -> w.getWearCount() != null ? w.getWearCount() : 0))
                .findFirst()
                .orElse(null);

        OutfitDto.SuggestedSwapVo swapVo = null;
        if (swapItem != null) {
            String reason = !cats.contains(swapItem.getCategory())
                    ? "衣橱里这件" + SLOT_LABELS.getOrDefault(swapItem.getCategory(), "单品") + "刚好能补齐整套层次，且色系易呼应"
                    : "用衣橱里这件替换同品类单品，可盘活利用率并让比例更利落";
            swapVo = OutfitDto.SuggestedSwapVo.builder()
                    .itemId(swapItem.getId())
                    .itemName(swapItem.getName())
                    .category(swapItem.getCategory())
                    .reason(reason)
                    .build();
        }

        String headline = overall >= 88
                ? "色彩与单品完成度都很稳，微调一处配饰即出片"
                : "基础搭配框架成立，补齐层次或锚定腰线会更高级";

        return OutfitDto.OutfitCritiqueVo.builder()
                .overallScore(overall)
                .colorScore(colorScore)
                .proportionScore(proportionScore)
                .sceneScore(sceneScore)
                .headline(headline)
                .highlights(highlights)
                .improvements(improvements)
                .suggestedSwap(swapVo)
                .usedRealVlm(false)
                .modelUsed("local_stylist_rules")
                .notice("未配置多模态视觉 API Key，当前基于衣橱色系/身形规则给出体检建议；前往「我的 → AI 配置」开启视觉模型即可直接看图深度点评")
                .build();
    }

    private OutfitHistory requireOwnedHistory(Long userId, Long historyId) {
        OutfitHistory h = outfitHistoryMapper.selectById(historyId);
        if (h == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "未找到穿搭历史记录");
        }
        if (!Objects.equals(h.getUserId(), userId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        return h;
    }

    private OutfitDto.HistoryVo toHistoryVoForUser(Long userId, OutfitHistory h) {
        List<WardrobeItem> wardrobe = wardrobeItemMapper.selectList(
                new LambdaQueryWrapper<WardrobeItem>().eq(WardrobeItem::getUserId, userId));
        Map<Long, WardrobeItem> itemMap = wardrobe.stream().collect(Collectors.toMap(WardrobeItem::getId, i -> i));
        return toHistoryVo(h, itemMap);
    }

    private List<Long> parseFlexibleItemIds(String raw) {
        if (raw == null || raw.isBlank()) return Collections.emptyList();
        String trimmed = raw.trim();
        if (trimmed.startsWith("[")) {
            return jsonUtils.toLongList(trimmed);
        }
        List<Long> ids = new ArrayList<>();
        for (String part : trimmed.split("[,\\s]+")) {
            try {
                if (!part.isBlank()) ids.add(Long.parseLong(part.trim()));
            } catch (NumberFormatException ignored) {
            }
        }
        return ids;
    }

    private static int clampScore(int score) {
        return Math.max(50, Math.min(99, score));
    }

    private static List<String> readStringArray(JsonNode node, int max) {
        List<String> out = new ArrayList<>();
        if (node != null && node.isArray()) {
            for (JsonNode n : node) {
                String s = n.asText("").trim();
                if (!s.isBlank()) {
                    out.add(s);
                    if (out.size() >= max) break;
                }
            }
        }
        return out;
    }

    public OutfitDto.HistoryVo updateHistory(Long userId, Long historyId, OutfitDto.UpdateHistoryRequest req) {
        OutfitHistory h = outfitHistoryMapper.selectById(historyId);
        if (h == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "未找到穿搭历史记录");
        }
        if (!Objects.equals(h.getUserId(), userId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        if (req.getFeedbackScore() != null) {
            int score = Math.max(1, Math.min(5, req.getFeedbackScore()));
            h.setFeedbackScore(score);
            List<Long> ids = jsonUtils.toLongList(h.getItemIds());
            if (!ids.isEmpty()) {
                List<WardrobeItem> items = wardrobeItemMapper.selectBatchIds(ids);
                double delta = score >= 4 ? 0.04 : (score <= 2 ? -0.04 : 0.0);
                preferenceService.reinforceStyleWeights(userId, items, delta);
            }
        }
        if (req.getNotes() != null) {
            h.setNotes(req.getNotes());
        }
        outfitHistoryMapper.updateById(h);

        List<WardrobeItem> wardrobe = wardrobeItemMapper.selectList(
                new LambdaQueryWrapper<WardrobeItem>().eq(WardrobeItem::getUserId, userId));
        Map<Long, WardrobeItem> itemMap = wardrobe.stream().collect(Collectors.toMap(WardrobeItem::getId, i -> i));
        return toHistoryVo(h, itemMap);
    }

    public OutfitDto.PlanVo saveCollageLayout(Long userId, Long planId, OutfitDto.SaveCollageLayoutRequest req) {
        OutfitPlan plan = requireOwnedPlan(userId, planId);
        List<OutfitDto.CollageNode> nodes = (req != null && req.getNodes() != null)
                ? req.getNodes() : Collections.emptyList();
        plan.setCollageLayout(jsonUtils.toJson(nodes));

        List<WardrobeItem> wardrobe = wardrobeItemMapper.selectList(
                new LambdaQueryWrapper<WardrobeItem>().eq(WardrobeItem::getUserId, userId));
        Set<Long> ownedIds = wardrobe.stream().map(WardrobeItem::getId).collect(Collectors.toSet());
        List<Long> syncedOwnedIds = nodes.stream()
                .filter(n -> n.getLabelText() == null || n.getLabelText().isBlank())
                .map(OutfitDto.CollageNode::getItemId)
                .filter(id -> id != null && id > 0 && ownedIds.contains(id))
                .distinct()
                .collect(Collectors.toList());
        if (!syncedOwnedIds.isEmpty()) {
            plan.setItemIds(jsonUtils.toJson(syncedOwnedIds));
        }

        outfitPlanMapper.updateById(plan);

        List<OutfitDto.ProductVo> products = commerceMatchService.findByIds(
                jsonUtils.toLongList(plan.getRecommendedProductIds()));
        return buildPlanVo(plan, wardrobe, null, products, false);
    }

    public OutfitDto.PlanVo removePlanItem(Long userId, Long planId, Long itemId) {
        OutfitPlan plan = requireOwnedPlan(userId, planId);
        List<Long> currentIds = new ArrayList<>(jsonUtils.toLongList(plan.getItemIds()));
        if (!currentIds.contains(itemId)) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "该单品不在当前穿搭方案中");
        }
        if (currentIds.size() <= 1) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "搭配至少需保留 1 件衣橱单品");
        }
        currentIds.removeIf(id -> Objects.equals(id, itemId));
        plan.setItemIds(jsonUtils.toJson(currentIds));

        List<OutfitDto.CollageNode> layout = jsonUtils.fromJson(
                plan.getCollageLayout(), new TypeReference<List<OutfitDto.CollageNode>>() {}, Collections.emptyList());
        if (!layout.isEmpty()) {
            List<OutfitDto.CollageNode> filteredLayout = layout.stream()
                    .filter(n -> !Objects.equals(n.getItemId(), itemId))
                    .collect(Collectors.toList());
            plan.setCollageLayout(jsonUtils.toJson(filteredLayout));
        }
        outfitPlanMapper.updateById(plan);

        List<WardrobeItem> wardrobe = wardrobeItemMapper.selectList(
                new LambdaQueryWrapper<WardrobeItem>().eq(WardrobeItem::getUserId, userId));
        List<OutfitDto.ProductVo> products = commerceMatchService.findByIds(
                jsonUtils.toLongList(plan.getRecommendedProductIds()));
        return buildPlanVo(plan, wardrobe, null, products, false);
    }

    public OutfitDto.PlanVo addPlanItem(Long userId, Long planId, Long itemId) {
        OutfitPlan plan = requireOwnedPlan(userId, planId);
        WardrobeItem item = wardrobeItemMapper.selectById(itemId);
        if (item == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "未找到该衣物单品");
        }
        if (!Objects.equals(item.getUserId(), userId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }

        List<Long> currentIds = new ArrayList<>(jsonUtils.toLongList(plan.getItemIds()));
        if (!currentIds.contains(itemId)) {
            currentIds.add(itemId);
        }
        String cat = Objects.toString(item.getCategory(), "");
        List<OutfitDto.MissingSlotVo> missing = parseMissing(plan.getMissingItems()).stream()
                .filter(m -> !cat.equalsIgnoreCase(m.getCategory()))
                .collect(Collectors.toList());
        plan.setItemIds(jsonUtils.toJson(currentIds));
        plan.setMissingItems(jsonUtils.toJson(missing));
        outfitPlanMapper.updateById(plan);

        List<WardrobeItem> wardrobe = wardrobeItemMapper.selectList(
                new LambdaQueryWrapper<WardrobeItem>().eq(WardrobeItem::getUserId, userId));
        List<OutfitDto.ProductVo> products = commerceMatchService.findByIds(
                jsonUtils.toLongList(plan.getRecommendedProductIds()));
        return buildPlanVo(plan, wardrobe, null, products, false);
    }

    public OutfitDto.TryOnResultVo generateTryOnPreview(Long userId, Long planId, OutfitDto.TryOnRequest req) {
        OutfitPlan plan = requireOwnedPlan(userId, planId);
        List<WardrobeItem> wardrobe = wardrobeItemMapper.selectList(
                new LambdaQueryWrapper<WardrobeItem>().eq(WardrobeItem::getUserId, userId));
        OutfitDto.PlanVo planVo = buildPlanVo(plan, wardrobe, null, Collections.emptyList(), false);

        AiConfigService.ResolvedAiCredentials creds = aiConfigService.resolveForUser(userId);
        UserPreference userPref = preferenceService.getOrCreateEntity(userId);
        boolean wantRef = req == null || !Boolean.FALSE.equals(req.getUseReferencePhoto());
        String stylePreset = req != null && req.getStylePreset() != null ? req.getStylePreset() : "studio_white";
        String customPrompt = req != null && req.getCustomPrompt() != null ? req.getCustomPrompt().trim() : "";
        String generationMode = req != null && req.getGenerationMode() != null ? req.getGenerationMode().trim() : "auto";

        Map<Long, WardrobeItem> wardrobeById = wardrobe.stream()
                .collect(Collectors.toMap(WardrobeItem::getId, w -> w, (a, b) -> a));

        // 1. Resolve ALL real garment images keyed by unique pieceKey (slotKey#itemId) so multi-accessory items never overwrite each other
        Map<String, StorageService.StoredImage> garmentImagesByPiece = new LinkedHashMap<>();
        List<OutfitDto.PlanSlotVo> allSlots = planVo.getSlots() != null ? planVo.getSlots() : Collections.emptyList();
        for (OutfitDto.PlanSlotVo slot : allSlots) {
            if (garmentImagesByPiece.size() >= 8 || slot.getItem() == null) continue;
            String pieceKey = buildPieceKey(slot);
            StorageService.StoredImage gImg = storageService.readGarmentImageForAi(userId, slot.getItem().getProcessedImageUrl());
            if (gImg == null && slot.getItem().getId() != null) {
                WardrobeItem entity = wardrobeById.get(slot.getItem().getId());
                if (entity != null) {
                    gImg = storageService.readGarmentImageForAi(userId, entity.getOriginalImageUrl());
                }
            }
            if (gImg != null && !garmentImagesByPiece.containsKey(pieceKey)) {
                garmentImagesByPiece.put(pieceKey, gImg);
            }
        }

        // 2. Plan A — VLM Visual Feature Grounding: inspect real garment cutouts keyed uniquely by pieceKey
        boolean usedVlmVisualExtraction = false;
        String vlmOverallPalette = null;
        Map<String, JsonNode> extractedByPiece = new LinkedHashMap<>();
        if (creds.visionActive() && !garmentImagesByPiece.isEmpty()) {
            try {
                StringBuilder metaBuilder = new StringBuilder();
                List<String> dataUris = new ArrayList<>();
                List<String> sentPieceKeys = new ArrayList<>();
                int idx = 1;
                for (OutfitDto.PlanSlotVo slot : allSlots) {
                    String pieceKey = buildPieceKey(slot);
                    StorageService.StoredImage gImg = garmentImagesByPiece.get(pieceKey);
                    if (gImg == null) continue;
                    String uri = llmClient.toCompactVisionDataUri(
                            "garment_" + pieceKey.replace("#", "_"), gImg.mimeType(), gImg.bytes());
                    if (uri == null) continue;
                    dataUris.add(uri);
                    sentPieceKeys.add(pieceKey);
                    String subCat = slot.getItem().getSubCategory();
                    metaBuilder.append("[图").append(idx++).append("] ")
                            .append("pieceKey=").append(pieceKey)
                            .append(" slotKey=").append(slot.getSlotKey())
                            .append(" (").append(slot.getSlotLabel());
                    if (subCat != null && !subCat.isBlank()) {
                        metaBuilder.append("/").append(subCat.trim());
                    }
                    metaBuilder.append("): ")
                            .append(Objects.toString(slot.getItem().getColor(), ""))
                            .append(" ")
                            .append(Objects.toString(slot.getItem().getName(), ""))
                            .append("\n");
                }
                if (!dataUris.isEmpty()) {
                    JsonNode vlmNode = llmClient.extractOutfitVisualDetails(creds, metaBuilder.toString(), dataUris);
                    if (vlmNode != null && vlmNode.path("items").isArray()) {
                        vlmOverallPalette = vlmNode.path("overallPalette").asText(null);
                        JsonNode itemsArr = vlmNode.path("items");
                        boolean exactSizeMatch = itemsArr.size() == sentPieceKeys.size();
                        for (int i = 0; i < itemsArr.size(); i++) {
                            JsonNode itemNode = itemsArr.get(i);
                            String pKey = itemNode.path("pieceKey").asText("").trim();
                            String targetKey = (!pKey.isBlank() && sentPieceKeys.contains(pKey)) ? pKey : null;
                            if (targetKey == null && exactSizeMatch) {
                                targetKey = sentPieceKeys.get(i);
                            } else if (targetKey == null) {
                                String sKey = itemNode.path("slotKey").asText("").trim();
                                for (String candidateKey : sentPieceKeys) {
                                    if (!extractedByPiece.containsKey(candidateKey)
                                            && (candidateKey.equals(sKey) || candidateKey.startsWith(sKey + "#"))) {
                                        targetKey = candidateKey;
                                        break;
                                    }
                                }
                            }
                            if (targetKey != null && !targetKey.isBlank()) {
                                extractedByPiece.put(targetKey, itemNode);
                            }
                        }
                        usedVlmVisualExtraction = !extractedByPiece.isEmpty();
                    }
                }
            } catch (Exception ex) {
                log.warn("VLM garment visual feature extraction fell back to wardrobe attributes: {}", ex.getMessage());
            }
        }

        // 3. Build structured piece features with authoritative-metadata conflict validation
        List<OutfitDto.VisualPieceFeatureVo> pieceFeatures = new ArrayList<>();
        for (OutfitDto.PlanSlotVo slot : allSlots) {
            WardrobeDto.ItemVo item = slot.getItem();
            if (item == null) continue;
            String pieceKey = buildPieceKey(slot);
            JsonNode extracted = extractedByPiece.get(pieceKey);
            String zhSummary = extracted != null ? extracted.path("zhSummary").asText("").trim() : "";
            String enPrompt = extracted != null ? extracted.path("enPrompt").asText("").trim() : "";
            boolean conflict = hasVisualMetadataConflict(slot, zhSummary);
            boolean grounded = !conflict && !zhSummary.isBlank() && !enPrompt.isBlank();
            if (!grounded) {
                zhSummary = buildFallbackZhSummary(slot);
                enPrompt = buildFallbackEnPrompt(slot);
            }
            pieceFeatures.add(OutfitDto.VisualPieceFeatureVo.builder()
                    .slotKey(slot.getSlotKey())
                    .slotLabel(slot.getSlotLabel())
                    .itemId(item.getId())
                    .name(item.getName())
                    .imageUrl(item.getProcessedImageUrl())
                    .colorHex(item.getColorHex())
                    .svgType(item.getSvgType())
                    .zhSummary(zhSummary)
                    .enPrompt(enPrompt)
                    .visualGrounded(grounded)
                    .build());
        }

        String garmentDescriptions = pieceFeatures.stream()
                .map(p -> p.getSlotLabel() + " (" + p.getName() + "): " + p.getEnPrompt())
                .collect(Collectors.joining("; "));

        String sceneDesc = switch (stylePreset) {
            case "street_shanghai" -> "chic minimal street style editorial on Shanghai Anfu Road, soft natural afternoon light, shallow depth of field";
            case "magazine_editorial" -> "high-fashion monochrome gallery lookbook editorial, architectural minimalism, crisp studio lighting";
            case "window_light" -> "warm minimalist indoor gallery near soft window daylight, clean cream and pure white studio backdrop";
            default -> "pure clean seamless white studio background, Alta Daily minimalist full-body lookbook photography, soft diffused fashion lighting";
        };
        String sceneLabelZh = switch (stylePreset) {
            case "street_shanghai" -> "安福路自然街拍";
            case "magazine_editorial" -> "高奢杂志 Lookbook";
            case "window_light" -> "画廊柔光大片";
            default -> "极简纯白棚拍";
        };

        int heightCm = userPref.getHeightCm() != null ? userPref.getHeightCm() : 165;
        String bodyShape = Objects.toString(userPref.getBodyShape(), "H型直筒");
        String colorSeason = Objects.toString(userPref.getColorSeason(), "中性百搭");

        // 4. Collect optional user model reference photo + ALL real garment cutouts for /images/edits or /chat/completions
        List<MultimodalLlmClient.ReferenceImageInput> refInputs = new ArrayList<>();
        boolean usedRefPhoto = false;
        if (wantRef && creds.modelReferenceUrl() != null && !creds.modelReferenceUrl().isBlank()) {
            StorageService.StoredImage refImg = storageService.readUserLocalUpload(userId, creds.modelReferenceUrl());
            if (refImg != null) {
                refInputs.add(new MultimodalLlmClient.ReferenceImageInput("model_reference.png", refImg.mimeType(), refImg.bytes()));
                usedRefPhoto = true;
            }
        }
        int attachedGarmentCount = 0;
        for (OutfitDto.PlanSlotVo slot : allSlots) {
            String pieceKey = buildPieceKey(slot);
            StorageService.StoredImage gImg = garmentImagesByPiece.get(pieceKey);
            if (gImg != null) {
                String ext = "image/png".equals(gImg.mimeType()) ? "png"
                        : "image/webp".equals(gImg.mimeType()) ? "webp" : "jpg";
                refInputs.add(new MultimodalLlmClient.ReferenceImageInput(
                        "garment_" + pieceKey.replace("#", "_") + "." + ext, gImg.mimeType(), gImg.bytes()));
                attachedGarmentCount++;
            }
        }

        StringBuilder prompt = new StringBuilder();
        if (usedRefPhoto) {
            prompt.append("Reference image 1 is the target person: keep their exact face, hairstyle, skin tone, and natural body proportions consistent. ");
        }
        if (attachedGarmentCount > 0) {
            prompt.append("The garment reference images show the exact clothing pieces to wear — faithfully reproduce each piece's silhouette, neckline, collar, color shade, fabric texture, buttons, pockets, and footwear shape without redesigning them. ");
        }
        boolean hasGeneralLegwear = pieceFeatures.stream()
                .anyMatch(p -> isLegwearItem(p.getSlotKey(), null, p.getName(), p.getZhSummary()));
        boolean hasGeneralBag = pieceFeatures.stream()
                .anyMatch(p -> "bag".equals(p.getSlotKey()));

        prompt.append("Full-body minimalist fashion editorial lookbook photo of a stylish East Asian model (height around ")
                .append(heightCm)
                .append("cm, silhouette tailored for ").append(bodyShape)
                .append(", color harmony for ").append(colorSeason)
                .append(") wearing this exact coordinated outfit: ")
                .append(garmentDescriptions).append(". ")
                .append("Setting: ").append(sceneDesc).append(". ")
                .append("Theme: ").append(plan.getThemeTitle()).append(". ");
        if (hasGeneralLegwear) {
            prompt.append("The model MUST visibly wear the specified stockings/socks on both legs (never bare legs). ");
        }
        if (hasGeneralBag) {
            prompt.append("The model MUST visibly hold or wear the specified handbag/bag. ");
        }
        if (!customPrompt.isBlank()) {
            prompt.append("Additional styling direction: ").append(customPrompt).append(". ");
        }
        prompt.append("Show complete head-to-toe silhouette, natural proportions, crisp fabric textures, ultra-clean commercial photography, no text or watermarks.");

        String overallPaletteZh = (vlmOverallPalette != null && !vlmOverallPalette.isBlank())
                ? vlmOverallPalette
                : buildFallbackOverallPalette(allSlots);
        String bodyProfileZh = heightCm + "cm · " + bodyShape + " · " + colorSeason;

        // 3.5 Plan C Primary Path: Alibaba Bailian Active Multi-Image Virtual Try-On (Base64 direct pass, works on localhost & prod)
        String vtonFallbackReason = null;
        String requestedPreset = req != null && req.getModelPreset() != null ? req.getModelPreset().trim() : "";
        if (creds.vtonActive()) {
            String effectivePublicBase = firstNonBlank(
                    creds.vtonPublicBaseUrl(),
                    configuredPublicBaseUrl,
                    req != null ? req.getClientOrigin() : null
            );
            try {
                String personAssetUrl;
                String userUploadPrefix = "/uploads/user_" + userId + "/";
                if (requestedPreset.startsWith("/alta/models/") || requestedPreset.startsWith(userUploadPrefix)) {
                    personAssetUrl = requestedPreset;
                } else if (wantRef && creds.modelReferenceUrl() != null && !creds.modelReferenceUrl().isBlank()) {
                    personAssetUrl = creds.modelReferenceUrl();
                } else {
                    personAssetUrl = "/alta/models/female-sweet.jpg";
                }

                String personDataUri = storageService.prepareVtonBase64DataUri(userId, personAssetUrl, effectivePublicBase);

                // Select ordered clothing slots up to model capacity (3.0-pro: 2 garments, 2.1/wan2.7: up to 5 garments),
                // prioritizing real user wardrobe items (!missing) over suggested missing items so real bags/accessories aren't bumped.
                List<OutfitDto.PlanSlotVo> baseOrder = new ArrayList<>();
                OutfitDto.PlanSlotVo onePieceSlot = allSlots.stream()
                        .filter(this::isOnePieceGarment)
                        .findFirst()
                        .orElse(null);
                OutfitDto.PlanSlotVo outerwearSlot = findSlotByKey(allSlots, "outerwear");
                OutfitDto.PlanSlotVo topOnlySlot = findSlotByKey(allSlots, "top");
                OutfitDto.PlanSlotVo bottomOnlySlot = findSlotByKey(allSlots, "bottom");
                OutfitDto.PlanSlotVo shoesSlot = findSlotByKey(allSlots, "shoes");
                OutfitDto.PlanSlotVo bagSlot = findSlotByKey(allSlots, "bag");

                String upperPref = req != null && req.getUpperGarmentPreference() != null
                        ? req.getUpperGarmentPreference().trim().toLowerCase(Locale.ROOT)
                        : "auto";

                if (onePieceSlot != null) {
                    baseOrder.add(onePieceSlot);
                    if (outerwearSlot != null && !Objects.equals(buildPieceKey(outerwearSlot), buildPieceKey(onePieceSlot))) {
                        baseOrder.add(outerwearSlot);
                    }
                } else if ("top".equals(upperPref)) {
                    if (topOnlySlot != null) baseOrder.add(topOnlySlot);
                    if (outerwearSlot != null) baseOrder.add(outerwearSlot);
                    if (bottomOnlySlot != null) baseOrder.add(bottomOnlySlot);
                } else {
                    if (outerwearSlot != null) baseOrder.add(outerwearSlot);
                    if (topOnlySlot != null) baseOrder.add(topOnlySlot);
                    if (bottomOnlySlot != null) baseOrder.add(bottomOnlySlot);
                }
                if (shoesSlot != null) baseOrder.add(shoesSlot);
                // Preserve ALL accessory pieces (e.g. hairclip + bowtie + stockings) instead of picking only the first
                for (OutfitDto.PlanSlotVo accSlot : allSlots) {
                    if (accSlot != null && "accessory".equalsIgnoreCase(accSlot.getSlotKey())) {
                        baseOrder.add(accSlot);
                    }
                }
                if (bagSlot != null) baseOrder.add(bagSlot);
                for (OutfitDto.PlanSlotVo extraSlot : allSlots) {
                    if (extraSlot != null && extraSlot.getItem() != null) {
                        String extraKey = buildPieceKey(extraSlot);
                        if (baseOrder.stream().noneMatch(s -> Objects.equals(buildPieceKey(s), extraKey))) {
                            baseOrder.add(extraSlot);
                        }
                    }
                }

                List<OutfitDto.PlanSlotVo> orderedCandidates = new ArrayList<>();
                for (OutfitDto.PlanSlotVo slot : baseOrder) {
                    if (slot != null && !slot.isMissing()) {
                        orderedCandidates.add(slot);
                    }
                }
                for (OutfitDto.PlanSlotVo slot : baseOrder) {
                    if (slot != null && slot.isMissing()) {
                        orderedCandidates.add(slot);
                    }
                }

                int maxGarments = DashScopeVtonClient.maxGarmentsForModel(creds.vtonModel());
                Map<String, OutfitDto.VisualPieceFeatureVo> featureByPiece = new LinkedHashMap<>();
                for (OutfitDto.VisualPieceFeatureVo pf : pieceFeatures) {
                    featureByPiece.putIfAbsent(buildPieceKey(pf), pf);
                }

                List<DashScopeVtonClient.GarmentImageInput> garmentInputs = new ArrayList<>();
                List<QcGarmentSpec> qcSpecs = new ArrayList<>();
                Set<String> appliedPieceKeys = new LinkedHashSet<>();
                Set<String> seenCandidatePieces = new LinkedHashSet<>();
                List<OutfitDto.PlanSlotVo> overflowSlots = new ArrayList<>();
                Set<String> textInjectedPieceKeys = new LinkedHashSet<>();
                boolean hasLegwearInBatch = false;
                boolean hasOuterwearAndTop = outerwearSlot != null && topOnlySlot != null;

                StringBuilder vtonPrompt = new StringBuilder();
                vtonPrompt.append("高定时尚全套虚拟试穿合成。请以[图1]中的人物作为试穿模特，严格保持[图1]模特的面部五官、发型、肤色、头身比例与自然站姿不变，全身从头到脚完整入镜。\n");

                for (OutfitDto.PlanSlotVo candidate : orderedCandidates) {
                    if (candidate == null) continue;
                    String pieceKey = buildPieceKey(candidate);
                    if (!seenCandidatePieces.add(pieceKey)) {
                        continue;
                    }
                    if (garmentInputs.size() >= maxGarments) {
                        overflowSlots.add(candidate);
                        continue;
                    }
                    String assetUrl = resolveSlotAssetUrl(candidate, wardrobeById);
                    String garmentDataUri = assetUrl != null
                            ? storageService.prepareVtonBase64DataUri(userId, assetUrl, effectivePublicBase)
                            : null;
                    if (garmentDataUri == null) {
                        overflowSlots.add(candidate);
                        continue;
                    }
                    appliedPieceKeys.add(pieceKey);
                    int imgIdx = garmentInputs.size() + 2;
                    OutfitDto.VisualPieceFeatureVo pf = featureByPiece.get(pieceKey);
                    String itemName = candidate.getItem() != null ? Objects.toString(candidate.getItem().getName(), candidate.getSlotLabel()) : candidate.getSlotLabel();
                    String subCategory = candidate.getItem() != null ? Objects.toString(candidate.getItem().getSubCategory(), "") : "";
                    String zhDesc = pf != null && pf.getZhSummary() != null ? pf.getZhSummary() : buildFallbackZhSummary(candidate);
                    if (isLegwearItem(candidate.getSlotKey(), subCategory, itemName, zhDesc)) {
                        hasLegwearInBatch = true;
                    }
                    garmentInputs.add(new DashScopeVtonClient.GarmentImageInput(candidate.getSlotLabel(), itemName, garmentDataUri));
                    qcSpecs.add(new QcGarmentSpec(pieceKey, candidate.getSlotKey(), candidate.getSlotLabel(), subCategory, itemName, garmentDataUri));
                    vtonPrompt.append("- [图").append(imgIdx).append("] 为本套搭配的").append(candidate.getSlotLabel())
                            .append("「").append(itemName).append("」（").append(zhDesc).append("）")
                            .append(buildVtonPlacementInstruction(candidate.getSlotKey(), subCategory, itemName, zhDesc, imgIdx, hasOuterwearAndTop))
                            .append("\n");
                }

                if (personDataUri == null || garmentInputs.isEmpty()) {
                    vtonFallbackReason = "当前搭配缺少可送入百炼多图试穿的服装参考图或模特全身照，已自动回退至通用生图通道";
                } else {
                    if (!overflowSlots.isEmpty()) {
                        vtonPrompt.append("【超出参考图上限的文字搭配补充】（因单次多图参考上限为 ").append(maxGarments)
                                .append(" 件，以下单品无独立参考图，请严格依据文字特征自然绘制融入整体造型）：\n");
                        for (OutfitDto.PlanSlotVo overflow : overflowSlots) {
                            String overflowKey = buildPieceKey(overflow);
                            OutfitDto.VisualPieceFeatureVo pf = featureByPiece.get(overflowKey);
                            String itemName = overflow.getItem() != null
                                    ? Objects.toString(overflow.getItem().getName(), overflow.getSlotLabel())
                                    : overflow.getSlotLabel();
                            String subCategory = overflow.getItem() != null ? Objects.toString(overflow.getItem().getSubCategory(), "") : "";
                            String zhDesc = pf != null && pf.getZhSummary() != null ? pf.getZhSummary() : buildFallbackZhSummary(overflow);
                            if (isLegwearItem(overflow.getSlotKey(), subCategory, itemName, zhDesc)) {
                                hasLegwearInBatch = true;
                            }
                            vtonPrompt.append(buildOverflowTextPromptLine(overflow, subCategory, itemName, zhDesc)).append("\n");
                            textInjectedPieceKeys.add(overflowKey);
                        }
                    }
                    if (hasLegwearInBatch) {
                        vtonPrompt.append("特别强制要求：模特双腿必须清晰可见地穿着清单中指定的袜类/丝袜单品，绝对不可生成光腿/裸腿。\n");
                    }
                    vtonPrompt.append("拍摄场景与光影风格：").append(sceneLabelZh).append("（").append(sceneDesc).append("）。\n");
                    if (!customPrompt.isBlank()) {
                        vtonPrompt.append("用户附加微调要求：").append(customPrompt).append("。\n");
                    }
                    vtonPrompt.append("要求成图光影与衣褶物理贴合真实人体，不要擅自改动原单品的颜色、图案与版型，无文字、无拼贴框、无水印。");

                    boolean wantQc = req == null || !Boolean.FALSE.equals(req.getEnableQualityCheck());
                    String activePrompt = vtonPrompt.toString();
                    DashScopeVtonClient.VtonResult vtonRes = dashScopeVtonClient.runMultiImageTryOn(
                            creds.vtonApiKey(),
                            creds.vtonModel(),
                            personDataUri,
                            garmentInputs,
                            activePrompt
                    );

                    QualityEvaluation qcEval = QualityEvaluation.skipped();
                    int retryCount = 0;
                    if (wantQc && creds.visionActive() && creds.visionModel() != null && !creds.visionModel().isBlank()) {
                        qcEval = evaluateTryOnResult(creds, personDataUri, qcSpecs, vtonRes.imageBytes());
                        if (qcEval.executed() && !qcEval.passed()) {
                            String fixHint = (qcEval.correctionHint() != null && !qcEval.correctionHint().isBlank())
                                    ? qcEval.correctionHint()
                                    : String.join("；", qcEval.issues());
                            String cleanFixHint = sanitizeQcCorrectionHint(fixHint, hasLegwearInBatch);
                            String retryPrompt = vtonPrompt + "\n【重要质检修正，请严格避免上一版问题】"
                                    + (cleanFixHint.isBlank() ? fixHint : cleanFixHint);
                            try {
                                DashScopeVtonClient.VtonResult vtonRetry = dashScopeVtonClient.runMultiImageTryOn(
                                        creds.vtonApiKey(),
                                        creds.vtonModel(),
                                        personDataUri,
                                        garmentInputs,
                                        retryPrompt
                                );
                                retryCount = 1;
                                QualityEvaluation qcRetry = evaluateTryOnResult(
                                        creds, personDataUri, qcSpecs, vtonRetry.imageBytes());
                                if (isBetterQualityResult(qcRetry, qcEval)) {
                                    vtonRes = vtonRetry;
                                    activePrompt = retryPrompt;
                                    if (qcRetry.executed()) {
                                        qcEval = qcRetry;
                                    }
                                }
                            } catch (Exception retryEx) {
                                log.warn("VTON QC auto-retry failed ({}), keeping initial result", retryEx.getMessage());
                            }
                        }
                    }

                    StorageService.StoredImage saved = storageService.storeGeneratedImageBytes(
                            userId, vtonRes.imageBytes(), "tryon_vton");
                    plan.setTryOnImageUrl(saved.url());
                    outfitPlanMapper.updateById(plan);

                    Set<String> finalMissingKeys = qcEval.executed()
                            ? new LinkedHashSet<>(qcEval.missingSlotKeys())
                            : Collections.emptySet();
                    List<String> appliedLabels = new ArrayList<>();
                    int appliedCount = 0;
                    for (OutfitDto.VisualPieceFeatureVo pf : pieceFeatures) {
                        String pKey = buildPieceKey(pf);
                        if (appliedPieceKeys.contains(pKey)) {
                            if (finalMissingKeys.contains(pKey) || finalMissingKeys.contains(pf.getSlotKey())) {
                                pf.setVtonApplied(false);
                                pf.setVtonStatus("missing");
                                pf.setVtonStatusNote("VLM 质检检测到本次成图未能呈现该单品，可点击重新生成或调整单品");
                            } else {
                                pf.setVtonApplied(true);
                                pf.setVtonStatus("applied");
                                pf.setVtonStatusNote(null);
                                appliedCount++;
                                appliedLabels.add(pf.getSlotLabel());
                            }
                        } else if (textInjectedPieceKeys.contains(pKey)) {
                            pf.setVtonApplied(false);
                            pf.setVtonStatus("text_reference");
                            pf.setVtonStatusNote("受多图试穿单次 " + maxGarments + " 件参考图上限限制，已转为文字描述融入画面");
                        } else {
                            pf.setVtonApplied(false);
                            pf.setVtonStatus("not_applied");
                            pf.setVtonStatusNote("未参与本次 1:1 参考图融合，仅作搭配参考");
                        }
                    }

                    OutfitDto.TryOnVisualReportVo vtonReport = OutfitDto.TryOnVisualReportVo.builder()
                            .usedRealVlm(usedVlmVisualExtraction)
                            .referencedGarmentCount(garmentInputs.size())
                            .usedGarmentImagesInGen(true)
                            .engineType("dashscope_vton")
                            .vtonFallbackReason(null)
                            .overallPalette(overallPaletteZh)
                            .bodyProfile(bodyProfileZh)
                            .sceneLabel(sceneLabelZh + " · 百炼多图实穿")
                            .pieces(pieceFeatures)
                            .qualityCheckExecuted(qcEval.executed())
                            .qualityCheckPassed(qcEval.executed() ? qcEval.passed() : null)
                            .qualityScore(qcEval.executed() ? qcEval.score() : null)
                            .qualityRetryCount(qcEval.executed() ? retryCount : null)
                            .qualitySummary(qcEval.summary())
                            .qualityIssues(qcEval.issues())
                            .qualityMissingSlots(qcEval.executed() ? qcEval.missingSlotKeys() : Collections.emptyList())
                            .build();

                    String appliedSummary = appliedLabels.isEmpty() ? "核心单品" : String.join("、", appliedLabels);
                    String qcNotice;
                    if (!qcEval.executed()) {
                        qcNotice = "";
                    } else if (qcEval.passed()) {
                        qcNotice = retryCount > 0
                                ? "（已自动质检并重画通过：" + qcEval.score() + "分）"
                                : "（已通过 VLM 质检：" + qcEval.score() + "分）";
                    } else if (!finalMissingKeys.isEmpty()) {
                        qcNotice = "（" + (retryCount > 0 ? "已自动重画复检：" : "VLM 质检提示：")
                                + qcEval.score() + "分，部分单品未能呈现已如实标注）";
                    } else {
                        qcNotice = "（" + (retryCount > 0 ? "已自动重画复检：" : "VLM 质检提示：")
                                + qcEval.score() + "分）";
                    }
                    return OutfitDto.TryOnResultVo.builder()
                            .planId(planId)
                            .previewImageUrl(saved.url())
                            .usedRealImageModel(true)
                            .usedReferencePhoto(true)
                            .modelUsed(vtonRes.modelUsed())
                            .endpointUsed("dashscope/" + vtonRes.modelUsed())
                            .promptUsed(activePrompt)
                            .visualReport(vtonReport)
                            .notice("已通过阿里云百炼多图试穿（" + vtonRes.modelUsed() + "）完成 1:1 融合，实际呈现在身 " + appliedCount + " 件（" + appliedSummary + "）" + qcNotice + "，效果图已永久保存至本地")
                            .build();
                }
            } catch (Exception ex) {
                log.warn("DashScope VTON try-on failed ({}), falling back to general image generation", ex.getMessage());
                String err = Objects.toString(ex.getMessage(), "未知错误");
                if (err.length() > 120) err = err.substring(0, 120) + "...";
                vtonFallbackReason = "百炼 VTON 调用异常（" + err + "），已自动回退至通用生图通道";
            }
        }

        // If VTON fell back and user picked a standard or custom AI model preset, attach that preset to general /images/edits too
        String userPresetPrefix = "/uploads/user_" + userId + "/";
        if (!usedRefPhoto && (requestedPreset.startsWith("/alta/models/") || requestedPreset.startsWith(userPresetPrefix))) {
            StorageService.StoredImage presetImg = storageService.readGarmentImageForAi(userId, requestedPreset);
            if (presetImg != null) {
                refInputs.add(0, new MultimodalLlmClient.ReferenceImageInput("model_reference.jpg", presetImg.mimeType(), presetImg.bytes()));
                usedRefPhoto = true;
            }
        }

        boolean wantQcGeneral = req == null || !Boolean.FALSE.equals(req.getEnableQualityCheck());
        if (creds.imageActive()) {
            try {
                String activePrompt = prompt.toString();
                MultimodalLlmClient.GeneratedImageResult gen = llmClient.generateEditorialTryOn(
                        creds, activePrompt, refInputs, generationMode);

                QualityEvaluation qcEval = QualityEvaluation.skipped();
                int retryCount = 0;
                if (wantQcGeneral && gen.imageBytes() != null && gen.imageBytes().length > 100
                        && creds.visionActive()
                        && creds.visionModel() != null && !creds.visionModel().isBlank()) {
                    String personUri = usedRefPhoto && !refInputs.isEmpty()
                            ? llmClient.toCompactVisionDataUri(refInputs.get(0).filename(), refInputs.get(0).mimeType(), refInputs.get(0).bytes())
                            : null;
                    List<QcGarmentSpec> generalQcSpecs = new ArrayList<>();
                    for (OutfitDto.PlanSlotVo slot : allSlots) {
                        if (slot == null || slot.getItem() == null) continue;
                        String pieceKey = buildPieceKey(slot);
                        StorageService.StoredImage gImg = garmentImagesByPiece.get(pieceKey);
                        String gUri = gImg != null
                                ? llmClient.toCompactVisionDataUri("garment_" + pieceKey.replace("#", "_") + ".jpg", gImg.mimeType(), gImg.bytes())
                                : null;
                        generalQcSpecs.add(new QcGarmentSpec(
                                pieceKey,
                                slot.getSlotKey(),
                                slot.getSlotLabel(),
                                Objects.toString(slot.getItem().getSubCategory(), ""),
                                Objects.toString(slot.getItem().getName(), slot.getSlotLabel()),
                                gUri
                        ));
                    }
                    qcEval = evaluateTryOnResult(creds, personUri, generalQcSpecs, gen.imageBytes());
                    if (qcEval.executed() && !qcEval.passed()) {
                        String fixHint = (qcEval.correctionHint() != null && !qcEval.correctionHint().isBlank())
                                ? qcEval.correctionHint()
                                : String.join("; ", qcEval.issues());
                        String cleanFixHint = sanitizeQcCorrectionHint(fixHint, hasGeneralLegwear);
                        String retryPrompt = activePrompt + " CRITICAL FIX: " + (cleanFixHint.isBlank() ? fixHint : cleanFixHint);
                        try {
                            MultimodalLlmClient.GeneratedImageResult genRetry = llmClient.generateEditorialTryOn(
                                    creds, retryPrompt, refInputs, generationMode);
                            retryCount = 1;
                            if (genRetry.imageBytes() != null && genRetry.imageBytes().length > 100) {
                                QualityEvaluation qcRetry = evaluateTryOnResult(
                                        creds, personUri, generalQcSpecs, genRetry.imageBytes());
                                if (isBetterQualityResult(qcRetry, qcEval)) {
                                    gen = genRetry;
                                    activePrompt = retryPrompt;
                                    if (qcRetry.executed()) qcEval = qcRetry;
                                }
                            } else {
                                gen = genRetry;
                                activePrompt = retryPrompt;
                            }
                        } catch (Exception retryEx) {
                            log.warn("General try-on QC auto-retry failed ({}), keeping initial result", retryEx.getMessage());
                        }
                    }
                }

                String finalUrl;
                if (gen.imageBytes() != null && gen.imageBytes().length > 100) {
                    StorageService.StoredImage saved = storageService.storeGeneratedImageBytes(userId, gen.imageBytes(), "tryon");
                    finalUrl = saved.url();
                } else {
                    finalUrl = gen.remoteUrl();
                }
                plan.setTryOnImageUrl(finalUrl);
                outfitPlanMapper.updateById(plan);

                boolean refApplied = usedRefPhoto && gen.endpointUsed() != null
                        && (gen.endpointUsed().startsWith("/images/edits") || gen.endpointUsed().startsWith("/chat/completions"));
                boolean garmentsAppliedInGen = attachedGarmentCount > 0 && gen.endpointUsed() != null
                        && (gen.endpointUsed().startsWith("/images/edits") || gen.endpointUsed().startsWith("/chat/completions"));

                if (qcEval.executed() && !qcEval.missingSlotKeys().isEmpty()) {
                    Set<String> generalMissing = new LinkedHashSet<>(qcEval.missingSlotKeys());
                    for (OutfitDto.VisualPieceFeatureVo pf : pieceFeatures) {
                        if (generalMissing.contains(buildPieceKey(pf)) || generalMissing.contains(pf.getSlotKey())) {
                            pf.setVtonApplied(false);
                            pf.setVtonStatus("missing");
                            pf.setVtonStatusNote("VLM 质检检测到本次成图未能呈现该单品");
                        }
                    }
                }

                OutfitDto.TryOnVisualReportVo visualReport = OutfitDto.TryOnVisualReportVo.builder()
                        .usedRealVlm(usedVlmVisualExtraction)
                        .referencedGarmentCount(garmentImagesByPiece.size())
                        .usedGarmentImagesInGen(garmentsAppliedInGen)
                        .engineType("general_image")
                        .vtonFallbackReason(vtonFallbackReason)
                        .overallPalette(overallPaletteZh)
                        .bodyProfile(bodyProfileZh)
                        .sceneLabel(sceneLabelZh)
                        .pieces(pieceFeatures)
                        .qualityCheckExecuted(qcEval.executed())
                        .qualityCheckPassed(qcEval.executed() ? qcEval.passed() : null)
                        .qualityScore(qcEval.executed() ? qcEval.score() : null)
                        .qualityRetryCount(qcEval.executed() ? retryCount : null)
                        .qualitySummary(qcEval.summary())
                        .qualityIssues(qcEval.issues())
                        .qualityMissingSlots(qcEval.executed() ? qcEval.missingSlotKeys() : Collections.emptyList())
                        .build();

                String noticeMsg;
                if (garmentsAppliedInGen) {
                    noticeMsg = "已直接携带本套 " + attachedGarmentCount + " 件单品原图与 VLM 视觉特征（"
                            + creds.imageModel() + " · " + gen.endpointUsed() + "）完成高保真上身融合";
                } else if (usedVlmVisualExtraction) {
                    noticeMsg = "已通过 VLM 看图提取 " + garmentImagesByPiece.size() + " 件单品精细版型/面料特征并注入生图（"
                            + creds.imageModel() + " · " + gen.endpointUsed() + "）";
                } else {
                    noticeMsg = "已通过服务端生图接口（" + creds.imageModel() + " · " + gen.endpointUsed() + "）生成上身杂志预览图";
                }
                if (qcEval.executed()) {
                    if (qcEval.passed()) {
                        noticeMsg += retryCount > 0
                                ? "；已完成 VLM 质检并自动重画（" + qcEval.score() + "分）"
                                : "；已通过 VLM 质检（" + qcEval.score() + "分）";
                    } else {
                        noticeMsg += (retryCount > 0 ? "；已自动重画复检（" : "；VLM 质检提示（")
                                + qcEval.score() + "分，部分单品未完整呈现）";
                    }
                }
                if (vtonFallbackReason != null && !vtonFallbackReason.isBlank()) {
                    noticeMsg = vtonFallbackReason + "；" + noticeMsg;
                }

                return OutfitDto.TryOnResultVo.builder()
                        .planId(planId)
                        .previewImageUrl(finalUrl)
                        .usedRealImageModel(true)
                        .usedReferencePhoto(refApplied)
                        .modelUsed(creds.imageModel())
                        .endpointUsed(gen.endpointUsed())
                        .promptUsed(activePrompt)
                        .visualReport(visualReport)
                        .notice(noticeMsg)
                        .build();
            } catch (Exception e) {
                log.warn("Real image model try-on failed ({}), degrading to curated editorial preview", e.getMessage());
                String fallbackUrl = pickCuratedEditorialFallback(planVo);
                plan.setTryOnImageUrl(fallbackUrl);
                outfitPlanMapper.updateById(plan);
                String errMsg = Objects.toString(e.getMessage(), "");
                String hint = errMsg.contains("HTTP 524") || errMsg.contains("HTTP 504")
                        ? "上游反代/CDN 等待超时（" + errMsg + "）：生图实际耗时约 25s，超过了域名网关/CDN 的 15s 超时限制；建议在 Base URL 改用直连地址或调大反代超时时间。"
                        : "上游生图接口返回异常（" + errMsg + "），已平滑降级为匹配该色系的杂志上身示意样片";
                if (vtonFallbackReason != null && !vtonFallbackReason.isBlank()) {
                    hint = vtonFallbackReason + "；" + hint;
                }
                OutfitDto.TryOnVisualReportVo fallbackReport = OutfitDto.TryOnVisualReportVo.builder()
                        .usedRealVlm(usedVlmVisualExtraction)
                        .referencedGarmentCount(garmentImagesByPiece.size())
                        .usedGarmentImagesInGen(false)
                        .engineType("editorial_fallback")
                        .vtonFallbackReason(vtonFallbackReason)
                        .overallPalette(overallPaletteZh)
                        .bodyProfile(bodyProfileZh)
                        .sceneLabel(sceneLabelZh)
                        .pieces(pieceFeatures)
                        .build();
                return OutfitDto.TryOnResultVo.builder()
                        .planId(planId)
                        .previewImageUrl(fallbackUrl)
                        .usedRealImageModel(false)
                        .usedReferencePhoto(false)
                        .modelUsed(creds.imageModel())
                        .endpointUsed("editorial_fallback")
                        .promptUsed(prompt.toString())
                        .visualReport(fallbackReport)
                        .notice(hint)
                        .build();
            }
        }

        // Graceful fallback when no API key is configured
        String fallbackUrl = pickCuratedEditorialFallback(planVo);
        plan.setTryOnImageUrl(fallbackUrl);
        outfitPlanMapper.updateById(plan);
        OutfitDto.TryOnVisualReportVo offlineReport = OutfitDto.TryOnVisualReportVo.builder()
                .usedRealVlm(false)
                .referencedGarmentCount(garmentImagesByPiece.size())
                .usedGarmentImagesInGen(false)
                .engineType("editorial_fallback")
                .vtonFallbackReason(vtonFallbackReason)
                .overallPalette(overallPaletteZh)
                .bodyProfile(bodyProfileZh)
                .sceneLabel(sceneLabelZh)
                .pieces(pieceFeatures)
                .build();
        String offlineNotice = creds.active()
                ? "当前主站端点不支持通用生图接口或未单独配置生图通道，已展示匹配该色系的杂志示意样片；前往「我的 → 偏好与设置」填写独立通用生图通道（中转站 Base URL & Key）或开启阿里云百炼 VTON 即可真机生图"
                : "尚未配置支持生图的中转站 API Key，当前展示匹配本套色系与风格的杂志示意样片；前往「我的 → 偏好与设置」填好 Key 即可实时激活 VLM 视觉反推与真机生图";
        if (vtonFallbackReason != null && !vtonFallbackReason.isBlank()) {
            offlineNotice = vtonFallbackReason + "；" + offlineNotice;
        }
        return OutfitDto.TryOnResultVo.builder()
                .planId(planId)
                .previewImageUrl(fallbackUrl)
                .usedRealImageModel(false)
                .usedReferencePhoto(false)
                .modelUsed(creds.imageModel())
                .endpointUsed("editorial_fallback")
                .promptUsed(prompt.toString())
                .visualReport(offlineReport)
                .notice(offlineNotice)
                .build();
    }

    private String buildPieceKey(OutfitDto.PlanSlotVo slot) {
        if (slot == null) return "";
        String slotKey = Objects.toString(slot.getSlotKey(), "item").trim();
        Long itemId = slot.getItem() != null ? slot.getItem().getId() : null;
        return (itemId != null && itemId > 0) ? (slotKey + "#" + itemId) : slotKey;
    }

    private String buildPieceKey(OutfitDto.VisualPieceFeatureVo pf) {
        if (pf == null) return "";
        String slotKey = Objects.toString(pf.getSlotKey(), "item").trim();
        Long itemId = pf.getItemId();
        return (itemId != null && itemId > 0) ? (slotKey + "#" + itemId) : slotKey;
    }

    private String resolveColorFamily(String text) {
        if (text == null || text.isBlank()) return "";
        String t = text.toLowerCase(Locale.ROOT);
        if (t.matches(".*(酒红|玫红|正红|绯红|大红|红色|赤红|crimson|burgundy|\\bred\\b|红).*") && !t.contains("网红")) return "red";
        if (t.matches(".*(粉色|柔粉|藕粉|裸粉|芭比粉|粉红|淡粉|pink|rose).*")) return "pink";
        if (t.matches(".*(薄荷绿|墨绿|军绿|橄榄绿|绿色|青绿|emerald|mint|olive|\\bgreen\\b|绿).*")) return "green";
        if (t.matches(".*(深蓝|宝蓝|藏青|靛蓝|天蓝|牛仔蓝|蓝色|navy|cobalt|\\bblue\\b|蓝).*")) return "blue";
        if (t.matches(".*(香芋紫|紫色|紫罗兰|purple|violet|lavender|紫).*")) return "purple";
        if (t.matches(".*(鹅黄|柠檬黄|姜黄|黄色|amber|\\byellow\\b|金黄).*")) return "yellow";
        if (t.matches(".*(焦糖|卡其|深棕|浅棕|咖啡|驼色|棕色|brown|camel|khaki|coffee).*")) return "brown";
        if (t.matches(".*(炭黑|纯黑|黑色|漆黑|black|charcoal).*")) return "black";
        if (t.matches(".*(纯白|米白|乳白|象牙白|白色|white|ivory).*")) return "white";
        return "";
    }

    private boolean hasVisualMetadataConflict(OutfitDto.PlanSlotVo slot, String zhSummary) {
        if (slot == null || slot.getItem() == null || zhSummary == null || zhSummary.isBlank()) {
            return false;
        }
        WardrobeDto.ItemVo item = slot.getItem();
        String slotKey = Objects.toString(slot.getSlotKey(), "").toLowerCase(Locale.ROOT);
        String metaText = (Objects.toString(item.getSubCategory(), "") + " " + Objects.toString(item.getName(), "")).toLowerCase(Locale.ROOT);
        String sum = zhSummary.toLowerCase(Locale.ROOT);

        // 1. Guard sub-category integrity (especially among multiple accessories)
        if ("accessory".equals(slotKey)) {
            boolean metaHeadwear = metaText.matches(".*(发饰|发夹|发卡|发箍|兔耳|头饰|贝雷|鸭舌|渔夫|帽).*");
            boolean metaEarring = metaText.matches(".*(耳环|耳饰|耳钉|耳夹).*");
            boolean metaNeckwear = metaText.matches(".*(领结|领带|项链|项圈|choker|围巾|丝巾|披肩).*");
            boolean metaLegwear = isLegwearItem(slotKey, item.getSubCategory(), item.getName(), "");
            boolean metaWrist = metaText.matches(".*(袖口|袖饰|手链|手镯|腕表|手套).*");

            boolean sumLegwear = LEGWEAR_PATTERN.matcher(sum).matches();
            boolean sumHeadwear = sum.matches(".*(发饰|发夹|发卡|发箍|兔耳|头饰|帽).*");
            boolean sumNeckwear = sum.matches(".*(领结|领带|项链|项圈|围巾|丝巾).*");
            boolean sumEarring = sum.matches(".*(耳环|耳饰|耳钉|耳夹).*");

            if (metaHeadwear && (sumLegwear || sumNeckwear || sumEarring || sum.contains("高跟鞋") || sum.contains("短裙"))) return true;
            if (metaEarring && (sumLegwear || sumNeckwear || sumHeadwear)) return true;
            if (metaNeckwear && (sumLegwear || sumHeadwear || sumEarring)) return true;
            if (metaLegwear && (sumHeadwear || sumNeckwear || sumEarring || sum.contains("高跟鞋"))) return true;
            if (metaWrist && (sumLegwear || sumNeckwear || sumHeadwear)) return true;
        } else if ("shoes".equals(slotKey) && (sum.contains("丝袜") || sum.contains("连裤袜") || sum.contains("上衣"))) {
            return true;
        } else if ("top".equals(slotKey) && (sum.contains("丝袜") || sum.contains("连裤袜") || sum.contains("高跟鞋"))) {
            return true;
        }

        // 2. Guard main hue truth (e.g. item is "红色高跟鞋" while VLM writes "黑色高跟鞋")
        String declaredColorFamily = resolveColorFamily(Objects.toString(item.getColor(), "") + " " + Objects.toString(item.getName(), ""));
        String summaryColorFamily = resolveColorFamily(zhSummary);
        if (!declaredColorFamily.isEmpty() && !summaryColorFamily.isEmpty() && !declaredColorFamily.equals(summaryColorFamily)) {
            return true;
        }
        return false;
    }

    private String sanitizeQcCorrectionHint(String fixHint, boolean hasLegwearInBatch) {
        if (fixHint == null || fixHint.isBlank()) return "";
        String[] clauses = fixHint.split("[；;。\n]+");
        List<String> kept = new ArrayList<>();
        for (String c : clauses) {
            String trimmed = c.trim();
            if (trimmed.isEmpty()) continue;
            if (hasLegwearInBatch && trimmed.matches(".*(移除|去掉|去除|删除|取消|不要穿|不穿).*(丝袜|黑丝|白丝|渔网|过膝袜|连裤袜|长筒袜).*")) {
                continue;
            }
            kept.add(trimmed);
        }
        return String.join("；", kept);
    }

    private record QcGarmentSpec(
            String pieceKey,
            String slotKey,
            String slotLabel,
            String subCategory,
            String name,
            String imageDataUri
    ) {}

    private record QualityEvaluation(
            boolean executed,
            boolean passed,
            int score,
            String summary,
            List<String> issues,
            List<String> missingSlotKeys,
            String correctionHint
    ) {
        static QualityEvaluation skipped() {
            return new QualityEvaluation(false, true, 0, null, Collections.emptyList(), Collections.emptyList(), "");
        }
    }

    private boolean isBetterQualityResult(QualityEvaluation candidate, QualityEvaluation baseline) {
        if (candidate == null || !candidate.executed()) {
            return true;
        }
        if (baseline == null || !baseline.executed()) {
            return true;
        }
        if (candidate.passed() != baseline.passed()) {
            return candidate.passed();
        }
        int candMissing = candidate.missingSlotKeys() != null ? candidate.missingSlotKeys().size() : 0;
        int baseMissing = baseline.missingSlotKeys() != null ? baseline.missingSlotKeys().size() : 0;
        if (candMissing != baseMissing) {
            return candMissing < baseMissing;
        }
        return candidate.score() >= baseline.score();
    }

    private QualityEvaluation evaluateTryOnResult(AiConfigService.ResolvedAiCredentials creds,
                                                  String personDataUri,
                                                  List<QcGarmentSpec> checkedGarments,
                                                  byte[] generatedBytes) {
        if (creds == null || !creds.visionActive()
                || creds.visionModel() == null || creds.visionModel().isBlank()
                || generatedBytes == null || generatedBytes.length < 64) {
            return QualityEvaluation.skipped();
        }
        try {
            String generatedUri = llmClient.toCompactVisionDataUri("tryon_generated.jpg", "image/jpeg", generatedBytes);
            if (generatedUri == null || generatedUri.isBlank()) {
                return QualityEvaluation.skipped();
            }
            List<String> uris = new ArrayList<>();
            StringBuilder checklist = new StringBuilder();
            int imgNum = 1;
            if (personDataUri != null && !personDataUri.isBlank()) {
                uris.add(personDataUri);
                checklist.append("- [图").append(imgNum++).append("] 为原模特参考图\n");
            }
            List<String> garmentSpecsText = new ArrayList<>();
            if (checkedGarments != null) {
                for (int i = 0; i < checkedGarments.size(); i++) {
                    QcGarmentSpec spec = checkedGarments.get(i);
                    if (spec == null) continue;
                    String subPart = (spec.subCategory() != null && !spec.subCategory().isBlank())
                            ? "/" + spec.subCategory().trim() : "";
                    String label = spec.slotLabel() + subPart + "「" + spec.name() + "」（pieceKey=" + spec.pieceKey() + ", slotKey=" + spec.slotKey() + "）";
                    garmentSpecsText.add(label);
                    if (spec.imageDataUri() != null && !spec.imageDataUri().isBlank() && uris.size() < 6) {
                        uris.add(spec.imageDataUri());
                        checklist.append("- [图").append(imgNum++).append("] 为真实衣物参考图：").append(label).append("\n");
                    }
                }
            }
            if (uris.isEmpty()) {
                return QualityEvaluation.skipped();
            }
            uris.add(generatedUri);
            checklist.append("- [图").append(imgNum).append("] 为 AI 生成待验收的试穿成图\n");
            if (!garmentSpecsText.isEmpty()) {
                checklist.append("本套应当穿在身上的核心单品列表：").append(String.join("、", garmentSpecsText)).append("。");
            }

            JsonNode res = llmClient.verifyTryOnQuality(creds, checklist.toString(), uris);
            if (res == null || res.isMissingNode() || res.isNull()) {
                return QualityEvaluation.skipped();
            }
            int score = Math.max(0, Math.min(100, res.path("score").asInt(85)));
            boolean rawPassed = res.path("passed").asBoolean(score >= 72);
            List<String> issues = readStringArray(res.path("issues"), 5);
            String summary = res.path("summary").asText("").trim();
            List<String> missingSlotKeys = resolveMissingSlotKeys(res.path("missingSlots"), issues, summary, checkedGarments);
            boolean passed = rawPassed && score >= 72 && missingSlotKeys.isEmpty();
            if (summary.isBlank()) {
                summary = passed ? "人物一致性与单品还原度良好" : "成图与原单品存在偏差或遗漏";
            }
            String correctionHint = res.path("correctionHint").asText("").trim();
            if (!missingSlotKeys.isEmpty()) {
                String missingDirective = buildMissingItemFixDirective(missingSlotKeys, checkedGarments);
                if (!missingDirective.isBlank()) {
                    correctionHint = correctionHint.isBlank()
                            ? missingDirective
                            : missingDirective + "；" + correctionHint;
                }
            }
            return new QualityEvaluation(true, passed, score, summary, issues, missingSlotKeys, correctionHint);
        } catch (Exception e) {
            log.warn("VLM try-on quality check skipped due to error: {}", e.getMessage());
            return QualityEvaluation.skipped();
        }
    }

    private static final Pattern LEGWEAR_PATTERN = Pattern.compile(
            ".*(丝袜|连裤袜|打底袜|打底裤袜|过膝袜|吊带袜|渔网袜|渔网丝袜|长筒袜|大腿袜|堆堆袜|中筒袜|小腿袜|袜套|长袜|短袜|袜子|黑丝(?!绒)|白丝(?!绒)|肉丝(?!绒)|stocking|tights|pantyhose|garter|socks).*",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern OMISSION_CLAUSE_PATTERN = Pattern.compile(
            ".*(缺失|未见|未呈现|未穿|没穿|漏画|遗漏|缺少|未佩戴|未背|未提|未携带|光腿|裸腿|腿部裸露|腿部落裸|未出现).*"
    );

    private boolean isLegwearItem(String itemName, String zhDesc) {
        return isLegwearItem(null, null, itemName, zhDesc);
    }

    private boolean isLegwearItem(String slotKey, String subCategory, String itemName, String zhDesc) {
        String key = Objects.toString(slotKey, "").trim().toLowerCase(Locale.ROOT);
        if ("top".equals(key) || "outerwear".equals(key) || "dress".equals(key)
                || "shoes".equals(key) || "bag".equals(key)) {
            return false;
        }
        String meta = (Objects.toString(subCategory, "") + " " + Objects.toString(itemName, "")).trim();
        if (!meta.isEmpty()) {
            if (LEGWEAR_PATTERN.matcher(meta).matches()) {
                return true;
            }
            if (meta.toLowerCase(Locale.ROOT).matches(".*(发饰|发夹|发卡|发箍|兔耳|头饰|耳环|耳饰|耳钉|领结|领带|项链|围巾|丝巾|袖口|袖饰|手链|手镯|手套|腰带|墨镜|眼镜|帽).*")) {
                return false;
            }
        }
        String desc = Objects.toString(zhDesc, "").trim();
        return !desc.isEmpty() && LEGWEAR_PATTERN.matcher(desc).matches();
    }

    private String buildVtonPlacementInstruction(String slotKey,
                                                 String subCategory,
                                                 String itemName,
                                                 String zhDesc,
                                                 int imgIdx,
                                                 boolean hasOuterwearAndTop) {
        String key = Objects.toString(slotKey, "").toLowerCase(Locale.ROOT);
        if (isLegwearItem(slotKey, subCategory, itemName, zhDesc)) {
            return "：请严格 1:1 还原[图" + imgIdx + "]的色彩深浅、半透质感、蕾丝/蝴蝶结/吊带/纹理细节，【必须完整穿着在[图1]模特的双腿上】（从大腿/膝上到小腿与脚踝清晰可见），严禁双腿裸露或光腿出镜。";
        }
        if ("bag".equals(key)) {
            return "：请严格 1:1 还原[图" + imgIdx + "]的包型轮廓、色彩材质、五金/蝴蝶结/链条等细节，【必须由[图1]模特自然手提或单肩/斜挎携带在身侧前景清晰可见】，不可省略包袋。";
        }
        if ("shoes".equals(key)) {
            return "：请严格 1:1 还原[图" + imgIdx + "]的鞋型轮廓、鞋跟高度、颜色材质与扣带/装饰细节，真实自然地穿在[图1]模特双脚上，确保全身从头到脚完整入镜不裁切鞋履。";
        }
        if ("accessory".equals(key)) {
            String authLower = (Objects.toString(subCategory, "") + " " + Objects.toString(itemName, "")).toLowerCase(Locale.ROOT).trim();
            String searchLower = !authLower.isEmpty() ? authLower : Objects.toString(zhDesc, "").toLowerCase(Locale.ROOT);
            if (searchLower.matches(".*(发饰|发夹|发卡|发箍|兔耳|头饰|蝴蝶结发|帽|贝雷|鸭舌|渔夫).*")) {
                return "：请严格 1:1 还原[图" + imgIdx + "]的头饰/帽型细节，自然佩戴在[图1]模特头部/发侧对应位置且清晰可见，不可戴在颈部。";
            }
            if (searchLower.matches(".*(耳环|耳饰|耳钉|耳夹).*")) {
                return "：请严格 1:1 还原[图" + imgIdx + "]的耳饰造型与材质细节，清晰佩戴在[图1]模特双耳部位。";
            }
            if (searchLower.matches(".*(围巾|丝巾|披肩|领带|领结|项圈|choker|项链).*")) {
                return "：请严格 1:1 还原[图" + imgIdx + "]的配饰质感与色彩，自然佩戴在[图1]模特颈肩领口部位且清晰可见。";
            }
            if (searchLower.matches(".*(袖口|袖饰|手链|手镯|腕表|手套).*")) {
                return "：请严格 1:1 还原[图" + imgIdx + "]的腕饰/袖饰细节，自然佩戴在[图1]模特手腕与前臂位置且清晰可见。";
            }
            if (searchLower.matches(".*(墨镜|太阳镜|眼镜).*")) {
                return "：请严格 1:1 还原[图" + imgIdx + "]的镜框细节，自然佩戴在[图1]模特面部眼部。";
            }
            if (searchLower.matches(".*(腰带|皮带|腰链).*")) {
                return "：请严格 1:1 还原[图" + imgIdx + "]的腰带扣头与质感，系在[图1]模特腰部对应位置。";
            }
            return "：请严格 1:1 还原[图" + imgIdx + "]的外观细节，真实自然地佩戴在[图1]模特对应身体部位且清晰可见，不可遗漏。";
        }
        if ("outerwear".equals(key) && hasOuterwearAndTop) {
            return "：作为最外层穿在[图1]模特上身，自然敞开或轻搭以露出内搭上衣，请严格 1:1 还原[图" + imgIdx + "]的针织纹理/剪裁轮廓、领型、袖口与色彩深浅。";
        }
        if ("top".equals(key)) {
            return "：作为上身/内搭穿着，请严格 1:1 还原[图" + imgIdx + "]的领口形态（保持原本领型，不要擅自添加多余蝴蝶结）、袖型、色调与面料质感。";
        }
        return "：请严格 1:1 还原[图" + imgIdx + "]的剪裁轮廓、裙摆/裤长、口袋与褶皱细节、色彩深浅与面料质感，真实自然地穿在[图1]模特对应部位上，不可简化关键细节。";
    }

    private String buildOverflowTextPromptLine(OutfitDto.PlanSlotVo slot, String subCategory, String itemName, String zhDesc) {
        String key = Objects.toString(slot.getSlotKey(), "").toLowerCase(Locale.ROOT);
        String label = Objects.toString(slot.getSlotLabel(), "单品");
        if ("bag".equals(key)) {
            return "- 补充" + label + "「" + itemName + "」（" + zhDesc + "）：请由[图1]模特在身侧自然手提或单肩/斜挎该样式的包袋，清晰入镜。";
        }
        if (isLegwearItem(key, subCategory, itemName, zhDesc)) {
            return "- 补充" + label + "「" + itemName + "」（" + zhDesc + "）：模特双腿必须完整穿着该样式的丝袜/长袜，严禁光腿出镜。";
        }
        if ("outerwear".equals(key)) {
            return "- 补充" + label + "「" + itemName + "」（" + zhDesc + "）：请为模特外搭一件" + itemName + "，自然敞开层次穿在内搭之外，不遮挡核心下装与鞋履。";
        }
        if ("shoes".equals(key)) {
            return "- 补充" + label + "「" + itemName + "」（" + zhDesc + "）：模特双脚穿着与之一致的鞋款。";
        }
        return "- 补充" + label + "「" + itemName + "」（" + zhDesc + "）：请将该单品自然搭配在模特对应身体部位上。";
    }

    private List<String> resolveMissingSlotKeys(JsonNode missingSlotsNode,
                                                List<String> issues,
                                                String summary,
                                                List<QcGarmentSpec> checkedGarments) {
        if (checkedGarments == null || checkedGarments.isEmpty()) {
            return Collections.emptyList();
        }
        Map<String, Integer> slotCounts = new HashMap<>();
        for (QcGarmentSpec spec : checkedGarments) {
            if (spec != null && spec.slotKey() != null) {
                slotCounts.merge(spec.slotKey(), 1, Integer::sum);
            }
        }
        Set<String> resolved = new LinkedHashSet<>();
        for (String raw : readStringArray(missingSlotsNode, 8)) {
            String normalized = normalizeQcSlotKey(raw, checkedGarments, slotCounts);
            if (normalized != null) {
                resolved.add(normalized);
            }
        }
        List<String> textSources = new ArrayList<>();
        if (issues != null) {
            textSources.addAll(issues);
        }
        if (summary != null && !summary.isBlank()) {
            textSources.add(summary);
        }
        for (String text : textSources) {
            if (text == null || text.isBlank()) continue;
            for (String clause : text.split("[,，。；;]+")) {
                String cleanClause = clause.trim();
                if (cleanClause.isEmpty() || !OMISSION_CLAUSE_PATTERN.matcher(cleanClause).matches()) {
                    continue;
                }
                String inferred = inferMissingSlotFromText(cleanClause, checkedGarments, slotCounts);
                if (inferred != null) {
                    resolved.add(inferred);
                }
            }
        }
        return new ArrayList<>(resolved);
    }

    private String toExternalQcKey(QcGarmentSpec spec, Map<String, Integer> slotCounts) {
        if (spec == null) return null;
        if (slotCounts != null && slotCounts.getOrDefault(spec.slotKey(), 0) <= 1) {
            return spec.slotKey();
        }
        return spec.pieceKey() != null ? spec.pieceKey() : spec.slotKey();
    }

    private String normalizeQcSlotKey(String raw, List<QcGarmentSpec> checkedGarments, Map<String, Integer> slotCounts) {
        if (raw == null || raw.isBlank() || checkedGarments == null) return null;
        String clean = raw.trim().toLowerCase(Locale.ROOT);
        for (QcGarmentSpec spec : checkedGarments) {
            if (spec == null) continue;
            if (spec.pieceKey() != null && spec.pieceKey().equalsIgnoreCase(clean)) {
                return toExternalQcKey(spec, slotCounts);
            }
        }
        for (QcGarmentSpec spec : checkedGarments) {
            if (spec == null || spec.slotKey() == null) continue;
            if (spec.slotKey().equalsIgnoreCase(clean) || spec.slotLabel().equalsIgnoreCase(clean)) {
                return toExternalQcKey(spec, slotCounts);
            }
        }
        return inferMissingSlotFromText(raw, checkedGarments, slotCounts);
    }

    private String inferMissingSlotFromText(String text, List<QcGarmentSpec> checkedGarments, Map<String, Integer> slotCounts) {
        if (text == null || text.isBlank() || checkedGarments == null) return null;
        String lower = text.trim().toLowerCase(Locale.ROOT);
        for (QcGarmentSpec spec : checkedGarments) {
            if (spec != null && spec.name() != null && !spec.name().isBlank()
                    && lower.contains(spec.name().toLowerCase(Locale.ROOT))) {
                return toExternalQcKey(spec, slotCounts);
            }
        }
        if (lower.matches(".*(光腿|裸腿|腿部裸露|腿部落裸).*") || LEGWEAR_PATTERN.matcher(lower).matches()) {
            for (QcGarmentSpec spec : checkedGarments) {
                if (spec != null && isLegwearItem(spec.slotKey(), spec.subCategory(), spec.name(), "")) {
                    return toExternalQcKey(spec, slotCounts);
                }
            }
        }
        if (lower.matches(".*(发饰|发夹|兔耳|发箍|头饰|帽子).*")) {
            for (QcGarmentSpec spec : checkedGarments) {
                if (spec != null && "accessory".equalsIgnoreCase(spec.slotKey())
                        && (Objects.toString(spec.subCategory(), "") + Objects.toString(spec.name(), "")).matches(".*(发饰|发夹|兔耳|发箍|头饰|帽).*")) {
                    return toExternalQcKey(spec, slotCounts);
                }
            }
        }
        if (lower.matches(".*(领结|领带|项链).*")) {
            for (QcGarmentSpec spec : checkedGarments) {
                if (spec != null && "accessory".equalsIgnoreCase(spec.slotKey())
                        && (Objects.toString(spec.subCategory(), "") + Objects.toString(spec.name(), "")).matches(".*(领结|领带|项链|颈).*")) {
                    return toExternalQcKey(spec, slotCounts);
                }
            }
        }
        if (lower.matches(".*(包袋|手提包|单肩包|斜挎包|腋下包|托特包|背包|爱心包|马鞍包|水桶包|链条包|拎包|小包|包包|未背|未提).*")) {
            for (QcGarmentSpec spec : checkedGarments) {
                if (spec != null && "bag".equalsIgnoreCase(spec.slotKey())) {
                    return toExternalQcKey(spec, slotCounts);
                }
            }
        }
        if (lower.matches(".*(外套|开衫|大衣|风衣|西装).*")) {
            for (QcGarmentSpec spec : checkedGarments) {
                if (spec != null && "outerwear".equalsIgnoreCase(spec.slotKey())) {
                    return toExternalQcKey(spec, slotCounts);
                }
            }
        }
        if (lower.matches(".*(上衣|衬衫|毛衣|针织衫|t恤|内搭).*")) {
            for (QcGarmentSpec spec : checkedGarments) {
                if (spec != null && "top".equalsIgnoreCase(spec.slotKey())) {
                    return toExternalQcKey(spec, slotCounts);
                }
            }
        }
        if (lower.contains("连衣裙") || lower.contains("长裙") || lower.contains("吊带裙")) {
            for (QcGarmentSpec spec : checkedGarments) {
                if (spec != null && "dress".equalsIgnoreCase(spec.slotKey())) {
                    return toExternalQcKey(spec, slotCounts);
                }
            }
        }
        if (lower.matches(".*(下装|半身裙|短裙|百褶裙|长裤|牛仔裤|裤子).*")) {
            for (QcGarmentSpec spec : checkedGarments) {
                if (spec != null && "bottom".equalsIgnoreCase(spec.slotKey())) {
                    return toExternalQcKey(spec, slotCounts);
                }
            }
        }
        if (lower.matches(".*(鞋履|高跟鞋|单鞋|长靴|短靴|乐福鞋|运动鞋|靴子|鞋子).*")) {
            for (QcGarmentSpec spec : checkedGarments) {
                if (spec != null && "shoes".equalsIgnoreCase(spec.slotKey())) {
                    return toExternalQcKey(spec, slotCounts);
                }
            }
        }
        for (QcGarmentSpec spec : checkedGarments) {
            if (spec == null) continue;
            if (spec.slotLabel() != null && !spec.slotLabel().isBlank() && lower.contains(spec.slotLabel().toLowerCase(Locale.ROOT))) {
                return toExternalQcKey(spec, slotCounts);
            }
        }
        return null;
    }

    private String buildMissingItemFixDirective(List<String> missingSlotKeys, List<QcGarmentSpec> checkedGarments) {
        if (missingSlotKeys == null || missingSlotKeys.isEmpty() || checkedGarments == null) {
            return "";
        }
        List<String> parts = new ArrayList<>();
        for (String missingKey : missingSlotKeys) {
            for (QcGarmentSpec spec : checkedGarments) {
                if (spec == null) continue;
                boolean matched = Objects.equals(spec.pieceKey(), missingKey) || Objects.equals(spec.slotKey(), missingKey);
                if (matched) {
                    if (isLegwearItem(spec.slotKey(), spec.subCategory(), spec.name(), "")) {
                        parts.add("上一版双腿裸露遗漏了" + spec.slotLabel() + "「" + spec.name() + "」，本次必须在[图1]模特双腿上完整穿着该「" + spec.name() + "」，严禁光腿/裸腿出镜");
                    } else if ("bag".equalsIgnoreCase(spec.slotKey())) {
                        parts.add("上一版遗漏了「" + spec.name() + "」，本次必须让[图1]模特手提或斜挎该包袋清晰入镜");
                    } else {
                        parts.add("上一版遗漏了" + spec.slotLabel() + "「" + spec.name() + "」，本次必须完整穿戴呈现");
                    }
                    break;
                }
            }
        }
        return String.join("；", parts);
    }

    private List<WardrobeItem> selectDiverseContactSheetItems(List<ScoredItem> scored,
                                                              WardrobeItem anchor,
                                                              int temp,
                                                              int maxCount) {
        return selectDiverseContactSheetItems(scored, anchor, temp, null, maxCount);
    }

    private List<WardrobeItem> selectDiverseContactSheetItems(List<ScoredItem> scored,
                                                              WardrobeItem anchor,
                                                              int temp,
                                                              String userQuery,
                                                              int maxCount) {
        return selectDiverseContactSheetItems(scored, anchor, temp, userQuery, Collections.emptySet(), maxCount);
    }

    private List<WardrobeItem> selectDiverseContactSheetItems(List<ScoredItem> scored,
                                                              WardrobeItem anchor,
                                                              int temp,
                                                              String userQuery,
                                                              Set<Long> excludeSet,
                                                              int maxCount) {
        List<WardrobeItem> selected = new ArrayList<>();
        Set<Long> seenIds = new LinkedHashSet<>();
        Set<Long> safeExclude = excludeSet != null ? excludeSet : Collections.emptySet();
        if (anchor != null && anchor.getId() != null && seenIds.add(anchor.getId())) {
            selected.add(anchor);
        }

        // Reserve up to 3 tiles for newly added items (<= 14 days) across distinct categories so new uploads always appear in VLM Contact Sheet
        LocalDateTime recentCutoff = LocalDateTime.now().minusDays(14);
        Set<String> newCats = new LinkedHashSet<>();
        int addedNew = 0;
        for (ScoredItem si : scored) {
            if (selected.size() >= maxCount || addedNew >= 3) break;
            WardrobeItem w = si.item;
            if (w.getId() == null || seenIds.contains(w.getId()) || safeExclude.contains(w.getId())) continue;
            if (si.score >= 0.40 && w.getCreatedAt() != null && w.getCreatedAt().isAfter(recentCutoff)) {
                String effCat = isOnePieceEntity(w) ? "dress" : Objects.toString(w.getCategory(), "top");
                if (newCats.add(effCat)) {
                    selected.add(w);
                    seenIds.add(w.getId());
                    addedNew++;
                }
            }
        }

        boolean wantsAcc = userQuery != null && userQuery.matches(".*(丝袜|黑丝|渔网|过膝袜|堆堆袜|配饰|项链|耳环|耳饰|墨镜|帽|围巾).*");
        Map<String, Integer> quotas = new LinkedHashMap<>();
        quotas.put("top", 2);
        quotas.put("dress", 2);
        quotas.put("bottom", 2);
        quotas.put("shoes", 2);
        quotas.put("outerwear", 1);
        quotas.put("bag", 1);
        quotas.put("accessory", wantsAcc ? 2 : 1);

        for (Map.Entry<String, Integer> entry : quotas.entrySet()) {
            String cat = entry.getKey();
            int need = entry.getValue();
            int have = (int) selected.stream()
                    .filter(w -> cat.equalsIgnoreCase(isOnePieceEntity(w) ? "dress" : w.getCategory()))
                    .count();
            for (ScoredItem si : scored) {
                if (selected.size() >= maxCount || have >= need) break;
                WardrobeItem w = si.item;
                if (w.getId() == null || seenIds.contains(w.getId()) || safeExclude.contains(w.getId())) continue;
                String effCat = isOnePieceEntity(w) ? "dress" : w.getCategory();
                if (cat.equalsIgnoreCase(effCat)) {
                    selected.add(w);
                    seenIds.add(w.getId());
                    have++;
                }
            }
        }
        // Backfill non-excluded items first, then remaining items
        for (ScoredItem si : scored) {
            if (selected.size() >= maxCount) break;
            WardrobeItem w = si.item;
            if (w.getId() != null && !safeExclude.contains(w.getId()) && seenIds.add(w.getId())) {
                selected.add(w);
            }
        }
        for (ScoredItem si : scored) {
            if (selected.size() >= maxCount) break;
            WardrobeItem w = si.item;
            if (w.getId() != null && seenIds.add(w.getId())) {
                selected.add(w);
            }
        }
        return selected;
    }

    private String sanitizeSafeInspirationUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) return null;
        String trimmed = rawUrl.trim();
        if (trimmed.contains("..") || trimmed.contains("\\")) return null;
        if (trimmed.startsWith("/uploads/") || trimmed.startsWith("/community/") || trimmed.startsWith("/alta/")) {
            return trimmed.length() > 480 ? trimmed.substring(0, 480) : trimmed;
        }
        return null;
    }

    private String loadInspirationDataUri(Long userId, String inspirationImageUrl) {
        String safe = sanitizeSafeInspirationUrl(inspirationImageUrl);
        if (safe == null) return null;
        try {
            StorageService.StoredImage img = storageService.readCommunityImageForAi(userId, safe);
            if (img == null || img.bytes() == null || img.bytes().length == 0) return null;
            return llmClient.toCompactVisionDataUri("inspo_ref.jpg", img.mimeType(), img.bytes());
        } catch (Exception e) {
            log.warn("Failed to load inspiration image {} for restyle VLM: {}", safe, e.getMessage());
            return null;
        }
    }

    private List<ScoredItem> scoreWardrobeForRestyle(List<WardrobeItem> wardrobe,
                                                     UserPreference pref,
                                                     List<OutfitDto.ReferencePieceInput> referencePieces,
                                                     String userQuery,
                                                     Set<Long> excludeItemIds) {
        List<String> queryTokens = extractQueryTokens(userQuery);
        List<String> favStyles = jsonUtils.toStringList(pref.getFavoriteStyles());
        Map<String, Double> styleWeights = jsonUtils.toDoubleMap(pref.getStyleWeights());

        List<ScoredItem> result = new ArrayList<>();
        for (WardrobeItem item : wardrobe) {
            double bestPieceScore = 0.0;
            if (referencePieces != null && !referencePieces.isEmpty()) {
                for (OutfitDto.ReferencePieceInput rp : referencePieces) {
                    if (rp == null) continue;
                    bestPieceScore = Math.max(bestPieceScore, computePieceSimilarity(item, rp));
                }
            } else if (!queryTokens.isEmpty()) {
                String hay = buildItemSearchHaystack(item);
                long hits = queryTokens.stream().filter(hay::contains).count();
                bestPieceScore = Math.min(0.85, hits * 0.14);
            }

            double tieBreaker = 0.08 * computeStylePref(item, favStyles, styleWeights);
            double total = bestPieceScore + tieBreaker;
            if (excludeItemIds != null && excludeItemIds.contains(item.getId())) {
                total -= 0.40;
            }
            result.add(new ScoredItem(item, Math.max(0.0, Math.min(2.0, total))));
        }
        result.sort((a, b) -> Double.compare(b.score, a.score));
        return result;
    }

    private double computePieceSimilarity(WardrobeItem item, OutfitDto.ReferencePieceInput rp) {
        if (item == null || rp == null) return 0.0;
        String rpCat = wardrobeService.refineCategory(
                rp.getCategory() != null ? rp.getCategory() : "top",
                rp.getSubCategory(),
                rp.getName(),
                null);
        String itemCat = wardrobeService.refineCategory(
                item.getCategory() != null ? item.getCategory() : "top",
                item.getSubCategory(),
                item.getName(),
                item.getStyleTags());

        boolean exactCat = rpCat.equalsIgnoreCase(itemCat);
        boolean topOuterBridge = (("top".equals(rpCat) && "outerwear".equals(itemCat))
                || ("outerwear".equals(rpCat) && "top".equals(itemCat)));
        if (!exactCat && !topOuterBridge) {
            return 0.0;
        }

        String rpSubType = VisionRecognitionService.resolveItemSubType(rpCat, rp.getName(), rp.getSubCategory());
        String itemSubType = VisionRecognitionService.resolveItemSubType(itemCat, item.getName(), item.getSubCategory());
        if (rpSubType != null && itemSubType != null && !rpSubType.equals(itemSubType)) {
            return 0.0;
        }

        double score = exactCat ? 0.35 : 0.22;
        if (rp.getMatchedWardrobeItemId() != null && Objects.equals(rp.getMatchedWardrobeItemId(), item.getId())) {
            score += 0.45;
        }
        if (rpSubType != null && rpSubType.equals(itemSubType)) {
            score += 0.22;
        }

        int colorBonus = VisionRecognitionService.colorSimilarityBonus(rp.getColor(), item.getColor());
        if (colorBonus >= 14) score += 0.32;
        else if (colorBonus >= 9) score += 0.20;
        else if (colorBonus < 0) score -= 0.18;

        List<String> rpTokens = extractQueryTokens(
                Objects.toString(rp.getName(), "") + " " + Objects.toString(rp.getSubCategory(), ""));
        String itemHay = buildItemSearchHaystack(item);
        long tokenHits = rpTokens.stream().filter(itemHay::contains).count();
        score += Math.min(0.28, tokenHits * 0.08);

        return Math.max(0.0, Math.min(1.5, score));
    }

    private List<WardrobeItem> selectRestyleContactSheetItems(List<ScoredItem> scored,
                                                              List<OutfitDto.ReferencePieceInput> referencePieces,
                                                              int maxCount) {
        List<WardrobeItem> selected = new ArrayList<>();
        Set<Long> seenIds = new LinkedHashSet<>();

        if (referencePieces != null && !referencePieces.isEmpty()) {
            for (OutfitDto.ReferencePieceInput rp : referencePieces) {
                if (rp == null || selected.size() >= maxCount) continue;
                List<WardrobeItem> topForPiece = scored.stream()
                        .map(s -> s.item)
                        .filter(w -> w.getId() != null && !seenIds.contains(w.getId()))
                        .filter(w -> computePieceSimilarity(w, rp) >= 0.25)
                        .sorted((a, b) -> Double.compare(computePieceSimilarity(b, rp), computePieceSimilarity(a, rp)))
                        .limit(2)
                        .toList();
                for (WardrobeItem w : topForPiece) {
                    if (selected.size() >= maxCount) break;
                    if (seenIds.add(w.getId())) {
                        selected.add(w);
                    }
                }
            }
        }
        for (ScoredItem si : scored) {
            if (selected.size() >= maxCount) break;
            WardrobeItem w = si.item;
            if (w.getId() != null && seenIds.add(w.getId())) {
                selected.add(w);
            }
        }
        return selected;
    }

    private StylistOutput deterministicRestyleStylist(List<WardrobeItem> wardrobe,
                                                      List<ScoredItem> scored,
                                                      OutfitDto.RecommendRequest req,
                                                      Set<Long> excludeSet) {
        Map<String, WardrobeItem> chosen = new LinkedHashMap<>();
        List<OutfitDto.MissingSlotVo> missing = new ArrayList<>();
        List<String> matchedNames = new ArrayList<>();
        Set<Long> usedIds = new HashSet<>();

        List<OutfitDto.ReferencePieceInput> refs = req.getReferencePieces() != null
                ? req.getReferencePieces() : Collections.emptyList();

        for (OutfitDto.ReferencePieceInput rp : refs) {
            if (rp == null) continue;
            String rpCat = wardrobeService.refineCategory(
                    rp.getCategory() != null ? rp.getCategory() : "top",
                    rp.getSubCategory(),
                    rp.getName(),
                    null);
            boolean onePiece = isOnePieceMeta(rpCat, rp.getSubCategory(), rp.getName(), null);
            String targetSlot = onePiece ? "dress" : rpCat;
            if (chosen.containsKey(targetSlot)) continue;
            if ("dress".equals(targetSlot) && (chosen.containsKey("top") || chosen.containsKey("bottom"))) continue;
            if (("top".equals(targetSlot) || "bottom".equals(targetSlot)) && chosen.containsKey("dress")) continue;

            WardrobeItem best = null;
            double bestSim = 0.0;
            for (WardrobeItem item : wardrobe) {
                if (item.getId() == null || usedIds.contains(item.getId())) continue;
                double sim = computePieceSimilarity(item, rp);
                if (excludeSet != null && excludeSet.contains(item.getId())) {
                    sim -= 0.25;
                }
                if (sim > bestSim) {
                    bestSim = sim;
                    best = item;
                }
            }

            if (best != null && bestSim >= 0.48) {
                String actualSlot = isOnePieceEntity(best) ? "dress" : best.getCategory();
                if (!chosen.containsKey(actualSlot)) {
                    chosen.put(actualSlot, best);
                    usedIds.add(best.getId());
                    matchedNames.add(best.getName());
                }
            } else {
                String mName = (rp.getName() != null && !rp.getName().isBlank()) ? rp.getName().trim() : "灵感同款单品";
                String mColor = (rp.getColor() != null && !rp.getColor().isBlank()) ? rp.getColor().trim() : "米白";
                String mHex = (rp.getColorHex() != null && !rp.getColorHex().isBlank()) ? rp.getColorHex().trim() : "#DFD3C3";
                missing.add(OutfitDto.MissingSlotVo.builder()
                        .category(rpCat)
                        .name(mName)
                        .color(mColor)
                        .colorHex(mHex)
                        .svgType(wardrobeService.inferSvgType(rpCat, mName))
                        .keywords((mColor + " " + mName).trim())
                        .reason("衣橱暂缺与原灵感图相近的「" + mName + "」，建议补全或搜同款")
                        .build());
            }
        }

        // If referencePieces was empty or yielded no owned items, fall back to top scored items avoiding unrelated drift
        if (chosen.isEmpty()) {
            pickDynamicOutfitSlots(scored, chosen, 20, Objects.toString(req.getUserQuery(), ""), Collections.emptyList());
        }

        String titleSuffix = matchedNames.isEmpty()
                ? "同款比对方案"
                : matchedNames.stream().limit(2).collect(Collectors.joining(" × "));
        String themeTitle = "灵感复刻 · " + (titleSuffix.length() > 16 ? titleSuffix.substring(0, 16) : titleSuffix);
        String reasoning;
        if (!matchedNames.isEmpty() && !missing.isEmpty()) {
            String missingStr = missing.stream().map(OutfitDto.MissingSlotVo::getName).collect(Collectors.joining("、"));
            reasoning = "已对照原灵感单品从你的衣橱匹配「" + String.join("、", matchedNames)
                    + "」；衣橱暂缺「" + missingStr + "」，已列入缺品补全与同款搜图列表，未强行凑数。";
        } else if (!matchedNames.isEmpty()) {
            reasoning = "已按原灵感图的单品品类与色彩基调，从你的衣橱精准复刻「" + String.join("、", matchedNames) + "」。";
        } else {
            reasoning = "当前衣橱暂缺与原灵感图高度匹配的同款单品，已为你保留核心缺品槽位用于搜同款或自由替换。";
        }
        return new StylistOutput(themeTitle, orderedIds(chosen), missing, reasoning, missing.isEmpty() ? 95.0 : 89.0);
    }

    private String firstNonBlank(String... values) {
        if (values == null) return null;
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return null;
    }

    private OutfitDto.PlanSlotVo findSlotByKey(List<OutfitDto.PlanSlotVo> slots, String key) {
        if (slots == null) return null;
        return slots.stream()
                .filter(s -> key.equals(s.getSlotKey()) && s.getItem() != null)
                .findFirst()
                .orElse(null);
    }

    private boolean isOnePieceGarment(OutfitDto.PlanSlotVo slot) {
        if (slot == null || slot.getItem() == null) return false;
        WardrobeDto.ItemVo vo = slot.getItem();
        return isOnePieceMeta(vo.getCategory(), vo.getSubCategory(), vo.getName(),
                vo.getStyleTags() != null ? String.join(" ", vo.getStyleTags()) : "");
    }

    private String resolveSlotAssetUrl(OutfitDto.PlanSlotVo slot, Map<Long, WardrobeItem> wardrobeById) {
        if (slot == null || slot.getItem() == null) return null;
        String url = slot.getItem().getProcessedImageUrl();
        if (url != null && !url.isBlank() && !url.trim().startsWith("svg://")) return url;
        if (slot.getItem().getId() != null) {
            WardrobeItem entity = wardrobeById.get(slot.getItem().getId());
            if (entity != null && entity.getOriginalImageUrl() != null && !entity.getOriginalImageUrl().isBlank()) {
                return entity.getOriginalImageUrl();
            }
        }
        return null;
    }

    private String buildFallbackZhSummary(OutfitDto.PlanSlotVo slot) {
        WardrobeDto.ItemVo item = slot.getItem();
        String color = Objects.toString(item.getColor(), "").trim();
        String subCat = Objects.toString(item.getSubCategory(), "").trim();
        String material = Objects.toString(item.getMaterial(), "").trim();
        String tags = item.getStyleTags() != null && !item.getStyleTags().isEmpty()
                ? String.join(" · ", item.getStyleTags().subList(0, Math.min(2, item.getStyleTags().size())))
                : "";
        List<String> parts = new ArrayList<>();
        if (!color.isBlank()) parts.add(color + "色调");
        if (!subCat.isBlank()) parts.add(subCat);
        if (!material.isBlank()) parts.add(material + "质感");
        if (!tags.isBlank()) parts.add(tags);
        if (parts.isEmpty()) {
            return Objects.toString(item.getName(), slot.getSlotLabel());
        }
        return String.join(" · ", parts);
    }

    private String buildFallbackEnPrompt(OutfitDto.PlanSlotVo slot) {
        WardrobeDto.ItemVo item = slot.getItem();
        String color = Objects.toString(item.getColor(), "").trim();
        String name = Objects.toString(item.getName(), "").trim();
        String material = Objects.toString(item.getMaterial(), "").trim();
        String matPart = material.isBlank() ? "" : " in " + material;
        return color + " " + name + matPart + ", clean tailored silhouette faithful to the garment photo";
    }

    private String buildFallbackOverallPalette(List<OutfitDto.PlanSlotVo> slots) {
        String colors = slots.stream()
                .map(s -> s.getItem() != null ? s.getItem().getColor() : null)
                .filter(c -> c != null && !c.isBlank())
                .distinct()
                .limit(4)
                .collect(Collectors.joining(" + "));
        if (colors.isBlank()) {
            return "极简中性色调层次搭配，视觉干净平衡";
        }
        return "以「" + colors + "」构成柔和和谐的画廊级色彩层次";
    }

    private String pickCuratedEditorialFallback(OutfitDto.PlanVo planVo) {
        String joined = (Objects.toString(planVo.getThemeTitle(), "") + " " +
                planVo.getSlots().stream().map(s -> s.getItem().getName() + " " + s.getItem().getColor()).collect(Collectors.joining(" ")))
                .toLowerCase();
        if (joined.contains("西装") || joined.contains("面试")) {
            return "/community/look-04.jpg";
        }
        if (joined.contains("美拉德") || joined.contains("焦糖") || joined.contains("麂皮") || joined.contains("风衣")) {
            return "/community/look-01.jpg";
        }
        if (joined.contains("裙") || joined.contains("约会")) {
            return "/community/look-07.jpg";
        }
        if (joined.contains("黑") || joined.contains("冷淡")) {
            return "/community/look-05.jpg";
        }
        return "/community/look-02.jpg";
    }

    public OutfitDto.PlanVo getPlanById(Long userId, Long planId) {
        OutfitPlan plan = requireOwnedPlan(userId, planId);
        List<WardrobeItem> wardrobe = wardrobeItemMapper.selectList(
                new LambdaQueryWrapper<WardrobeItem>().eq(WardrobeItem::getUserId, userId));
        List<OutfitDto.ProductVo> products = commerceMatchService.findByIds(
                jsonUtils.toLongList(plan.getRecommendedProductIds()));
        return buildPlanVo(plan, wardrobe, null, products, false);
    }

    public OutfitDto.PlanVo applyTryOnCover(Long userId, Long planId, String previewImageUrl) {
        return applyTryOnCover(userId, planId, previewImageUrl, null, null, null);
    }

    public OutfitDto.PlanVo applyTryOnCover(Long userId,
                                            Long planId,
                                            String previewImageUrl,
                                            Long sourcePlanId,
                                            List<Long> syncedItemIds,
                                            String syncedThemeTitle) {
        OutfitPlan plan = requireOwnedPlan(userId, planId);
        plan.setTryOnImageUrl(previewImageUrl);

        OutfitPlan sourcePlan = null;
        if (sourcePlanId != null && !Objects.equals(sourcePlanId, planId)) {
            OutfitPlan candidate = outfitPlanMapper.selectById(sourcePlanId);
            if (candidate != null && Objects.equals(candidate.getUserId(), userId)) {
                sourcePlan = candidate;
            }
        }

        List<Long> candidateIds = new ArrayList<>();
        if (syncedItemIds != null && !syncedItemIds.isEmpty()) {
            for (Long id : syncedItemIds) {
                if (id != null && id > 0 && !candidateIds.contains(id)) {
                    candidateIds.add(id);
                }
            }
        }
        if (candidateIds.isEmpty() && sourcePlan != null) {
            for (Long id : jsonUtils.toLongList(sourcePlan.getItemIds())) {
                if (id != null && id > 0 && !candidateIds.contains(id)) {
                    candidateIds.add(id);
                }
            }
        }

        if (!candidateIds.isEmpty()) {
            List<WardrobeItem> owned = wardrobeItemMapper.selectList(
                    new LambdaQueryWrapper<WardrobeItem>()
                            .eq(WardrobeItem::getUserId, userId)
                            .in(WardrobeItem::getId, candidateIds));
            Set<Long> ownedIdSet = owned.stream()
                    .map(WardrobeItem::getId)
                    .collect(Collectors.toSet());
            List<Long> validSyncedIds = candidateIds.stream()
                    .filter(ownedIdSet::contains)
                    .collect(Collectors.toList());

            List<Long> currentIds = jsonUtils.toLongList(plan.getItemIds());
            if (!validSyncedIds.isEmpty() && !validSyncedIds.equals(currentIds)) {
                plan.setItemIds(jsonUtils.toJson(validSyncedIds));
                if (sourcePlan != null) {
                    plan.setMissingItems(sourcePlan.getMissingItems() != null ? sourcePlan.getMissingItems() : "[]");
                    plan.setCollageLayout(sourcePlan.getCollageLayout());
                    if (sourcePlan.getThemeTitle() != null && !sourcePlan.getThemeTitle().isBlank()) {
                        plan.setThemeTitle(sourcePlan.getThemeTitle());
                    } else if (syncedThemeTitle != null && !syncedThemeTitle.isBlank()) {
                        plan.setThemeTitle(syncedThemeTitle.trim());
                    }
                    if (sourcePlan.getSceneTag() != null && !sourcePlan.getSceneTag().isBlank()) {
                        plan.setSceneTag(sourcePlan.getSceneTag());
                    }
                } else {
                    plan.setCollageLayout(null);
                    if (syncedThemeTitle != null && !syncedThemeTitle.isBlank()) {
                        plan.setThemeTitle(syncedThemeTitle.trim());
                    }
                }
            }
        }

        outfitPlanMapper.updateById(plan);
        return getPlanById(userId, planId);
    }

    /**
     * Generalized Remix entry: turns cutout/uploaded garments (optionally mixed with existing wardrobe items)
     * into a real OutfitPlan backed by non-polluting remix_draft items so flat-lay collage, VTON 1:1 try-on,
     * external 5-platform shopping, and 1-click promote-to-closet all work natively.
     */
    @Transactional
    public OutfitDto.PlanVo createRemixPlan(Long userId, OutfitDto.CreateRemixPlanRequest req) {
        if (req == null || req.getItems() == null || req.getItems().isEmpty()) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "请至少提供 1 件单品用于 Remix 试穿");
        }
        if (req.getItems().size() > 8) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "单次 Remix 最多支持 8 件单品");
        }

        UserPreference pref = preferenceService.getOrCreateEntity(userId);
        WeatherVo weather = weatherApiClient.getCurrentWeather(pref.getDefaultCity());
        List<Long> resolvedItemIds = new ArrayList<>();
        int draftCount = 0;
        int closetCount = 0;

        for (OutfitDto.RemixItemInput input : req.getItems()) {
            if (input == null) continue;
            if (input.getExistingWardrobeItemId() != null && input.getExistingWardrobeItemId() > 0) {
                WardrobeItem owned = wardrobeService.requireOwnedItem(userId, input.getExistingWardrobeItemId());
                if (!resolvedItemIds.contains(owned.getId())) {
                    resolvedItemIds.add(owned.getId());
                    closetCount++;
                }
                continue;
            }

            String name = (input.getName() != null && !input.getName().isBlank())
                    ? input.getName().trim() : "灵感抠图单品";
            if (name.length() > 95) {
                name = name.substring(0, 95);
            }
            String category = wardrobeService.normalizeCategory(input.getCategory());
            String color = (input.getColor() != null && !input.getColor().isBlank())
                    ? input.getColor().trim() : "米白";
            String colorHex = (input.getColorHex() != null && !input.getColorHex().isBlank())
                    ? input.getColorHex().trim() : "#EFECE6";
            String svgType = (input.getSvgType() != null && !input.getSvgType().isBlank())
                    ? input.getSvgType().trim() : wardrobeService.inferSvgType(category, name);

            String processedUrl = input.getProcessedImageUrl();
            if (processedUrl != null && !processedUrl.isBlank()) {
                processedUrl = processedUrl.trim();
                if (!wardrobeService.isSafeItemImageUrl(userId, processedUrl)) {
                    throw new BusinessException(ErrorCode.FORBIDDEN, "非法的单品图片路径，请先上传抠图后再送入画板");
                }
            } else {
                processedUrl = SeedDataInitializer.resolveAltaPieceCutout(svgType, name, color);
            }

            String originalUrl = null;
            if (input.getOriginalImageUrl() != null && !input.getOriginalImageUrl().isBlank()
                    && wardrobeService.isSafeItemImageUrl(userId, input.getOriginalImageUrl())) {
                originalUrl = input.getOriginalImageUrl().trim();
            }

            WardrobeDto.CreateItemRequest createReq = new WardrobeDto.CreateItemRequest();
            createReq.setName(name);
            createReq.setCategory(category);
            createReq.setSubCategory(input.getSubCategory());
            createReq.setColor(color);
            createReq.setColorHex(colorHex);
            createReq.setSeasons(input.getSeasons() != null && !input.getSeasons().isEmpty()
                    ? input.getSeasons() : List.of("春", "秋"));
            createReq.setStyleTags(input.getStyleTags() != null && !input.getStyleTags().isEmpty()
                    ? input.getStyleTags() : List.of("灵感 Remix"));
            createReq.setMaterial(input.getMaterial());
            createReq.setSvgType(svgType);
            createReq.setProcessedImageUrl(processedUrl);
            createReq.setOriginalImageUrl(originalUrl);
            createReq.setSourceType(WardrobeService.SOURCE_REMIX_DRAFT);
            String remark = input.getRemark();
            if ((remark == null || remark.isBlank()) && input.getSearchKeywords() != null && !input.getSearchKeywords().isBlank()) {
                remark = input.getSearchKeywords().trim();
            }
            if (remark != null && remark.length() > 240) {
                remark = remark.substring(0, 240);
            }
            createReq.setRemark(remark);

            WardrobeDto.ItemVo created = wardrobeService.createItem(userId, createReq);
            resolvedItemIds.add(created.getId());
            draftCount++;
        }

        if (resolvedItemIds.isEmpty()) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "未能生成有效的 Remix 单品");
        }

        String title = (req.getThemeTitle() != null && !req.getThemeTitle().isBlank())
                ? req.getThemeTitle().trim() : "灵感 Remix · 抠图试穿";
        if (title.length() > 95) {
            title = title.substring(0, 95);
        }
        String sceneTag = (req.getSceneTag() != null && !req.getSceneTag().isBlank())
                ? req.getSceneTag().trim() : "灵感 Remix 试穿";
        String sourceLabel = (req.getSourceLabel() != null && !req.getSourceLabel().isBlank())
                ? req.getSourceLabel().trim() : "抠图进画板试穿";

        String reasoning = (req.getAiReasoning() != null && !req.getAiReasoning().isBlank())
                ? req.getAiReasoning().trim()
                : String.format("已通过「%s」载入 %d 件单品（含 %d 件灵感草稿抠图%s），不会污染正式衣橱；支持自由拼贴、局部换用我的衣橱单品、一键 AI 模特上身试穿，以及满意后 5 平台比价或正式收入衣橱。",
                sourceLabel, resolvedItemIds.size(), draftCount,
                closetCount > 0 ? " + " + closetCount + " 件衣橱已有单品" : "");

        OutfitPlan plan = new OutfitPlan();
        plan.setUserId(userId);
        plan.setThemeTitle(title);
        plan.setTriggerType("remix_cutout");
        plan.setSceneTag(sceneTag);
        plan.setWeatherSnapshot(jsonUtils.toJson(weather));
        plan.setUserQuery(sourceLabel);
        if (req.getSourceImageUrl() != null && !req.getSourceImageUrl().isBlank()
                && !req.getSourceImageUrl().trim().startsWith("data:")) {
            String srcImg = req.getSourceImageUrl().trim();
            plan.setInspirationImageUrl(srcImg.length() > 480 ? srcImg.substring(0, 480) : srcImg);
        }
        plan.setItemIds(jsonUtils.toJson(resolvedItemIds));
        plan.setMissingItems("[]");
        plan.setRecommendedProductIds("[]");
        plan.setAiReasoning(reasoning);
        plan.setMatchScore(new BigDecimal("96.0"));
        plan.setIsFavorite(0);
        plan.setCreatedAt(LocalDateTime.now());
        outfitPlanMapper.insert(plan);

        return getPlanById(userId, plan.getId());
    }

    public OutfitPlan requireOwnedPlan(Long userId, Long planId) {
        OutfitPlan plan = outfitPlanMapper.selectById(planId);
        if (plan == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "未找到该穿搭方案");
        }
        if (!Objects.equals(plan.getUserId(), userId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        return plan;
    }

    private OutfitDto.PlanVo buildPlanVo(OutfitPlan plan, List<WardrobeItem> wardrobe, Long anchorId,
                                         List<OutfitDto.ProductVo> products, boolean usedRealLlm) {
        return buildPlanVo(plan, wardrobe, anchorId, products, usedRealLlm, false);
    }

    private OutfitDto.PlanVo buildPlanVo(OutfitPlan plan, List<WardrobeItem> wardrobe, Long anchorId,
                                         List<OutfitDto.ProductVo> products, boolean usedRealLlm,
                                         boolean usedVisualReview) {
        Map<Long, WardrobeItem> map = wardrobe.stream().collect(Collectors.toMap(WardrobeItem::getId, i -> i));
        List<Long> ids = jsonUtils.toLongList(plan.getItemIds());
        List<OutfitDto.MissingSlotVo> missing = parseMissing(plan.getMissingItems());

        List<OutfitDto.PlanSlotVo> slots = new ArrayList<>();
        // Put missing outerwear first if present so slot 0 renders tall in the Flat-Lay collage
        for (OutfitDto.MissingSlotVo m : missing) {
            if ("outerwear".equals(m.getCategory())) {
                slots.add(missingToSlot(m));
            }
        }
        // Order owned items cleanly by category order
        List<WardrobeItem> ownedOrdered = ids.stream()
                .map(map::get)
                .filter(Objects::nonNull)
                .sorted(Comparator.comparingInt(i -> {
                    int idx = SLOT_ORDER.indexOf(i.getCategory());
                    return idx >= 0 ? idx : 99;
                }))
                .collect(Collectors.toList());
        for (WardrobeItem item : ownedOrdered) {
            slots.add(OutfitDto.PlanSlotVo.builder()
                    .slotKey(item.getCategory())
                    .slotLabel(SLOT_LABELS.getOrDefault(item.getCategory(), "单品"))
                    .isMissing(false)
                    .isAnchor(anchorId != null && Objects.equals(anchorId, item.getId()))
                    .item(wardrobeService.toVo(item))
                    .build());
        }
        for (OutfitDto.MissingSlotVo m : missing) {
            if (!"outerwear".equals(m.getCategory())) {
                slots.add(missingToSlot(m));
            }
        }

        WeatherVo weatherSnap = jsonUtils.fromJson(plan.getWeatherSnapshot(), WeatherVo.class, null);
        List<OutfitDto.CollageNode> collageNodes = jsonUtils.fromJson(
                plan.getCollageLayout(), new TypeReference<List<OutfitDto.CollageNode>>() {}, Collections.emptyList());
        return OutfitDto.PlanVo.builder()
                .id(plan.getId())
                .themeTitle(plan.getThemeTitle())
                .triggerType(plan.getTriggerType())
                .sceneTag(plan.getSceneTag())
                .weatherSnapshot(weatherSnap)
                .userQuery(plan.getUserQuery())
                .inspirationImageUrl(plan.getInspirationImageUrl())
                .slots(slots)
                .missingItems(missing)
                .recommendedProducts(products != null ? products : Collections.emptyList())
                .aiReasoning(plan.getAiReasoning())
                .matchScore(plan.getMatchScore() != null ? plan.getMatchScore() : new BigDecimal("95.0"))
                .collageLayout(collageNodes)
                .tryOnImageUrl(plan.getTryOnImageUrl())
                .isFavorite(plan.getIsFavorite() != null && plan.getIsFavorite() == 1)
                .usedRealLlm(usedRealLlm)
                .usedVisualReview(usedVisualReview)
                .createdAt(plan.getCreatedAt())
                .build();
    }

    private OutfitDto.PlanSlotVo missingToSlot(OutfitDto.MissingSlotVo m) {
        String svgType = m.getSvgType() != null ? m.getSvgType() : wardrobeService.inferSvgType(m.getCategory(), m.getName());
        WardrobeDto.ItemVo virtual = WardrobeDto.ItemVo.builder()
                .id(-Math.abs((long) Objects.hash(m.getCategory(), m.getName())))
                .name(m.getName())
                .category(m.getCategory())
                .color(m.getColor())
                .colorHex(m.getColorHex() != null ? m.getColorHex() : "#DFD3C3")
                .svgType(svgType)
                .processedImageUrl(SeedDataInitializer.resolveAltaPieceCutout(svgType, m.getName(), m.getColor()))
                .styleTags(List.of("建议补全"))
                .wearCount(0)
                .build();
        return OutfitDto.PlanSlotVo.builder()
                .slotKey(m.getCategory())
                .slotLabel(SLOT_LABELS.getOrDefault(m.getCategory(), "补全"))
                .isMissing(true)
                .isAnchor(false)
                .item(virtual)
                .build();
    }

    private OutfitDto.HistoryVo toHistoryVo(OutfitHistory h, Map<Long, WardrobeItem> itemMap) {
        List<Long> ids = jsonUtils.toLongList(h.getItemIds());
        List<WardrobeDto.ItemVo> items = ids.stream()
                .map(itemMap::get)
                .filter(Objects::nonNull)
                .map(wardrobeService::toVo)
                .collect(Collectors.toList());
        List<String> palette = items.stream()
                .map(WardrobeDto.ItemVo::getColorHex)
                .filter(Objects::nonNull)
                .distinct()
                .limit(3)
                .collect(Collectors.toList());
        if (palette.isEmpty()) palette = List.of("#DFD3C3");

        return OutfitDto.HistoryVo.builder()
                .id(h.getId())
                .planId(h.getPlanId())
                .themeTitle(h.getThemeTitle() != null ? h.getThemeTitle() : "当日精选穿搭")
                .wearDate(h.getWearDate())
                .sceneTag(h.getSceneTag())
                .weatherInfo(h.getWeatherInfo())
                .weatherTemp(h.getWeatherTemp() != null ? h.getWeatherTemp() : 18)
                .weatherIcon(h.getWeatherIcon() != null ? h.getWeatherIcon() : "cloud-sun")
                .itemIds(ids)
                .items(items)
                .palette(palette)
                .aiReasoning(h.getAiReasoning())
                .ootdPhotoUrl(h.getOotdPhotoUrl())
                .feedbackScore(h.getFeedbackScore() != null ? h.getFeedbackScore() : 5)
                .notes(h.getNotes())
                .build();
    }

    private WeatherVo resolveWeather(UserPreference pref, OutfitDto.RecommendRequest req) {
        String city = req.getWeatherCity() != null && !req.getWeatherCity().isBlank()
                ? req.getWeatherCity() : pref.getDefaultCity();
        if (req.getWeatherTemp() != null) {
            int t = req.getWeatherTemp();
            String cond = req.getWeatherCondition() != null ? req.getWeatherCondition() : (t >= 25 ? "晴朗" : (t <= 11 ? "小雨" : "多云"));
            String icon = req.getWeatherIcon() != null ? req.getWeatherIcon() : (t >= 25 ? "sun" : (t <= 11 ? "cloud-rain" : "cloud-sun"));
            String tip = t >= 25 ? "轻薄透气" : (t <= 11 ? "保暖防风" : "适宜叠穿");
            return WeatherVo.builder().city(city).temp(t).condition(cond).icon(icon).tip(tip).live(false).build();
        }
        return weatherApiClient.getCurrentWeather(city);
    }

    private String resolveScene(String triggerType, OutfitDto.RecommendRequest req, WeatherVo weather) {
        if (isRestyleRequest(req)) return "灵感复刻";
        if (req.getSceneTag() != null && !req.getSceneTag().isBlank()) return req.getSceneTag();
        if ("anchor_item".equals(triggerType)) return "单品锚点驱动";
        if ("nl_query".equals(triggerType) && req.getUserQuery() != null) {
            if (req.getUserQuery().contains("面试")) return "场景定制 · 互联网面试";
            if (req.getUserQuery().contains("约会")) return "场景定制 · 浪漫约会";
            return "场景定制 · 灵感穿搭";
        }
        return weather.getCondition() + " " + weather.getTemp() + "℃ · " + weather.getTip();
    }

    private long countClusterNegativeHits(WardrobeItem item, List<StyleCluster> activeClusters) {
        if (item == null || activeClusters == null || activeClusters.isEmpty()) return 0;
        String hay = buildItemSearchHaystack(item);
        return activeClusters.stream()
                .flatMap(c -> c.negatives().stream())
                .distinct()
                .filter(hay::contains)
                .count();
    }

    private void pickDynamicOutfitSlots(List<ScoredItem> scored, Map<String, WardrobeItem> chosen,
                                        int temp, String userQuery, List<StyleCluster> activeClusters) {
        pickDynamicOutfitSlots(scored, chosen, temp, userQuery, activeClusters, Collections.emptySet());
    }

    private void pickDynamicOutfitSlots(List<ScoredItem> scored, Map<String, WardrobeItem> chosen,
                                        int temp, String userQuery, List<StyleCluster> activeClusters, Set<Long> excludeSet) {
        Set<Long> safeExclude = excludeSet != null ? excludeSet : Collections.emptySet();
        ScoredItem bestDress = pickBestScoredCandidate(scored, "dress", activeClusters, safeExclude);
        if (bestDress == null && !safeExclude.isEmpty()) {
            bestDress = pickBestScoredCandidate(scored, "dress", activeClusters, Collections.emptySet());
        }
        ScoredItem bestTop = pickBestScoredCandidate(scored, "top", activeClusters, safeExclude);
        if (bestTop == null && !safeExclude.isEmpty()) {
            bestTop = pickBestScoredCandidate(scored, "top", activeClusters, Collections.emptySet());
        }
        boolean preferDress = bestDress != null && (bestTop == null || bestDress.score >= bestTop.score);

        if (preferDress) {
            chosen.put("dress", bestDress.item);
        } else {
            if (bestTop != null) {
                chosen.put("top", bestTop.item);
            }
            pickHighestScoredForSlot(scored, chosen, "bottom", activeClusters, safeExclude);
        }

        if (temp < 25) {
            pickHighestScoredForSlot(scored, chosen, "outerwear", activeClusters, safeExclude);
        }
        pickHighestScoredForSlot(scored, chosen, "shoes", activeClusters, safeExclude);
        pickHighestScoredForSlot(scored, chosen, "bag", activeClusters, safeExclude);

        // Optional accessory: include aligned or top-scored compatible accessory (skip hosiery with long trousers unless asked)
        List<String> qTokens = extractQueryTokens(userQuery);
        String qLower = Objects.toString(userQuery, "").toLowerCase(Locale.ROOT);
        boolean wantsHosiery = qLower.contains("丝袜") || qLower.contains("黑丝") || qLower.contains("渔网")
                || qLower.contains("过膝袜") || qLower.contains("堆堆袜") || qLower.contains("袜");
        WardrobeItem pickedBottom = chosen.get("bottom");
        scored.stream()
                .map(s -> s.item)
                .filter(i -> !safeExclude.contains(i.getId()))
                .filter(i -> "accessory".equalsIgnoreCase(i.getCategory()) && !isOnePieceEntity(i))
                .filter(i -> countClusterNegativeHits(i, activeClusters) == 0)
                .filter(i -> wantsHosiery || !isLongTrousers(pickedBottom) || !isHosieryEntity(i))
                .filter(i -> {
                    if (activeClusters != null && !activeClusters.isEmpty()) {
                        String hay = buildItemSearchHaystack(i);
                        boolean pos = activeClusters.stream().flatMap(c -> c.positives().stream()).anyMatch(hay::contains);
                        boolean tok = qTokens.stream().anyMatch(hay::contains);
                        return pos || tok;
                    }
                    if (!qTokens.isEmpty()) {
                        return qTokens.stream().anyMatch(buildItemSearchHaystack(i)::contains);
                    }
                    return true;
                })
                .findFirst()
                .ifPresent(it -> chosen.put("accessory", it));
    }

    private ScoredItem pickBestScoredCandidate(List<ScoredItem> scored, String cat,
                                               List<StyleCluster> activeClusters, Set<Long> excludeSet) {
        return scored.stream()
                .filter(s -> {
                    WardrobeItem i = s.item;
                    if (excludeSet != null && excludeSet.contains(i.getId())) return false;
                    String effCat = isOnePieceEntity(i) ? "dress" : i.getCategory();
                    return cat.equalsIgnoreCase(effCat);
                })
                .filter(s -> countClusterNegativeHits(s.item, activeClusters) == 0)
                .findFirst()
                .orElseGet(() -> scored.stream()
                        .filter(s -> (excludeSet == null || !excludeSet.contains(s.item.getId()))
                                && cat.equalsIgnoreCase(isOnePieceEntity(s.item) ? "dress" : s.item.getCategory()))
                        .findFirst()
                        .orElse(null));
    }

    private void pickHighestScoredForSlot(List<ScoredItem> scored, Map<String, WardrobeItem> chosen,
                                          String cat, List<StyleCluster> activeClusters, Set<Long> excludeSet) {
        if (("top".equals(cat) || "bottom".equals(cat)) && (chosen.containsKey("dress") || isOnePieceEntity(chosen.get("top")))) {
            return;
        }
        ScoredItem best = pickBestScoredCandidate(scored, cat, activeClusters, excludeSet);
        if (best == null && excludeSet != null && !excludeSet.isEmpty()) {
            best = pickBestScoredCandidate(scored, cat, activeClusters, Collections.emptySet());
        }
        if (best != null) {
            chosen.put(cat, best.item);
        }
    }

    private void pickBest(List<ScoredItem> scored, List<WardrobeItem> all, Map<String, WardrobeItem> chosen,
                          String cat, String prefer1, String prefer2) {
        pickBest(scored, all, chosen, cat, prefer1, prefer2, Collections.emptySet());
    }

    private void pickBest(List<ScoredItem> scored, List<WardrobeItem> all, Map<String, WardrobeItem> chosen,
                          String cat, String prefer1, String prefer2, Set<Long> excludeSet) {
        if (("top".equals(cat) || "bottom".equals(cat)) && (chosen.containsKey("dress") || isOnePieceEntity(chosen.get("top")))) {
            return;
        }
        if (excludeSet != null && !excludeSet.isEmpty()) {
            Optional<WardrobeItem> freshScored = scored.stream()
                    .map(s -> s.item)
                    .filter(i -> cat.equals(i.getCategory()) && !excludeSet.contains(i.getId()))
                    .findFirst();
            if (freshScored.isPresent()) {
                chosen.put(cat, freshScored.get());
                return;
            }
            Optional<WardrobeItem> freshAll = all.stream()
                    .filter(i -> cat.equals(i.getCategory()) && !excludeSet.contains(i.getId()))
                    .findFirst();
            if (freshAll.isPresent()) {
                chosen.put(cat, freshAll.get());
                return;
            }
        }
        Optional<WardrobeItem> preferred = findMatch(all, cat, prefer1, prefer2);
        if (preferred.isPresent()) {
            chosen.put(cat, preferred.get());
            return;
        }
        scored.stream().map(s -> s.item).filter(i -> cat.equals(i.getCategory())).findFirst()
                .or(() -> all.stream().filter(i -> cat.equals(i.getCategory())).findFirst())
                .ifPresent(it -> chosen.put(cat, it));
    }

    private Optional<WardrobeItem> findMatch(List<WardrobeItem> items, String cat, String k1, String k2) {
        return items.stream()
                .filter(i -> cat.equals(i.getCategory()))
                .filter(i -> {
                    String h = Objects.toString(i.getName(), "") + Objects.toString(i.getColor(), "") + Objects.toString(i.getStyleTags(), "");
                    return (k1 != null && h.contains(k1)) || (k2 != null && h.contains(k2));
                })
                .findFirst();
    }

    private List<Long> orderedIds(Map<String, WardrobeItem> chosen) {
        List<Long> ids = new ArrayList<>();
        for (String cat : SLOT_ORDER) {
            if (chosen.containsKey(cat)) ids.add(chosen.get(cat).getId());
        }
        return ids;
    }

    private List<OutfitDto.MissingSlotVo> parseMissing(String json) {
        return jsonUtils.fromJson(json, new TypeReference<List<OutfitDto.MissingSlotVo>>() {}, Collections.emptyList());
    }

    private OutfitDto.MissingSlotVo trenchMissing() {
        return OutfitDto.MissingSlotVo.builder()
                .category("outerwear").name("米色短款双排扣风衣").color("燕麦").colorHex("#DFD3C3")
                .svgType("trench").keywords("米色 短款 风衣 通勤").reason("微凉多云天气外搭短款风衣更显比例与质感").build();
    }

    private OutfitDto.MissingSlotVo suedeMissing() {
        return OutfitDto.MissingSlotVo.builder()
                .category("outerwear").name("美拉德翻毛麂皮夹克").color("焦糖棕").colorHex("#8A5230")
                .svgType("suede_jacket").keywords("美拉德 麂皮 夹克 外套").reason("秋冬季暖调防风外套，点亮基础款内搭").build();
    }

    private OutfitDto.MissingSlotVo stripedTeeMissing() {
        return OutfitDto.MissingSlotVo.builder()
                .category("top").name("法式条纹海魂衫").color("牛仔蓝").colorHex("#3B5372")
                .svgType("striped_shirt").keywords("法式 条纹 海魂衫").reason("清爽透气百搭基础款").build();
    }

    public record ScoredItem(WardrobeItem item, double score) {}

    private record StylistOutput(String themeTitle, List<Long> selectedItemIds,
                                 List<OutfitDto.MissingSlotVo> missingItems, String aiReasoning,
                                 double matchScore, boolean usedVisualReview) {
        StylistOutput(String themeTitle, List<Long> selectedItemIds,
                      List<OutfitDto.MissingSlotVo> missingItems, String aiReasoning, double matchScore) {
            this(themeTitle, selectedItemIds, missingItems, aiReasoning, matchScore, false);
        }
    }
}
