package com.wardrobe.controller;

import com.wardrobe.common.Result;
import com.wardrobe.model.dto.AiJobDto;
import com.wardrobe.model.dto.VisionDto;
import com.wardrobe.security.UserContextHolder;
import com.wardrobe.service.AiAsyncJobService;
import com.wardrobe.service.VisionRecognitionService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;

@RestController
@RequestMapping("/api/vision")
@RequiredArgsConstructor
public class VisionController {
    private final VisionRecognitionService visionService;
    private final AiAsyncJobService aiAsyncJobService;

    @PostMapping("/recognize-item")
    public Result<VisionDto.ItemRecognitionVo> recognizeItem(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "cutoutFile", required = false) MultipartFile cutoutFile,
            @RequestParam(value = "sourceType", defaultValue = "photo") String sourceType) {
        return Result.ok(visionService.recognizeItem(UserContextHolder.getUserId(), file, cutoutFile, sourceType));
    }

    /** One photo in, N garments out (each with a normalized bounding box) for multi-item wardrobe ingestion. */
    @PostMapping("/detect-items")
    public Result<VisionDto.ItemsDetectionVo> detectItems(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "sourceType", defaultValue = "photo") String sourceType) {
        return Result.ok(visionService.detectItems(UserContextHolder.getUserId(), file, sourceType));
    }

    /** Persists one client-side crop (+ optional browser cutout) of a detected garment. */
    @PostMapping("/store-item-image")
    public Result<VisionDto.StoredItemImageVo> storeItemImage(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "cutoutFile", required = false) MultipartFile cutoutFile) {
        return Result.ok(visionService.storeItemImage(UserContextHolder.getUserId(), file, cutoutFile));
    }

    /** Reconstructs one worn/occluded garment into a centered pure-white studio flat-lay cutout (Try-Off). */
    @PostMapping("/reconstruct-flatlay")
    public Result<VisionDto.FlatLayReconstructVo> reconstructFlatLay(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "cropFile", required = false) MultipartFile cropFile,
            @RequestParam(value = "cutoutFile", required = false) MultipartFile cutoutFile,
            @RequestParam("name") String name,
            @RequestParam(value = "category", defaultValue = "top") String category,
            @RequestParam(value = "subCategory", required = false) String subCategory,
            @RequestParam(value = "color", required = false) String color,
            @RequestParam(value = "material", required = false) String material,
            @RequestParam(value = "styleTags", required = false) String styleTags,
            @RequestParam(value = "removeWhiteBg", defaultValue = "true") boolean removeWhiteBg) {
        return Result.ok(visionService.reconstructGarmentFlatLay(
                UserContextHolder.getUserId(), file, cropFile, cutoutFile, name, category, subCategory, color, material, styleTags, removeWhiteBg));
    }

    /** Async persistent job entrypoint for Studio Flat-Lay Reconstruction (survives tab switches / page refresh). */
    @PostMapping("/reconstruct-flatlay/jobs")
    public Result<AiJobDto.JobVo> submitFlatLayJob(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "cropFile", required = false) MultipartFile cropFile,
            @RequestParam(value = "cutoutFile", required = false) MultipartFile cutoutFile,
            @RequestParam("name") String name,
            @RequestParam(value = "category", defaultValue = "top") String category,
            @RequestParam(value = "subCategory", required = false) String subCategory,
            @RequestParam(value = "color", required = false) String color,
            @RequestParam(value = "material", required = false) String material,
            @RequestParam(value = "styleTags", required = false) String styleTags,
            @RequestParam(value = "removeWhiteBg", defaultValue = "true") boolean removeWhiteBg,
            @RequestParam(value = "clientRefKey", required = false) String clientRefKey) {
        return Result.ok("已提交后台 AI 棚拍重建任务",
                aiAsyncJobService.submitFlatLayJob(
                        UserContextHolder.getUserId(), file, cropFile, cutoutFile,
                        name, category, subCategory, color, material, styleTags, removeWhiteBg, clientRefKey));
    }

    @PostMapping("/analyze-inspiration")
    public Result<VisionDto.InspirationAnalyzeVo> analyzeInspiration(
            @RequestParam(value = "file", required = false) MultipartFile file,
            @RequestParam(value = "presetId", required = false) String presetId,
            @RequestParam(value = "userQuery", required = false) String userQuery,
            @RequestParam(value = "budgetLimit", required = false) BigDecimal budgetLimit) {
        return Result.ok(visionService.analyzeInspiration(
                UserContextHolder.getUserId(), file, presetId, userQuery, budgetLimit));
    }
}
