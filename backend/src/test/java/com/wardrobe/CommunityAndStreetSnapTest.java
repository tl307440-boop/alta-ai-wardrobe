package com.wardrobe;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wardrobe.service.SeedDataInitializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CommunityAndStreetSnapTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private SeedDataInitializer seedDataInitializer;

    private String loginAsDemo() throws Exception {
        MvcResult res = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", "demo_user",
                                "password", "Wardrobe2026!"
                        ))))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode root = objectMapper.readTree(res.getResponse().getContentAsString());
        return root.path("data").path("token").asText();
    }

    private String registerAndLogin(String username) throws Exception {
        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", username,
                                "nickname", "测试用户_" + username,
                                "password", "pass123456",
                                "defaultCity", "武汉",
                                "loadStarterPack", false
                        ))))
                .andExpect(status().isOk());
        MvcResult res = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", username,
                                "password", "pass123456"
                        ))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString())
                .path("data").path("token").asText();
    }

    @Test
    void testCommunityFiltersFeedDetailFormulasAndIdorGuards() throws Exception {
        seedDataInitializer.run(null);
        String demoToken = loginAsDemo();
        String otherToken = registerAndLogin("comm_other_" + System.currentTimeMillis());

        // 1. Filters & initial feed seeded with 20 approachable Chinese young-woman posts
        mockMvc.perform(get("/api/community/filters")
                        .header("Authorization", "Bearer " + demoToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.heights").isArray())
                .andExpect(jsonPath("$.data.bodyShapes").isArray());

        MvcResult listRes = mockMvc.perform(get("/api/community/posts")
                        .param("sort", "priority")
                        .param("limit", "30")
                        .header("Authorization", "Bearer " + demoToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(org.hamcrest.Matchers.greaterThanOrEqualTo(20)))
                .andExpect(jsonPath("$.data.posts[0].title").isNotEmpty())
                .andReturn();

        long firstPostId = objectMapper.readTree(listRes.getResponse().getContentAsString())
                .path("data").path("posts").get(0).path("id").asLong();

        // Filter by height & scene
        mockMvc.perform(get("/api/community/posts")
                        .param("heightMax", "162")
                        .param("scene", "约会")
                        .header("Authorization", "Bearer " + demoToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.posts").isArray());

        // 2. Detail includes worn items with external links & persisted comments
        mockMvc.perform(get("/api/community/posts/" + firstPostId)
                        .header("Authorization", "Bearer " + demoToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.wornItems[0].externalLinks[0].url").isNotEmpty())
                .andExpect(jsonPath("$.data.xhsMoreUrl").isNotEmpty());

        // 3. Reject spoofed non-image upload with 40002 & reject data: URL with 40001
        MockMultipartFile fakeImg = new MockMultipartFile(
                "file", "evil.png", "image/png", "not-real-png-bytes".getBytes(StandardCharsets.UTF_8));
        MockMultipartFile payloadPart = new MockMultipartFile(
                "payload", "", "application/json",
                objectMapper.writeValueAsBytes(Map.of("title", "伪造图片测试", "sceneTag", "周末")));
        mockMvc.perform(multipart("/api/community/posts")
                        .file(fakeImg)
                        .file(payloadPart)
                        .header("Authorization", "Bearer " + demoToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40002));

        mockMvc.perform(post("/api/community/posts/from-source")
                        .header("Authorization", "Bearer " + demoToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "title", "禁止DataUrl测试",
                                "coverImageUrl", "data:image/png;base64,AAA"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        // 4. Create real post with valid PNG magic bytes
        byte[] realPngHeader = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D};
        MockMultipartFile realPng = new MockMultipartFile("file", "ootd.png", "image/png", realPngHeader);
        MockMultipartFile validPayload = new MockMultipartFile(
                "payload", "", "application/json",
                objectMapper.writeValueAsBytes(Map.of(
                        "title", "162cm 周末对镜拍测试",
                        "caption", "百褶裙配过膝袜真的很显比例",
                        "sceneTag", "周末",
                        "heightCm", 162)));

        MvcResult createdRes = mockMvc.perform(multipart("/api/community/posts")
                        .file(realPng)
                        .file(validPayload)
                        .header("Authorization", "Bearer " + demoToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.canDelete").value(true))
                .andReturn();
        long createdPostId = objectMapper.readTree(createdRes.getResponse().getContentAsString())
                .path("data").path("id").asLong();

        // 5. Like toggle + Comment add + Cross-user IDOR 40301 guard on delete post/comment
        mockMvc.perform(post("/api/community/posts/" + createdPostId + "/like")
                        .header("Authorization", "Bearer " + otherToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.liked").value(true))
                .andExpect(jsonPath("$.data.likesCount").value(1));

        MvcResult commentRes = mockMvc.perform(post("/api/community/posts/" + createdPostId + "/comments")
                        .header("Authorization", "Bearer " + demoToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("content", "请问百褶裙什么码？"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.canDelete").value(true))
                .andReturn();
        long commentId = objectMapper.readTree(commentRes.getResponse().getContentAsString())
                .path("data").path("id").asLong();

        // Cross-user delete post -> 40301
        mockMvc.perform(delete("/api/community/posts/" + createdPostId)
                        .header("Authorization", "Bearer " + otherToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301));

        // Cross-user delete comment -> 40301
        mockMvc.perform(delete("/api/community/comments/" + commentId)
                        .header("Authorization", "Bearer " + otherToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301));

        // Owner deletes comment & post cleanly
        mockMvc.perform(delete("/api/community/comments/" + commentId)
                        .header("Authorization", "Bearer " + demoToken))
                .andExpect(status().isOk());
        mockMvc.perform(delete("/api/community/posts/" + createdPostId)
                        .header("Authorization", "Bearer " + demoToken))
                .andExpect(status().isOk());

        // 6. Formulas endpoint computes closet ownership & external fallback links
        mockMvc.perform(get("/api/community/formulas")
                        .param("temp", "19")
                        .header("Authorization", "Bearer " + demoToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].totalCount").isNumber())
                .andExpect(jsonPath("$.data[0].slots[0].externalLinks[0].url").isNotEmpty());
    }

    @Test
    void testStreetSnapTightBudgetAlwaysProvides5ExternalLinksAndNoCrossCategoryGarbage() throws Exception {
        seedDataInitializer.run(null);
        String otherToken = registerAndLogin("snap_tight_" + System.currentTimeMillis());

        // Tight budget ¥50 with empty wardrobe: strict catalog returns [] for outerwear/top/bottom/shoes
        // and every item exposes external_fallback + all 5 real external platform links
        MvcResult res = mockMvc.perform(multipart("/api/vision/analyze-inspiration")
                        .param("presetId", "insp-1")
                        .param("budgetLimit", "50")
                        .header("Authorization", "Bearer " + otherToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].matchSource").value("external_fallback"))
                .andExpect(jsonPath("$.data.items[0].searchQuery").isNotEmpty())
                .andExpect(jsonPath("$.data.items[0].externalLinks.length()").value(5))
                .andExpect(jsonPath("$.data.items[0].externalLinks[0].platform").value("taobao"))
                .andExpect(jsonPath("$.data.items[0].externalLinks[2].platform").value("1688"))
                .andExpect(jsonPath("$.data.items[0].externalLinks[4].platform").value("xhs"))
                .andReturn();

        JsonNode root = objectMapper.readTree(res.getResponse().getContentAsString());
        String tbUrl = root.path("data").path("items").get(0).path("externalLinks").get(0).path("url").asText();
        assertThat(tbUrl).contains("s.taobao.com/search").contains("reserve_price");
    }

    @Test
    void testXhsDynamicIngestStrictRealVsFlatlaySeparationAndLazyBreakdown() throws Exception {
        seedDataInitializer.run(null);
        String demoToken = loginAsDemo();
        String otherToken = registerAndLogin("xs_" + (System.currentTimeMillis() % 10000000L));

        byte[] realPngHeader = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D};
        String pngBase64 = "data:image/png;base64," + java.util.Base64.getEncoder().encodeToString(realPngHeader);
        String noteId = "xhs_note_test_" + System.currentTimeMillis();

        // 1. Batch ingest: 1 valid Base64 image + 1 untrusted external URL (blocked by SSRF allowlist)
        mockMvc.perform(post("/api/community/ingest")
                        .header("Authorization", "Bearer " + demoToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "sourcePlatform", "xhs",
                                "batchTag", "对镜拍",
                                "items", java.util.List.of(
                                        Map.of(
                                                "externalNoteId", noteId,
                                                "sourceUrl", "https://www.rednote.com/discovery/item/" + noteId,
                                                "title", "163cm 对镜拍黑丝百褶短裙 + 尖头高跟太绝了",
                                                "authorName", "小圆今天拍什么",
                                                "imageBase64", pngBase64,
                                                "imageWidth", 640,
                                                "imageHeight", 853,
                                                "likesCount", 520
                                        ),
                                        Map.of(
                                                "externalNoteId", "evil_" + noteId,
                                                "title", "SSRF Guard Check",
                                                "coverImageUrl", "http://127.0.0.1:8080/api/health"
                                        )
                                )))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.inserted").value(1))
                .andExpect(jsonPath("$.data.failed").value(1))
                .andExpect(jsonPath("$.data.posts[0].coverImageUrl").value(org.hamcrest.Matchers.startsWith("/uploads/community/")))
                .andExpect(jsonPath("$.data.posts[0].heightCm").value(163))
                .andExpect(jsonPath("$.data.posts[0].breakdownReady").value(false));

        // 2. Deduplication on repeat ingest updates likes without inserting duplicate row
        MvcResult dupRes = mockMvc.perform(post("/api/community/ingest")
                        .header("Authorization", "Bearer " + demoToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "sourcePlatform", "xhs",
                                "items", java.util.List.of(Map.of(
                                        "externalNoteId", noteId,
                                        "title", "163cm 对镜拍黑丝百褶短裙 + 尖头高跟太绝了",
                                        "imageBase64", pngBase64,
                                        "likesCount", 888
                                ))))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.inserted").value(0))
                .andExpect(jsonPath("$.data.updated").value(1))
                .andExpect(jsonPath("$.data.posts[0].likesCount").value(888))
                .andReturn();
        long syncedPostId = objectMapper.readTree(dupRes.getResponse().getContentAsString())
                .path("data").path("posts").get(0).path("id").asLong();

        // 3. Strict separation: sourceType=real MUST exclude seed & flatlay; sourceType=flatlay MUST return only flatlay
        mockMvc.perform(get("/api/community/sync-status")
                        .header("Authorization", "Bearer " + demoToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.usingSeedFallback").value(false))
                .andExpect(jsonPath("$.data.syncedCount").value(org.hamcrest.Matchers.greaterThanOrEqualTo(1)));

        mockMvc.perform(get("/api/community/posts")
                        .param("sourceType", "real")
                        .header("Authorization", "Bearer " + demoToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.usingSeedFallback").value(false))
                .andExpect(jsonPath("$.data.posts[*].sourceType").value(org.hamcrest.Matchers.everyItem(
                        org.hamcrest.Matchers.anyOf(
                                org.hamcrest.Matchers.is("xhs_sync"),
                                org.hamcrest.Matchers.is("ootd_photo")))));

        mockMvc.perform(get("/api/community/posts")
                        .param("sourceType", "flatlay")
                        .header("Authorization", "Bearer " + demoToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.posts.length()").value(org.hamcrest.Matchers.greaterThanOrEqualTo(6)))
                .andExpect(jsonPath("$.data.posts[*].sourceType").value(org.hamcrest.Matchers.everyItem(
                        org.hamcrest.Matchers.is("flatlay"))));

        // 4. Lazy AI breakdown + caching + external 5-platform links + clean state isolation across users
        mockMvc.perform(post("/api/community/posts/" + syncedPostId + "/breakdown")
                        .header("Authorization", "Bearer " + demoToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.cached").value(false))
                .andExpect(jsonPath("$.data.wornItems.length()").value(org.hamcrest.Matchers.greaterThanOrEqualTo(2)))
                .andExpect(jsonPath("$.data.wornItems[0].externalLinks.length()").value(5));

        mockMvc.perform(post("/api/community/posts/" + syncedPostId + "/breakdown")
                        .header("Authorization", "Bearer " + otherToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.cached").value(true))
                .andExpect(jsonPath("$.data.wornItems[0].matchedWardrobeName").value(org.hamcrest.Matchers.nullValue()));

        // 5. Deleting synced post acts as tombstone: repeat ingest skips it
        mockMvc.perform(delete("/api/community/posts/" + syncedPostId)
                        .header("Authorization", "Bearer " + demoToken))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/community/ingest")
                        .header("Authorization", "Bearer " + demoToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "items", java.util.List.of(Map.of(
                                        "externalNoteId", noteId,
                                        "title", "Deleted Tombstone Check",
                                        "imageBase64", pngBase64
                                ))))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.inserted").value(0))
                .andExpect(jsonPath("$.data.skipped").value(1));
    }
}
