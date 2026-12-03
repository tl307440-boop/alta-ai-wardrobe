package com.wardrobe;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wardrobe.mapper.OutfitPlanMapper;
import com.wardrobe.mapper.TryOnJobMapper;
import com.wardrobe.mapper.WardrobeItemMapper;
import com.wardrobe.model.entity.OutfitPlan;
import com.wardrobe.model.entity.TryOnJob;
import com.wardrobe.model.entity.WardrobeItem;
import com.wardrobe.service.OutfitRecommendationService;
import com.wardrobe.service.StorageService;
import com.wardrobe.service.TryOnJobService;
import com.wardrobe.service.client.DashScopeVtonClient;
import com.wardrobe.service.client.MultimodalLlmClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TryOnPromptAndGachaTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private StorageService storageService;

    @Autowired
    private WardrobeItemMapper wardrobeItemMapper;

    @Autowired
    private OutfitPlanMapper outfitPlanMapper;

    @Autowired
    private TryOnJobMapper tryOnJobMapper;

    @Autowired
    private OutfitRecommendationService outfitRecommendationService;

    @MockBean
    private MultimodalLlmClient llmClient;

    @MockBean
    private DashScopeVtonClient dashScopeVtonClient;

    private record TestUser(long id, String token) {}

    private TestUser registerUser(String prefix, boolean loadStarterPack) throws Exception {
        String uname = prefix + "_" + System.nanoTime();
        MvcResult res = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", uname,
                                "nickname", "试穿测试用户",
                                "password", "Pass123456!",
                                "defaultCity", "武汉",
                                "loadStarterPack", loadStarterPack
                        ))))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode data = objectMapper.readTree(res.getResponse().getContentAsString(StandardCharsets.UTF_8)).path("data");
        return new TestUser(data.path("userInfo").path("id").asLong(), data.path("token").asText());
    }

    private byte[] createDummyPng() throws Exception {
        BufferedImage img = new BufferedImage(120, 160, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.BLACK);
        g.fillRect(20, 20, 80, 120);
        g.dispose();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(img, "png", baos);
        return baos.toByteArray();
    }

    private WardrobeItem createItemWithImage(long userId,
                                             String name,
                                             String category,
                                             String subCategory,
                                             String color,
                                             String styleTagsJson,
                                             String season,
                                             int thickness,
                                             LocalDateTime createdAt,
                                             byte[] pngBytes) {
        StorageService.StoredImage stored = storageService.storeGeneratedImageBytes(userId, pngBytes, "garment");
        WardrobeItem item = new WardrobeItem();
        item.setUserId(userId);
        item.setName(name);
        item.setCategory(category);
        item.setSubCategory(subCategory);
        item.setColor(color);
        item.setColorHex("#111111");
        item.setSeason(season);
        item.setThickness(thickness);
        item.setMaterial("丝绒");
        item.setStyleTags(styleTagsJson);
        item.setSvgType("top");
        item.setOriginalImageUrl(stored.url());
        item.setProcessedImageUrl(stored.url());
        item.setSourceType("manual");
        item.setWearCount(0);
        item.setCreatedAt(createdAt);
        item.setUpdatedAt(createdAt);
        wardrobeItemMapper.insert(item);
        return item;
    }

    @Test
    void testVtonMultiAccessoryPromptPreservesAllPiecesGuardsConflictsAndAvoidsVelvetFalsePositive() throws Exception {
        TestUser u = registerUser("vton_multi_acc", false);
        byte[] dummyPng = createDummyPng();

        // Configure both VLM & DashScope VTON
        mockMvc.perform(put("/api/ai-config")
                        .header("Authorization", "Bearer " + u.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "providerName", "dashscope",
                                "baseUrl", "https://dashscope.aliyuncs.com/compatible-mode/v1",
                                "apiKey", "sk-dashscope-multi-acc-123456",
                                "visionModel", "qwen-vl-max",
                                "chatModel", "qwen-plus",
                                "enabled", true,
                                "vtonEnabled", true,
                                "vtonModel", "qwen-image-2.1-pro"
                        ))))
                .andExpect(status().isOk());

        LocalDateTime now = LocalDateTime.now();
        WardrobeItem top = createItemWithImage(u.id(), "炭黑 上衣", "top", "吊带/背心", "黑色", "[\"纯欲\",\"辣妹\"]", "spring,autumn", 2, now, dummyPng);
        WardrobeItem shoes = createItemWithImage(u.id(), "红色高跟鞋", "shoes", "高跟鞋", "亮红", "[\"纯欲\"]", "all", 2, now, dummyPng);
        WardrobeItem hairclip = createItemWithImage(u.id(), "黑色兔耳发饰", "accessory", "发饰/发夹", "黑色", "[\"甜酷\"]", "all", 1, now, dummyPng);
        WardrobeItem bowtie = createItemWithImage(u.id(), "黑色蝴蝶结领结", "accessory", "项链/颈饰", "黑色", "[\"甜酷\"]", "all", 1, now, dummyPng);
        WardrobeItem stockings = createItemWithImage(u.id(), "黑色丝袜", "accessory", "丝袜/过膝袜", "黑色", "[\"纯欲\"]", "all", 1, now, dummyPng);

        OutfitPlan plan = new OutfitPlan();
        plan.setUserId(u.id());
        plan.setThemeTitle("多配饰高保真试穿测试");
        plan.setTriggerType("manual");
        plan.setSceneTag("夜场派对");
        plan.setItemIds("[" + top.getId() + "," + shoes.getId() + "," + hairclip.getId() + "," + bowtie.getId() + "," + stockings.getId() + "]");
        plan.setMissingItems("[]");
        plan.setRecommendedProductIds("[]");
        plan.setAiReasoning("测试多配饰试穿推理说明");
        plan.setMatchScore(BigDecimal.valueOf(96.0));
        plan.setIsFavorite(0);
        plan.setCreatedAt(now);
        outfitPlanMapper.insert(plan);

        // Simulate realistic VLM quirks:
        // - Top description contains "深炭黑丝绒无袖上衣" ("黑丝" substring inside "黑丝绒"!)
        // - Shoes VLM mistakenly writes "黑色高跟鞋" instead of "红色高跟鞋" (color conflict!)
        // - Returns pieceKey matching our unique keys
        when(llmClient.toCompactVisionDataUri(anyString(), anyString(), any()))
                .thenReturn("data:image/jpeg;base64,/9j/4AAQSkZJRg==");

        String topKey = "top#" + top.getId();
        String shoesKey = "shoes#" + shoes.getId();
        String hairKey = "accessory#" + hairclip.getId();
        String bowKey = "accessory#" + bowtie.getId();
        String sockKey = "accessory#" + stockings.getId();

        JsonNode vlmDetails = objectMapper.readTree("""
                {
                  "overallPalette": "炭黑搭配亮红高跟与多层次配饰",
                  "items": [
                    {
                      "pieceKey": "%s",
                      "slotKey": "top",
                      "zhSummary": "深炭黑丝绒无袖上衣 · 深V翻领设计 · 微光亮片细节",
                      "enPrompt": "charcoal black velvet sleeveless V-neck top"
                    },
                    {
                      "pieceKey": "%s",
                      "slotKey": "shoes",
                      "zhSummary": "黑色高跟鞋 · 漆皮材质 · 尖头设计",
                      "enPrompt": "black patent pointed stiletto heels"
                    },
                    {
                      "pieceKey": "%s",
                      "slotKey": "accessory",
                      "zhSummary": "黑色丝绒兔耳发饰 · 立体蝴蝶结发箍",
                      "enPrompt": "black velvet bunny ear hairband"
                    },
                    {
                      "pieceKey": "%s",
                      "slotKey": "accessory",
                      "zhSummary": "黑色缎面领结 · 小巧蝴蝶结颈饰",
                      "enPrompt": "black satin bowtie collar"
                    },
                    {
                      "pieceKey": "%s",
                      "slotKey": "accessory",
                      "zhSummary": "黑色连裤袜 · 哑光半透紧身设计",
                      "enPrompt": "black sheer matte stockings"
                    }
                  ]
                }
                """.formatted(topKey, shoesKey, hairKey, bowKey, sockKey));
        when(llmClient.extractOutfitVisualDetails(any(), anyString(), anyList())).thenReturn(vlmDetails);

        List<String> capturedPrompts = new ArrayList<>();
        List<Integer> capturedGarmentCounts = new ArrayList<>();
        when(dashScopeVtonClient.runMultiImageTryOn(anyString(), anyString(), anyString(), anyList(), anyString()))
                .thenAnswer(inv -> {
                    @SuppressWarnings("unchecked")
                    List<DashScopeVtonClient.GarmentImageInput> inputs = inv.getArgument(3);
                    capturedGarmentCounts.add(inputs.size());
                    capturedPrompts.add(inv.getArgument(4));
                    return new DashScopeVtonClient.VtonResult(dummyPng, "https://oss.example/multi-acc.png", "multi-task-1", "qwen-image-2.1-pro");
                });

        // QC passes on first run
        when(llmClient.verifyTryOnQuality(any(), anyString(), anyList()))
                .thenReturn(objectMapper.readTree("{\"passed\":true,\"score\":93,\"summary\":\"全套 5 件单品与红鞋兔耳均精准呈现\",\"issues\":[],\"missingSlots\":[],\"correctionHint\":\"\"}"));

        MvcResult tryOnRes = mockMvc.perform(post("/api/outfit/plans/" + plan.getId() + "/try-on")
                        .header("Authorization", "Bearer " + u.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "modelPreset", "/alta/models/female-1.jpg",
                                "enableQualityCheck", true
                        ))))
                .andExpect(status().isOk())
                .andReturn();

        // 1. ALL 5 garments (including all 3 accessories) were passed to VTON — none dropped by slotKey collision!
        assertThat(capturedGarmentCounts).containsExactly(5);
        String prompt = capturedPrompts.get(0);

        // 2. "深炭黑丝绒无袖上衣" must NOT falsely trigger legwear prompt
        String topLine = java.util.Arrays.stream(prompt.split("\n"))
                .filter(l -> l.contains("「炭黑 上衣」"))
                .findFirst().orElseThrow();
        assertThat(topLine).doesNotContain("双腿上").doesNotContain("光腿");

        // 3. Red heels must reject VLM "黑色高跟鞋" hue conflict via fallback summary
        String shoeLine = java.util.Arrays.stream(prompt.split("\n"))
                .filter(l -> l.contains("「红色高跟鞋」"))
                .findFirst().orElseThrow();
        assertThat(shoeLine).doesNotContain("黑色高跟鞋").contains("亮红");

        // 4. Bunny hairclip must route to headwear/head placement, NOT stockings or neckwear
        String hairLine = java.util.Arrays.stream(prompt.split("\n"))
                .filter(l -> l.contains("「黑色兔耳发饰」"))
                .findFirst().orElseThrow();
        assertThat(hairLine).contains("头部").doesNotContain("连裤袜").doesNotContain("双腿上").doesNotContain("颈肩");

        // 5. Bowtie routes to neck/collar, stockings route to legs
        String bowLine = java.util.Arrays.stream(prompt.split("\n"))
                .filter(l -> l.contains("「黑色蝴蝶结领结」"))
                .findFirst().orElseThrow();
        assertThat(bowLine).contains("颈肩").doesNotContain("双腿上");

        String sockLine = java.util.Arrays.stream(prompt.split("\n"))
                .filter(l -> l.contains("「黑色丝袜」"))
                .findFirst().orElseThrow();
        assertThat(sockLine).contains("双腿上");

        JsonNode reportPieces = objectMapper.readTree(tryOnRes.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").path("visualReport").path("pieces");
        assertThat(reportPieces).hasSize(5);
        for (JsonNode p : reportPieces) {
            assertThat(p.path("vtonApplied").asBoolean()).isTrue();
        }
    }

    @Test
    void testConcurrentCrossPlanTryOnJobsAndPerUserConcurrencyLimit() throws Exception {
        TestUser u = registerUser("concurrent_tryon", true);

        // Create 5 distinct plans for the same user
        List<Long> planIds = new ArrayList<>();
        for (int i = 1; i <= 5; i++) {
            OutfitPlan plan = new OutfitPlan();
            plan.setUserId(u.id());
            plan.setThemeTitle("并发测试搭配 #" + i);
            plan.setTriggerType("daily_weather");
            plan.setItemIds("[1]");
            plan.setMissingItems("[]");
            plan.setRecommendedProductIds("[]");
            plan.setAiReasoning("测试并发试穿推理说明 #" + i);
            plan.setMatchScore(BigDecimal.valueOf(92.0));
            plan.setIsFavorite(0);
            plan.setCreatedAt(LocalDateTime.now());
            outfitPlanMapper.insert(plan);
            planIds.add(plan.getId());
        }

        // Seed 2 existing active jobs directly for plans 1 & 2 (safe from async race during test)
        for (int i = 0; i < 2; i++) {
            TryOnJob existing = new TryOnJob();
            existing.setUserId(u.id());
            existing.setPlanId(planIds.get(i));
            existing.setPlanThemeTitle("并发测试搭配 #" + (i + 1));
            existing.setStatus("PROCESSING");
            existing.setStylePreset("studio_white");
            existing.setGenerationMode("auto");
            existing.setUseReferencePhoto(0);
            existing.setUsedRealImageModel(0);
            existing.setUsedReferencePhoto(0);
            existing.setCreatedAt(LocalDateTime.now());
            existing.setUpdatedAt(LocalDateTime.now());
            tryOnJobMapper.insert(existing);
        }

        // Submitting plan 1 again returns the existing active job (same-plan idempotency)
        MvcResult dupPlan1Res = mockMvc.perform(post("/api/outfit/plans/" + planIds.get(0) + "/try-on/jobs")
                        .header("Authorization", "Bearer " + u.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andReturn();
        long dupJobId = objectMapper.readTree(dupPlan1Res.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").path("id").asLong();

        // Submitting plans 3 & 4 succeeds concurrently without blocking on plans 1 & 2!
        MvcResult plan3Res = mockMvc.perform(post("/api/outfit/plans/" + planIds.get(2) + "/try-on/jobs")
                        .header("Authorization", "Bearer " + u.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andReturn();
        long job3Id = objectMapper.readTree(plan3Res.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").path("id").asLong();
        assertThat(job3Id).isNotEqualTo(dupJobId);

        // Remove async job 3 (which may complete quickly in fallback mode) and pin 4 DB-only PROCESSING jobs
        // so the 5th concurrent plan deterministically hits MAX_CONCURRENT_JOBS_PER_USER=4 without thread races
        tryOnJobMapper.deleteById(job3Id);
        for (int idx : List.of(2, 3)) {
            TryOnJob pinned = new TryOnJob();
            pinned.setUserId(u.id());
            pinned.setPlanId(planIds.get(idx));
            pinned.setPlanThemeTitle("并发测试搭配 #" + (idx + 1));
            pinned.setStatus("PROCESSING");
            pinned.setStylePreset("studio_white");
            pinned.setGenerationMode("auto");
            pinned.setUseReferencePhoto(0);
            pinned.setUsedRealImageModel(0);
            pinned.setUsedReferencePhoto(0);
            pinned.setCreatedAt(LocalDateTime.now());
            pinned.setUpdatedAt(LocalDateTime.now());
            tryOnJobMapper.insert(pinned);
        }

        // Submitting a 5th concurrent plan exceeds MAX_CONCURRENT_JOBS_PER_USER (4)
        mockMvc.perform(post("/api/outfit/plans/" + planIds.get(4) + "/try-on/jobs")
                        .header("Authorization", "Bearer " + u.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        assertThat(TryOnJobService.MAX_CONCURRENT_JOBS_PER_USER).isEqualTo(4);
    }

    @Test
    void testWholeWardrobeGachaPromotesNewArrivalsAtMildTempAndRotatesWithExcludes() throws Exception {
        TestUser u = registerUser("gacha_boost", false);
        byte[] dummyPng = createDummyPng();
        LocalDateTime oldTime = LocalDateTime.now().minusDays(45);
        LocalDateTime now = LocalDateTime.now();

        WardrobeItem oldTee = createItemWithImage(u.id(), "纯白圆领T恤", "top", "T恤", "白色", "[\"日常\",\"极简\"]", "spring,autumn", 2, oldTime, dummyPng);
        oldTee.setWearCount(6);
        wardrobeItemMapper.updateById(oldTee);
        WardrobeItem oldJeans = createItemWithImage(u.id(), "深蓝直筒牛仔裤", "bottom", "长裤", "深蓝", "[\"日常\"]", "spring,autumn", 2, oldTime, dummyPng);
        WardrobeItem oldLoafers = createItemWithImage(u.id(), "黑色乐福鞋", "shoes", "乐福鞋", "黑色", "[\"通勤\"]", "all", 2, oldTime, dummyPng);

        // Newly added sexy summer dress -> must NOT be starved at 18C vs old basics!
        WardrobeItem newSexyDress = createItemWithImage(u.id(), "炭黑镂空挂脖性感短裙", "dress", "连衣裙", "黑色", "[\"纯欲\",\"辣妹\"]", "summer", 1, now, dummyPng);
        WardrobeItem newHeels = createItemWithImage(u.id(), "亮红细高跟鞋", "shoes", "高跟鞋", "红色", "[\"纯欲\",\"辣妹\"]", "summer", 1, now, dummyPng);

        MvcResult firstRes = mockMvc.perform(post("/api/outfit/recommend")
                        .header("Authorization", "Bearer " + u.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "triggerType", "daily_weather",
                                "weatherTemp", 18,
                                "weatherCondition", "晴"
                        ))))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode firstPlan = objectMapper.readTree(firstRes.getResponse().getContentAsString(StandardCharsets.UTF_8)).path("data");
        List<Long> firstIds = new ArrayList<>();
        for (JsonNode s : firstPlan.path("slots")) {
            if (!s.path("missing").asBoolean(false)) {
                firstIds.add(s.path("item").path("id").asLong());
            }
        }
        assertThat(firstIds).contains(newSexyDress.getId(), newHeels.getId());

        // Passing firstIds in excludeItemIds must rotate to the older basics instead of repeating the dress
        MvcResult rotatedRes = mockMvc.perform(post("/api/outfit/recommend")
                        .header("Authorization", "Bearer " + u.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "triggerType", "daily_weather",
                                "weatherTemp", 18,
                                "weatherCondition", "晴",
                                "excludeItemIds", firstIds
                        ))))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode rotatedPlan = objectMapper.readTree(rotatedRes.getResponse().getContentAsString(StandardCharsets.UTF_8)).path("data");
        List<Long> rotatedIds = new ArrayList<>();
        for (JsonNode s : rotatedPlan.path("slots")) {
            if (!s.path("missing").asBoolean(false)) {
                rotatedIds.add(s.path("item").path("id").asLong());
            }
        }
        assertThat(rotatedIds).contains(oldTee.getId(), oldJeans.getId(), oldLoafers.getId());
    }
}
