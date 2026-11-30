package com.wardrobe.model.dto;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

public class AiJobDto {

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class JobVo {
        private Long id;
        private String jobType;
        private String status;
        private String title;
        private String clientRefKey;
        private String stageLabel;
        private Integer progressHint;
        private JsonNode result;
        private String errorMessage;
        private LocalDateTime createdAt;
        private LocalDateTime updatedAt;
    }
}
