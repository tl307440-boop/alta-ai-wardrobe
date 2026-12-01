package com.wardrobe.controller;

import com.wardrobe.common.JsonUtils;
import com.wardrobe.common.Result;
import com.wardrobe.model.dto.CommunityDto;
import com.wardrobe.security.UserContextHolder;
import com.wardrobe.service.CommunityService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/community")
@RequiredArgsConstructor
public class CommunityController {

    private final CommunityService communityService;
    private final JsonUtils jsonUtils;

    @GetMapping("/filters")
    public Result<CommunityDto.FiltersVo> filters() {
        return Result.ok(communityService.getFilters(UserContextHolder.getUserId()));
    }

    @GetMapping("/posts")
    public Result<CommunityDto.FeedResponse> listPosts(
            @RequestParam(required = false) Integer heightMin,
            @RequestParam(required = false) Integer heightMax,
            @RequestParam(required = false) String bodyShape,
            @RequestParam(required = false) String colorSeason,
            @RequestParam(required = false) String scene,
            @RequestParam(required = false) String sourceType,
            @RequestParam(required = false) Integer temp,
            @RequestParam(required = false) String tag,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "false") boolean likedOnly,
            @RequestParam(defaultValue = "false") boolean mineOnly,
            @RequestParam(defaultValue = "priority") String sort,
            @RequestParam(defaultValue = "0") int offset,
            @RequestParam(defaultValue = "30") int limit) {
        return Result.ok(communityService.listPosts(
                UserContextHolder.getUserId(),
                heightMin, heightMax, bodyShape, colorSeason, scene, sourceType,
                temp, tag, q, likedOnly, mineOnly, sort, offset, limit));
    }

    @GetMapping("/posts/{id}")
    public Result<CommunityDto.PostDetailVo> postDetail(@PathVariable Long id) {
        return Result.ok(communityService.getPostDetail(UserContextHolder.getUserId(), id));
    }

    @PostMapping(value = "/posts", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Result<CommunityDto.PostDetailVo> createPostMultipart(
            @RequestPart(value = "file", required = false) MultipartFile file,
            @RequestPart("payload") String payloadJson) {
        CommunityDto.CreatePostRequest req = jsonUtils.fromJson(
                payloadJson, CommunityDto.CreatePostRequest.class, new CommunityDto.CreatePostRequest());
        return Result.ok(communityService.createPost(UserContextHolder.getUserId(), file, req));
    }

    @PostMapping("/posts/from-source")
    public Result<CommunityDto.PostDetailVo> createPostFromSource(@RequestBody CommunityDto.CreatePostRequest req) {
        return Result.ok(communityService.createPost(UserContextHolder.getUserId(), null, req));
    }

    @DeleteMapping("/posts/{id}")
    public Result<Void> deletePost(@PathVariable Long id) {
        communityService.deletePost(UserContextHolder.getUserId(), id);
        return Result.ok();
    }

    @PostMapping("/posts/{id}/like")
    public Result<CommunityDto.LikeToggleVo> toggleLike(@PathVariable Long id) {
        return Result.ok(communityService.toggleLike(UserContextHolder.getUserId(), id));
    }

    @PostMapping("/posts/{id}/comments")
    public Result<CommunityDto.CommentVo> addComment(@PathVariable Long id,
                                                     @RequestBody CommunityDto.CreateCommentRequest req) {
        return Result.ok(communityService.addComment(
                UserContextHolder.getUserId(), id, req != null ? req.getContent() : ""));
    }

    @DeleteMapping("/comments/{commentId}")
    public Result<Void> deleteComment(@PathVariable Long commentId) {
        communityService.deleteComment(UserContextHolder.getUserId(), commentId);
        return Result.ok();
    }

    @PostMapping("/posts/{id}/restyle")
    public Result<CommunityDto.RestyleVo> recordRestyle(@PathVariable Long id) {
        return Result.ok(communityService.recordRestyle(UserContextHolder.getUserId(), id));
    }

    @GetMapping("/formulas")
    public Result<List<CommunityDto.OutfitFormulaVo>> listFormulas(@RequestParam(required = false) Integer temp) {
        return Result.ok(communityService.listFormulas(UserContextHolder.getUserId(), temp));
    }

    @PostMapping("/ingest")
    public Result<CommunityDto.BatchIngestVo> ingestExternalPosts(@RequestBody CommunityDto.BatchIngestRequest req) {
        return Result.ok(communityService.ingestExternalPosts(UserContextHolder.getUserId(), req));
    }

    @GetMapping("/sync-status")
    public Result<CommunityDto.SyncStatusVo> syncStatus() {
        return Result.ok(communityService.getSyncStatus(UserContextHolder.getUserId()));
    }

    @PostMapping("/posts/{id}/breakdown")
    public Result<CommunityDto.BreakdownVo> breakdownPost(
            @PathVariable Long id,
            @RequestParam(defaultValue = "false") boolean force,
            @RequestParam(required = false) BigDecimal budgetLimit) {
        return Result.ok(communityService.breakdownPost(UserContextHolder.getUserId(), id, force, budgetLimit));
    }

    @DeleteMapping("/posts/synced")
    public Result<Map<String, Integer>> clearSyncedPosts() {
        int removed = communityService.clearSyncedPosts(UserContextHolder.getUserId());
        return Result.ok(Map.of("removed", removed));
    }
}
