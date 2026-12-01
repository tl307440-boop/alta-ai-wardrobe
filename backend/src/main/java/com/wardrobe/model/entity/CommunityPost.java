package com.wardrobe.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@TableName("community_post")
public class CommunityPost {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private String authorName;
    private String authorAvatar;
    private String sourceType; // ootd_photo | flatlay | tryon | seed
    private String title;
    private String caption;
    private String coverImageUrl;
    private String gender; // womens | mens | unisex
    private Integer heightCm;
    private Integer weightKg;
    private String bodyShape;
    private String colorSeason;
    private String city;
    private Integer weatherTemp;
    private String sceneTag;
    private BigDecimal budgetTotal;
    private String hashtagsJson;
    private String wornItemsJson;
    private Integer likesCount;
    private Integer commentsCount;
    private Integer restylesCount;
    private String status; // PUBLISHED | DELETED
    private String sourcePlatform; // alta | xhs
    private String externalNoteId;
    private String sourceUrl;
    private Integer imageWidth;
    private Integer imageHeight;
    private LocalDateTime syncedAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
