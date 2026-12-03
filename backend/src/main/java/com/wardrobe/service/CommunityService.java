package com.wardrobe.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.wardrobe.common.BusinessException;
import com.wardrobe.common.ErrorCode;
import com.wardrobe.common.ExternalSearchLinkBuilder;
import com.wardrobe.common.JsonUtils;
import com.wardrobe.mapper.*;
import com.wardrobe.model.dto.CommunityDto;
import com.wardrobe.model.dto.VisionDto;
import com.wardrobe.model.dto.WardrobeDto;
import com.wardrobe.model.entity.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class CommunityService {

    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final DateTimeFormatter SYNC_FMT = DateTimeFormatter.ofPattern("MM-dd HH:mm");
    private static final Pattern HEIGHT_CM_PATTERN = Pattern.compile("(?:身高\\s*|\\b)(1[4-8]\\d)\\s*(?:cm|厘米)", Pattern.CASE_INSENSITIVE);
    private static final Pattern XHS_NOTE_ID_PATTERN = Pattern.compile("/(?:explore|discovery/item)/([a-zA-Z0-9]{12,40})");

    private final CommunityPostMapper postMapper;
    private final CommunityLikeMapper likeMapper;
    private final CommunityCommentMapper commentMapper;
    private final WardrobeItemMapper wardrobeItemMapper;
    private final OutfitPlanMapper outfitPlanMapper;
    private final SysUserMapper sysUserMapper;
    private final PreferenceService preferenceService;
    private final WardrobeService wardrobeService;
    private final StorageService storageService;
    private final VisionRecognitionService visionRecognitionService;
    private final JsonUtils jsonUtils;

    public CommunityDto.FiltersVo getFilters(Long userId) {
        UserPreference pref = preferenceService.getOrCreateEntity(userId);
        List<CommunityPost> published = postMapper.selectList(
                new LambdaQueryWrapper<CommunityPost>().eq(CommunityPost::getStatus, "PUBLISHED"));

        int h158 = 0, h158_165 = 0, h166_172 = 0, h172plus = 0;
        Map<String, Integer> bodyCounts = new LinkedHashMap<>();
        Map<String, Integer> sceneCounts = new LinkedHashMap<>();
        int ootdCount = 0, flatlayCount = 0;

        for (CommunityPost p : published) {
            Integer h = p.getHeightCm();
            if (h != null) {
                if (h < 158) h158++;
                else if (h <= 165) h158_165++;
                else if (h <= 172) h166_172++;
                else h172plus++;
            }
            if (p.getBodyShape() != null && !p.getBodyShape().isBlank()) {
                bodyCounts.merge(p.getBodyShape(), 1, Integer::sum);
            }
            if (p.getSceneTag() != null && !p.getSceneTag().isBlank()) {
                sceneCounts.merge(p.getSceneTag(), 1, Integer::sum);
            }
            if ("flatlay".equalsIgnoreCase(p.getSourceType())) flatlayCount++;
            else ootdCount++;
        }

        List<CommunityDto.FacetOption> heights = List.of(
                facet("<158", "158cm 以下", h158),
                facet("158-165", "158 - 165cm", h158_165),
                facet("166-172", "166 - 172cm", h166_172),
                facet(">172", "172cm 以上", h172plus)
        );
        List<CommunityDto.FacetOption> bodyShapes = bodyCounts.entrySet().stream()
                .map(e -> facet(e.getKey(), e.getKey(), e.getValue()))
                .collect(Collectors.toList());
        List<CommunityDto.FacetOption> scenes = sceneCounts.entrySet().stream()
                .map(e -> facet(e.getKey(), e.getKey(), e.getValue()))
                .collect(Collectors.toList());
        List<CommunityDto.FacetOption> sourceTypes = List.of(
                facet("ootd", "上身实穿", ootdCount),
                facet("flatlay", "平铺拼贴", flatlayCount)
        );

        return CommunityDto.FiltersVo.builder()
                .heights(heights)
                .bodyShapes(bodyShapes)
                .scenes(scenes)
                .sourceTypes(sourceTypes)
                .userHeightCm(pref.getHeightCm())
                .userBodyShape(pref.getBodyShape())
                .userColorSeason(pref.getColorSeason())
                .userCity(pref.getDefaultCity())
                .build();
    }

    public CommunityDto.FeedResponse listPosts(Long userId,
                                               Integer heightMin,
                                               Integer heightMax,
                                               String bodyShape,
                                               String colorSeason,
                                               String scene,
                                               String sourceType,
                                               Integer temp,
                                               String tag,
                                               String q,
                                               boolean likedOnly,
                                               boolean mineOnly,
                                               String sort,
                                               int offset,
                                               int limit) {
        UserPreference pref = preferenceService.getOrCreateEntity(userId);
        Set<Long> likedIds = likeMapper.selectList(
                        new LambdaQueryWrapper<CommunityLike>().eq(CommunityLike::getUserId, userId))
                .stream().map(CommunityLike::getPostId).collect(Collectors.toSet());

        Map<Long, Long> likes7dMap = new HashMap<>();
        LocalDateTime sevenDaysAgo = LocalDateTime.now().minusDays(7);
        likeMapper.selectList(new LambdaQueryWrapper<CommunityLike>()
                        .ge(CommunityLike::getCreatedAt, sevenDaysAgo))
                .forEach(l -> likes7dMap.merge(l.getPostId(), 1L, Long::sum));

        List<CommunityPost> all = postMapper.selectList(
                new LambdaQueryWrapper<CommunityPost>().eq(CommunityPost::getStatus, "PUBLISHED"));

        long genuineRealCount = all.stream().filter(this::isGenuineRealPost).count();
        boolean usingSeedFallback = genuineRealCount == 0;
        int syncedCount = (int) all.stream().filter(p -> "xhs_sync".equalsIgnoreCase(p.getSourceType())).count();
        String lastSyncedAt = all.stream()
                .map(CommunityPost::getSyncedAt)
                .filter(Objects::nonNull)
                .max(LocalDateTime::compareTo)
                .map(t -> t.format(SYNC_FMT))
                .orElse(null);

        String bodyFilter = trimLower(bodyShape);
        String seasonFilter = trimLower(colorSeason);
        String sceneFilter = trimLower(scene);
        String sourceFilter = trimLower(sourceType);
        String tagFilter = trimLower(tag);
        String qFilter = trimLower(q);
        boolean realTabMode = "real".equals(sourceFilter);

        List<CommunityPost> matched = all.stream()
                .filter(p -> !likedOnly || likedIds.contains(p.getId()))
                .filter(p -> !mineOnly || userId.equals(p.getUserId()))
                .filter(p -> heightMin == null || (p.getHeightCm() != null && p.getHeightCm() >= heightMin))
                .filter(p -> heightMax == null || (p.getHeightCm() != null && p.getHeightCm() <= heightMax))
                .filter(p -> bodyFilter.isEmpty() || containsIgnoreCase(p.getBodyShape(), bodyFilter))
                .filter(p -> seasonFilter.isEmpty() || containsIgnoreCase(p.getColorSeason(), seasonFilter))
                .filter(p -> sceneFilter.isEmpty() || containsIgnoreCase(p.getSceneTag(), sceneFilter))
                .filter(p -> realTabMode
                        ? (usingSeedFallback ? !"flatlay".equalsIgnoreCase(p.getSourceType()) : isGenuineRealPost(p))
                        : matchesSourceType(p.getSourceType(), sourceFilter))
                .filter(p -> temp == null || p.getWeatherTemp() == null || Math.abs(p.getWeatherTemp() - temp) <= 6)
                .filter(p -> tagFilter.isEmpty() || matchesTag(p, tagFilter))
                .filter(p -> qFilter.isEmpty() || matchesQuery(p, qFilter))
                .collect(Collectors.toList());

        String sortMode = sort != null ? sort.trim().toLowerCase(Locale.ROOT) : "priority";
        if ("latest".equals(sortMode)) {
            matched.sort(Comparator.comparing((CommunityPost p) -> p.getSyncedAt() != null ? p.getSyncedAt() : p.getCreatedAt(),
                    Comparator.nullsLast(Comparator.reverseOrder())).thenComparing(CommunityPost::getId, Comparator.reverseOrder()));
        } else if ("hot7d".equals(sortMode)) {
            matched.sort((a, b) -> Long.compare(
                    (b.getLikesCount() != null ? b.getLikesCount() : 0) + likes7dMap.getOrDefault(b.getId(), 0L) * 5,
                    (a.getLikesCount() != null ? a.getLikesCount() : 0) + likes7dMap.getOrDefault(a.getId(), 0L) * 5));
        } else {
            Integer refTemp = temp != null ? temp : 20;
            matched.sort((a, b) -> Double.compare(
                    scorePriority(b, pref, refTemp, realTabMode && !usingSeedFallback),
                    scorePriority(a, pref, refTemp, realTabMode && !usingSeedFallback)));
        }

        List<WardrobeItem> viewerWardrobe = wardrobeItemMapper.selectList(
                new LambdaQueryWrapper<WardrobeItem>()
                        .eq(WardrobeItem::getUserId, userId)
                        .and(w -> w.isNull(WardrobeItem::getSourceType)
                                .or()
                                .ne(WardrobeItem::getSourceType, WardrobeService.SOURCE_REMIX_DRAFT)));

        int total = matched.size();
        int safeOffset = Math.max(0, offset);
        int safeLimit = Math.max(1, Math.min(60, limit));
        List<CommunityDto.PostSummaryVo> page = matched.stream()
                .skip(safeOffset)
                .limit(safeLimit)
                .map(p -> toSummaryVo(p, userId, pref, likedIds.contains(p.getId()), viewerWardrobe))
                .collect(Collectors.toList());

        String xhsKw = !qFilter.isEmpty() ? q.trim() : (!tagFilter.isEmpty() ? tag.trim() : "对镜拍 黑丝高跟 纯欲穿搭");
        return CommunityDto.FeedResponse.builder()
                .posts(page)
                .total(total)
                .likedCount(likedIds.size())
                .usingSeedFallback(usingSeedFallback)
                .syncedCount(syncedCount)
                .lastSyncedAt(lastSyncedAt)
                .xhsMoreUrl(ExternalSearchLinkBuilder.xhsSearchUrl(xhsKw))
                .build();
    }

    public CommunityDto.PostDetailVo getPostDetail(Long userId, Long postId) {
        CommunityPost post = requirePublishedPost(postId);
        UserPreference pref = preferenceService.getOrCreateEntity(userId);
        boolean liked = likeMapper.selectCount(new LambdaQueryWrapper<CommunityLike>()
                .eq(CommunityLike::getUserId, userId)
                .eq(CommunityLike::getPostId, postId)) > 0;

        List<CommunityDto.CommentVo> comments = commentMapper.selectList(
                        new LambdaQueryWrapper<CommunityComment>()
                                .eq(CommunityComment::getPostId, postId)
                                .orderByDesc(CommunityComment::getCreatedAt))
                .stream()
                .map(c -> CommunityDto.CommentVo.builder()
                        .id(c.getId())
                        .postId(c.getPostId())
                        .userId(c.getUserId())
                        .authorName(c.getAuthorName())
                        .content(c.getContent())
                        .canDelete(userId.equals(c.getUserId()))
                        .createdAt(c.getCreatedAt() != null ? c.getCreatedAt().format(TIME_FMT) : "")
                        .build())
                .collect(Collectors.toList());

        Set<Long> likedIds = likeMapper.selectList(
                        new LambdaQueryWrapper<CommunityLike>().eq(CommunityLike::getUserId, userId))
                .stream().map(CommunityLike::getPostId).collect(Collectors.toSet());

        List<CommunityPost> others = postMapper.selectList(
                new LambdaQueryWrapper<CommunityPost>()
                        .eq(CommunityPost::getStatus, "PUBLISHED")
                        .ne(CommunityPost::getId, postId));
        others.sort((a, b) -> {
            int sa = (Objects.equals(a.getSceneTag(), post.getSceneTag()) ? 20 : 0)
                    + (a.getHeightCm() != null && post.getHeightCm() != null && Math.abs(a.getHeightCm() - post.getHeightCm()) <= 5 ? 15 : 0);
            int sb = (Objects.equals(b.getSceneTag(), post.getSceneTag()) ? 20 : 0)
                    + (b.getHeightCm() != null && post.getHeightCm() != null && Math.abs(b.getHeightCm() - post.getHeightCm()) <= 5 ? 15 : 0);
            return Integer.compare(sb, sa);
        });
        List<WardrobeItem> viewerWardrobe = wardrobeItemMapper.selectList(
                new LambdaQueryWrapper<WardrobeItem>()
                        .eq(WardrobeItem::getUserId, userId)
                        .and(w -> w.isNull(WardrobeItem::getSourceType)
                                .or()
                                .ne(WardrobeItem::getSourceType, WardrobeService.SOURCE_REMIX_DRAFT)));

        List<CommunityDto.PostSummaryVo> related = others.stream()
                .limit(4)
                .map(p -> toSummaryVo(p, userId, pref, likedIds.contains(p.getId()), viewerWardrobe))
                .collect(Collectors.toList());

        CommunityDto.PostSummaryVo base = toSummaryVo(post, userId, pref, liked, viewerWardrobe);
        String xhsKw = (post.getSceneTag() != null ? post.getSceneTag() : "日常")
                + " " + (post.getBodyShape() != null ? post.getBodyShape() : "") + " 穿搭";

        return CommunityDto.PostDetailVo.builder()
                .id(base.getId())
                .userId(base.getUserId())
                .authorName(base.getAuthorName())
                .authorAvatar(base.getAuthorAvatar())
                .sourceType(base.getSourceType())
                .title(base.getTitle())
                .caption(base.getCaption())
                .coverImageUrl(base.getCoverImageUrl())
                .gender(base.getGender())
                .heightCm(base.getHeightCm())
                .weightKg(base.getWeightKg())
                .bodyShape(base.getBodyShape())
                .colorSeason(base.getColorSeason())
                .city(base.getCity())
                .weatherTemp(base.getWeatherTemp())
                .sceneTag(base.getSceneTag())
                .budgetTotal(base.getBudgetTotal())
                .hashtags(base.getHashtags())
                .wornItems(base.getWornItems())
                .likesCount(base.getLikesCount())
                .commentsCount(comments.size())
                .restylesCount(base.getRestylesCount())
                .liked(base.isLiked())
                .canDelete(base.isCanDelete())
                .heightDiffCm(base.getHeightDiffCm())
                .matchHint(base.getMatchHint())
                .sourcePlatform(base.getSourcePlatform())
                .externalNoteId(base.getExternalNoteId())
                .sourceUrl(base.getSourceUrl())
                .imageWidth(base.getImageWidth())
                .imageHeight(base.getImageHeight())
                .syncedAt(base.getSyncedAt())
                .breakdownReady(base.isBreakdownReady())
                .createdAt(base.getCreatedAt())
                .comments(comments)
                .relatedPosts(related)
                .xhsMoreUrl(ExternalSearchLinkBuilder.xhsSearchUrl(xhsKw))
                .build();
    }

    @Transactional
    public CommunityDto.PostDetailVo createPost(Long userId, MultipartFile file, CommunityDto.CreatePostRequest req) {
        if (req == null || req.getTitle() == null || req.getTitle().isBlank()) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "请填写穿搭标题");
        }
        String title = req.getTitle().trim();
        if (title.length() > 120) {
            title = title.substring(0, 120);
        }

        SysUser user = sysUserMapper.selectById(userId);
        UserPreference pref = preferenceService.getOrCreateEntity(userId);

        String coverUrl;
        String sourceType = (req.getSourceType() != null && !req.getSourceType().isBlank())
                ? req.getSourceType().trim() : "ootd_photo";

        if (file != null && !file.isEmpty()) {
            StorageService.StoredImage stored = storageService.validateAndStoreImage(userId, file, "comm");
            coverUrl = stored.url();
        } else if (req.getCoverImageUrl() != null && !req.getCoverImageUrl().isBlank()) {
            coverUrl = validateSafeCoverUrl(req.getCoverImageUrl().trim());
        } else if (req.getPlanId() != null) {
            OutfitPlan plan = outfitPlanMapper.selectById(req.getPlanId());
            if (plan == null) {
                throw new BusinessException(ErrorCode.NOT_FOUND, "关联搭配方案不存在");
            }
            if (!userId.equals(plan.getUserId())) {
                throw new BusinessException(ErrorCode.FORBIDDEN, "无权分享他人的搭配方案");
            }
            if (plan.getTryOnImageUrl() != null && isAllowedStaticOrUploadUrl(plan.getTryOnImageUrl())) {
                coverUrl = plan.getTryOnImageUrl();
                if ("ootd_photo".equals(sourceType)) sourceType = "tryon";
            } else {
                coverUrl = "/alta/pieces/cream-blazer.webp";
                sourceType = "flatlay";
            }
        } else {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "请上传实拍图片或选择已有搭配方案/试穿图");
        }

        List<CommunityDto.WornItemVo> wornItems = req.getWornItems() != null
                ? new ArrayList<>(req.getWornItems())
                : new ArrayList<>();
        BigDecimal computedBudget = req.getBudgetTotal();

        if (wornItems.isEmpty() && req.getPlanId() != null) {
            OutfitPlan plan = outfitPlanMapper.selectById(req.getPlanId());
            if (plan != null && userId.equals(plan.getUserId())) {
                List<Long> itemIds = jsonUtils.toLongList(plan.getItemIds());
                if (!itemIds.isEmpty()) {
                    List<WardrobeItem> items = wardrobeItemMapper.selectBatchIds(itemIds);
                    BigDecimal sum = BigDecimal.ZERO;
                    for (WardrobeItem item : items) {
                        if (!userId.equals(item.getUserId())) continue;
                        if (item.getPrice() != null) sum = sum.add(item.getPrice());
                        wornItems.add(CommunityDto.WornItemVo.builder()
                                .id("wi-" + item.getId())
                                .name(item.getName())
                                .category(item.getCategory())
                                .slotLabel(categoryLabel(item.getCategory()))
                                .color(item.getColor())
                                .colorHex(item.getColorHex())
                                .size("均码")
                                .price(item.getPrice())
                                .brand("我的衣橱")
                                .imageUrl(item.getProcessedImageUrl())
                                .svgType(item.getSvgType())
                                .build());
                    }
                    if (computedBudget == null && sum.compareTo(BigDecimal.ZERO) > 0) {
                        computedBudget = sum;
                    }
                }
            }
        }

        String displayName = (user != null && user.getNickname() != null && !user.getNickname().isBlank())
                ? user.getNickname() : (user != null ? user.getUsername() : "智搭用户");

        CommunityPost post = new CommunityPost();
        post.setUserId(userId);
        post.setAuthorName(displayName);
        post.setAuthorAvatar(user != null ? user.getAvatarUrl() : null);
        post.setSourceType(sourceType);
        post.setTitle(title);
        post.setCaption(req.getCaption() != null ? req.getCaption().trim() : "");
        post.setCoverImageUrl(coverUrl);
        post.setGender(req.getGender() != null && !req.getGender().isBlank() ? req.getGender().trim() : "womens");
        post.setHeightCm(req.getHeightCm() != null ? req.getHeightCm() : pref.getHeightCm());
        post.setWeightKg(req.getWeightKg());
        post.setBodyShape(req.getBodyShape() != null && !req.getBodyShape().isBlank() ? req.getBodyShape() : pref.getBodyShape());
        post.setColorSeason(req.getColorSeason() != null && !req.getColorSeason().isBlank() ? req.getColorSeason() : pref.getColorSeason());
        post.setCity(req.getCity() != null && !req.getCity().isBlank() ? req.getCity() : pref.getDefaultCity());
        post.setWeatherTemp(req.getWeatherTemp() != null ? req.getWeatherTemp() : 20);
        post.setSceneTag(req.getSceneTag() != null && !req.getSceneTag().isBlank() ? req.getSceneTag() : "日常通勤");
        post.setBudgetTotal(computedBudget);
        post.setHashtagsJson(jsonUtils.toJson(req.getHashtags() != null ? req.getHashtags() : List.of("日常分享")));
        post.setWornItemsJson(jsonUtils.toJson(wornItems));
        post.setLikesCount(0);
        post.setCommentsCount(0);
        post.setRestylesCount(0);
        post.setStatus("PUBLISHED");
        post.setCreatedAt(LocalDateTime.now());
        post.setUpdatedAt(LocalDateTime.now());
        postMapper.insert(post);

        return getPostDetail(userId, post.getId());
    }

    @Transactional
    public CommunityDto.BatchIngestVo ingestExternalPosts(Long userId, CommunityDto.BatchIngestRequest req) {
        if (req == null || req.getItems() == null || req.getItems().isEmpty()) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "同步列表不能为空");
        }
        if (req.getItems().size() > 50) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "单次最多同步 50 条穿搭素材");
        }
        String defaultPlatform = (req.getSourcePlatform() != null && !req.getSourcePlatform().isBlank())
                ? req.getSourcePlatform().trim().toLowerCase(Locale.ROOT) : "xhs";
        String batchTag = req.getBatchTag() != null ? req.getBatchTag().trim() : "";

        UserPreference pref = preferenceService.getOrCreateEntity(userId);
        List<WardrobeItem> viewerWardrobe = wardrobeItemMapper.selectList(
                new LambdaQueryWrapper<WardrobeItem>()
                        .eq(WardrobeItem::getUserId, userId)
                        .and(w -> w.isNull(WardrobeItem::getSourceType)
                                .or()
                                .ne(WardrobeItem::getSourceType, WardrobeService.SOURCE_REMIX_DRAFT)));

        int inserted = 0;
        int updated = 0;
        int skipped = 0;
        int failed = 0;
        List<String> errors = new ArrayList<>();
        List<CommunityDto.PostSummaryVo> resultPosts = new ArrayList<>();
        LocalDateTime now = LocalDateTime.now();

        for (CommunityDto.IngestItemRequest item : req.getItems()) {
            if (item == null) continue;
            try {
                String platform = (item.getSourcePlatform() != null && !item.getSourcePlatform().isBlank())
                        ? item.getSourcePlatform().trim().toLowerCase(Locale.ROOT) : defaultPlatform;
                String safeSourceUrl = sanitizeExternalSourceUrl(item.getSourceUrl());
                String noteId = resolveExternalNoteId(item, safeSourceUrl);

                CommunityPost existing = postMapper.selectOne(new LambdaQueryWrapper<CommunityPost>()
                        .eq(CommunityPost::getExternalNoteId, noteId)
                        .last("LIMIT 1"));

                if (existing != null) {
                    if ("DELETED".equalsIgnoreCase(existing.getStatus())) {
                        skipped++;
                        continue;
                    }
                    boolean dirty = false;
                    int incomingLikes = item.getLikesCount() != null ? Math.max(0, item.getLikesCount()) : 0;
                    if (existing.getLikesCount() == null || incomingLikes > existing.getLikesCount()) {
                        existing.setLikesCount(incomingLikes);
                        dirty = true;
                    }
                    if ((existing.getSourceUrl() == null || existing.getSourceUrl().isBlank()) && safeSourceUrl != null) {
                        existing.setSourceUrl(safeSourceUrl);
                        dirty = true;
                    }
                    if ((existing.getImageWidth() == null || existing.getImageWidth() <= 0)
                            && item.getImageWidth() != null && item.getImageWidth() > 0) {
                        existing.setImageWidth(item.getImageWidth());
                        existing.setImageHeight(item.getImageHeight());
                        dirty = true;
                    }
                    existing.setSyncedAt(now);
                    existing.setUpdatedAt(now);
                    postMapper.updateById(existing);
                    updated++;
                    resultPosts.add(toSummaryVo(existing, userId, pref, false, viewerWardrobe));
                    continue;
                }

                StorageService.LocalizedCommunityImage localized;
                if (item.getImageBase64() != null && !item.getImageBase64().isBlank()) {
                    localized = storageService.storeCommunityBase64Image(item.getImageBase64(), platform);
                } else {
                    localized = storageService.downloadAndStoreCommunityImage(item.getCoverImageUrl(), platform);
                }

                String avatarUrl = null;
                if (item.getAuthorAvatarUrl() != null && !item.getAuthorAvatarUrl().isBlank()) {
                    try {
                        avatarUrl = storageService.downloadAndStoreCommunityImage(item.getAuthorAvatarUrl(), "ava").url();
                    } catch (Exception ignored) {
                        // Optional avatar localization failure should never block post ingestion
                    }
                }

                int imgW = localized.width() > 0 ? localized.width()
                        : (item.getImageWidth() != null && item.getImageWidth() > 0 ? item.getImageWidth() : 0);
                int imgH = localized.height() > 0 ? localized.height()
                        : (item.getImageHeight() != null && item.getImageHeight() > 0 ? item.getImageHeight() : 0);

                String rawTitle = (item.getTitle() != null && !item.getTitle().isBlank())
                        ? item.getTitle().trim() : "小红书质感穿搭分享";
                if (rawTitle.length() > 120) rawTitle = rawTitle.substring(0, 120);
                String rawCaption = item.getCaption() != null ? item.getCaption().trim() : "";
                if (rawCaption.length() > 1000) rawCaption = rawCaption.substring(0, 1000);
                String combinedText = rawTitle + " " + rawCaption + " " + batchTag;

                String author = (item.getAuthorName() != null && !item.getAuthorName().isBlank())
                        ? item.getAuthorName().trim() : "小红书时髦精";
                if (author.length() > 60) author = author.substring(0, 60);

                List<String> autoTags = inferHashtags(combinedText, item.getHashtags(), batchTag);
                Integer detectedHeight = item.getHeightCm() != null ? item.getHeightCm() : extractHeightCm(combinedText);
                String inferredScene = (item.getSceneTag() != null && !item.getSceneTag().isBlank())
                        ? item.getSceneTag().trim() : inferSceneTag(combinedText);

                CommunityPost post = new CommunityPost();
                post.setUserId(userId);
                post.setAuthorName(author);
                post.setAuthorAvatar(avatarUrl);
                post.setSourceType("xhs_sync");
                post.setSourcePlatform(platform);
                post.setExternalNoteId(noteId);
                post.setSourceUrl(safeSourceUrl);
                post.setTitle(rawTitle);
                post.setCaption(rawCaption);
                post.setCoverImageUrl(localized.url());
                post.setImageWidth(imgW > 0 ? imgW : null);
                post.setImageHeight(imgH > 0 ? imgH : null);
                post.setGender("womens");
                post.setHeightCm(detectedHeight);
                post.setBodyShape(inferBodyShapeHint(combinedText));
                post.setCity(item.getCity() != null && !item.getCity().isBlank() ? item.getCity().trim() : null);
                post.setSceneTag(inferredScene);
                post.setHashtagsJson(jsonUtils.toJson(autoTags));
                post.setWornItemsJson("[]");
                post.setLikesCount(item.getLikesCount() != null ? Math.max(0, item.getLikesCount()) : 0);
                post.setCommentsCount(0);
                post.setRestylesCount(0);
                post.setStatus("PUBLISHED");
                post.setSyncedAt(now);
                post.setCreatedAt(now);
                post.setUpdatedAt(now);
                postMapper.insert(post);
                inserted++;
                resultPosts.add(toSummaryVo(post, userId, pref, false, viewerWardrobe));
            } catch (Exception ex) {
                failed++;
                if (errors.size() < 5) {
                    String titleHint = item.getTitle() != null ? item.getTitle() : "未命名笔记";
                    errors.add(titleHint + ": " + ex.getMessage());
                }
            }
        }

        return CommunityDto.BatchIngestVo.builder()
                .inserted(inserted)
                .updated(updated)
                .skipped(skipped)
                .failed(failed)
                .errors(errors)
                .posts(resultPosts)
                .lastSyncedAt(now.format(SYNC_FMT))
                .build();
    }

    public CommunityDto.SyncStatusVo getSyncStatus(Long userId) {
        List<CommunityPost> published = postMapper.selectList(
                new LambdaQueryWrapper<CommunityPost>().eq(CommunityPost::getStatus, "PUBLISHED"));
        int syncedCount = 0;
        int realPhotoCount = 0;
        int flatlayCount = 0;
        LocalDateTime latestSync = null;
        LinkedHashSet<String> recentTags = new LinkedHashSet<>();

        List<CommunityPost> syncedList = new ArrayList<>();
        for (CommunityPost p : published) {
            if ("flatlay".equalsIgnoreCase(p.getSourceType())) {
                flatlayCount++;
            } else if (isGenuineRealPost(p)) {
                realPhotoCount++;
                if ("xhs_sync".equalsIgnoreCase(p.getSourceType())) {
                    syncedCount++;
                    syncedList.add(p);
                }
                if (p.getSyncedAt() != null && (latestSync == null || p.getSyncedAt().isAfter(latestSync))) {
                    latestSync = p.getSyncedAt();
                }
            }
        }
        syncedList.sort(Comparator.comparing((CommunityPost p) -> p.getSyncedAt() != null ? p.getSyncedAt() : p.getCreatedAt(),
                Comparator.nullsLast(Comparator.reverseOrder())));
        for (CommunityPost p : syncedList) {
            for (String tag : jsonUtils.toStringList(p.getHashtagsJson())) {
                if (recentTags.size() < 12) recentTags.add(tag);
            }
        }

        return CommunityDto.SyncStatusVo.builder()
                .syncedCount(syncedCount)
                .realPhotoCount(realPhotoCount)
                .flatlayCount(flatlayCount)
                .usingSeedFallback(realPhotoCount == 0)
                .lastSyncedAt(latestSync != null ? latestSync.format(SYNC_FMT) : null)
                .recentTags(new ArrayList<>(recentTags))
                .build();
    }

    @Transactional
    public CommunityDto.BreakdownVo breakdownPost(Long userId, Long postId, boolean force, BigDecimal budgetLimit) {
        CommunityPost post = requirePublishedPost(postId);
        List<WardrobeItem> viewerWardrobe = wardrobeItemMapper.selectList(
                new LambdaQueryWrapper<WardrobeItem>()
                        .eq(WardrobeItem::getUserId, userId)
                        .and(w -> w.isNull(WardrobeItem::getSourceType)
                                .or()
                                .ne(WardrobeItem::getSourceType, WardrobeService.SOURCE_REMIX_DRAFT)));

        List<CommunityDto.WornItemVo> existing = parseWornItems(post.getWornItemsJson());
        if (!force && !existing.isEmpty()) {
            enrichWornItemsForViewer(existing, viewerWardrobe, budgetLimit);
            return CommunityDto.BreakdownVo.builder()
                    .postId(postId)
                    .wornItems(existing)
                    .usedRealLlm(false)
                    .cached(true)
                    .notice("已加载缓存同款单品，并实时比对你的个人衣橱与 5 平台比价")
                    .build();
        }

        StorageService.StoredImage stored = storageService.readCommunityImageForAi(userId, post.getCoverImageUrl());
        String contextHint = buildBreakdownContextHint(post);
        VisionDto.InspirationAnalyzeVo analyzed = visionRecognitionService.breakdownStoredImage(
                userId, stored, contextHint, budgetLimit);

        List<CommunityDto.WornItemVo> objectiveItems = new ArrayList<>();
        int idx = 1;
        for (VisionDto.InspirationItemMatch m : analyzed.getItems()) {
            objectiveItems.add(CommunityDto.WornItemVo.builder()
                    .id("bd-" + postId + "-" + idx++)
                    .name(m.getName())
                    .category(m.getCategory())
                    .subCategory(m.getSubCategory())
                    .slotLabel(m.getSlotLabel())
                    .color(m.getColor())
                    .colorHex(m.getColorHex())
                    .size("均码")
                    .svgType(m.getSvgType())
                    .bbox(m.getBbox())
                    .build());
        }

        // Persist ONLY objective garment structure; never leak one user's matchedWardrobe into shared rows
        post.setWornItemsJson(jsonUtils.toJson(objectiveItems));
        post.setUpdatedAt(LocalDateTime.now());
        postMapper.updateById(post);

        enrichWornItemsForViewer(objectiveItems, viewerWardrobe, budgetLimit);
        return CommunityDto.BreakdownVo.builder()
                .postId(postId)
                .wornItems(objectiveItems)
                .usedRealLlm(analyzed.isUsedRealLlm())
                .cached(false)
                .notice(analyzed.getNotice())
                .build();
    }

    @Transactional
    public int clearSyncedPosts(Long userId) {
        List<CommunityPost> list = postMapper.selectList(new LambdaQueryWrapper<CommunityPost>()
                .eq(CommunityPost::getUserId, userId)
                .eq(CommunityPost::getSourceType, "xhs_sync")
                .eq(CommunityPost::getStatus, "PUBLISHED"));
        LocalDateTime now = LocalDateTime.now();
        for (CommunityPost p : list) {
            p.setStatus("DELETED");
            p.setUpdatedAt(now);
            postMapper.updateById(p);
        }
        return list.size();
    }

    @Transactional
    public void deletePost(Long userId, Long postId) {
        CommunityPost post = requirePublishedPost(postId);
        if (post.getUserId() == null || !userId.equals(post.getUserId())) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "无权删除他人发布的穿搭帖子");
        }
        post.setStatus("DELETED");
        post.setUpdatedAt(LocalDateTime.now());
        postMapper.updateById(post);
    }

    @Transactional
    public CommunityDto.LikeToggleVo toggleLike(Long userId, Long postId) {
        CommunityPost post = requirePublishedPost(postId);
        CommunityLike existing = likeMapper.selectOne(
                new LambdaQueryWrapper<CommunityLike>()
                        .eq(CommunityLike::getUserId, userId)
                        .eq(CommunityLike::getPostId, postId));
        int current = post.getLikesCount() != null ? post.getLikesCount() : 0;
        boolean nowLiked;
        if (existing != null) {
            likeMapper.deleteById(existing.getId());
            current = Math.max(0, current - 1);
            nowLiked = false;
        } else {
            CommunityLike like = new CommunityLike();
            like.setUserId(userId);
            like.setPostId(postId);
            like.setCreatedAt(LocalDateTime.now());
            likeMapper.insert(like);
            current = current + 1;
            nowLiked = true;
        }
        post.setLikesCount(current);
        post.setUpdatedAt(LocalDateTime.now());
        postMapper.updateById(post);

        List<String> tags = jsonUtils.toStringList(post.getHashtagsJson());
        if (!tags.isEmpty()) {
            preferenceService.reinforceStyleTags(userId, tags, nowLiked ? 0.02 : -0.01);
        }
        return CommunityDto.LikeToggleVo.builder()
                .postId(postId)
                .liked(nowLiked)
                .likesCount(current)
                .build();
    }

    @Transactional
    public CommunityDto.CommentVo addComment(Long userId, Long postId, String rawContent) {
        CommunityPost post = requirePublishedPost(postId);
        String content = rawContent != null ? rawContent.trim() : "";
        if (content.isEmpty()) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "评论内容不能为空");
        }
        if (content.length() > 500) {
            content = content.substring(0, 500);
        }
        SysUser user = sysUserMapper.selectById(userId);
        String authorName = (user != null && user.getNickname() != null && !user.getNickname().isBlank())
                ? user.getNickname() : (user != null ? user.getUsername() : "智搭用户");

        CommunityComment comment = new CommunityComment();
        comment.setPostId(postId);
        comment.setUserId(userId);
        comment.setAuthorName(authorName);
        comment.setContent(content);
        comment.setCreatedAt(LocalDateTime.now());
        commentMapper.insert(comment);

        int count = (post.getCommentsCount() != null ? post.getCommentsCount() : 0) + 1;
        post.setCommentsCount(count);
        post.setUpdatedAt(LocalDateTime.now());
        postMapper.updateById(post);

        return CommunityDto.CommentVo.builder()
                .id(comment.getId())
                .postId(postId)
                .userId(userId)
                .authorName(authorName)
                .content(content)
                .canDelete(true)
                .createdAt(comment.getCreatedAt().format(TIME_FMT))
                .build();
    }

    @Transactional
    public void deleteComment(Long userId, Long commentId) {
        CommunityComment comment = commentMapper.selectById(commentId);
        if (comment == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "评论不存在");
        }
        if (!userId.equals(comment.getUserId())) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "无权删除他人发表的评论");
        }
        commentMapper.deleteById(commentId);
        CommunityPost post = postMapper.selectById(comment.getPostId());
        if (post != null) {
            int current = post.getCommentsCount() != null ? post.getCommentsCount() : 0;
            post.setCommentsCount(Math.max(0, current - 1));
            postMapper.updateById(post);
        }
    }

    @Transactional
    public CommunityDto.RestyleVo recordRestyle(Long userId, Long postId) {
        CommunityPost post = requirePublishedPost(postId);
        int count = (post.getRestylesCount() != null ? post.getRestylesCount() : 0) + 1;
        post.setRestylesCount(count);
        post.setUpdatedAt(LocalDateTime.now());
        postMapper.updateById(post);

        List<String> tags = jsonUtils.toStringList(post.getHashtagsJson());
        List<CommunityDto.WornItemVo> items = parseWornItems(post.getWornItemsJson());
        if (!items.isEmpty()) {
            List<WardrobeItem> viewerWardrobe = wardrobeItemMapper.selectList(
                    new LambdaQueryWrapper<WardrobeItem>()
                            .eq(WardrobeItem::getUserId, userId)
                            .and(w -> w.isNull(WardrobeItem::getSourceType)
                                    .or()
                                    .ne(WardrobeItem::getSourceType, WardrobeService.SOURCE_REMIX_DRAFT)));
            enrichWornItemsForViewer(items, viewerWardrobe, null);
        }

        String piecesDesc = items.stream()
                .map(it -> {
                    String c = it.getColor() != null ? it.getColor().trim() : "";
                    String n = it.getName() != null ? it.getName().trim() : "";
                    if (!c.isEmpty() && !n.contains(c)) {
                        return c + n;
                    }
                    return n;
                })
                .filter(s -> !s.isBlank())
                .limit(6)
                .collect(Collectors.joining(" + "));
        String query = "复刻「" + post.getAuthorName() + "」灵感穿搭（" + post.getTitle()
                + (piecesDesc.isBlank() ? "" : "：" + piecesDesc)
                + "）";

        return CommunityDto.RestyleVo.builder()
                .postId(postId)
                .restylesCount(count)
                .promptQuery(query)
                .styleTags(tags)
                .coverImageUrl(post.getCoverImageUrl())
                .referencePieces(items)
                .build();
    }

    public List<CommunityDto.OutfitFormulaVo> listFormulas(Long userId, Integer temp) {
        int currentTemp = temp != null ? temp : 19;
        List<WardrobeItem> wardrobe = wardrobeItemMapper.selectList(
                new LambdaQueryWrapper<WardrobeItem>()
                        .eq(WardrobeItem::getUserId, userId)
                        .and(w -> w.isNull(WardrobeItem::getSourceType)
                                .or()
                                .ne(WardrobeItem::getSourceType, WardrobeService.SOURCE_REMIX_DRAFT)));

        List<FormulaTemplate> templates = List.of(
                new FormulaTemplate(
                        "f-soft-date",
                        "温柔纯欲约会 · 一字肩针织 + 高腰牛仔 + 尖头高跟",
                        "显锁骨与直角肩，高腰拉腿长比例，餐厅逛街都不违和",
                        16, 25, "约会",
                        "微肉或梨形姐妹选直筒/微喇深蓝牛仔更藏肉，露脚背细跟瞬间拔高 5cm",
                        List.of(
                                slotSpec("上衣", "top", "奶白一字肩修身针织上衣", "米白", "#F3EDE2", "cardigan", "一字肩 针织 上衣 温柔"),
                                slotSpec("下装", "bottom", "深蓝高腰直筒牛仔裤", "牛仔蓝", "#3B5372", "jeans", "高腰 直筒 牛仔裤 显瘦"),
                                slotSpec("鞋履", "shoes", "酒红/黑色尖头细高跟", "酒红", "#5E182E", "loafers", "尖头 细跟 高跟鞋 温柔"),
                                slotSpec("包袋", "bag", "焦糖腋下链条单肩包", "焦糖棕", "#8A5230", "crossbody_bag", "腋下包 链条包 棕色")
                        )
                ),
                new FormulaTemplate(
                        "f-jk-stockings",
                        "甜酷显腿长 · 针织开衫 + 高腰百褶短裙 + 蕾丝过膝袜",
                        "小个子拉长下半身比例王牌公式，甜美又有氛围感",
                        12, 22, "周末",
                        "155-163cm 小个子选裙长 38cm 左右高腰 A 字百褶，配过膝黑丝+乐福/长靴最显高",
                        List.of(
                                slotSpec("外套", "outerwear", "浅燕麦麻花短款针织开衫", "燕麦", "#DFD3C3", "cardigan", "短款 麻花 针织开衫 燕麦"),
                                slotSpec("下装", "bottom", "高腰格纹/卡其百褶短裙", "卡其", "#C7B299", "pleated_skirt", "高腰 A字 百褶短裙"),
                                slotSpec("袜饰", "accessory", "透肤蕾丝花边过膝黑丝袜", "炭黑", "#1C1C1E", "tote_bag", "蕾丝 过膝 黑丝袜 防滑"),
                                slotSpec("鞋履", "shoes", "黑色厚底乐福鞋/长筒靴", "炭黑", "#262628", "loafers", "黑色 厚底 乐福鞋 过膝靴")
                        )
                ),
                new FormulaTemplate(
                        "f-pear-skirt",
                        "梨形遮胯万能 · 软糯开衫 + 高腰伞摆长裙 + 珍珠低跟",
                        "胯宽大腿有肉闭眼照穿，温柔显瘦又完全不挑人",
                        15, 24, "约会",
                        "上短下宽露出腰线最细处，A 字伞摆长裙刚好到脚踝上方最细的位置",
                        List.of(
                                slotSpec("上衣", "top", "温柔柔糯开衫/缎面衬衫", "米白", "#F3EDE2", "cardigan", "柔糯 开衫 缎面 衬衫"),
                                slotSpec("下装", "bottom", "高腰垂感醋酸/百褶长裙", "米白", "#F3EDE2", "pleated_skirt", "高腰 垂感 长裙 遮胯"),
                                slotSpec("鞋履", "shoes", "法式珍珠绊带猫跟鞋", "米白", "#F3EDE2", "loafers", "珍珠 绊带 猫跟 高跟鞋"),
                                slotSpec("包袋", "bag", "法式马鞍/托特腋下包", "柔粉", "#F4C2CE", "crossbody_bag", "马鞍 腋下包 通勤")
                        )
                ),
                new FormulaTemplate(
                        "f-early-commute",
                        "早八 3 分钟通勤 · 短风衣/西装 + 白T + 垂感阔腿裤",
                        "不用费脑直接套上就出门，地铁不臃肿，开会见客户都得体",
                        14, 23, "通勤",
                        "垂感阔腿裤内部可以偷偷穿平底德训鞋或低跟鞋，久站通勤一整天不累脚",
                        List.of(
                                slotSpec("外套", "outerwear", "燕麦短风衣/黑色微廓西装", "燕麦", "#DFD3C3", "trench", "燕麦 短款风衣 西装外套"),
                                slotSpec("上衣", "top", "纯白高克重圆领打底T", "纯白", "#FFFFFF", "tshirt", "纯白 重磅 T恤 打底"),
                                slotSpec("下装", "bottom", "高腰垂感黑色阔腿长裤", "炭黑", "#262628", "trousers", "高腰 垂感 阔腿裤 黑色"),
                                slotSpec("鞋履", "shoes", "小白德训鞋/乐福鞋", "米白", "#F3EDE2", "sneakers", "德训鞋 乐福鞋 通勤"),
                                slotSpec("包袋", "bag", "能装电脑大容量托特包", "炭黑", "#262628", "tote_bag", "大容量 托特包 通勤")
                        )
                ),
                new FormulaTemplate(
                        "f-petite-elevated",
                        "158 小个子显高 10cm · 短款外套 + 高腰迷你裙 + 粗跟短靴",
                        "严守三七分黄金比例，视觉拉长下半身",
                        13, 21, "周末",
                        "外套长度不超过胯部上缘，露肤留给小腿配短靴或长靴最稳",
                        List.of(
                                slotSpec("外套", "outerwear", "短款毛领/西装小外套", "燕麦", "#DFD3C3", "blazer", "短款 西装 小个子 外套"),
                                slotSpec("上衣", "top", "修身方领/V领打底衫", "纯白", "#FFFFFF", "tshirt", "方领 V领 修身 打底"),
                                slotSpec("下装", "bottom", "高腰格纹A字超短裙", "卡其", "#C7B299", "pleated_skirt", "高腰 格纹 超短裙 A字"),
                                slotSpec("鞋履", "shoes", "瘦瘦及膝长靴/粗跟短靴", "焦糖棕", "#8A5230", "loafers", "骑士长靴 短靴 显瘦")
                        )
                ),
                new FormulaTemplate(
                        "f-warm-dress",
                        "24°C+ 一条搞定 · 吊带网纱/修身连衣裙 + 精致高跟",
                        "不用上下身纠结配色，拍照出片率最高懒人穿搭",
                        22, 32, "约会",
                        "连衣裙重点挑带高腰收褶设计的款式，配合细跟凉鞋或珍珠猫跟最轻盈",
                        List.of(
                                slotSpec("连衣裙", "dress", "温柔收腰连衣裙", "柔粉", "#F4C2CE", "pleated_skirt", "收腰 连衣裙 温柔 约会"),
                                slotSpec("鞋履", "shoes", "细带/珍珠尖头细高跟", "米白", "#F3EDE2", "loafers", "尖头 细跟 高跟鞋"),
                                slotSpec("包袋", "bag", "小巧链条/马鞍迷你包", "米白", "#F5F2EB", "crossbody_bag", "迷你 链条包 女")
                        )
                ),
                new FormulaTemplate(
                        "f-winter-layers",
                        "10°C 降温防风 · 双排扣大衣 + 打底衫 + 长裙/长裤 + 长靴",
                        "遵循排汗内搭 + 保暖中层 + 防风外层，进地铁不闷汗",
                        4, 14, "通勤",
                        "敞开穿露出高腰内搭下装，既有风度又抗风保暖",
                        List.of(
                                slotSpec("外套", "outerwear", "浅燕麦/深黑双排扣大衣", "燕麦", "#DFD3C3", "trench", "羊毛 大衣 女 显瘦"),
                                slotSpec("上衣", "top", "蕾丝/修身打底针织衫", "米白", "#F3EDE2", "tshirt", "蕾丝 打底衫 针织 内搭"),
                                slotSpec("下装", "bottom", "格纹短裙配黑丝/垂感长裤", "牛仔蓝", "#3B5372", "jeans", "秋冬 长裤 半身裙"),
                                slotSpec("鞋履", "shoes", "加绒乐福/过膝长靴", "炭黑", "#262628", "loafers", "秋冬 长靴 短靴 女")
                        )
                ),
                new FormulaTemplate(
                        "f-uniqlo-casual",
                        "全身¥350内平价质感 · 优衣库条纹衫 + 阔腿工装裤 + 帆布鞋",
                        "周末逛市集、图书馆自习最松弛不费力的高性价比穿搭",
                        16, 26, "校园",
                        "袖口卷起露出手腕 + 帆布托特包，平价基础款也能穿出干净精致感",
                        List.of(
                                slotSpec("上衣", "top", "蓝白条纹海魂衫长袖T", "牛仔蓝", "#3B5372", "striped_shirt", "优衣库 条纹 长袖 T恤"),
                                slotSpec("下装", "bottom", "宽松直筒牛仔/工装裤", "牛仔蓝", "#3B5372", "jeans", "宽松 直筒 牛仔裤 平价"),
                                slotSpec("鞋履", "shoes", "白色复古板鞋/德训鞋", "纯白", "#FFFFFF", "sneakers", "小白鞋 帆布鞋 百搭"),
                                slotSpec("包袋", "bag", "平价帆布/尼龙大容量托特", "米白", "#F3EDE2", "tote_bag", "帆布 托特包 大学生")
                        )
                )
        );

        List<CommunityDto.OutfitFormulaVo> result = new ArrayList<>();
        for (FormulaTemplate tpl : templates) {
            List<CommunityDto.FormulaSlotVo> slotVos = new ArrayList<>();
            int ownedCount = 0;
            Set<Long> usedIds = new HashSet<>();
            for (FormulaSlotSpec spec : tpl.slots()) {
                WardrobeItem matched = findBestSlotMatch(wardrobe, spec, usedIds);
                if (matched != null) {
                    usedIds.add(matched.getId());
                    ownedCount++;
                }
                List<ExternalSearchLinkBuilder.ExternalSearchLink> links =
                        ExternalSearchLinkBuilder.buildLinks(spec.searchQuery(), spec.category(), null);
                slotVos.add(CommunityDto.FormulaSlotVo.builder()
                        .slotLabel(spec.slotLabel())
                        .category(spec.category())
                        .itemTitle(spec.itemTitle())
                        .color(spec.color())
                        .colorHex(spec.colorHex())
                        .svgType(spec.svgType())
                        .owned(matched != null)
                        .matchedItem(matched != null ? wardrobeService.toVo(matched) : null)
                        .searchQuery(spec.searchQuery())
                        .externalLinks(links)
                        .build());
            }
            int total = tpl.slots().size();
            int pct = total > 0 ? (int) Math.round(ownedCount * 100.0 / total) : 0;
            result.add(CommunityDto.OutfitFormulaVo.builder()
                    .id(tpl.id())
                    .title(tpl.title())
                    .subtitle(tpl.subtitle())
                    .tempMin(tpl.tempMin())
                    .tempMax(tpl.tempMax())
                    .tempLabel(tpl.tempMin() + "~" + tpl.tempMax() + "°C")
                    .sceneTag(tpl.sceneTag())
                    .bodyTip(tpl.bodyTip())
                    .ownedCount(ownedCount)
                    .totalCount(total)
                    .coveragePct(pct)
                    .slots(slotVos)
                    .restyleQuery("按「" + tpl.title() + "」公式，优先使用我衣橱已有单品搭配")
                    .xhsMoreUrl(ExternalSearchLinkBuilder.xhsSearchUrl(tpl.title()))
                    .build());
        }

        // Prioritize formulas matching current weather temp, then higher closet coverage
        result.sort((a, b) -> {
            boolean aInRange = currentTemp >= a.getTempMin() && currentTemp <= a.getTempMax();
            boolean bInRange = currentTemp >= b.getTempMin() && currentTemp <= b.getTempMax();
            if (aInRange != bInRange) return aInRange ? -1 : 1;
            int cov = Integer.compare(b.getCoveragePct(), a.getCoveragePct());
            if (cov != 0) return cov;
            int aDist = Math.abs(currentTemp - (a.getTempMin() + a.getTempMax()) / 2);
            int bDist = Math.abs(currentTemp - (b.getTempMin() + b.getTempMax()) / 2);
            return Integer.compare(aDist, bDist);
        });
        return result;
    }

    /**
     * Idempotently seeds 20 approachable Chinese young-woman everyday community posts
     * (14 lifestyle/try-on full-body looks + 6 pure flat-lay outfit collage cards) on boot.
     */
    @Transactional
    public void seedDefaultPostsIfEmpty() {
        Long count = postMapper.selectCount(null);
        if (count != null && count > 0) {
            return;
        }

        SysUser demo = sysUserMapper.selectOne(
                new LambdaQueryWrapper<SysUser>().eq(SysUser::getUsername, "demo_user"));
        Long commentUserId = demo != null ? demo.getId() : null;
        LocalDateTime now = LocalDateTime.now();

        List<SeedSpec> seeds = List.of(
                seed("小满爱穿裙子", "seed", "162cm 梨形逛安福路｜奶油一字领配直筒牛仔超显瘦！",
                        "上身是稍微有一点弹力的一字肩针织，刚好挡住拜拜肉还能露锁骨，162 穿 M 码配高腰直筒牛仔完全不会拖地，走一整天安福路也不累。",
                        "/community/look-01.jpg", 162, 51, "梨形曲线", "暖春", "上海", 21, "周末", "389",
                        List.of("周末探店", "一字领", "梨形显瘦", "裙装穿搭"),
                        List.of(
                                wi("w1-1", "上衣", "top", "UR 奶油色一字领坑条针织衫", "米白", "#F3EDE2", "M", "159", "URBAN REVIVO", "/alta/pieces/demo-p39-cutout.png", "cardigan", null),
                                wi("w1-2", "下装", "bottom", "优衣库高腰深蓝直筒牛仔裤", "牛仔蓝", "#3B5372", "26", "199", "UNIQLO", "/alta/pieces/dark-blue-jeans.webp", "jeans", null),
                                wi("w1-3", "鞋履", "shoes", "热风复古焦糖棕方头乐福鞋", "焦糖棕", "#8A5230", "37", "169", "热风", "/alta/pieces/tan-oxfords.webp", "loafers", null),
                                wi("w1-4", "包袋", "bag", "复古焦糖软皮腋下肩背包", "焦糖棕", "#8A5230", "均码", "149", "高性价比严选", "/alta/pieces/brown-shoulder-bag.webp", "crossbody_bag", null)
                        ), 328, 19, 42,
                        List.of("姐妹请问牛仔裤是九分还是长款呀？160 穿会长吗", "同款一字肩奶白色真的很衬黄皮，已冲！")),

                seed("阿梨不吃葱", "seed", "美术馆拍照被问爆的露肩针织长裙｜温柔氛围感拉满✨",
                        "米白直坑条纹真的巨显瘦还不显小肚子，配焦糖色短靴一下就有了秋日暖阳的感觉，身高 164 选 S 码刚好到小腿肚下面最细那里。",
                        "/community/look-02.jpg", 164, 52, "沙漏型", "暖秋", "杭州", 19, "约会", "468",
                        List.of("温柔纯欲", "裙装穿搭", "约会穿搭", "秋日氛围"),
                        List.of(
                                wi("w2-1", "连衣裙", "dress", "法式温柔米白一字肩针织连衣裙", "米白", "#F3EDE2", "S", "259", "太平鸟", "/alta/pieces/beige-knit-dress.webp", "pleated_skirt", null),
                                wi("w2-2", "鞋履", "shoes", "麂皮焦糖色粗跟切尔西短靴", "焦糖棕", "#8A5230", "37", "219", "热风", "/alta/pieces/brown-suede-boots.webp", "loafers", null),
                                wi("w2-3", "包袋", "bag", "奶油白迷你手提小方包", "米白", "#F5F2EB", "均码", "158", "URBAN REVIVO", "/alta/pieces/white-saddle-bag.webp", "crossbody_bag", null)
                        ), 412, 24, 58,
                        List.of("这套太适合周末去美术馆了，看着就舒服！", "露肩领口会很容易滑下来吗？")),

                seed("周周今天穿什么", "seed", "20°C 浪漫小酒馆约会｜酒红修身针织 × 垂感燕麦长裙",
                        "酒红色真的很抬白皮！这件针织领口有点小微弹不勒脖子，下摆塞进燕麦色高腰醋酸长裙里，腰线直接拉高，微胖苹果身材也能轻松藏住小腹。",
                        "/community/look-03.jpg", 163, 54, "苹果型", "冷冬", "成都", 18, "约会", "429",
                        List.of("浪漫约会", "裙装穿搭", "酒红色", "微胖显瘦"),
                        List.of(
                                wi("w3-1", "上衣", "top", "酒红法式显白罗纹长袖针织", "酒红", "#5E182E", "M", "169", "URBAN REVIVO", "/alta/pieces/demo-p32-cutout.png", "cardigan", null),
                                wi("w3-2", "下装", "bottom", "浅燕麦垂感醋酸A字半身长裙", "燕麦", "#DFD3C3", "M", "189", "MUJI", "/alta/pieces/beige-pleated-skirt.webp", "pleated_skirt", null),
                                wi("w3-3", "包袋", "bag", "黑金菱格链条单肩包", "炭黑", "#262628", "均码", "199", "淘宝严选", "/alta/pieces/demo-p61-cutout.png", "crossbody_bag", null),
                                wi("w3-4", "鞋履", "shoes", "极简黑方头粗跟瘦瘦短靴", "炭黑", "#1C1C1E", "37", "229", "热风", "/alta/pieces/black-knee-boots.webp", "loafers", null)
                        ), 295, 16, 37,
                        List.of("酒红配燕麦真的绝配，很高级又不会太隆重。")),

                seed("奶冻小丸子", "seed", "158cm 甜美纯欲公式｜麻花开衫配百褶短裙 + 蕾丝过膝袜绝了",
                        "小个子姐妹一定要试试过膝黑丝+长靴的组合！留一点大腿肤色出来，视觉腿长瞬间多 10 厘米，蕾丝边有防滑硅胶穿一天也不往下掉。",
                        "/community/look-06.jpg", 158, 46, "H型直筒", "暖春", "长沙", 17, "周末", "358",
                        List.of("过膝袜显腿长", "甜酷百褶", "小个子显高", "裙装穿搭"),
                        List.of(
                                wi("w6-1", "上衣", "top", "奶杏半露肩麻花针织拼接衬衫", "米白", "#F3EDE2", "S", "179", "太平鸟", "/alta/pieces/cream-polo-knit.webp", "cardigan", null),
                                wi("w6-2", "下装", "bottom", "燕麦格纹系带高腰百褶短裙", "燕麦", "#D2CABD", "S", "139", "校服严选", "/alta/pieces/demo-p78-cutout.png", "pleated_skirt", null),
                                wi("w6-3", "袜饰", "accessory", "法式蕾丝防滑过膝黑色丝袜", "炭黑", "#1C1C1E", "均码", "49", "宝藏袜饰", "/alta/pieces/demo-p73-cutout.png", "tote_bag", null),
                                wi("w6-4", "鞋履", "shoes", "美拉德深棕麂皮显瘦过膝长靴", "焦糖棕", "#5C3A28", "36", "289", "热风", "/alta/pieces/demo-p57-cutout.png", "loafers", null)
                        ), 520, 38, 74,
                        List.of("请问蕾丝过膝袜勒大腿吗？我的腿围 50cm", "这套甜辣平衡得好好，腿看着超级长！")),

                seed("桃汽水日记", "seed", "闺蜜过生日这样穿！缎面衬衫 + 百褶裙 + 蕾丝过膝黑丝 + 珍珠高跟",
                        "香槟色缎面衬衫自带温柔光泽，下面搭了百褶短裙和蕾丝过膝黑丝，踩上 4cm 珍珠低猫跟高跟鞋走路完全不累，拍照巨好看！",
                        "/community/look-07.jpg", 161, 48, "沙漏型", "暖春", "武汉", 20, "约会", "498",
                        List.of("过膝袜显腿长", "高跟约会", "温柔纯欲", "甜酷百褶"),
                        List.of(
                                wi("w7-1", "上衣", "top", "香槟米光泽真丝感缎面衬衫", "燕麦", "#DFD3C3", "S", "199", "URBAN REVIVO", "/alta/pieces/beige-satin-shirt.webp", "tshirt", null),
                                wi("w7-2", "下装", "bottom", "燕麦细格纹高腰JK百褶短裙", "燕麦", "#D2CABD", "S", "149", "日常严选", "/alta/pieces/demo-p78-cutout.png", "pleated_skirt", null),
                                wi("w7-3", "袜饰", "accessory", "法式蝴蝶结吊带过膝黑丝袜", "炭黑", "#1C1C1E", "均码", "69", "宝藏袜饰", "/alta/pieces/demo-p74-cutout.png", "tote_bag", null),
                                wi("w7-4", "鞋履", "shoes", "法式米白尖头珍珠绊带高跟鞋", "米白", "#F3EDE2", "37", "239", "热风", "/alta/pieces/demo-p72-cutout.png", "loafers", null),
                                wi("w7-5", "包袋", "bag", "柔粉蕾丝蝴蝶结爱心手提包", "柔粉", "#F4C2CE", "均码", "149", "甜美设计", "/alta/pieces/demo-p62-cutout.png", "crossbody_bag", null)
                        ), 640, 45, 89,
                        List.of("珍珠高跟鞋太好看了，4cm 对不会穿高跟的人很友好！", "请问衬衫透吗需要另外穿打底吗？")),

                seed("林浅浅", "seed", "纯欲天花板｜宫廷蕾丝一字肩配牛仔裤，踩双酒红细高跟杀疯了",
                        "平时怕蕾丝穿出廉价感的可以照这套搭！用硬挺的深蓝高腰直筒牛仔中和蕾丝的甜腻，再点缀一双酒红漆皮尖头细高跟，约会绝杀。",
                        "/community/look-08.jpg", 163, 49, "沙漏型", "冷夏", "上海", 22, "约会", "448",
                        List.of("高跟约会", "温柔纯欲", "牛仔穿搭"),
                        List.of(
                                wi("w8-1", "上衣", "top", "星夜宫廷蕾丝一字肩修身上衣", "米白", "#F3EDE2", "S", "189", "设计感集合", "/alta/pieces/demo-p48-cutout.png", "tshirt", null),
                                wi("w8-2", "下装", "bottom", "优衣库高腰直筒深蓝牛仔裤", "牛仔蓝", "#3B5372", "25", "199", "UNIQLO", "/alta/pieces/dark-blue-jeans.webp", "jeans", null),
                                wi("w8-3", "鞋履", "shoes", "酒红漆皮尖头露跟细高跟鞋", "酒红", "#5E182E", "37", "269", "淘宝精选", "/alta/pieces/demo-p54-cutout.png", "loafers", null)
                        ), 488, 31, 63,
                        List.of("酒红色高跟鞋配深蓝牛仔好绝，显白又温柔！")),

                seed("晚风甜茶", "seed", "168cm 清冷氛围感｜黑色长风衣叠穿蕾丝半裙 + 尖头细跟",
                        "很适合看展或晚上小酌的一套！大衣敞开走起路来带风，里面的暗纹蕾丝半裙开叉刚好若隐若现拉长小腿，踩黑漆皮尖头细跟超级衬气质。",
                        "/community/look-05.jpg", 168, 53, "H型直筒", "冷冬", "北京", 14, "约会", "598",
                        List.of("高跟约会", "黑丝穿搭", "裙装穿搭", "极简通勤"),
                        List.of(
                                wi("w5-1", "外套", "outerwear", "极简全黑长款修身西装大衣", "炭黑", "#1C1C1E", "M", "399", "URBAN REVIVO", "/alta/pieces/black-blazer.webp", "blazer", null),
                                wi("w5-2", "下装", "bottom", "暗夜植绒蕾丝高开叉长裙", "炭黑", "#262628", "M", "189", "太平鸟", "/alta/pieces/demo-p49-cutout.png", "pleated_skirt", null),
                                wi("w5-3", "鞋履", "shoes", "黑漆皮尖头露跟细高跟鞋", "炭黑", "#1C1C1E", "38", "249", "热风", "/alta/pieces/demo-p55-cutout.png", "loafers", null),
                                wi("w5-4", "包袋", "bag", "黑色挂锁极简素皮腋下包", "炭黑", "#1C1C1E", "均码", "199", "淘宝严选", "/alta/pieces/demo-p59-cutout.png", "crossbody_bag", null)
                        ), 379, 22, 41,
                        List.of("开叉蕾丝长裙不会太露又有女人味，168 穿真好看。")),

                seed("苏打泡泡糖", "seed", "160cm 在逃小公主！柔粉网纱吊带连衣裙 + 珍珠细跟鞋",
                        "生日和周末约拍都超爱的一条！高腰蓬蓬薄纱对扁身和梨形身材都超级友好，完全藏住假胯宽，配珍珠猫跟高跟鞋走路优雅不累脚。",
                        "/community/look-12.jpg", 160, 47, "梨形曲线", "暖春", "广州", 24, "约会", "458",
                        List.of("裙装穿搭", "高跟约会", "甜美约会", "梨形遮胯"),
                        List.of(
                                wi("w12-1", "连衣裙", "dress", "芭蕾柔粉蓬蓬薄纱仙女连衣裙", "柔粉", "#F4C2CE", "S", "299", "淘宝设计馆", "/alta/pieces/demo-p46-cutout.png", "pleated_skirt", null),
                                wi("w12-2", "鞋履", "shoes", "法式米白珍珠绊带猫跟单鞋", "米白", "#F3EDE2", "36", "229", "热风", "/alta/pieces/demo-p72-cutout.png", "loafers", null),
                                wi("w12-3", "包袋", "bag", "奶白金扣复古小巧马鞍包", "米白", "#F5F2EB", "均码", "179", "URBAN REVIVO", "/alta/pieces/white-saddle-bag.webp", "crossbody_bag", null)
                        ), 562, 41, 77,
                        List.of("这条粉纱裙太梦幻了，梨形妹妹可以冲吗？", "裙摆很蓬松完全遮胯，亲测可！")),

                seed("沈知微呀", "seed", "早八不费脑通勤！奶油开衫配条纹微喇裤，腿直得像 P 过",
                        "每天早上抓起来就能走！奶油黄针织开衫软软糯糯的，下面这条灰调竖条纹微喇长裤绝了，把小腿弯和粗完全盖住，配奶油托特刚好能装 14 寸电脑。",
                        "/community/look-04.jpg", 166, 54, "H型直筒", "暖秋", "南京", 19, "通勤", "398",
                        List.of("早八通勤", "显腿直", "平价穿搭"),
                        List.of(
                                wi("w4-1", "外套", "outerwear", "浅奶油软糯麻花针织开衫", "米白", "#F3EDE2", "M", "169", "UNIQLO", "/alta/pieces/cream-cable-sweater.webp", "cardigan", null),
                                wi("w4-2", "上衣", "top", "奶黄方领显瘦修身打底T", "米白", "#F5ECCD", "M", "89", "MUJI", "/alta/pieces/demo-p39-cutout.png", "tshirt", null),
                                wi("w4-3", "下装", "bottom", "灰调细条纹显瘦微喇西裤", "炭黑", "#4B4E54", "M", "179", "URBAN REVIVO", "/alta/pieces/demo-p66-cutout.png", "trousers", null),
                                wi("w4-4", "包袋", "bag", "奶油大号通勤荔枝纹托特包", "米白", "#F3EDE2", "均码", "219", "太平鸟", "/alta/pieces/cream-tote.webp", "tote_bag", null)
                        ), 344, 18, 49,
                        List.of("微喇裤真的神，求裤子关键词！", "点进单品卡片可直接去淘宝/1688搜同款哦")),

                seed("小葵学姐", "seed", "暗夜大小姐出街｜黑大衣 + 格纹短裙 + 吊带蕾丝黑丝 + 尖头高跟",
                        "秋冬天穿短裙既想要温度又不想太沉闷，黑西装大衣里面叠穿高腰格纹百褶，吊带蕾丝黑丝配上 8cm 黑色尖头细高跟，整个人线条利落到不行。",
                        "/community/look-10.jpg", 165, 50, "沙漏型", "冷冬", "上海", 15, "周末", "548",
                        List.of("过膝袜显腿长", "高跟约会", "甜酷百褶", "黑丝穿搭"),
                        List.of(
                                wi("w10-1", "外套", "outerwear", "极简全黑长款毛呢西装大衣", "炭黑", "#1C1C1E", "M", "399", "URBAN REVIVO", "/alta/pieces/black-blazer.webp", "blazer", null),
                                wi("w10-2", "下装", "bottom", "复古灰格高腰百褶迷你裙", "燕麦", "#D2CABD", "S", "149", "太平鸟", "/alta/pieces/demo-p78-cutout.png", "pleated_skirt", null),
                                wi("w10-3", "袜饰", "accessory", "法式蕾丝吊带透肤黑丝袜", "炭黑", "#1C1C1E", "均码", "69", "宝藏袜饰", "/alta/pieces/demo-p74-cutout.png", "tote_bag", null),
                                wi("w10-4", "鞋履", "shoes", "极简黑漆皮尖头露跟细高跟", "炭黑", "#1C1C1E", "37", "239", "热风", "/alta/pieces/demo-p55-cutout.png", "loafers", null)
                        ), 495, 29, 61,
                        List.of("吊带黑丝配漆皮尖头高跟太有气场了！")),

                seed("半熟可颂", "seed", "周末看展微甜酷｜燕麦西装 + 百褶短裙 + 渔网袜 + 珍珠高跟",
                        "想把职业感西装穿出年轻甜辣味，内搭香槟色缎面衬衫把下摆扎进卡其百褶短裙里，小格子网袜配白色珍珠猫跟鞋，一点都不刻板！",
                        "/community/look-11.jpg", 163, 49, "H型直筒", "暖秋", "杭州", 18, "周末", "438",
                        List.of("甜酷百褶", "高跟约会", "黑丝穿搭"),
                        List.of(
                                wi("w11-1", "外套", "outerwear", "奶油宽松双排扣西装外套", "米白", "#F3EDE2", "M", "299", "URBAN REVIVO", "/alta/pieces/cream-blazer.webp", "blazer", null),
                                wi("w11-2", "下装", "bottom", "卡其高腰A字百褶短裙", "卡其", "#C7B299", "S", "149", "优衣库", "/alta/pieces/beige-pleated-skirt.webp", "pleated_skirt", null),
                                wi("w11-3", "袜饰", "accessory", "暗黑辣妹精细菱格网袜", "炭黑", "#1C1C1E", "均码", "39", "宝藏袜饰", "/alta/pieces/demo-p75-cutout.png", "tote_bag", null),
                                wi("w11-4", "鞋履", "shoes", "米白珍珠绊带猫跟高跟鞋", "米白", "#F3EDE2", "37", "229", "热风", "/alta/pieces/demo-p72-cutout.png", "loafers", null)
                        ), 312, 15, 39,
                        List.of("西装配短裙真的很减龄，逛街很轻松。")),

                seed("芋泥波波糖", "seed", "165cm 大衣不沉闷秘诀｜浅燕麦风衣叠穿牛仔裤 + 细高跟",
                        "长款风衣很容易把个子压矮，秘诀是里面穿短款露脐/蕾丝内搭把高腰线露出来，再选一双露脚背的尖头黑高跟鞋，显高至少 5 公分！",
                        "/community/look-13.jpg", 165, 52, "梨形曲线", "暖秋", "武汉", 16, "通勤", "489",
                        List.of("温柔通勤", "高跟约会", "梨形遮胯"),
                        List.of(
                                wi("w13-1", "外套", "outerwear", "浅燕麦双排扣质感羊毛大衣", "燕麦", "#DFD3C3", "M", "499", "太平鸟", "/alta/pieces/beige-belted-coat.webp", "trench", null),
                                wi("w13-2", "上衣", "top", "镂空钩花蕾丝短款内搭", "米白", "#F3EDE2", "S", "139", "淘宝设计", "/alta/pieces/demo-p48-cutout.png", "tshirt", null),
                                wi("w13-3", "下装", "bottom", "深蓝微阔高腰直筒牛仔裤", "牛仔蓝", "#3B5372", "26", "199", "UNIQLO", "/alta/pieces/dark-blue-jeans.webp", "jeans", null),
                                wi("w13-4", "鞋履", "shoes", "黑漆皮尖头露跟细高跟", "炭黑", "#1C1C1E", "37", "229", "热风", "/alta/pieces/demo-p55-cutout.png", "loafers", null)
                        ), 278, 14, 33,
                        List.of("长风衣配露脚背高跟确实不压个子，学到了！")),

                seed("芝士脆脆", "seed", "学院风减龄实穿｜米白风衣配百褶裙 + 蕾丝暗纹黑丝 + 厚底乐福",
                        "很日韩校园感的一套，白衬衫领结配卡其格纹百褶短裙，腿上搭微透的暗纹蕾丝黑丝既有少女感又防风，配 4cm 厚底亮面乐福鞋超好走。",
                        "/community/look-14.jpg", 159, 46, "H型直筒", "暖春", "长沙", 17, "校园", "378",
                        List.of("甜酷百褶", "过膝袜显腿长", "学院风"),
                        List.of(
                                wi("w14-1", "外套", "outerwear", "米白双排扣翻领长风衣", "米白", "#F3EDE2", "S", "329", "太平鸟", "/alta/pieces/beige-belted-coat.webp", "trench", null),
                                wi("w14-2", "上衣", "top", "学院蝴蝶结纯白牛津衬衫", "纯白", "#FFFFFF", "S", "129", "UNIQLO", "/alta/pieces/white-blouse.webp", "tshirt", null),
                                wi("w14-3", "下装", "bottom", "焦糖格纹高腰JK百褶短裙", "焦糖棕", "#6E4733", "S", "149", "日常严选", "/alta/pieces/demo-p77-cutout.png", "pleated_skirt", null),
                                wi("w14-4", "袜饰", "accessory", "透肤复古暗纹蕾丝黑丝袜", "炭黑", "#1C1C1E", "均码", "45", "宝藏袜饰", "/alta/pieces/demo-p73-cutout.png", "tote_bag", null),
                                wi("w14-5", "鞋履", "shoes", "亮面黑色厚底乐福鞋", "炭黑", "#1C1C1E", "36", "199", "热风", "/alta/pieces/black-loafers.webp", "loafers", null)
                        ), 430, 27, 52,
                        List.of("这套配厚底乐福显腿又细又直，159 可以直接抄。")),

                seed("青柠冰美式", "seed", "160cm 平价日常！优衣库风短夹克 + 白T + 牛仔裤才花三百多",
                        "主打一个舒服耐穿不出错！米白短夹克抬高腰线对 160 以下超级友好，内搭纯白重磅 T 恤和深蓝直筒牛仔，背焦糖马鞍包就够日常出片了。",
                        "/community/look-18.jpg", 160, 49, "梨形曲线", "中性百搭", "苏州", 20, "校园", "349",
                        List.of("平价日常", "早八通勤", "小个子显高"),
                        List.of(
                                wi("w18-1", "外套", "outerwear", "米灰宽松防风短款立领夹克", "米白", "#DFD3C3", "S", "249", "UNIQLO", "/alta/pieces/brown-bomber-jacket.webp", "suede_jacket", null),
                                wi("w18-2", "上衣", "top", "纯白重磅全棉圆领短袖T", "纯白", "#FFFFFF", "M", "79", "UNIQLO", "/alta/pieces/white-shirt.webp", "tshirt", null),
                                wi("w18-3", "下装", "bottom", "深蓝高腰直筒水洗牛仔裤", "牛仔蓝", "#3B5372", "25", "199", "UNIQLO", "/alta/pieces/dark-blue-jeans.webp", "jeans", null),
                                wi("w18-4", "鞋履", "shoes", "米灰拼色复古德训鞋", "燕麦", "#DFD3C3", "36", "199", "热风", "/alta/pieces/veja-suede-sneakers.webp", "sneakers", null)
                        ), 289, 13, 44,
                        List.of("全套都好基础百搭，直接能从自己衣橱翻出来。")),

                // ---- 6 Pure Flat-Lay Outfit Collage Cards (Style B, rendered cleanly from real garment cutouts) ----
                seed("平铺穿搭酱", "flatlay", "约会平铺｜柔粉薄纱仙女短裙 × 珍珠猫跟高跟，温柔到心化✨",
                        "帮不爱露脸照的姐妹拼了一套约会 flat-lay！柔粉多层蛋糕蓬蓬裙配奶白马鞍包和珍珠低跟高跟鞋，再加一对小珍珠耳环，整套温柔显白。",
                        "/alta/pieces/demo-p46-cutout.png", 160, 48, "梨形曲线", "暖春", "上海", 23, "约会", "468",
                        List.of("平铺穿搭", "裙装穿搭", "高跟约会", "温柔纯欲"),
                        List.of(
                                wi("f1-1", "连衣裙", "dress", "芭蕾柔粉薄纱蓬蓬短裙", "柔粉", "#F4C2CE", "S", "289", "设计感裙装", "/alta/pieces/demo-p46-cutout.png", "pleated_skirt", null),
                                wi("f1-2", "鞋履", "shoes", "法式珍珠绊带猫跟高跟鞋", "米白", "#F3EDE2", "36", "229", "热风", "/alta/pieces/demo-p72-cutout.png", "loafers", null),
                                wi("f1-3", "包袋", "bag", "奶白金扣复古马鞍包", "米白", "#F5F2EB", "均码", "179", "URBAN REVIVO", "/alta/pieces/white-saddle-bag.webp", "crossbody_bag", null),
                                wi("f1-4", "配饰", "accessory", "巴洛克珍珠镀金耳钉", "米白", "#D4AF37", "均码", "99", "平价配饰", "/alta/pieces/gold-pearl-earrings.webp", "crossbody_bag", null)
                        ), 356, 21, 64,
                        List.of("这种平铺图看单品搭配好清楚，配色很奶！")),

                seed("糖分超标啦", "flatlay", "158cm 纯欲公式平铺｜JK 水手服 + 燕麦格纹短裙 + 蕾丝透肤黑丝",
                        "超受小个子欢迎的一组周末探店平铺方案：高腰格纹短裙把腰线提到肚脐上面，搭微透蕾丝花边黑丝和黑色厚底乐福，俏皮又有女人味。",
                        "/alta/pieces/demo-p78-cutout.png", 158, 45, "H型直筒", "冷夏", "成都", 19, "周末", "328",
                        List.of("平铺穿搭", "过膝袜显腿长", "甜酷百褶", "黑丝穿搭"),
                        List.of(
                                wi("f2-1", "上衣", "top", "收腰短袖海军领JK水手服", "纯白", "#FFFFFF", "S", "149", "校园严选", "/alta/pieces/demo-p76-cutout.png", "tshirt", null),
                                wi("f2-2", "下装", "bottom", "燕麦细格纹系带高腰百褶短裙", "燕麦", "#D2CABD", "S", "149", "日常百褶", "/alta/pieces/demo-p78-cutout.png", "pleated_skirt", null),
                                wi("f2-3", "袜饰", "accessory", "暗夜蕾丝花边超薄透肤黑丝袜", "炭黑", "#1C1C1E", "均码", "49", "宝藏袜饰", "/alta/pieces/demo-p73-cutout.png", "tote_bag", null),
                                wi("f2-4", "鞋履", "shoes", "亮面英伦黑厚底乐福鞋", "炭黑", "#1C1C1E", "36", "199", "热风", "/alta/pieces/black-loafers.webp", "loafers", null)
                        ), 472, 33, 81,
                        List.of("黑丝+百褶短裙真的是永远不会过时的显腿长密码！")),

                seed("橘子海风", "flatlay", "平铺灵感｜宫廷蕾丝一字肩 × 高腰牛仔 × 酒红细高跟",
                        "想把约会感穿得不费力，上衣挑带小鱼骨收腰的微透蕾丝，下装用最日常的深蓝直筒牛仔压住甜味，一双酒红色漆皮尖头高跟直接定调。",
                        "/alta/pieces/demo-p48-cutout.png", 164, 50, "沙漏型", "暖秋", "上海", 21, "约会", "488",
                        List.of("平铺穿搭", "高跟约会", "温柔纯欲"),
                        List.of(
                                wi("f3-1", "上衣", "top", "星夜宫廷蕾丝一字肩束腰上衣", "米白", "#F3EDE2", "S", "199", "法式严选", "/alta/pieces/demo-p48-cutout.png", "tshirt", null),
                                wi("f3-2", "下装", "bottom", "深蓝高腰直筒牛仔长裤", "牛仔蓝", "#3B5372", "26", "199", "UNIQLO", "/alta/pieces/dark-blue-jeans.webp", "jeans", null),
                                wi("f3-3", "鞋履", "shoes", "酒红漆皮尖头露跟细高跟鞋", "酒红", "#5E182E", "37", "269", "淘宝精选", "/alta/pieces/demo-p54-cutout.png", "loafers", null),
                                wi("f3-4", "包袋", "bag", "黑金绳结扣小香风链条包", "炭黑", "#262628", "均码", "229", "URBAN REVIVO", "/alta/pieces/demo-p61-cutout.png", "crossbody_bag", null)
                        ), 390, 19, 55,
                        List.of("酒红色细高跟简直是这整套的灵魂！")),

                seed("夜色莓果", "flatlay", "冷艳约会平铺｜黑西装 × 暗夜蕾丝高开叉长裙 × 漆皮细高跟",
                        "微凉夜晚小酌或晚宴直接照着摆！西装剪裁利落，里面高开叉植绒蕾丝半身裙走动时自带轻盈张力，全身黑白极简高级又有小性感。",
                        "/alta/pieces/demo-p49-cutout.png", 167, 52, "H型直筒", "冷冬", "北京", 16, "约会", "568",
                        List.of("平铺穿搭", "高跟约会", "裙装穿搭", "黑丝穿搭"),
                        List.of(
                                wi("f4-1", "外套", "outerwear", "极简全黑长款西装大衣", "炭黑", "#1C1C1E", "M", "399", "URBAN REVIVO", "/alta/pieces/black-blazer.webp", "blazer", null),
                                wi("f4-2", "下装", "bottom", "暗夜暗纹蕾丝透视高开叉长裙", "炭黑", "#262628", "M", "199", "太平鸟", "/alta/pieces/demo-p49-cutout.png", "pleated_skirt", null),
                                wi("f4-3", "鞋履", "shoes", "极简黑漆皮尖头露跟细高跟", "炭黑", "#1C1C1E", "38", "249", "热风", "/alta/pieces/demo-p55-cutout.png", "loafers", null),
                                wi("f4-4", "包袋", "bag", "极简黑不对称挂锁腋下包", "炭黑", "#1C1C1E", "均码", "199", "严选箱包", "/alta/pieces/demo-p59-cutout.png", "crossbody_bag", null)
                        ), 315, 17, 46,
                        List.of("黑西装配高开叉蕾丝裙，又酷又撩好绝！")),

                seed("草莓奶昔酱", "flatlay", "甜妹平铺｜草莓蕾丝蝴蝶结连衣裙 + 纯白堆堆袜 + 粉蝴蝶结玛丽珍",
                        "去游乐园或者周末和闺蜜拍照必穿！甜美高腰印花茶歇连衣裙配软糯纯白堆堆袜和双蝴蝶结玛丽珍鞋，显小腿细又超级少女。",
                        "/alta/pieces/demo-p45-cutout.png", 157, 45, "梨形曲线", "暖春", "广州", 22, "周末", "388",
                        List.of("平铺穿搭", "裙装穿搭", "小个子显高"),
                        List.of(
                                wi("f5-1", "连衣裙", "dress", "草莓庄园蕾丝蝴蝶结甜美连衣裙", "米白", "#F3EDE2", "S", "259", "设计连衣裙", "/alta/pieces/demo-p45-cutout.png", "pleated_skirt", null),
                                wi("f5-2", "袜饰", "accessory", "日系软糯纯白粗针织堆堆袜", "纯白", "#FAF8F5", "均码", "29", "日常袜饰", "/alta/pieces/demo-p79-cutout.png", "tote_bag", null),
                                wi("f5-3", "鞋履", "shoes", "柔粉漆皮双蝴蝶结厚底玛丽珍", "柔粉", "#F4C2CE", "36", "189", "热风", "/alta/pieces/demo-p67-cutout.png", "loafers", null),
                                wi("f5-4", "包袋", "bag", "甜美蕾丝蝴蝶结爱心手提包", "柔粉", "#F4C2CE", "均码", "149", "设计包袋", "/alta/pieces/demo-p62-cutout.png", "crossbody_bag", null)
                        ), 298, 15, 38,
                        List.of("纯白堆堆袜配玛丽珍超级遮小腿肚！")),

                seed("麦田打工人", "flatlay", "优衣库/无印早八平铺｜燕麦大衣 × 白衬衫 × 奶油阔腿裤",
                        "所有普通打工人衣橱里几乎都能找到的一组浅色系通勤方案：系带燕麦风衣/大衣加白色挺括衬衫，踩双小白德训鞋赶地铁毫不费力。",
                        "/alta/pieces/beige-belted-coat.webp", 165, 53, "H型直筒", "中性百搭", "武汉", 17, "通勤", "499",
                        List.of("平铺穿搭", "早八通勤", "平价日常"),
                        List.of(
                                wi("f6-1", "外套", "outerwear", "浅燕麦双排扣系带大衣", "燕麦", "#DFD3C3", "M", "399", "UNIQLO", "/alta/pieces/beige-belted-coat.webp", "trench", null),
                                wi("f6-2", "上衣", "top", "纯白免烫垂感基础衬衫", "纯白", "#FFFFFF", "M", "149", "MUJI", "/alta/pieces/white-shirt.webp", "tshirt", null),
                                wi("f6-3", "下装", "bottom", "浅燕麦高腰垂感直筒阔腿裤", "燕麦", "#DFD3C3", "M", "199", "UNIQLO", "/alta/pieces/cream-wide-pants.webp", "trousers", null),
                                wi("f6-4", "鞋履", "shoes", "白色简约复古德训鞋", "纯白", "#FFFFFF", "37", "199", "热风", "/alta/pieces/veja-white-sneakers.webp", "sneakers", null)
                        ), 366, 20, 68,
                        List.of("这一套我衣橱直接凑齐 3 件，点下复刻就能试穿太方便了！"))
        );

        for (int i = 0; i < seeds.size(); i++) {
            SeedSpec s = seeds.get(i);
            CommunityPost post = new CommunityPost();
            post.setUserId(null); // Global seed posts (read-only community showcase)
            post.setAuthorName(s.authorName());
            post.setAuthorAvatar(s.coverUrl());
            post.setSourceType(s.sourceType());
            post.setTitle(s.title());
            post.setCaption(s.caption());
            post.setCoverImageUrl(s.coverUrl());
            post.setGender("womens");
            post.setHeightCm(s.heightCm());
            post.setWeightKg(s.weightKg());
            post.setBodyShape(s.bodyShape());
            post.setColorSeason(s.colorSeason());
            post.setCity(s.city());
            post.setWeatherTemp(s.temp());
            post.setSceneTag(s.sceneTag());
            post.setBudgetTotal(new BigDecimal(s.budget()));
            post.setHashtagsJson(jsonUtils.toJson(s.hashtags()));
            post.setWornItemsJson(jsonUtils.toJson(s.wornItems()));
            post.setLikesCount(s.likes());
            post.setCommentsCount(commentUserId != null ? s.starterComments().size() : 0);
            post.setRestylesCount(s.restyles());
            post.setStatus("PUBLISHED");
            post.setCreatedAt(now.minusHours((long) i * 3 + 1));
            post.setUpdatedAt(now.minusHours((long) i * 3 + 1));
            postMapper.insert(post);

            if (commentUserId != null) {
                for (int cIdx = 0; cIdx < s.starterComments().size(); cIdx++) {
                    CommunityComment c = new CommunityComment();
                    c.setPostId(post.getId());
                    c.setUserId(commentUserId);
                    c.setAuthorName(cIdx == 0 ? "热心穿搭路人" : "小红书同好");
                    c.setContent(s.starterComments().get(cIdx));
                    c.setCreatedAt(now.minusMinutes((long) (i * 15 + cIdx * 7 + 5)));
                    commentMapper.insert(c);
                }
            }
        }
        log.info("Seeded {} approachable Chinese young-woman community posts.", seeds.size());
    }

    private CommunityPost requirePublishedPost(Long postId) {
        CommunityPost post = postMapper.selectById(postId);
        if (post == null || !"PUBLISHED".equalsIgnoreCase(post.getStatus())) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "穿搭帖子不存在或已删除");
        }
        return post;
    }

    private CommunityDto.PostSummaryVo toSummaryVo(CommunityPost p,
                                                   Long viewerUserId,
                                                   UserPreference pref,
                                                   boolean liked,
                                                   List<WardrobeItem> viewerWardrobe) {
        Integer viewerHeight = pref.getHeightCm();
        Integer heightDiff = (viewerHeight != null && p.getHeightCm() != null)
                ? Math.abs(viewerHeight - p.getHeightCm()) : null;
        String matchHint = null;
        if (heightDiff != null && heightDiff <= 3) {
            matchHint = heightDiff == 0 ? "和你同身高 · 版型参考度极高" : "和你身高差仅 " + heightDiff + "cm";
        } else if (pref.getBodyShape() != null && Objects.equals(pref.getBodyShape(), p.getBodyShape())) {
            matchHint = "同为「" + p.getBodyShape() + "」身材参考";
        } else if (pref.getColorSeason() != null && Objects.equals(pref.getColorSeason(), p.getColorSeason())) {
            matchHint = "同为「" + p.getColorSeason() + "」肤色季型";
        }

        List<CommunityDto.WornItemVo> worn = parseWornItems(p.getWornItemsJson());
        enrichWornItemsForViewer(worn, viewerWardrobe, null);

        return CommunityDto.PostSummaryVo.builder()
                .id(p.getId())
                .userId(p.getUserId())
                .authorName(p.getAuthorName())
                .authorAvatar(p.getAuthorAvatar())
                .sourceType(p.getSourceType())
                .title(p.getTitle())
                .caption(p.getCaption())
                .coverImageUrl(p.getCoverImageUrl())
                .gender(p.getGender())
                .heightCm(p.getHeightCm())
                .weightKg(p.getWeightKg())
                .bodyShape(p.getBodyShape())
                .colorSeason(p.getColorSeason())
                .city(p.getCity())
                .weatherTemp(p.getWeatherTemp())
                .sceneTag(p.getSceneTag())
                .budgetTotal(p.getBudgetTotal())
                .hashtags(jsonUtils.toStringList(p.getHashtagsJson()))
                .wornItems(worn)
                .likesCount(p.getLikesCount() != null ? p.getLikesCount() : 0)
                .commentsCount(p.getCommentsCount() != null ? p.getCommentsCount() : 0)
                .restylesCount(p.getRestylesCount() != null ? p.getRestylesCount() : 0)
                .liked(liked)
                .canDelete(p.getUserId() != null && viewerUserId.equals(p.getUserId()))
                .heightDiffCm(heightDiff)
                .matchHint(matchHint)
                .sourcePlatform(p.getSourcePlatform() != null ? p.getSourcePlatform() : "alta")
                .externalNoteId(p.getExternalNoteId())
                .sourceUrl(p.getSourceUrl())
                .imageWidth(p.getImageWidth())
                .imageHeight(p.getImageHeight())
                .syncedAt(p.getSyncedAt() != null ? p.getSyncedAt().format(SYNC_FMT) : null)
                .breakdownReady(!worn.isEmpty())
                .createdAt(p.getCreatedAt() != null ? p.getCreatedAt().format(TIME_FMT) : "")
                .build();
    }

    private void enrichWornItemsForViewer(List<CommunityDto.WornItemVo> items,
                                          List<WardrobeItem> viewerWardrobe,
                                          BigDecimal budgetOverride) {
        if (items == null || items.isEmpty()) return;
        for (CommunityDto.WornItemVo item : items) {
            String query = ExternalSearchLinkBuilder.buildCleanQuery(item.getColor(), item.getName(), item.getBrand());
            BigDecimal cap = budgetOverride != null ? budgetOverride : item.getPrice();
            item.setExternalLinks(ExternalSearchLinkBuilder.buildLinks(query, item.getCategory(), cap));
            if (viewerWardrobe != null && !viewerWardrobe.isEmpty()) {
                VisionRecognitionService.MatchScoreResult match = visionRecognitionService.matchWornItemToWardrobe(
                        viewerWardrobe, item.getCategory(), item.getSubCategory(), item.getName(), item.getColor(), item.getSvgType());
                if (match != null) {
                    item.setMatchedWardrobeItemId(match.itemId());
                    item.setMatchedWardrobeName(match.itemName());
                    item.setSimilarity(match.similarity());
                } else {
                    item.setMatchedWardrobeItemId(null);
                    item.setMatchedWardrobeName(null);
                    item.setSimilarity(0);
                }
            }
        }
    }

    private List<CommunityDto.WornItemVo> parseWornItems(String json) {
        return jsonUtils.fromJson(json, new TypeReference<List<CommunityDto.WornItemVo>>() {}, Collections.emptyList());
    }

    private double scorePriority(CommunityPost p, UserPreference pref, int targetTemp, boolean prioritizeFreshSync) {
        double score = 50.0;
        if (prioritizeFreshSync) {
            if ("xhs_sync".equalsIgnoreCase(p.getSourceType())) score += 16.0;
            LocalDateTime refTime = p.getSyncedAt() != null ? p.getSyncedAt() : p.getCreatedAt();
            if (refTime != null) {
                long hours = Math.max(0, java.time.Duration.between(refTime, LocalDateTime.now()).toHours());
                score += Math.max(0, 18.0 - hours * 0.25);
            }
        }
        if (pref.getHeightCm() != null && p.getHeightCm() != null) {
            int diff = Math.abs(pref.getHeightCm() - p.getHeightCm());
            score += Math.max(0, 22.0 - diff * 1.8);
        }
        if (pref.getBodyShape() != null && pref.getBodyShape().equals(p.getBodyShape())) {
            score += 14.0;
        }
        if (pref.getColorSeason() != null && pref.getColorSeason().equals(p.getColorSeason())) {
            score += 10.0;
        }
        if (p.getWeatherTemp() != null) {
            score += Math.max(0, 12.0 - Math.abs(p.getWeatherTemp() - targetTemp) * 1.2);
        }
        score += Math.min(20.0, (p.getLikesCount() != null ? p.getLikesCount() : 0) * 0.03);
        return score;
    }

    private boolean isGenuineRealPost(CommunityPost p) {
        if (p == null) return false;
        String st = p.getSourceType();
        return "xhs_sync".equalsIgnoreCase(st) || "ootd_photo".equalsIgnoreCase(st);
    }

    private boolean matchesSourceType(String actual, String filter) {
        if (filter.isEmpty() || "all".equals(filter)) return true;
        if ("real".equals(filter)) return "xhs_sync".equalsIgnoreCase(actual) || "ootd_photo".equalsIgnoreCase(actual);
        if ("flatlay".equals(filter)) return "flatlay".equalsIgnoreCase(actual);
        if ("ootd".equals(filter)) return !"flatlay".equalsIgnoreCase(actual);
        return filter.equalsIgnoreCase(actual);
    }

    private String resolveExternalNoteId(CommunityDto.IngestItemRequest item, String safeSourceUrl) {
        if (item.getExternalNoteId() != null && !item.getExternalNoteId().isBlank()) {
            String clean = item.getExternalNoteId().trim();
            return clean.length() > 110 ? clean.substring(0, 110) : clean;
        }
        if (safeSourceUrl != null) {
            Matcher m = XHS_NOTE_ID_PATTERN.matcher(safeSourceUrl);
            if (m.find()) {
                return m.group(1);
            }
        }
        String raw = Objects.toString(item.getCoverImageUrl(), "") + "|" + Objects.toString(item.getTitle(), "");
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(raw.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder("xhs_");
            for (int i = 0; i < 8; i++) sb.append(String.format("%02x", d[i]));
            return sb.toString();
        } catch (Exception e) {
            return "xhs_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        }
    }

    private String sanitizeExternalSourceUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) return null;
        String trimmed = rawUrl.trim();
        if (!trimmed.startsWith("https://")) return null;
        if (trimmed.contains("xiaohongshu.com/") || trimmed.contains("rednote.com/") || trimmed.contains("xhslink.com/")) {
            return trimmed.length() > 490 ? trimmed.substring(0, 490) : trimmed;
        }
        return null;
    }

    private List<String> inferHashtags(String text, List<String> incoming, String batchTag) {
        LinkedHashSet<String> tags = new LinkedHashSet<>();
        if (batchTag != null && !batchTag.isBlank()) {
            tags.add(batchTag.replace("#", "").trim());
        }
        if (incoming != null) {
            for (String t : incoming) {
                if (t != null && !t.isBlank()) {
                    tags.add(t.replace("#", "").trim());
                }
            }
        }
        String lower = Objects.toString(text, "").toLowerCase(Locale.ROOT);
        if (lower.contains("对镜") || lower.contains("镜子")) tags.add("对镜拍");
        if (lower.contains("黑丝") || lower.contains("丝袜") || lower.contains("渔网")) tags.add("黑丝高跟");
        if (lower.contains("过膝") || lower.contains("长靴") || lower.contains("显腿长")) tags.add("过膝袜显腿长");
        if (lower.contains("高跟") || lower.contains("尖头") || lower.contains("细跟") || lower.contains("猫跟")) tags.add("高跟约会");
        if (lower.contains("百褶") || lower.contains("jk") || lower.contains("迷你裙")) tags.add("甜酷百褶");
        if (lower.contains("纯欲") || lower.contains("约会") || lower.contains("撩") || lower.contains("性感")) tags.add("温柔纯欲");
        if (lower.contains("连衣裙") || lower.contains("吊带裙") || lower.contains("短裙") || lower.contains("半裙")) tags.add("裙装穿搭");
        if (lower.contains("通勤") || lower.contains("早八") || lower.contains("上班")) tags.add("早八通勤");
        if (tags.isEmpty()) tags.add("日常穿搭");
        return tags.stream().limit(5).collect(Collectors.toList());
    }

    private Integer extractHeightCm(String text) {
        if (text == null || text.isBlank()) return null;
        Matcher m = HEIGHT_CM_PATTERN.matcher(text);
        if (m.find()) {
            try {
                int h = Integer.parseInt(m.group(1));
                if (h >= 145 && h <= 188) return h;
            } catch (NumberFormatException ignored) {}
        }
        return null;
    }

    private String inferSceneTag(String text) {
        String lower = Objects.toString(text, "").toLowerCase(Locale.ROOT);
        if (lower.contains("约会") || lower.contains("夜场") || lower.contains("酒") || lower.contains("纯欲") || lower.contains("派对")) return "约会";
        if (lower.contains("通勤") || lower.contains("早八") || lower.contains("上班") || lower.contains("面试")) return "通勤";
        if (lower.contains("对镜") || lower.contains("在家") || lower.contains("居家") || lower.contains("试衣间")) return "居家对镜";
        if (lower.contains("逛街") || lower.contains("探店") || lower.contains("出街") || lower.contains("旅游")) return "出街";
        return "周末";
    }

    private String inferBodyShapeHint(String text) {
        String lower = Objects.toString(text, "").toLowerCase(Locale.ROOT);
        if (lower.contains("梨形")) return "梨形曲线";
        if (lower.contains("苹果")) return "苹果型";
        if (lower.contains("沙漏") || lower.contains("曲线")) return "沙漏型";
        if (lower.contains("小个子")) return "H型直筒";
        return null;
    }

    private String buildBreakdownContextHint(CommunityPost post) {
        StringBuilder sb = new StringBuilder();
        if (post.getTitle() != null) sb.append(post.getTitle()).append(" ");
        if (post.getCaption() != null) sb.append(post.getCaption()).append(" ");
        if (post.getHashtagsJson() != null) sb.append(post.getHashtagsJson());
        return sb.toString().trim();
    }

    private boolean matchesTag(CommunityPost p, String tagFilter) {
        if (containsIgnoreCase(p.getHashtagsJson(), tagFilter)) return true;
        if (containsIgnoreCase(p.getSceneTag(), tagFilter)) return true;
        return containsIgnoreCase(p.getTitle(), tagFilter);
    }

    private boolean matchesQuery(CommunityPost p, String qFilter) {
        return containsIgnoreCase(p.getTitle(), qFilter)
                || containsIgnoreCase(p.getCaption(), qFilter)
                || containsIgnoreCase(p.getAuthorName(), qFilter)
                || containsIgnoreCase(p.getCity(), qFilter)
                || containsIgnoreCase(p.getBodyShape(), qFilter)
                || containsIgnoreCase(p.getSceneTag(), qFilter)
                || containsIgnoreCase(p.getHashtagsJson(), qFilter)
                || containsIgnoreCase(p.getWornItemsJson(), qFilter);
    }

    private WardrobeItem findBestSlotMatch(List<WardrobeItem> wardrobe, FormulaSlotSpec spec, Set<Long> usedIds) {
        WardrobeItem best = null;
        int bestScore = 0;
        for (WardrobeItem item : wardrobe) {
            if (usedIds.contains(item.getId())) continue;
            if (!categoriesRoughlyMatch(spec.category(), item.getCategory())) continue;
            int score = 55;
            String itemSvg = item.getSvgType() != null ? item.getSvgType() : "";
            if (spec.svgType().equalsIgnoreCase(itemSvg)) score += 20;
            if (item.getColor() != null && spec.color() != null &&
                    (item.getColor().contains(spec.color()) || spec.color().contains(item.getColor()))) {
                score += 15;
            }
            String hay = (Objects.toString(item.getName(), "") + " " + Objects.toString(item.getSubCategory(), "")).toLowerCase();
            for (String tk : spec.itemTitle().split("[\\s/×+]+")) {
                if (tk.length() >= 2 && hay.contains(tk.toLowerCase())) {
                    score += 8;
                }
            }
            if (score > bestScore) {
                bestScore = score;
                best = item;
            }
        }
        return bestScore >= 60 ? best : null;
    }

    private boolean categoriesRoughlyMatch(String expected, String actual) {
        if (expected == null || actual == null) return false;
        if (expected.equalsIgnoreCase(actual)) return true;
        return ("top".equalsIgnoreCase(expected) && "outerwear".equalsIgnoreCase(actual))
                || ("outerwear".equalsIgnoreCase(expected) && "top".equalsIgnoreCase(actual));
    }

    private String validateSafeCoverUrl(String url) {
        if (!isAllowedStaticOrUploadUrl(url)) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "不支持无效图片链接或 Base64 数据，请上传图片或选择站内方案");
        }
        return url;
    }

    private boolean isAllowedStaticOrUploadUrl(String url) {
        if (url == null || url.isBlank()) return false;
        String lower = url.trim().toLowerCase(Locale.ROOT);
        if (lower.startsWith("data:") || lower.startsWith("javascript:")) return false;
        return url.startsWith("/uploads/")
                || url.startsWith("/community/")
                || url.startsWith("/alta/pieces/");
    }

    private static CommunityDto.FacetOption facet(String key, String label, int count) {
        return CommunityDto.FacetOption.builder().key(key).label(label).count(count).build();
    }

    private static CommunityDto.WornItemVo wi(String id, String slotLabel, String cat, String name, String color,
                                              String hex, String size, String price, String brand, String img,
                                              String svg, com.wardrobe.model.dto.VisionDto.BoundingBox bbox) {
        return CommunityDto.WornItemVo.builder()
                .id(id)
                .slotLabel(slotLabel)
                .category(cat)
                .name(name)
                .color(color)
                .colorHex(hex)
                .size(size)
                .price(new BigDecimal(price))
                .brand(brand)
                .imageUrl(img)
                .svgType(svg)
                .bbox(bbox)
                .build();
    }

    private static SeedSpec seed(String author, String sourceType, String title, String caption, String coverUrl,
                                 int heightCm, int weightKg, String bodyShape, String colorSeason, String city,
                                 int temp, String sceneTag, String budget, List<String> hashtags,
                                 List<CommunityDto.WornItemVo> wornItems, int likes, int comments, int restyles,
                                 List<String> starterComments) {
        return new SeedSpec(author, sourceType, title, caption, coverUrl, heightCm, weightKg, bodyShape,
                colorSeason, city, temp, sceneTag, budget, hashtags, wornItems, likes, comments, restyles, starterComments);
    }

    private static FormulaSlotSpec slotSpec(String slotLabel, String category, String itemTitle,
                                            String color, String colorHex, String svgType, String searchQuery) {
        return new FormulaSlotSpec(slotLabel, category, itemTitle, color, colorHex, svgType, searchQuery);
    }

    private static String trimLower(String s) {
        return s == null ? "" : s.trim().toLowerCase(Locale.ROOT);
    }

    private static boolean containsIgnoreCase(String haystack, String needleLower) {
        return haystack != null && haystack.toLowerCase(Locale.ROOT).contains(needleLower);
    }

    private static String categoryLabel(String cat) {
        if (cat == null) return "单品";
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

    private record SeedSpec(String authorName, String sourceType, String title, String caption, String coverUrl,
                            int heightCm, int weightKg, String bodyShape, String colorSeason, String city,
                            int temp, String sceneTag, String budget, List<String> hashtags,
                            List<CommunityDto.WornItemVo> wornItems, int likes, int comments, int restyles,
                            List<String> starterComments) {}

    private record FormulaSlotSpec(String slotLabel, String category, String itemTitle,
                                   String color, String colorHex, String svgType, String searchQuery) {}

    private record FormulaTemplate(String id, String title, String subtitle, int tempMin, int tempMax,
                                   String sceneTag, String bodyTip, List<FormulaSlotSpec> slots) {}
}
