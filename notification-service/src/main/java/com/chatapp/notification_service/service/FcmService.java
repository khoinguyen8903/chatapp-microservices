package com.chatapp.notification_service.service;

import java.util.List;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

@Service
public class FcmService {
    // Legacy registrations used an unauthenticated userId. Only use bindings made after verified login.
    private static final String USER = "verified-push:user:";
    private static final String DEVICE = "verified-push:device:";
    private static final int TTL_SECONDS = 30 * 24 * 60 * 60;
    private static final DefaultRedisScript<Long> REGISTER = new DefaultRedisScript<>("""
            redis.call('SET', KEYS[1], ARGV[1], 'EX', ARGV[3])
            redis.call('SET', KEYS[2], ARGV[2], 'EX', ARGV[3])
            return 1
            """, Long.class);
    private static final DefaultRedisScript<String> LOOKUP = new DefaultRedisScript<>("""
            local token = redis.call('GET', KEYS[1])
            if token and redis.call('GET', ARGV[1] .. token) == ARGV[2] then return token end
            return nil
            """, String.class);

    private final StringRedisTemplate redis;

    public FcmService(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public void saveToken(String userId, String token) {
        redis.execute(REGISTER, List.of(USER + userId, DEVICE + token), token, userId, String.valueOf(TTL_SECONDS));
    }

    public String getToken(String userId) {
        return redis.execute(LOOKUP, List.of(USER + userId), DEVICE, userId);
    }
}
