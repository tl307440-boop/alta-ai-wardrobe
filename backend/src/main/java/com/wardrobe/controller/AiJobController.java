package com.wardrobe.controller;

import com.wardrobe.common.Result;
import com.wardrobe.model.dto.AiJobDto;
import com.wardrobe.security.UserContextHolder;
import com.wardrobe.service.AiAsyncJobService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/ai-jobs")
@RequiredArgsConstructor
public class AiJobController {
    private final AiAsyncJobService aiAsyncJobService;

    @GetMapping
    public Result<List<AiJobDto.JobVo>> listJobs(
            @RequestParam(required = false) String jobType,
            @RequestParam(defaultValue = "20") int limit) {
        return Result.ok(aiAsyncJobService.listJobs(UserContextHolder.getUserId(), jobType, limit));
    }

    @GetMapping("/{id}")
    public Result<AiJobDto.JobVo> getJob(@PathVariable Long id) {
        return Result.ok(aiAsyncJobService.getJob(UserContextHolder.getUserId(), id));
    }

    @DeleteMapping("/{id}")
    public Result<Void> deleteJob(@PathVariable Long id) {
        aiAsyncJobService.deleteJob(UserContextHolder.getUserId(), id);
        return Result.ok();
    }
}
