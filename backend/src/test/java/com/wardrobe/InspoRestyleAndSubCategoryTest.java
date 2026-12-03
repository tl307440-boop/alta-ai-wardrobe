package com.wardrobe;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wardrobe.model.dto.CommunityDto;
import com.wardrobe.model.dto.OutfitDto;
import com.wardrobe.model.entity.SysUser;
import com.wardrobe.model.entity.WardrobeItem;
import com.wardrobe.mapper.SysUserMapper;
import com.wardrobe.mapper.WardrobeItemMapper;
import com.wardrobe.service.CommunityService;
import com.wardrobe.service.OutfitRecommendationService;
import com.wardrobe.service.SeedDataInitializer;
import com.wardrobe.service.VisionRecognitionService;
import com.wardrobe.service.WardrobeService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class InspoRestyleAndSubCategoryTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private SeedDataInitializer seedDataInitializer;

    @Autowired
    private WardrobeService wardrobeService;

    @Autowired
    private VisionRecognitionService visionRecognitionService;

    @Autowired
    private CommunityService communityService;

    @Autowired
    private OutfitRecommendationService outfitRecommendationService;

    @Autowired
    private SysUserMapper sysUserMapper;

    @Autowired
    private WardrobeItemMapper wardrobeItemMapper;

    private Long createTestUser(String username) throws Exception {
        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", username,
                                "nickname", username,
                                "password", "pass123456",
                                "defaultCity", "武汉",
                                "loadStarterPack", false
                        ))))
                .andExpect(status().isOk());
        SysUser user = sysUserMapper.selectOne(
                new LambdaQueryWrapper<SysUser>().eq(SysUser::getUsername, username));
        return user.getId();
    }

    private WardrobeItem insertItem(Long userId, String name, String category, String subCategory, String color, String svgType, String styleTagsJson) {
        WardrobeItem item = new WardrobeItem();
        item.setUserId(userId);
        item.setName(name);
        item.setCategory(category);
        item.setSubCategory(subCategory);
        item.setColor(color);
        item.setColorHex("#262628");
        item.setSeason("spring,autumn");
        item.setThickness(2);
        item.setStyleTags(styleTagsJson);
        item.setSvgType(svgType);
        item.setProcessedImageUrl("svg://" + svgType);
        item.setSourceType("manual");
        item.setWearCount(1);
        wardrobeItemMapper.insert(item);
        return item;
    }

    @Test
    void testRefineCategoryMapsHosieryAndHairAccessoriesToAccessory() {
        assertThat(wardrobeService.refineCategory("bottom", null, "薄荷绿过膝袜", ""))
                .isEqualTo("accessory");
        assertThat(wardrobeService.refineCategory("bottom", "丝袜/过膝袜", "透肤黑丝袜", ""))
                .isEqualTo("accessory");
        assertThat(wardrobeService.refineCategory("top", null, "银色蝴蝶结发夹", ""))
                .isEqualTo("accessory");
        assertThat(wardrobeService.refineCategory("accessory", "链条包", "黑色链条腋下包", ""))
                .isEqualTo("bag");
    }

    @Test
    void testAccessoryAndBottomSubTypeIsolationInWardrobeMatching() {
        WardrobeItem whiteSocks = new WardrobeItem();
        whiteSocks.setId(1L);
        whiteSocks.setName("白色堆堆袜");
        whiteSocks.setCategory("accessory");
        whiteSocks.setSubCategory("丝袜/过膝袜");
        whiteSocks.setColor("纯白");
        whiteSocks.setSvgType("tote_bag");

        WardrobeItem necklace = new WardrobeItem();
        necklace.setId(2L);
        necklace.setName("金属三角项链");
        necklace.setCategory("accessory");
        necklace.setSubCategory("项链/颈饰");
        necklace.setColor("银色");
        necklace.setSvgType("tote_bag");

        WardrobeItem jeans = new WardrobeItem();
        jeans.setId(3L);
        jeans.setName("深蓝直筒牛仔裤");
        jeans.setCategory("bottom");
        jeans.setSubCategory("牛仔裤");
        jeans.setColor("深蓝");
        jeans.setSvgType("jeans");

        WardrobeItem blackHeels = new WardrobeItem();
        blackHeels.setId(4L);
        blackHeels.setName("黑色尖头高跟鞋");
        blackHeels.setCategory("shoes");
        blackHeels.setSubCategory("高跟鞋");
        blackHeels.setColor("炭黑");
        blackHeels.setSvgType("loafers");

        List<WardrobeItem> wardrobe = List.of(whiteSocks, necklace, jeans, blackHeels);

        // Must NOT match pearl earrings to socks, hairclip to necklace, or denim skirt to straight jeans
        assertThat(visionRecognitionService.matchWornItemToWardrobe(
                wardrobe, "accessory", "耳环/耳饰", "珍珠耳环", "白色", "tote_bag")).isNull();
        assertThat(visionRecognitionService.matchWornItemToWardrobe(
                wardrobe, "accessory", "发饰/发夹", "银色蝴蝶结发夹", "银色", "tote_bag")).isNull();
        assertThat(visionRecognitionService.matchWornItemToWardrobe(
                wardrobe, "bottom", "半身短裙", "深蓝色高腰牛仔短裙", "深蓝色", "jeans")).isNull();

        // MUST match compatible hosiery (white socks) and compatible black heels
        VisionRecognitionService.MatchScoreResult sockMatch = visionRecognitionService.matchWornItemToWardrobe(
                wardrobe, "accessory", "丝袜/过膝袜", "白色中筒堆堆袜", "纯白", "tote_bag");
        assertThat(sockMatch).isNotNull();
        assertThat(sockMatch.itemId()).isEqualTo(1L);

        VisionRecognitionService.MatchScoreResult heelMatch = visionRecognitionService.matchWornItemToWardrobe(
                wardrobe, "shoes", "高跟鞋", "黑色漆皮高跟鞋", "黑色", "loafers");
        assertThat(heelMatch).isNotNull();
        assertThat(heelMatch.itemId()).isEqualTo(4L);
    }

    @Test
    void testRecordRestyleReturnsCoverAndReferencePiecesWithoutCasualTrigger() throws Exception {
        seedDataInitializer.run(null);
        Long userId = createTestUser("restyle_meta_" + System.currentTimeMillis());

        CommunityDto.FeedResponse feed = communityService.listPosts(
                userId, null, null, null, null, null, null, null, null, null, false, false, "priority", 0, 10);
        assertThat(feed.getPosts()).isNotEmpty();
        Long postId = feed.getPosts().get(0).getId();

        CommunityDto.RestyleVo restyle = communityService.recordRestyle(userId, postId);
        assertThat(restyle.getPostId()).isEqualTo(postId);
        assertThat(restyle.getPromptQuery()).doesNotContain("日常分享");
        assertThat(restyle.getCoverImageUrl()).isNotBlank();
        assertThat(restyle.getReferencePieces()).isNotNull();
    }

    @Test
    void testInspirationRestyleMatchesTargetColorsAndRecordsMissingSignaturePieces() throws Exception {
        Long userId = createTestUser("restyle_match_" + System.currentTimeMillis());

        // Decoy beige/brown casual items that old casual_retro trigger used to pick
        WardrobeItem beigeSweater = insertItem(userId, "米白麻花针织毛衣", "top", "针织衫", "米白", "cardigan", "[\"温柔韩系\",\"日常\"]");
        WardrobeItem brownBag = insertItem(userId, "焦糖棕手提包", "bag", "手提包", "焦糖棕", "crossbody_bag", "[\"复古休闲\"]");
        WardrobeItem whiteMaryJanes = insertItem(userId, "白色玛丽珍平底鞋", "shoes", "单鞋", "纯白", "loafers", "[\"日常\"]");

        // Actual matching dark pieces for the inspiration look
        WardrobeItem blackCardigan = insertItem(userId, "黑色短款针织开衫", "outerwear", "针织开衫", "炭黑", "cardigan", "[\"纯欲\"]");
        WardrobeItem darkSkirt = insertItem(userId, "深色高腰百褶短裙", "bottom", "半身短裙", "炭黑", "pleated_skirt", "[\"纯欲\"]");
        WardrobeItem blackHeels = insertItem(userId, "黑色尖头细高跟鞋", "shoes", "高跟鞋", "炭黑", "loafers", "[\"约会\"]");

        OutfitDto.ReferencePieceInput refCardigan = new OutfitDto.ReferencePieceInput();
        refCardigan.setCategory("outerwear");
        refCardigan.setSubCategory("针织开衫");
        refCardigan.setName("黑色短款针织开衫");
        refCardigan.setColor("黑色");

        OutfitDto.ReferencePieceInput refSkirt = new OutfitDto.ReferencePieceInput();
        refSkirt.setCategory("bottom");
        refSkirt.setSubCategory("半身短裙");
        refSkirt.setName("黑色高腰短裙");
        refSkirt.setColor("黑色");

        OutfitDto.ReferencePieceInput refSocks = new OutfitDto.ReferencePieceInput();
        refSocks.setCategory("accessory");
        refSocks.setSubCategory("丝袜/过膝袜");
        refSocks.setName("薄荷绿过膝袜");
        refSocks.setColor("薄荷绿");
        refSocks.setColorHex("#7FD8BE");

        OutfitDto.ReferencePieceInput refHeels = new OutfitDto.ReferencePieceInput();
        refHeels.setCategory("shoes");
        refHeels.setSubCategory("高跟鞋");
        refHeels.setName("黑色漆皮高跟鞋");
        refHeels.setColor("黑色");

        OutfitDto.RecommendRequest req = new OutfitDto.RecommendRequest();
        req.setTriggerType("inspiration_restyle");
        req.setUserQuery("复刻「测试博主」灵感穿搭（黑色开衫 + 黑色短裙 + 薄荷绿过膝袜 + 黑色高跟鞋）");
        req.setInspirationImageUrl("/community/look-06.jpg");
        req.setReferencePieces(List.of(refCardigan, refSkirt, refSocks, refHeels));

        OutfitDto.PlanVo plan = outfitRecommendationService.recommend(userId, req);
        assertThat(plan.getInspirationImageUrl()).isEqualTo("/community/look-06.jpg");

        List<Long> ownedIds = plan.getSlots().stream()
                .filter(s -> !s.isMissing() && s.getItem() != null)
                .map(s -> s.getItem().getId())
                .toList();
        assertThat(ownedIds).containsExactlyInAnyOrder(blackCardigan.getId(), darkSkirt.getId(), blackHeels.getId());
        assertThat(ownedIds).doesNotContain(beigeSweater.getId(), brownBag.getId(), whiteMaryJanes.getId());

        // Mint green over-the-knee socks are absent in closet, so they should appear in missingItems
        assertThat(plan.getMissingItems()).isNotEmpty();
        assertThat(plan.getMissingItems().stream().map(OutfitDto.MissingSlotVo::getName))
                .anyMatch(n -> n.contains("薄荷绿过膝袜"));
    }
}
