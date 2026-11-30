package com.chatapp.media_service.controller;

import com.chatapp.media_service.entity.MediaFile;
import com.chatapp.media_service.repository.MediaFileRepository;
import com.chatapp.media_service.service.MinioStorageService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;
import java.util.Set;

@RestController
public class MediaController {
    private static final Set<String> AVATAR_TYPES = Set.of("image/jpeg", "image/png", "image/webp", "image/gif", "image/avif");
    private final MinioStorageService storage;
    private final MediaFileRepository files;
    private final RestClient chat;
    private final RestClient auth;

    public MediaController(MinioStorageService storage, MediaFileRepository files,
                           @Value("${CHAT_SERVICE_URL:http://chat-service:8082}") String chatUrl,
                           @Value("${AUTH_SERVICE_URL:http://auth-service:8081}") String authUrl) {
        this.storage = storage;
        this.files = files;
        chat = RestClient.create(chatUrl);
        auth = RestClient.create(authUrl);
    }

    @PostMapping("/api/v1/media/upload")
    public Map<String, Object> upload(@RequestParam MultipartFile file, @io.swagger.v3.oas.annotations.Parameter(hidden = true) @RequestHeader("X-User-Id") String user) {
        return store(file, user, "CHAT");
    }

    @PostMapping("/api/v1/media/avatar")
    public Map<String, Object> uploadAvatar(@RequestParam MultipartFile file, @io.swagger.v3.oas.annotations.Parameter(hidden = true) @RequestHeader("X-User-Id") String user) {
        if (file.getContentType() == null || !AVATAR_TYPES.contains(file.getContentType())) {
            throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
        }
        return store(file, user, "AVATAR");
    }

    private Map<String, Object> store(MultipartFile file, String user, String purpose) {
        if (file.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        if (user.isBlank()) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        MediaFile saved = storage.uploadFile(file, user, purpose);
        return Map.of("url", saved.getUrl(), "fileName", saved.getOriginalFileName(),
                "type", saved.getContentType(), "size", saved.getSize());
    }

    // Only reachable on the service network. A new attachment must be the sender's chat upload.
    @GetMapping("/internal/chat-upload")
    public boolean ownsChatUpload(@RequestParam String url, @RequestParam String sender) {
        return files.findByUrlAndUploaderIdAndPurpose(url, sender, "CHAT").isPresent();
    }

    @GetMapping("/chatapp-files/{key}")
    public ResponseEntity<Resource> download(@PathVariable String key, @io.swagger.v3.oas.annotations.Parameter(hidden = true) @RequestHeader("X-User-Id") String caller) throws Exception {
        MediaFile file = files.findByFileName(key).orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN));
        if ("AVATAR".equals(file.getPurpose()) || file.getUploaderId() == null || !Boolean.TRUE.equals(
                chat.get().uri("/internal/attachment/read?url={url}&sender={sender}&caller={caller}",
                        file.getUrl(), file.getUploaderId(), caller).retrieve().body(Boolean.class))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        return serve(file);
    }

    @io.swagger.v3.oas.annotations.security.SecurityRequirements
    @GetMapping("/avatars/{key}")
    public ResponseEntity<Resource> avatar(@PathVariable String key) throws Exception {
        MediaFile file = files.findByFileName(key).filter(f -> "AVATAR".equals(f.getPurpose()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        return serve(file);
    }

    public record Profile(String avatarUrl) {}

    @io.swagger.v3.oas.annotations.security.SecurityRequirements
    @GetMapping("/avatars/legacy/{owner}/{key}")
    public ResponseEntity<Resource> legacyAvatar(@PathVariable String owner, @PathVariable String key) throws Exception {
        var candidate = files.findByFileName(key).filter(file -> file.getPurpose() == null
                && owner.equals(file.getUploaderId()) && file.getContentType() != null && AVATAR_TYPES.contains(file.getContentType()));
        if (candidate.isPresent()) {
            MediaFile file = candidate.get();
            Profile profile = auth.get().uri("/api/users/{id}", owner).accept(MediaType.APPLICATION_JSON)
                    .retrieve().body(Profile.class);
            String expected = file.getUrl().replace("/chatapp-files/", "/avatars/legacy/" + owner + "/");
            if (profile != null && expected.equals(profile.avatarUrl()) && Boolean.FALSE.equals(
                    chat.get().uri("/internal/attachment/referenced?url={url}", file.getUrl()).retrieve().body(Boolean.class))) {
                return serve(file);
            }
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.valueOf("image/svg+xml"))
                .body(new ClassPathResource("default-avatar.svg"));
    }

    private ResponseEntity<Resource> serve(MediaFile file) throws Exception {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Security-Policy", "sandbox; default-src 'none'")
                .contentType(MediaType.parseMediaType(file.getContentType())).contentLength(file.getSize())
                .body(new InputStreamResource(storage.open(file)));
    }
}
