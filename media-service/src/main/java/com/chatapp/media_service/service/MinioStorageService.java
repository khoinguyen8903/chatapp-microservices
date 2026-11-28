package com.chatapp.media_service.service;

import com.chatapp.media_service.entity.MediaFile;
import com.chatapp.media_service.repository.MediaFileRepository;
import io.minio.*;
import jakarta.annotation.PostConstruct;
import java.io.InputStream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDateTime;
import java.util.UUID;

@Service
public class MinioStorageService { // Tên Class giữ nguyên

    // Inject Bean đã tạo ở MinioConfig
    private final MinioClient minioClient;
    private final MediaFileRepository mediaFileRepository; // Tên biến Repository chuẩn

    @Value("${minio.bucket-name}")
    private String bucketName;

    @Value("${minio.public-url}")
    private String minioPublicUrl;

    // [SỬA] Tên Constructor phải trùng tên Class (MinioStorageService)
    // [SỬA] Tham số phải là MediaFileRepository để khớp với biến ở trên
    public MinioStorageService(MinioClient minioClient, MediaFileRepository mediaFileRepository) {
        this.minioClient = minioClient;
        this.mediaFileRepository = mediaFileRepository;
    }

    @PostConstruct
    public void ensurePrivateBucket() throws Exception {
        if (!minioClient.bucketExists(BucketExistsArgs.builder().bucket(bucketName).build())) {
            minioClient.makeBucket(MakeBucketArgs.builder().bucket(bucketName).build());
        }
        // Applies to existing objects as well. Stop startup if reconciliation fails.
        minioClient.deleteBucketPolicy(DeleteBucketPolicyArgs.builder().bucket(bucketName).build());
    }

    public InputStream open(MediaFile file) throws Exception {
        return minioClient.getObject(GetObjectArgs.builder().bucket(bucketName).object(file.getFileName()).build());
    }

    public MediaFile uploadFile(MultipartFile file, String uploaderId, String purpose) {
        try (InputStream input = file.getInputStream()) {
            // 2. Tạo tên file unique
            String originalFilename = file.getOriginalFilename();
            String extension = "";
            if (originalFilename != null && originalFilename.contains(".")) {
                extension = originalFilename.substring(originalFilename.lastIndexOf("."));
            }
            // Dùng UUID để tránh trùng tên
            String fileName = UUID.randomUUID().toString() + (extension.matches("[.][a-zA-Z0-9]{1,16}") ? extension : "");

            // 3. Upload file lên MinIO
            minioClient.putObject(
                    PutObjectArgs.builder()
                            .bucket(bucketName)
                            .object(fileName)
                            .stream(input, file.getSize(), -1)
                            .contentType(file.getContentType())
                            .build()
            );

            String route = "AVATAR".equals(purpose) ? "avatars" : "chatapp-files";
            String publicUrl = String.format("%s/%s/%s", minioPublicUrl, route, fileName);

            MediaFile mediaFile = new MediaFile();
            mediaFile.setFileName(fileName); // UUID-based unique name
            mediaFile.setOriginalFileName(originalFilename); // Original name from user
            mediaFile.setContentType(file.getContentType());
            mediaFile.setSize(file.getSize());
            mediaFile.setPurpose(purpose);
            mediaFile.setUrl(publicUrl);
            mediaFile.setUploaderId(uploaderId);
            mediaFile.setCreatedAt(LocalDateTime.now());

            // Lưu bằng repository đã inject đúng
            return mediaFileRepository.save(mediaFile);

        } catch (Exception e) {
            e.printStackTrace();
            throw new RuntimeException("Failed to upload file to MinIO: " + e.getMessage());
        }
    }

}
