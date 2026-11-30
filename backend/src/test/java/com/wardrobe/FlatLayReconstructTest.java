package com.wardrobe;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.wardrobe.service.StorageService;
import com.wardrobe.service.client.DashScopeVtonClient;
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
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class FlatLayReconstructTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private StorageService storageService;

    @Autowired
    private DashScopeVtonClient dashScopeVtonClient;

    private record CapturedCall(String method, String path, String body) {}

    @Test
    void testFlatLayReconstructSecurityMattingAndRouting() throws Exception {
        byte[] sourcePng = createGarmentStudioPng(new Color(70, 110, 165), false);
        MockMultipartFile validFile = new MockMultipartFile("file", "outfit.png", "image/png", sourcePng);

        // 1. Unauthenticated request must return 40101
        mockMvc.perform(multipart("/api/vision/reconstruct-flatlay")
                        .file(validFile)
                        .param("name", "浅蓝衬衫")
                        .param("category", "top"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40101));

        String tokenA = registerUser("flatlay_a_" + System.currentTimeMillis());
        String tokenB = registerUser("flatlay_b_" + System.currentTimeMillis());

        // 2. Non-image disguised bytes must return 40002
        MockMultipartFile fakeFile = new MockMultipartFile("file", "fake.jpg", "image/jpeg",
                "not-a-real-image-content".getBytes(StandardCharsets.UTF_8));
        mockMvc.perform(multipart("/api/vision/reconstruct-flatlay")
                        .file(fakeFile)
                        .param("name", "伪装文件")
                        .header("Authorization", "Bearer " + tokenA))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40002));

        // 3. User with neither imageActive nor vtonActive must receive 40001
        mockMvc.perform(multipart("/api/vision/reconstruct-flatlay")
                        .file(validFile)
                        .param("name", "白衬衫")
                        .header("Authorization", "Bearer " + tokenA))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        // 4. Mock OpenAI /images/edits server returning a colored garment centered on pure #FFFFFF PNG
        byte[] coloredGarmentPng = createGarmentStudioPng(new Color(62, 102, 152), false);
        byte[] allWhitePng = createGarmentStudioPng(Color.WHITE, true);
        final boolean[] returnAllWhite = new boolean[]{false};
        List<CapturedCall> openAiCalls = new CopyOnWriteArrayList<>();

        HttpServer mockOpenAi = startMockServer(exchange -> {
            byte[] reqBytes = exchange.getRequestBody().readAllBytes();
            openAiCalls.add(new CapturedCall(
                    exchange.getRequestMethod(),
                    exchange.getRequestURI().getPath(),
                    new String(reqBytes, StandardCharsets.UTF_8)
            ));
            if ("GET".equalsIgnoreCase(exchange.getRequestMethod()) && exchange.getRequestURI().getPath().endsWith("/models")) {
                sendJson(exchange, 200, "{\"data\":[{\"id\":\"gpt-image-1\"}]}");
                return;
            }
            if ("POST".equalsIgnoreCase(exchange.getRequestMethod()) && exchange.getRequestURI().getPath().endsWith("/chat/completions")) {
                String anchorJson = "{\"exactItem\":\"藕粉色一字肩双层连衣裙\",\"silhouetteAndCut\":\"一字肩大领口、前片光滑无中缝\",\"fabricAndColor\":\"低饱和藕粉色哑光垂坠面料\",\"keyDetails\":\"双层荷叶边披肩、收腰抽褶\",\"mustExclude\":\"禁止圆领、禁止项链或包袋\"}";
                sendJson(exchange, 200, objectMapper.writeValueAsString(Map.of(
                        "choices", List.of(Map.of("message", Map.of("content", anchorJson)))
                )));
                return;
            }
            byte[] outBytes = returnAllWhite[0] ? allWhitePng : coloredGarmentPng;
            String b64 = Base64.getEncoder().encodeToString(outBytes);
            sendJson(exchange, 200, "{\"data\":[{\"b64_json\":\"" + b64 + "\"}]}");
        });

        // 5. Mock Bailian DashScope multimodal-generation server
        List<CapturedCall> bailianCalls = new CopyOnWriteArrayList<>();
        HttpServer mockBailian = startMockServer(exchange -> {
            byte[] reqBytes = exchange.getRequestBody().readAllBytes();
            bailianCalls.add(new CapturedCall(
                    exchange.getRequestMethod(),
                    exchange.getRequestURI().getPath(),
                    new String(reqBytes, StandardCharsets.UTF_8)
            ));
            String b64 = Base64.getEncoder().encodeToString(coloredGarmentPng);
            sendJson(exchange, 200, "{\"request_id\":\"req-test-1\",\"output\":{\"choices\":[{\"message\":{\"content\":[{\"image\":\"data:image/png;base64," + b64 + "\"}]}}]}}");
        });

        String originalDashScopeBase = (String) ReflectionTestUtils.getField(dashScopeVtonClient, "dashscopeBaseUrl");
        try {
            String openAiBase = "http://127.0.0.1:" + mockOpenAi.getAddress().getPort() + "/v1";
            String bailianBase = "http://127.0.0.1:" + mockBailian.getAddress().getPort();

            // Configure user A with general image-edit channel
            mockMvc.perform(put("/api/ai-config")
                            .header("Authorization", "Bearer " + tokenA)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "providerName", "openai-relay",
                                    "baseUrl", openAiBase,
                                    "apiKey", "sk-test-flatlay-111",
                                    "visionModel", "gpt-4o",
                                    "chatModel", "gpt-4o-mini",
                                    "imageModel", "gpt-image-1",
                                    "enabled", true,
                                    "vtonEnabled", false
                            ))))
                    .andExpect(status().isOk());

            // 4a. Pure-white studio PNG -> border flood-fill matting produces transparent PNG
            MvcResult resColored = mockMvc.perform(multipart("/api/vision/reconstruct-flatlay")
                            .file(validFile)
                            .param("name", "牛仔背带裤")
                            .param("category", "dress")
                            .param("color", "牛仔蓝")
                            .param("removeWhiteBg", "true")
                            .header("Authorization", "Bearer " + tokenA))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(200))
                    .andExpect(jsonPath("$.data.transparentCutout").value(true))
                    .andExpect(jsonPath("$.data.engineUsed").value("image/gpt-image-1"))
                    .andExpect(jsonPath("$.data.studioImageUrl").isNotEmpty())
                    .andExpect(jsonPath("$.data.whiteBgImageUrl").isNotEmpty())
                    .andReturn();

            String studioUrl = objectMapper.readTree(resColored.getResponse().getContentAsString(StandardCharsets.UTF_8))
                    .path("data").path("studioImageUrl").asText();
            Long userAId = fetchUserId(tokenA);
            StorageService.StoredImage storedCutout = storageService.readUserLocalUpload(userAId, studioUrl);
            assertThat(storedCutout).isNotNull();
            BufferedImage matteImg = ImageIO.read(new ByteArrayInputStream(storedCutout.bytes()));
            int cornerAlpha = (matteImg.getRGB(0, 0) >>> 24) & 0xFF;
            int centerAlpha = (matteImg.getRGB(matteImg.getWidth() / 2, matteImg.getHeight() / 2) >>> 24) & 0xFF;
            assertThat(cornerAlpha).isEqualTo(0);
            assertThat(centerAlpha).isEqualTo(255);
            assertThat(openAiCalls).isNotEmpty();

            // 4b. White-garment safety guard: all-white output must NOT be eaten hollow
            returnAllWhite[0] = true;
            mockMvc.perform(multipart("/api/vision/reconstruct-flatlay")
                            .file(validFile)
                            .param("name", "纯白基础衬衫")
                            .param("category", "top")
                            .param("removeWhiteBg", "true")
                            .header("Authorization", "Bearer " + tokenA))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.transparentCutout").value(false))
                    .andExpect(jsonPath("$.data.studioImageUrl").isNotEmpty());
            returnAllWhite[0] = false;

            // 4c. Validate transparent cutout conditioning (white garment -> neutral gray backdrop, dark -> white)
            byte[] whiteCutoutPng = createTransparentCutoutPng(new Color(248, 248, 248));
            StorageService.ConditioningJpeg whiteCond = storageService.toCutoutConditioningJpeg(whiteCutoutPng);
            assertThat(whiteCond.hasTransparency()).isTrue();
            assertThat(whiteCond.usedGrayBackdrop()).isTrue();
            BufferedImage whiteCondImg = ImageIO.read(new ByteArrayInputStream(whiteCond.bytes()));
            int whiteCornerRgb = whiteCondImg.getRGB(2, 2);
            int wR = (whiteCornerRgb >> 16) & 0xFF;
            int wG = (whiteCornerRgb >> 8) & 0xFF;
            int wB = whiteCornerRgb & 0xFF;
            assertThat(wR).isBetween(215, 240);
            assertThat(wG).isBetween(218, 242);
            assertThat(wB).isBetween(220, 245);

            byte[] darkCutoutPng = createTransparentCutoutPng(new Color(45, 70, 120));
            StorageService.ConditioningJpeg darkCond = storageService.toCutoutConditioningJpeg(darkCutoutPng);
            assertThat(darkCond.hasTransparency()).isTrue();
            assertThat(darkCond.usedGrayBackdrop()).isFalse();
            BufferedImage darkCondImg = ImageIO.read(new ByteArrayInputStream(darkCond.bytes()));
            int darkCornerRgb = darkCondImg.getRGB(2, 2);
            assertThat((darkCornerRgb >> 16) & 0xFF).isGreaterThanOrEqualTo(248);

            // 5. Enable Bailian VTON on user A -> flat-lay reconstruction uses cutout_only (refs=1) + VLM anchor
            ReflectionTestUtils.setField(dashScopeVtonClient, "dashscopeBaseUrl", bailianBase);
            mockMvc.perform(put("/api/ai-config")
                            .header("Authorization", "Bearer " + tokenA)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "providerName", "openai-relay",
                                    "baseUrl", openAiBase,
                                    "visionModel", "gpt-4o",
                                    "chatModel", "gpt-4o-mini",
                                    "imageModel", "gpt-image-1",
                                    "enabled", true,
                                    "vtonEnabled", true,
                                    "vtonModel", "qwen-image-2.1-pro",
                                    "vtonApiKey", "sk-bailian-test-222"
                            ))))
                    .andExpect(status().isOk());

            MockMultipartFile cutoutUpload = new MockMultipartFile("cutoutFile", "dress-cutout.png", "image/png", darkCutoutPng);
            mockMvc.perform(multipart("/api/vision/reconstruct-flatlay")
                            .file(validFile)
                            .file(cutoutUpload)
                            .param("name", "藕粉一字肩连衣裙")
                            .param("category", "dress")
                            .header("Authorization", "Bearer " + tokenA))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.engineUsed").value("dashscope/qwen-image-2.1-pro"))
                    .andExpect(jsonPath("$.data.transparentCutout").value(true));
            assertThat(bailianCalls).hasSize(1);
            JsonNode bailianReq = objectMapper.readTree(bailianCalls.get(0).body());
            JsonNode contentArr = bailianReq.path("input").path("messages").path(0).path("content");
            int imagePartCount = 0;
            String promptText = "";
            for (JsonNode part : contentArr) {
                if (part.has("image")) imagePartCount++;
                if (part.has("text")) promptText = part.path("text").asText("");
            }
            assertThat(imagePartCount).isEqualTo(1);
            assertThat(promptText).contains("图1").doesNotContain("[图1]").contains("一字肩大领口");

            // 6. Custom Studio Sweet Model generation, listing, IDOR tenant isolation & deletion
            MvcResult genModelRes = mockMvc.perform(post("/api/ai-config/custom-models/generate")
                            .header("Authorization", "Bearer " + tokenA)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "archetype", "sweet_pure",
                                    "customPrompt", "梨涡笑眼，空气刘海"
                            ))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.archetype").value("sweet_pure"))
                    .andExpect(jsonPath("$.data.label").value("纯欲甜妹"))
                    .andExpect(jsonPath("$.data.engineUsed").value("dashscope/qwen-image-2.1-pro"))
                    .andReturn();
            String customFilename = objectMapper.readTree(genModelRes.getResponse().getContentAsString(StandardCharsets.UTF_8))
                    .path("data").path("filename").asText();
            assertThat(customFilename).startsWith("custom_model_sweet_pure_");

            // Owner sees it
            mockMvc.perform(get("/api/ai-config/custom-models")
                            .header("Authorization", "Bearer " + tokenA))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data[0].filename").value(customFilename));

            // User B must NOT see User A's custom model or delete it
            mockMvc.perform(get("/api/ai-config/custom-models")
                            .header("Authorization", "Bearer " + tokenB))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data").isEmpty());

            // Invalid traversal filename rejected with 40301
            mockMvc.perform(delete("/api/ai-config/custom-models/not_custom_file.png")
                            .header("Authorization", "Bearer " + tokenB))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value(40301));

            // Owner deletes cleanly
            mockMvc.perform(delete("/api/ai-config/custom-models/" + customFilename)
                            .header("Authorization", "Bearer " + tokenA))
                    .andExpect(status().isOk());

            mockMvc.perform(get("/api/ai-config/custom-models")
                            .header("Authorization", "Bearer " + tokenA))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data").isEmpty());
        } finally {
            ReflectionTestUtils.setField(dashScopeVtonClient, "dashscopeBaseUrl", originalDashScopeBase);
            mockOpenAi.stop(0);
            mockBailian.stop(0);
        }
    }

    private String registerUser(String username) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", username,
                                "nickname", "棚拍测试",
                                "password", "Pass123456!",
                                "defaultCity", "武汉",
                                "loadStarterPack", false
                        ))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").path("token").asText();
    }

    private Long fetchUserId(String token) throws Exception {
        MvcResult res = mockMvc.perform(get("/api/auth/me")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").path("id").asLong();
    }

    private static byte[] createGarmentStudioPng(Color centerColor, boolean fillEntireCanvas) throws IOException {
        BufferedImage img = new BufferedImage(120, 120, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, 120, 120);
        g.setColor(centerColor);
        if (fillEntireCanvas) {
            g.fillRect(0, 0, 120, 120);
        } else {
            g.fillRect(30, 20, 60, 80);
        }
        g.dispose();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(img, "png", baos);
        return baos.toByteArray();
    }

    private static byte[] createTransparentCutoutPng(Color garmentColor) throws IOException {
        BufferedImage img = new BufferedImage(140, 160, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setComposite(AlphaComposite.Clear);
        g.fillRect(0, 0, 140, 160);
        g.setComposite(AlphaComposite.SrcOver);
        g.setColor(garmentColor);
        g.fillRect(35, 30, 70, 100);
        g.dispose();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(img, "png", baos);
        return baos.toByteArray();
    }

    @FunctionalInterface
    private interface ExchangeHandler {
        void handle(HttpExchange exchange) throws IOException;
    }

    private HttpServer startMockServer(ExchangeHandler handler) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", handler::handle);
        server.start();
        return server;
    }

    private void sendJson(HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }
}
