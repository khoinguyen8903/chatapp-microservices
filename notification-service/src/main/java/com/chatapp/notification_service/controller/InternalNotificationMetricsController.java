package com.chatapp.notification_service.controller;

import com.chatapp.notification_service.service.EventDeduplicationService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequiredArgsConstructor
@RequestMapping("/internal/notifications")
public class InternalNotificationMetricsController {

    private final EventDeduplicationService deduplicationService;

    @GetMapping("/metrics")
    public ResponseEntity<Map<String, Object>> metrics() {
        return ResponseEntity.ok(deduplicationService.getMetricsSnapshot());
    }
}
