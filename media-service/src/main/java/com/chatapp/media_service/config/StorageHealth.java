package com.chatapp.media_service.config;

import io.minio.BucketExistsArgs;
import io.minio.MinioClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.actuate.health.*;
import org.springframework.stereotype.Component;

@Component
public class StorageHealth implements HealthIndicator {
    private final MinioClient client;
    private final String bucket;

    public StorageHealth(MinioClient client, @Value("${minio.bucket-name}") String bucket) {
        this.client = client;
        this.bucket = bucket;
    }

    @Override
    public Health health() {
        try {
            return client.bucketExists(BucketExistsArgs.builder().bucket(bucket).build())
                    ? Health.up().build() : Health.down().build();
        } catch (Exception e) {
            return Health.down().build();
        }
    }
}
