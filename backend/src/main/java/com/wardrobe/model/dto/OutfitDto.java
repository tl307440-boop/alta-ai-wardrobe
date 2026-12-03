package com.wardrobe.model.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

public class OutfitDto {

    @Data
    public static class ReferencePieceInput {
        private String name;
        private String category;
        private String subCategory;
        private String color;
        private String colorHex;
        private Long matchedWardrobeItemId;
    }

    @Data
    public static class RecommendRequest {
        /** daily_weather | nl_query | anchor_item | inspiration_img | inspiration_restyle */
        private String triggerType = "daily_weather";
        private String sceneTag;
        private String userQuery;
        private Long anchorItemId;
        private BigDecimal budgetLimit;
        private String refineInstruction;
        private Long basePlanId;
        /** Optional weather override from header/lookbook simulator */
        private Integer weatherTemp;
        private String weatherCondition;
        private String weatherIcon;
        private String weatherCity;
        /** Revive neglected/idle wardrobe pieces (wearCount <= 2) */
        private Boolean reviveIdle;
        /** Optional item IDs to penalize/avoid (used by dislike-and-replace) */
        private List<Long> excludeItemIds;
        /** Optional candidate batch size (1..3) used by /outfit/recommend/batch */
        private Integer candidateCount;
        /** Optional inspiration source for 1:1 wardrobe restyling */
        private Long sourcePostId;
        private String inspirationImageUrl;
        private List<ReferencePieceInput> referencePieces;
    }

    @Data
    public static class SwapSlotRequest {
        private String category;
        private List<Long> excludeItemIds;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CollageNode {
        private String nodeKey;
        private String slotKey;
        private Long itemId;
        private Double x;        // percentage 0..100
        private Double y;        // percentage 0..100
        private Double scale;    // 0.35..2.2
        private Double rotation; // degrees -180..180
        @JsonProperty("zIndex")
        private Integer zIndex;
        private Boolean flipX;
        private String customName;
        private String customImageUrl;
        private String customSvgType;
        private String customColorHex;
        private String labelText;
    }

    @Data
    public static class SaveCollageLayoutRequest {
        private List<CollageNode> nodes;
    }

    @Data
    public static class AddPlanItemRequest {
        @jakarta.validation.constraints.NotNull(message = "单品 ID 不能为空")
        private Long itemId;
    }

    @Data
    public static class RemixItemInput {
        /** Optional owned wardrobe item ID (when mixing owned pieces alongside cutout drafts) */
        private Long existingWardrobeItemId;
        private String name;
        private String category;
        private String subCategory;
        private String color;
        private String colorHex;
        private List<String> seasons;
        private List<String> styleTags;
        private String material;
        private String svgType;
        private String processedImageUrl;
        private String originalImageUrl;
        private String searchKeywords;
        private String remark;
    }

    @Data
    public static class CreateRemixPlanRequest {
        private String themeTitle;
        private String sceneTag;
        private String sourceLabel;
        private String sourceImageUrl;
        private String aiReasoning;
        private List<RemixItemInput> items;
    }

