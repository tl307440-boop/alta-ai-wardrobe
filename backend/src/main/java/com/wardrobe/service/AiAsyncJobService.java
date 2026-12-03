package com.wardrobe.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.wardrobe.common.BusinessException;
import com.wardrobe.common.ErrorCode;
import com.wardrobe.common.JsonUtils;
import com.wardrobe.mapper.AiAsyncJobMapper;
import com.wardrobe.model.dto.AiConfigDto;
import com.wardrobe.model.dto.AiJobDto;
import com.wardrobe.model.dto.VisionDto;
import com.wardrobe.model.entity.AiAsyncJob;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class AiAsyncJobService {
    public static final String TYPE_FLATLAY_RECONSTRUCT = "FLATLAY_RECONSTRUCT";
    public static final String TYPE_CUSTOM_MODEL_GEN = "CUSTOM_MODEL_GEN";
    private static final int STALE_JOB_MINUTES = 6;

    private final AiAsyncJobMapper aiAsyncJobMapper;
    private final VisionRecognitionService visionRecognitionService;
    private final StorageService storageService;
    private final AiConfigService aiConfigService;
    private final JsonUtils jsonUtils;

    private final ExecutorService executor = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "ai-async-job-worker");
        t.setDaemon(true);
        return t;
    });

    @EventListener(ApplicationReadyEvent.class)
    public void recoverInterruptedJobsOnStartup() {
        List<AiAsyncJob> interrupted = aiAsyncJobMapper.selectList(
                new LambdaQueryWrapper<AiAsyncJob>().in(AiAsyncJob::getStatus, List.of("QUEUED", "PROCESSING")));
        if (interrupted.isEmpty()) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        for (AiAsyncJob job : interrupted) {
            job.setStatus("FAILED");
            job.setStageLabel("服务重启导致任务中断");
            job.setErrorMessage("服务重启导致本次生成中断，请重新发起");
            job.setUpdatedAt(now);
            aiAsyncJobMapper.updateById(job);
        }
        log.info("Recovered {} interrupted ai_async_job(s) on startup.", interrupted.size());
    }

    @PreDestroy
    public void shutdownExecutor() {
        executor.shutdownNow();
    }

    public AiJobDto.JobVo submitFlatLayJob(Long userId,
                                           MultipartFile file,
                                           MultipartFile cropFile,
                                           MultipartFile cutoutFile,
                                           String name,
                                           String category,
                                           String color,
                                           String material,
                                           String styleTags,
                                           boolean removeWhiteBg,
                                           String clientRefKey) {
        return submitFlatLayJob(userId, file, cropFile, cutoutFile, name, category, null,
                color, material, styleTags, removeWhiteBg, clientRefKey);
    }

    public AiJobDto.JobVo submitFlatLayJob(Long userId,
                                           MultipartFile file,
                                           MultipartFile cropFile,
                                           MultipartFile cutoutFile,
                                           String name,
                                           String category,
                                           String subCategory,
                                           String color,
                                           String material,
                                           String styleTags,
                                           boolean removeWhiteBg,
                                           String clientRefKey) {
        // Validate and read multipart bytes synchronously on the HTTP thread before async execution
        StorageService.StoredImage validatedSource = storageService.validateImageOnly(file);
        StorageService.StoredImage validatedCutout = null;
        if (cutoutFile != null && !cutoutFile.isEmpty()) {
            try {
                validatedCutout = storageService.validateImageOnly(cutoutFile);
            } catch (Exception e) {
                log.warn("Optional cutoutFile ignored during async flat-lay submit: {}", e.getMessage());
            }
        }
        StorageService.StoredImage validatedCrop = null;
        if (cropFile != null && !cropFile.isEmpty()) {
            try {
                validatedCrop = storageService.validateImageOnly(cropFile);
            } catch (Exception e) {
                log.warn("Optional cropFile ignored during async flat-lay submit: {}", e.getMessage());
            }
        }

        AiConfigService.ResolvedAiCredentials creds = aiConfigService.resolveForUser(userId);
        if (!creds.vtonActive() && !creds.imageActive()) {
            throw new BusinessException(ErrorCode.PARAM_INVALID,
                    "尚未配置云端生图或百炼多图编辑通道，请前往「我的 → 偏好与设置 → AI 模型配置」填写后使用棚拍重建");
        }

        sweepStaleJobsForUser(userId);

        String safeName = (name != null && !name.isBlank()) ? name.trim() : "目标服装单品";
        String cleanRef = (clientRefKey != null && !clientRefKey.isBlank()) ? clientRefKey.trim() : null;
        if (cleanRef != null) {
            AiAsyncJob activeSame = aiAsyncJobMapper.selectOne(
                    new LambdaQueryWrapper<AiAsyncJob>()
                            .eq(AiAsyncJob::getUserId, userId)
                            .eq(AiAsyncJob::getJobType, TYPE_FLATLAY_RECONSTRUCT)
                            .eq(AiAsyncJob::getClientRefKey, cleanRef)
                            .in(AiAsyncJob::getStatus, List.of("QUEUED", "PROCESSING"))
                            .orderByDesc(AiAsyncJob::getId)
                            .last("LIMIT 1"));
            if (activeSame != null) {
                return toVo(activeSame);
            }
        }

        LocalDateTime now = LocalDateTime.now();
        AiAsyncJob job = new AiAsyncJob();
        job.setUserId(userId);
        job.setJobType(TYPE_FLATLAY_RECONSTRUCT);
        job.setStatus("PROCESSING");
        job.setTitle("棚拍重建 · " + safeName);
        job.setClientRefKey(cleanRef);
        job.setStageLabel("正在提取服装视觉锚点…");
        job.setProgressHint(15);
        job.setCreatedAt(now);
        job.setUpdatedAt(now);
        aiAsyncJobMapper.insert(job);

        final StorageService.StoredImage finalSource = validatedSource;
        final StorageService.StoredImage finalCrop = validatedCrop;
        final StorageService.StoredImage finalCutout = validatedCutout;
        final Long jobId = job.getId();

        executor.submit(() -> {
            try {
                VisionDto.FlatLayReconstructVo res = visionRecognitionService.reconstructGarmentFlatLayValidated(
                        userId, finalSource, finalCrop, finalCutout,
                        safeName, category, subCategory, color, material, styleTags, removeWhiteBg,
                        (stageLabel, progress) -> updateStage(jobId, stageLabel, progress)
                );
                markSucceeded(jobId, res, "棚拍重建已完成");
            } catch (Exception e) {
                log.warn("Async flat-lay job {} failed: {}", jobId, e.getMessage());
                markFailed(jobId, e.getMessage(), "AI 棚拍单品重建失败");
            }
        });
        return toVo(job);
    }

    public AiJobDto.JobVo submitCustomModelJob(Long userId, AiConfigDto.GenerateModelRequest req) {
        AiConfigService.ResolvedAiCredentials creds = aiConfigService.resolveForUser(userId);
        if (!creds.vtonActive() && !creds.imageActive()) {
            throw new BusinessException(ErrorCode.PARAM_INVALID,
                    "尚未配置云端生图或百炼多图通道，请先前往「我的 → 偏好与设置 → AI 模型配置」填写后再生成专属模特");
        }

        sweepStaleJobsForUser(userId);

        String archetype = (req != null && req.getArchetype() != null && !req.getArchetype().isBlank())
                ? req.getArchetype().trim() : "sweet_pure";
        String label = visionRecognitionService.resolveArchetypeLabel(archetype);

        AiAsyncJob existingActive = aiAsyncJobMapper.selectOne(
                new LambdaQueryWrapper<AiAsyncJob>()
                        .eq(AiAsyncJob::getUserId, userId)
                        .eq(AiAsyncJob::getJobType, TYPE_CUSTOM_MODEL_GEN)
                        .in(AiAsyncJob::getStatus, List.of("QUEUED", "PROCESSING"))
                        .orderByDesc(AiAsyncJob::getId)
                        .last("LIMIT 1"));
        if (existingActive != null) {
            return toVo(existingActive);
        }

        LocalDateTime now = LocalDateTime.now();
        AiAsyncJob job = new AiAsyncJob();
        job.setUserId(userId);
        job.setJobType(TYPE_CUSTOM_MODEL_GEN);
        job.setStatus("PROCESSING");
        job.setTitle("AI 捏模特 · " + label);
        job.setClientRefKey(archetype);
        job.setStageLabel("正在构思脸型比例与棚拍打光…");
        job.setProgressHint(25);
        job.setCreatedAt(now);
        job.setUpdatedAt(now);
        aiAsyncJobMapper.insert(job);

        final Long jobId = job.getId();
        final AiConfigDto.GenerateModelRequest safeReq = req != null ? req : new AiConfigDto.GenerateModelRequest();

        executor.submit(() -> {
            try {
                updateStage(jobId, "正在渲染 3:4 全身棚拍专属模特…", 58);
                AiConfigDto.CustomModelVo res = visionRecognitionService.generateCustomStudioModel(userId, safeReq);
                markSucceeded(jobId, res, "专属棚拍模特已生成并保存");
            } catch (Exception e) {
                log.warn("Async custom model job {} failed: {}", jobId, e.getMessage());
                markFailed(jobId, e.getMessage(), "AI 生成定制模特失败");
            }
        });
        return toVo(job);
    }

    public List<AiJobDto.JobVo> listJobs(Long userId, String jobType, int limit) {
        sweepStaleJobsForUser(userId);
        int safeLimit = Math.max(1, Math.min(limit, 30));
        LambdaQueryWrapper<AiAsyncJob> qw = new LambdaQueryWrapper<AiAsyncJob>()
                .eq(AiAsyncJob::getUserId, userId)
                .orderByDesc(AiAsyncJob::getId)
                .last("LIMIT " + safeLimit);
        if (jobType != null && !jobType.isBlank()) {
            qw.eq(AiAsyncJob::getJobType, jobType.trim());
        }
        return aiAsyncJobMapper.selectList(qw).stream()
                .map(this::toVo)
                .collect(Collectors.toList());
    }

    public AiJobDto.JobVo getJob(Long userId, Long jobId) {
        AiAsyncJob job = requireOwnedJob(userId, jobId);
        sweepIfStale(job);
        return toVo(job);
    }

    public void deleteJob(Long userId, Long jobId) {
        AiAsyncJob job = requireOwnedJob(userId, jobId);
        aiAsyncJobMapper.deleteById(job.getId());
    }

    private void updateStage(Long jobId, String stageLabel, int progressHint) {
        AiAsyncJob job = aiAsyncJobMapper.selectById(jobId);
        if (job == null || !"PROCESSING".equals(job.getStatus())) return;
        job.setStageLabel(stageLabel);
        job.setProgressHint(Math.max(1, Math.min(99, progressHint)));
        job.setUpdatedAt(LocalDateTime.now());
        aiAsyncJobMapper.updateById(job);
    }

    private void markSucceeded(Long jobId, Object result, String stageLabel) {
        AiAsyncJob job = aiAsyncJobMapper.selectById(jobId);
        if (job == null) return;
        job.setStatus("SUCCEEDED");
        job.setStageLabel(stageLabel);
        job.setProgressHint(100);
        job.setResultJson(jsonUtils.toJson(result));
        job.setErrorMessage(null);
        job.setUpdatedAt(LocalDateTime.now());
        aiAsyncJobMapper.updateById(job);
    }

    private void markFailed(Long jobId, String rawError, String fallbackTitle) {
        AiAsyncJob job = aiAsyncJobMapper.selectById(jobId);
        if (job == null) return;
        String msg = (rawError != null && !rawError.isBlank()) ? rawError : fallbackTitle;
        if (msg.length() > 480) msg = msg.substring(0, 480);
        job.setStatus("FAILED");
        job.setStageLabel("任务执行失败");
        job.setErrorMessage(msg);
        job.setUpdatedAt(LocalDateTime.now());
        aiAsyncJobMapper.updateById(job);
    }

    private AiAsyncJob requireOwnedJob(Long userId, Long jobId) {
        AiAsyncJob job = aiAsyncJobMapper.selectById(jobId);
        if (job == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "未找到该异步任务记录");
        }
        if (!Objects.equals(job.getUserId(), userId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        return job;
    }

    private void sweepStaleJobsForUser(Long userId) {
        List<AiAsyncJob> active = aiAsyncJobMapper.selectList(
                new LambdaQueryWrapper<AiAsyncJob>()
                        .eq(AiAsyncJob::getUserId, userId)
                        .in(AiAsyncJob::getStatus, List.of("QUEUED", "PROCESSING")));
        for (AiAsyncJob job : active) {
            sweepIfStale(job);
        }
    }

    private void sweepIfStale(AiAsyncJob job) {
        if (!"QUEUED".equals(job.getStatus()) && !"PROCESSING".equals(job.getStatus())) {
            return;
        }
        LocalDateTime refTime = job.getUpdatedAt() != null ? job.getUpdatedAt() : job.getCreatedAt();
        if (refTime != null && refTime.isBefore(LocalDateTime.now().minusMinutes(STALE_JOB_MINUTES))) {
            job.setStatus("FAILED");
            job.setStageLabel("任务执行超时");
            job.setErrorMessage("任务执行超时（超过 " + STALE_JOB_MINUTES + " 分钟未响应），已自动回收状态");
            job.setUpdatedAt(LocalDateTime.now());
            aiAsyncJobMapper.updateById(job);
        }
    }

    private AiJobDto.JobVo toVo(AiAsyncJob job) {
        JsonNode parsedResult = jsonUtils.fromJson(job.getResultJson(), JsonNode.class, null);
        return AiJobDto.JobVo.builder()
                .id(job.getId())
                .jobType(job.getJobType())
                .status(job.getStatus())
                .title(job.getTitle())
                .clientRefKey(job.getClientRefKey())
                .stageLabel(job.getStageLabel())
                .progressHint(job.getProgressHint())
                .result(parsedResult)
                .errorMessage(job.getErrorMessage())
                .createdAt(job.getCreatedAt())
                .updatedAt(job.getUpdatedAt())
                .build();
    }
}
