package com.wardrobe.model.dto;

import com.wardrobe.common.ExternalSearchLinkBuilder;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.List;

public class CommunityDto {

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class WornItemVo {
        private String id;
        private String name;
        private String category;
        private String subCategory;
        private String slotLabel;
        private String color;
        private String colorHex;
        private String size;
        private BigDecimal price;
        private String brand;
        private String imageUrl;
        private String svgType;
        private VisionDto.BoundingBox bbox;
        private Long matchedWardrobeItemId;
        private String matchedWardrobeName;
        private Integer similarity;
        private List<ExternalSearchLinkBuilder.ExternalSearchLink> externalLinks;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CommentVo {
        private Long id;
        private Long postId;
        private Long userId;
        private String authorName;
        private String content;
        private boolean canDelete;
        private String createdAt;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PostSummaryVo {
        private Long id;
        private Long userId;
        private String authorName;
        private String authorAvatar;
        private String sourceType; // ootd_photo | flatlay | tryon | seed
        private String title;
        private String caption;
        private String coverImageUrl;
        private String gender;
        private Integer heightCm;
        private Integer weightKg;
        private String bodyShape;
        private String colorSeason;
        private String city;
        private Integer weatherTemp;
        private String sceneTag;
        private BigDecimal budgetTotal;
        private List<String> hashtags;
        private List<WornItemVo> wornItems;
        private int likesCount;
        private int commentsCount;
        private int restylesCount;
        private boolean liked;
        private boolean canDelete;
        private Integer heightDiffCm;
        private String matchHint;
        private String sourcePlatform;
        private String externalNoteId;
        private String sourceUrl;
        private Integer imageWidth;
        private Integer imageHeight;
        private String syncedAt;
        private boolean breakdownReady;
        private String createdAt;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PostDetailVo {
        private Long id;
        private Long userId;
        private String authorName;
        private String authorAvatar;
        private String sourceType;
        private String title;
        private String caption;
        private String coverImageUrl;
        private String gender;
        private Integer heightCm;
        private Integer weightKg;
        private String bodyShape;
        private String colorSeason;
        private String city;
        private Integer weatherTemp;
        private String sceneTag;
        private BigDecimal budgetTotal;
        private List<String> hashtags;
        private List<WornItemVo> wornItems;
        private int likesCount;
        private int commentsCount;
        private int restylesCount;
        private boolean liked;
        private boolean canDelete;
        private Integer heightDiffCm;
        private String matchHint;
        private String sourcePlatform;
        private String externalNoteId;
        private String sourceUrl;
        private Integer imageWidth;
        private Integer imageHeight;
        private String syncedAt;
        private boolean breakdownReady;
        private String createdAt;
        private List<CommentVo> comments;
        private List<PostSummaryVo> relatedPosts;
        private String xhsMoreUrl;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class FeedResponse {
        private List<PostSummaryVo> posts;
        private int total;
        private int likedCount;
        private boolean usingSeedFallback;
        private int syncedCount;
        private String lastSyncedAt;
        private String xhsMoreUrl;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class FacetOption {
        private String key;
        private String label;
        private int count;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class FiltersVo {
        private List<FacetOption> heights;
        private List<FacetOption> bodyShapes;
        private List<FacetOption> scenes;
        private List<FacetOption> sourceTypes;
        private Integer userHeightCm;
        private String userBodyShape;
        private String userColorSeason;
        private String userCity;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CreatePostRequest {
        private String title;
        private String caption;
        private String sourceType;
        private String coverImageUrl;
        private Long planId;
        private Long historyId;
        private String gender;
        private Integer heightCm;
        private Integer weightKg;
        private String bodyShape;
        private String colorSeason;
        private String city;
        private Integer weatherTemp;
        private String sceneTag;
        private BigDecimal budgetTotal;
        private List<String> hashtags;
        private List<WornItemVo> wornItems;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CreateCommentRequest {
        private String content;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class LikeToggleVo {
        private Long postId;
        private boolean liked;
        private int likesCount;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RestyleVo {
        private Long postId;
        private int restylesCount;
        private String promptQuery;
        private List<String> styleTags;
        private String coverImageUrl;
        private List<WornItemVo> referencePieces;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class FormulaSlotVo {
        private String slotLabel;
        private String category;
        private String itemTitle;
        private String color;
        private String colorHex;
        private String svgType;
        private boolean owned;
        private WardrobeDto.ItemVo matchedItem;
        private String searchQuery;
        private List<ExternalSearchLinkBuilder.ExternalSearchLink> externalLinks;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class OutfitFormulaVo {
        private String id;
        private String title;
        private String subtitle;
        private int tempMin;
        private int tempMax;
        private String tempLabel;
        private String sceneTag;
        private String bodyTip;
        private int ownedCount;
        private int totalCount;
        private int coveragePct;
        private List<FormulaSlotVo> slots;
        private String restyleQuery;
        private String xhsMoreUrl;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class IngestItemRequest {
        private String externalNoteId;
        private String sourcePlatform;
        private String sourceUrl;
        private String title;
        private String caption;
        private String authorName;
        private String authorAvatarUrl;
        private String coverImageUrl;
        private String imageBase64;
        private Integer imageWidth;
        private Integer imageHeight;
        private Integer likesCount;
        private List<String> hashtags;
        private String sceneTag;
        private Integer heightCm;
        private String city;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class BatchIngestRequest {
        private List<IngestItemRequest> items;
        private String batchTag;
        private String sourcePlatform;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class BatchIngestVo {
        private int inserted;
        private int updated;
        private int skipped;
        private int failed;
        private List<String> errors;
        private List<PostSummaryVo> posts;
        private String lastSyncedAt;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SyncStatusVo {
        private int syncedCount;
        private int realPhotoCount;
        private int flatlayCount;
        private boolean usingSeedFallback;
        private String lastSyncedAt;
        private List<String> recentTags;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class BreakdownVo {
        private Long postId;
        private List<WornItemVo> wornItems;
        private boolean usedRealLlm;
        private boolean cached;
        private String notice;
    }
}
