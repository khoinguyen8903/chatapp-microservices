package com.chatapp.notification_service.controller;

import com.chatapp.notification_service.service.FcmService;
import com.chatapp.notification_service.service.NotificationService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/notifications")
public class NotificationController {

    @Autowired
    private FcmService fcmService;

    @Autowired
    private NotificationService notificationService;

    @PostMapping("/token")
    public ResponseEntity<String> registerToken(@RequestBody Map<String, String> payload, @io.swagger.v3.oas.annotations.Parameter(hidden = true) @RequestHeader("X-User-Id") String userId) {
        if (payload.get("userId") != null && !userId.equals(payload.get("userId"))) {
            return ResponseEntity.status(403).build();
        }
        String token = payload.get("token");

        if (userId.isBlank() || token == null || token.isBlank()) {
            return ResponseEntity.badRequest().body("Thiếu userId hoặc token");
        }
        fcmService.saveToken(userId, token);
        return ResponseEntity.ok("Lưu token thành công!");
    }

    /**
     * @deprecated Legacy synchronous HTTP dispatch endpoint retained only for backward compatibility.
     *             Producers should publish domain events to Kafka topics instead.
     */
    @Deprecated(forRemoval = false)
    @PostMapping("/send")
    public ResponseEntity<String> sendNotification(@RequestBody Map<String, Object> request) {
        // [FIX] Dùng String.valueOf để tránh lỗi ép kiểu null
        String userId = String.valueOf(request.get("userId"));

        // [UPDATED] Fallback to "Người lạ" (Stranger) when senderName is missing
        String senderName = request.get("senderName") != null ? String.valueOf(request.get("senderName")) : "Người lạ";
        String body = request.get("body") != null ? String.valueOf(request.get("body")) : "";
        String roomId = request.get("roomId") != null ? String.valueOf(request.get("roomId")) : "";

        // Log what we received
        System.out.println("📥 [NotificationController] Received request - userId: " + userId + ", senderName: " + senderName);

        notificationService.sendChatNotification(userId, senderName, body, roomId);

        return ResponseEntity.ok("Đã gửi lệnh thông báo");
    }
}