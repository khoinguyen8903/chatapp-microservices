package com.chatapp.notification_service.service;

import com.chatapp.notification_service.event.NotificationEventType;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Slf4j
@Service
public class EventDeduplicationService {

    static final String DEDUP_PREFIX = "notif:dedup:";
    static final String METRIC_PROCESSED = "notif:metrics:processed";
    static final String METRIC_DEDUPLICATED = "notif:metrics:deduplicated";
    static final String METRIC_DLT = "notif:metrics:dlt";
    static final String METRIC_TYPE_PREFIX = "notif:metrics:type:";
    static final String DLT_RECENT_KEY = "notif:dlt:recent";
    private static final Duration DEDUP_TTL = Duration.ofHours(24);
    private static final int MAX_RECENT_DLT = 50;

    private final StringRedisTemplate redis;

    public EventDeduplicationService(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public boolean tryAcquire(String eventId) {
        if (eventId == null || eventId.isBlank()) {
            return false;
        }
        Boolean acquired = redis.opsForValue().setIfAbsent(DEDUP_PREFIX + eventId, "1", DEDUP_TTL);
        return Boolean.TRUE.equals(acquired);
    }

    public void release(String eventId) {
        if (eventId != null && !eventId.isBlank()) {
            redis.delete(DEDUP_PREFIX + eventId);
        }
    }

    public void recordProcessed(NotificationEventType type) {
        redis.opsForValue().increment(METRIC_PROCESSED);
        if (type != null) {
            redis.opsForValue().increment(METRIC_TYPE_PREFIX + type.name());
        }
    }

    public void recordDeduplicated() {
        redis.opsForValue().increment(METRIC_DEDUPLICATED);
    }

    public void recordDlt(String summaryJson) {
        redis.opsForValue().increment(METRIC_DLT);
        if (summaryJson != null && !summaryJson.isBlank()) {
            redis.opsForList().leftPush(DLT_RECENT_KEY, summaryJson);
            redis.opsForList().trim(DLT_RECENT_KEY, 0, MAX_RECENT_DLT - 1);
        }
    }

    public Map<String, Object> getMetricsSnapshot() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("processed", readCounter(METRIC_PROCESSED));
        result.put("deduplicated", readCounter(METRIC_DEDUPLICATED));
        result.put("dlt", readCounter(METRIC_DLT));

        Map<String, Long> byType = new LinkedHashMap<>();
        for (NotificationEventType type : NotificationEventType.values()) {
            byType.put(type.name(), readCounter(METRIC_TYPE_PREFIX + type.name()));
        }
        result.put("byType", byType);

        List<String> recentDlt = redis.opsForList().range(DLT_RECENT_KEY, 0, MAX_RECENT_DLT - 1);
        result.put("recentDlt", recentDlt != null ? recentDlt : Collections.emptyList());
        return result;
    }

    private long readCounter(String key) {
        String raw = redis.opsForValue().get(key);
        if (raw == null || raw.isBlank()) {
            return 0L;
        }
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException ex) {
            log.warn("Invalid numeric metric value for key {}: {}", key, raw);
            return 0L;
        }
    }
}
