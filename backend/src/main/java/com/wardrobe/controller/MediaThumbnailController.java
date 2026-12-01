package com.wardrobe.controller;

import com.wardrobe.service.StorageService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;

@RestController
@RequestMapping("/api/media")
@RequiredArgsConstructor
public class MediaThumbnailController {
    private final StorageService storageService;

    @GetMapping("/thumb")
    public ResponseEntity<byte[]> thumbnail(
            @RequestParam("path") String path,
            @RequestParam(value = "w", defaultValue = "360") int width,
            @RequestParam(value = "q", defaultValue = "78") int quality) {
        StorageService.ThumbnailResource thumb = storageService.getOrCreateThumbnail(path, width, quality);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(thumb.contentType()))
                .eTag(thumb.etag())
                .cacheControl(CacheControl.maxAge(Duration.ofDays(7)).cachePublic().immutable())
                .body(thumb.bytes());
    }
}
