package com.chatapp.notification_service.event;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Map;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class NotificationEventPayload {
    private String recipientId;
    private String senderId;
    private String senderName;
    private String title;
    private String body;
    private String roomId;
    private Map<String, String> metadata;
}
