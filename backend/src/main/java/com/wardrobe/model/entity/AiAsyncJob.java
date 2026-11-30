package com.wardrobe.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("ai_async_job")
public class AiAsyncJob {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private String jobType;
    private String status;
    private String title;
    private String clientRefKey;
    private String stageLabel;
    private Integer progressHint;
    private String resultJson;
    private String errorMessage;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
