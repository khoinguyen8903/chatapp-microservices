package com.chatapp.notification_service.event;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class NotificationEventEnvelope {
    private String eventId;
    private NotificationEventType eventType;
    private Integer schemaVersion;
    private String source;
    private Instant occurredAt;
    private String correlationId;
    private NotificationEventPayload payload;
}
