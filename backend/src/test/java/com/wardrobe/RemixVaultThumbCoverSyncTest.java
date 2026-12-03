package com.wardrobe;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wardrobe.common.JsonUtils;
import com.wardrobe.mapper.OutfitPlanMapper;
import com.wardrobe.mapper.TryOnJobMapper;
import com.wardrobe.model.dto.OutfitDto;
import com.wardrobe.model.entity.OutfitPlan;
import com.wardrobe.model.entity.TryOnJob;
import com.wardrobe.service.AiConfigService;
import com.wardrobe.service.StorageService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import com.sun.net.httpserver.HttpServer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RemixVaultThumbCoverSyncTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private AiConfigService aiConfigService;

    @Autowired
    private StorageService storageService;

    @Autowired
    private OutfitPlanMapper outfitPlanMapper;

    @Autowired
    private TryOnJobMapper tryOnJobMapper;

    @Autowired
    private JsonUtils jsonUtils;

    private record TestUser(long id, String token) {}

    private TestUser registerUser(String prefix) throws Exception {
        String uname = prefix + "_" + System.nanoTime();
        MvcResult res = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", uname,
                                "nickname", "测试用户",
                                "password", "Pass123456!",
                                "defaultCity", "武汉",
                                "loadStarterPack", true
                        ))))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode data = objectMapper.readTree(res.getResponse().getContentAsString(StandardCharsets.UTF_8)).path("data");
        return new TestUser(data.path("userInfo").path("id").asLong(), data.path("token").asText());
    }

    @Test
    void testMultiProviderVaultPreservesEncryptedConfigAcrossSwitches() throws Exception {
        TestUser u = registerUser("vault_u");

        // 1. Configure Provider A (miau / openai-relay)
        mockMvc.perform(put("/api/ai-config")
                        .header("Authorization", "Bearer " + u.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "providerName", "openai-relay",
                                "baseUrl", "https://api.miau-demo.example/v1",
                                "apiKey", "sk-miau-secret-alpha-1111",
                                "chatModel", "claude-3-7-sonnet",
                                "visionModel", "gpt-4o",
                                "imageModel", "gpt-image-1",
                                "enabled", true
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.providerName").value("openai-relay"))
                .andExpect(jsonPath("$.data.hasApiKey").value(true))
                .andExpect(jsonPath("$.data.providerProfiles['openai-relay'].hasApiKey").value(true))
                .andExpect(jsonPath("$.data.providerProfiles['openai-relay'].baseUrl").value("https://api.miau-demo.example/v1"));

        // 2. Switch to Provider B (dashscope) with its own key
        mockMvc.perform(put("/api/ai-config")
                        .header("Authorization", "Bearer " + u.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "providerName", "dashscope",
                                "baseUrl", "https://dashscope.aliyuncs.com/compatible-mode/v1",
                                "apiKey", "sk-dash-secret-beta-2222",
                                "chatModel", "qwen-plus",
                                "visionModel", "qwen-vl-max",
                                "imageModel", "gpt-image-1",
                                "enabled", true
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.providerName").value("dashscope"))
                .andExpect(jsonPath("$.data.hasApiKey").value(true))
                .andExpect(jsonPath("$.data.providerProfiles['openai-relay'].hasApiKey").value(true))
                .andExpect(jsonPath("$.data.providerProfiles['dashscope'].hasApiKey").value(true));

        assertThat(aiConfigService.resolveForUser(u.id()).apiKey()).isEqualTo("sk-dash-secret-beta-2222");

        // 3. Switch BACK to Provider A with blank apiKey -> MUST restore Provider A's encrypted key
        mockMvc.perform(put("/api/ai-config")
                        .header("Authorization", "Bearer " + u.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "providerName", "openai-relay",
                                "baseUrl", "https://api.miau-demo.example/v1",
                                "chatModel", "claude-3-7-sonnet",
                                "visionModel", "gpt-4o",
                                "imageModel", "gpt-image-1",
                                "enabled", true
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.providerName").value("openai-relay"))
                .andExpect(jsonPath("$.data.hasApiKey").value(true));

        assertThat(aiConfigService.resolveForUser(u.id()).apiKey()).isEqualTo("sk-miau-secret-alpha-1111");

        // 4. Switch to unconfigured Provider C (deepseek) with blank apiKey -> MUST NOT leak Provider A's key
        mockMvc.perform(put("/api/ai-config")
                        .header("Authorization", "Bearer " + u.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "providerName", "deepseek",
                                "baseUrl", "https://api.deepseek.com/v1",
                                "chatModel", "deepseek-chat",
                                "visionModel", "deepseek-flash",
                                "imageModel", "gpt-image-1",
                                "enabled", true
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.providerName").value("deepseek"))
                .andExpect(jsonPath("$.data.hasApiKey").value(false))
                .andExpect(jsonPath("$.data.providerProfiles['openai-relay'].hasApiKey").value(true))
                .andExpect(jsonPath("$.data.providerProfiles['dashscope'].hasApiKey").value(true));

        assertThat(aiConfigService.resolveForUser(u.id()).apiKey()).isNull();
    }

    @Test
    void testApplyCoverSyncsCrossPlanItemsAndEnforcesTenantIsolation() throws Exception {
        TestUser owner = registerUser("cover_owner");
        TestUser intruder = registerUser("cover_intruder");

        MvcResult listRes = mockMvc.perform(get("/api/wardrobe/items")
                        .header("Authorization", "Bearer " + owner.token()))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode items = objectMapper.readTree(listRes.getResponse().getContentAsString(StandardCharsets.UTF_8)).path("data");
        assertThat(items.size()).isGreaterThanOrEqualTo(3);
        long itemA = items.get(0).path("id").asLong();
        long itemB = items.get(1).path("id").asLong();
        long itemC = items.get(2).path("id").asLong();

        // Create Plan 1 (source) wearing [itemA, itemB] and Plan 2 (target) wearing [itemC]
        OutfitPlan sourcePlan = new OutfitPlan();
        sourcePlan.setUserId(owner.id());
        sourcePlan.setThemeTitle("奶油甜心复刻");
        sourcePlan.setTriggerType("daily_weather");
        sourcePlan.setSceneTag("周末约会");
        sourcePlan.setItemIds(jsonUtils.toJson(List.of(itemA, itemB)));
        sourcePlan.setMissingItems("[]");
        sourcePlan.setRecommendedProductIds("[]");
        sourcePlan.setAiReasoning("source plan");
        sourcePlan.setMatchScore(new BigDecimal("96.0"));
        sourcePlan.setIsFavorite(0);
        sourcePlan.setCreatedAt(LocalDateTime.now());
        outfitPlanMapper.insert(sourcePlan);

        OutfitPlan targetPlan = new OutfitPlan();
        targetPlan.setUserId(owner.id());
        targetPlan.setThemeTitle("旧方案标题");
        targetPlan.setTriggerType("daily_weather");
        targetPlan.setSceneTag("通勤");
        targetPlan.setItemIds(jsonUtils.toJson(List.of(itemC)));
        targetPlan.setMissingItems("[]");
        targetPlan.setRecommendedProductIds("[]");
        targetPlan.setAiReasoning("target plan");
        targetPlan.setMatchScore(new BigDecimal("91.0"));
        targetPlan.setIsFavorite(0);
        targetPlan.setCreatedAt(LocalDateTime.now());
        outfitPlanMapper.insert(targetPlan);

        OutfitDto.TryOnVisualReportVo report = OutfitDto.TryOnVisualReportVo.builder()
                .pieces(List.of(
                        OutfitDto.VisualPieceFeatureVo.builder().slotKey("top").slotLabel("上衣").itemId(itemA).name("A").build(),
                        OutfitDto.VisualPieceFeatureVo.builder().slotKey("bottom").slotLabel("下装").itemId(itemB).name("B").build()
                ))
                .build();

        TryOnJob job = new TryOnJob();
        job.setUserId(owner.id());
        job.setPlanId(sourcePlan.getId());
        job.setPlanThemeTitle(sourcePlan.getThemeTitle());
        job.setStatus("SUCCEEDED");
        job.setStylePreset("studio_white");
        job.setGenerationMode("auto");
        job.setUseReferencePhoto(1);
        job.setUsedRealImageModel(1);
        job.setUsedReferencePhoto(1);
        job.setPreviewImageUrl("/uploads/user_" + owner.id() + "/tryon_demo.png");
        job.setVisualReport(jsonUtils.toJson(report));
        job.setCreatedAt(LocalDateTime.now());
        job.setUpdatedAt(LocalDateTime.now());
        tryOnJobMapper.insert(job);

        // Intruder IDOR attempt must return 403 / 40301
        mockMvc.perform(post("/api/outfit/try-on/jobs/" + job.getId() + "/apply-cover")
                        .header("Authorization", "Bearer " + intruder.token())
                        .param("planId", String.valueOf(targetPlan.getId())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301));

        // Owner applies job from sourcePlan as cover of targetPlan -> slots & title MUST sync to [itemA, itemB]!
        MvcResult applyRes = mockMvc.perform(post("/api/outfit/try-on/jobs/" + job.getId() + "/apply-cover")
                        .header("Authorization", "Bearer " + owner.token())
                        .param("planId", String.valueOf(targetPlan.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.tryOnImageUrl").value("/uploads/user_" + owner.id() + "/tryon_demo.png"))
                .andExpect(jsonPath("$.data.themeTitle").value("奶油甜心复刻"))
                .andReturn();

        JsonNode updatedSlots = objectMapper.readTree(applyRes.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").path("slots");
        List<Long> slotItemIds = new java.util.ArrayList<>();
        for (JsonNode s : updatedSlots) {
            slotItemIds.add(s.path("item").path("id").asLong());
        }
        assertThat(slotItemIds).containsExactlyInAnyOrder(itemA, itemB);
    }

    @Test
    void testOnDemandThumbnailCompressionAndPathTraversalProtection() throws Exception {
        TestUser u = registerUser("thumb_u");

        // 1. Reject path traversal & disallowed paths
        mockMvc.perform(get("/api/media/thumb").param("path", "/uploads/../application.yml"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
        mockMvc.perform(get("/api/media/thumb").param("path", "/etc/passwd"))
                .andExpect(status().isBadRequest());

        // 2. Create a large opaque 1000x1200 PNG -> thumb must compress cleanly to lightweight JPEG <= 360px wide
        BufferedImage opaqueImg = new BufferedImage(1000, 1200, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = opaqueImg.createGraphics();
        g.setPaint(new GradientPaint(0, 0, Color.PINK, 1000, 1200, Color.CYAN));
        g.fillRect(0, 0, 1000, 1200);
        g.dispose();
        ByteArrayOutputStream opaqueOut = new ByteArrayOutputStream();
        ImageIO.write(opaqueImg, "png", opaqueOut);
        StorageService.StoredImage storedOpaque = storageService.storeGeneratedImageBytes(u.id(), opaqueOut.toByteArray(), "tryon_test");

        MvcResult opaqueThumb = mockMvc.perform(get("/api/media/thumb")
                        .param("path", storedOpaque.url())
                        .param("w", "360")
                        .param("q", "78"))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.IMAGE_JPEG))
                .andReturn();
        byte[] thumbBytes = opaqueThumb.getResponse().getContentAsByteArray();
        BufferedImage decodedThumb = ImageIO.read(new ByteArrayInputStream(thumbBytes));
        assertThat(decodedThumb).isNotNull();
        assertThat(decodedThumb.getWidth()).isEqualTo(360);
        assertThat(thumbBytes.length).isLessThan(opaqueOut.size());

        // 3. Create a transparent cutout 800x800 PNG -> thumb must preserve alpha as PNG!
        BufferedImage alphaImg = new BufferedImage(800, 800, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = alphaImg.createGraphics();
        g2.setColor(new Color(40, 40, 40, 255));
        g2.fillOval(200, 200, 400, 400);
        g2.dispose();
        ByteArrayOutputStream alphaOut = new ByteArrayOutputStream();
        ImageIO.write(alphaImg, "png", alphaOut);
        StorageService.StoredImage storedCutout = storageService.storeGeneratedImageBytes(u.id(), alphaOut.toByteArray(), "cutout_test");

        MvcResult cutoutThumb = mockMvc.perform(get("/api/media/thumb")
                        .param("path", storedCutout.url())
                        .param("w", "240"))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.IMAGE_PNG))
                .andReturn();
        BufferedImage decodedCutout = ImageIO.read(new ByteArrayInputStream(cutoutThumb.getResponse().getContentAsByteArray()));
        assertThat(decodedCutout).isNotNull();
        assertThat(decodedCutout.getWidth()).isEqualTo(240);
        assertThat((decodedCutout.getRGB(5, 5) >>> 24) & 0xFF).isLessThan(10);
    }

    @Test
    void testRemixPlanCreatesNonPollutingDraftsAndSupportsPromoteAndIdorGuard() throws Exception {
        TestUser owner = registerUser("remix_owner");
        TestUser other = registerUser("remix_other");

        // Record baseline formal wardrobe count
        MvcResult beforeList = mockMvc.perform(get("/api/wardrobe/items")
                        .header("Authorization", "Bearer " + owner.token()))
                .andExpect(status().isOk())
                .andReturn();
        int initialCount = objectMapper.readTree(beforeList.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").size();

        // Store a real cutout image for owner
        BufferedImage img = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(img, "png", baos);
        MockMultipartFile file = new MockMultipartFile("file", "cutout.png", "image/png", baos.toByteArray());
        MvcResult storeRes = mockMvc.perform(multipart("/api/vision/store-item-image")
                        .file(file)
                        .header("Authorization", "Bearer " + owner.token()))
                .andExpect(status().isOk())
                .andReturn();
        String ownerCutoutUrl = objectMapper.readTree(storeRes.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").path("processedImageUrl").asText();

        // Cross-user IDOR guard: other user cannot inject owner's cutout path into their remix plan
        mockMvc.perform(post("/api/outfit/remix")
                        .header("Authorization", "Bearer " + other.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "themeTitle", "非法跨用户引用",
                                "items", List.of(Map.of(
                                        "name", "偷来的裙子",
                                        "category", "dress",
                                        "color", "米白",
                                        "processedImageUrl", ownerCutoutUrl
                                ))
                        ))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301));

        // Owner creates a Remix plan with a cutout draft
        MvcResult remixRes = mockMvc.perform(post("/api/outfit/remix")
                        .header("Authorization", "Bearer " + owner.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "themeTitle", "灵感 Remix · 甜妹百褶",
                                "sceneTag", "灵感 Remix 试穿",
                                "sourceLabel", "来自灵感实拍",
                                "items", List.of(Map.of(
                                        "name", "奶油蕾丝短裙",
                                        "category", "bottom",
                                        "color", "米白",
                                        "colorHex", "#F5F0E6",
                                        "processedImageUrl", ownerCutoutUrl,
                                        "searchKeywords", "米白 奶油蕾丝短裙"
                                ))
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.triggerType").value("remix_cutout"))
                .andExpect(jsonPath("$.data.slots[0].item.sourceType").value("remix_draft"))
                .andReturn();

        long draftItemId = objectMapper.readTree(remixRes.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").path("slots").get(0).path("item").path("id").asLong();

        // Formal wardrobe list MUST NOT be polluted by remix_draft
        MvcResult afterDraftList = mockMvc.perform(get("/api/wardrobe/items")
                        .header("Authorization", "Bearer " + owner.token()))
                .andExpect(status().isOk())
                .andReturn();
        int countWithDraft = objectMapper.readTree(afterDraftList.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").size();
        assertThat(countWithDraft).isEqualTo(initialCount);

        // Intruder cannot promote owner's draft
        mockMvc.perform(post("/api/wardrobe/items/" + draftItemId + "/promote")
                        .header("Authorization", "Bearer " + other.token()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301));

        // Owner promotes draft -> now appears in formal wardrobe!
        mockMvc.perform(post("/api/wardrobe/items/" + draftItemId + "/promote")
                        .header("Authorization", "Bearer " + owner.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.sourceType").value("inspo_remix"));

        MvcResult afterPromoteList = mockMvc.perform(get("/api/wardrobe/items")
                        .header("Authorization", "Bearer " + owner.token()))
                .andExpect(status().isOk())
                .andReturn();
        int countAfterPromote = objectMapper.readTree(afterPromoteList.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").size();
        assertThat(countAfterPromote).isEqualTo(initialCount + 1);
    }

    @Test
    void testOnDemandThumbnailInternalWebFallbackForDockerStaticAssets() throws Exception {
        BufferedImage alphaImg = new BufferedImage(800, 800, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = alphaImg.createGraphics();
        g2.setColor(new Color(20, 20, 20, 255));
        g2.fillOval(180, 180, 440, 440);
        g2.dispose();
        ByteArrayOutputStream alphaOut = new ByteArrayOutputStream();
        ImageIO.write(alphaImg, "png", alphaOut);
        byte[] pngBytes = alphaOut.toByteArray();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/alta/pieces/docker-fallback-test.png", exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "image/png");
            exchange.sendResponseHeaders(200, pngBytes.length);
            exchange.getResponseBody().write(pngBytes);
            exchange.close();
        });
        server.createContext("/community/spa-fallback-missing.png", exchange -> {
            byte[] html = "<!DOCTYPE html><html><body>SPA fallback</body></html>".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html");
            exchange.sendResponseHeaders(200, html.length);
            exchange.getResponseBody().write(html);
            exchange.close();
        });
        server.createContext("/", exchange -> {
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
        });
        server.start();

        Object prevBase = ReflectionTestUtils.getField(storageService, "internalWebBaseUrl");
        try {
            ReflectionTestUtils.setField(storageService, "internalWebBaseUrl", "http://127.0.0.1:" + server.getAddress().getPort());

            MvcResult okRes = mockMvc.perform(get("/api/media/thumb")
                            .param("path", "/alta/pieces/docker-fallback-test.png")
                            .param("w", "360")
                            .param("q", "78"))
                    .andExpect(status().isOk())
                    .andExpect(content().contentType(MediaType.IMAGE_PNG))
                    .andReturn();
            BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(okRes.getResponse().getContentAsByteArray()));
            assertThat(decoded).isNotNull();
            assertThat(decoded.getWidth()).isEqualTo(360);
            assertThat((decoded.getRGB(5, 5) >>> 24) & 0xFF).isLessThan(10);

            // HTML 200 SPA fallback must be rejected as 404, never cached as an image
            mockMvc.perform(get("/api/media/thumb")
                            .param("path", "/community/spa-fallback-missing.png")
                            .param("w", "360"))
                    .andExpect(status().isNotFound());

            mockMvc.perform(get("/api/media/thumb")
                            .param("path", "/alta/pieces/truly-missing.png")
                            .param("w", "360"))
                    .andExpect(status().isNotFound());
        } finally {
            ReflectionTestUtils.setField(storageService, "internalWebBaseUrl", prevBase);
            server.stop(0);
        }
    }
}