    @Data
    public static class TryOnRequest {
        private String stylePreset;       // studio_white | street_shanghai | magazine_editorial | window_light
        private String customPrompt;
        private Boolean useReferencePhoto = true;
        private String generationMode;    // auto | fast | chat_stream | hd
        private String modelPreset;       // "user" | "/alta/models/female-1.jpg" | ...
        private String upperGarmentPreference; // "auto" | "outerwear" | "top"
        private String clientOrigin;      // browser origin e.g. http://47.111.163.151:8680
        private Boolean enableQualityCheck = true;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class VisualPieceFeatureVo {
        private String slotKey;
        private String slotLabel;
        private Long itemId;
        private String name;
        private String imageUrl;
        private String colorHex;
        private String svgType;
        private String zhSummary;
        private String enPrompt;
        private boolean visualGrounded;
        private boolean vtonApplied;
        /**
         * applied | missing | text_reference | not_applied
         */
        private String vtonStatus;
        private String vtonStatusNote;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TryOnVisualReportVo {
        private boolean usedRealVlm;
        private int referencedGarmentCount;
        private boolean usedGarmentImagesInGen;
        private String engineType; // dashscope_vton | general_image | editorial_fallback
        private String vtonFallbackReason;
        private String overallPalette;
        private String bodyProfile;
        private String sceneLabel;
        private List<VisualPieceFeatureVo> pieces;
        private Boolean qualityCheckExecuted;
        private Boolean qualityCheckPassed;
        private Integer qualityScore;
        private Integer qualityRetryCount;
        private String qualitySummary;
        private List<String> qualityIssues;
        private List<String> qualityMissingSlots;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TryOnResultVo {
        private Long planId;
        private String previewImageUrl;
        private boolean usedRealImageModel;
        private boolean usedReferencePhoto;
        private String modelUsed;
        private String endpointUsed;
        private String promptUsed;
        private String notice;
        private TryOnVisualReportVo visualReport;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TryOnJobVo {
        private Long id;
        private Long planId;
        private String planThemeTitle;
        private String status; // QUEUED | PROCESSING | SUCCEEDED | FAILED
        private String stylePreset;
        private String generationMode;
        private boolean useReferencePhoto;
        private boolean usedRealImageModel;
        private boolean usedReferencePhoto;
        private String modelUsed;
        private String endpointUsed;
        private String promptUsed;
        private String previewImageUrl;
        private String notice;
        private String errorMessage;
        private TryOnVisualReportVo visualReport;
        private LocalDateTime createdAt;
        private LocalDateTime updatedAt;
    }

    @Data
    public static class RecordHistoryRequest {
        private Long planId;
        private String themeTitle;
        private LocalDate wearDate;
        private String sceneTag;
        private String weatherInfo;
        private Integer weatherTemp;
        private String weatherIcon;
        private List<Long> itemIds;
        private String aiReasoning;
        private String ootdPhotoUrl;
        private Integer feedbackScore = 5;
        private String notes;
    }

    @Data
    public static class UpdateHistoryRequest {
        private Integer feedbackScore;
        private String notes;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SuggestedSwapVo {
        private Long itemId;
        private String itemName;
        private String category;
        private String reason;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class OutfitCritiqueVo {
        private Integer overallScore;
        private Integer colorScore;
        private Integer proportionScore;
        private Integer sceneScore;
        private String headline;
        private List<String> highlights;
        private List<String> improvements;
        private SuggestedSwapVo suggestedSwap;
        private boolean usedRealVlm;
        private String modelUsed;
        private String notice;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class MissingSlotVo {
        private String category;
        private String name;
        private String color;
        private String colorHex;
        private String svgType;
        private String keywords;
        private String reason;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PlanSlotVo {
        private String slotKey;
        private String slotLabel;
        private boolean isMissing;
        private boolean isAnchor;
        private WardrobeDto.ItemVo item;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ProductVo {
        private Long id;
        private String title;
        private String category;
        private String color;
        private String colorHex;
        private String svgType;
        private List<String> styleTags;
        private BigDecimal price;
        private String platform;
        private String platformLabel;
        private String imageUrl;
        private String productUrl;
        private String description;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PlanVo {
        private Long id;
        private String themeTitle;
        private String triggerType;
        private String sceneTag;
        private WeatherVo weatherSnapshot;
        private String userQuery;
        private String inspirationImageUrl;
        private List<PlanSlotVo> slots;
        private List<MissingSlotVo> missingItems;
        private List<ProductVo> recommendedProducts;
        private String aiReasoning;
        private BigDecimal matchScore;
        private List<CollageNode> collageLayout;
        private String tryOnImageUrl;
        private boolean isFavorite;
        private boolean usedRealLlm;
        private boolean usedVisualReview;
        private LocalDateTime createdAt;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class HistoryVo {
        private Long id;
        private Long planId;
        private String themeTitle;
        private LocalDate wearDate;
        private String sceneTag;
        private String weatherInfo;
        private Integer weatherTemp;
        private String weatherIcon;
        private List<Long> itemIds;
        private List<WardrobeDto.ItemVo> items;
        private List<String> palette;
        private String aiReasoning;
        private String ootdPhotoUrl;
        private Integer feedbackScore;
        private String notes;
    }
}
