package com.chatapp.notification_service.service;

import com.chatapp.notification_service.event.NotificationEventEnvelope;
import com.chatapp.notification_service.event.NotificationEventPayload;
import com.chatapp.notification_service.event.NotificationEventType;
import com.chatapp.notification_service.event.TransientNotificationException;
import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.FirebaseMessagingException;
import com.google.firebase.messaging.Message;
import com.google.firebase.messaging.MessagingErrorCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.Map;

@Slf4j
@Service
public class NotificationService {

    @org.springframework.beans.factory.annotation.Value("${app.firebase.enabled:false}")
    private boolean enabled;

    @Autowired
    private FcmService fcmService;

    public void sendChatNotification(String recipientId, String senderName, String messageContent, String roomId) {
        dispatchToFcm(
                recipientId,
                NotificationEventType.CHAT_MESSAGE_CREATED.toFcmType(),
                senderName,
                senderName,
                messageContent,
                roomId,
                null,
                null,
                false
        );
    }

    public void dispatchEvent(NotificationEventEnvelope event) {
        NotificationEventPayload payload = event.getPayload();
        NotificationEventType type = event.getEventType();
        String title = (payload.getTitle() != null && !payload.getTitle().isBlank())
                ? payload.getTitle()
                : payload.getSenderName();

        dispatchToFcm(
                payload.getRecipientId(),
                type.toFcmType(),
                payload.getSenderName(),
                title,
                payload.getBody(),
                payload.getRoomId(),
                event.getEventId(),
                payload.getMetadata(),
                true
        );
    }

    private void dispatchToFcm(String recipientId,
                               String fcmType,
                               String senderName,
                               String title,
                               String messageContent,
                               String roomId,
                               String eventId,
                               Map<String, String> metadata,
                               boolean propagateTransientErrors) {
        if (!enabled) {
            return;
        }
        String token = fcmService.getToken(recipientId);
        if (token == null) {
            log.debug("User {} has no registered FCM token; skipping push.", recipientId);
            return;
        }

        String safeSenderName = (senderName != null && !senderName.trim().isEmpty()) ? senderName : "Người lạ";
        String safeTitle = (title != null && !title.trim().isEmpty()) ? title : safeSenderName;
        String safeBody = (messageContent != null) ? messageContent : "Bạn có tin nhắn";
        String safeRoomId = (roomId != null) ? roomId : "";

        Message.Builder builder = Message.builder()
                .setToken(token)
                .putData("type", fcmType)
                .putData("username", safeSenderName)
                .putData("title", safeTitle)
                .putData("body", safeBody)
                .putData("roomId", safeRoomId);

        if (eventId != null && !eventId.isBlank()) {
            builder.putData("eventId", eventId);
        }
        if (metadata != null) {
            metadata.forEach((key, value) -> {
                if (key != null && !key.isBlank() && value != null) {
                    builder.putData(key, value);
                }
            });
        }

        try {
            String response = FirebaseMessaging.getInstance().send(builder.build());
            log.info("Sent FCM notification [type={}, recipient={}, eventId={}, response={}]",
                    fcmType, recipientId, eventId, response);
        } catch (FirebaseMessagingException e) {
            if (propagateTransientErrors && isTransient(e)) {
                throw new TransientNotificationException("Transient Firebase delivery failure: " + e.getMessage(), e);
            }
            log.warn("Non-retryable Firebase error for recipient {}: {} (code={})",
                    recipientId, e.getMessage(), e.getMessagingErrorCode());
        } catch (Exception e) {
            if (propagateTransientErrors) {
                throw new TransientNotificationException("Unexpected notification dispatch failure: " + e.getMessage(), e);
            }
            log.error("Failed to dispatch notification to {}: {}", recipientId, e.getMessage(), e);
        }
    }

    private boolean isTransient(FirebaseMessagingException e) {
        MessagingErrorCode code = e.getMessagingErrorCode();
        if (code == MessagingErrorCode.INTERNAL
                || code == MessagingErrorCode.UNAVAILABLE
                || code == MessagingErrorCode.QUOTA_EXCEEDED) {
            return true;
        }
        return e.getHttpResponse() != null && e.getHttpResponse().getStatusCode() >= 500;
    }
}
