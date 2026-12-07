package com.chatapp.chat_service.event;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChatEventEnvelope {
    private String eventId;
    private String eventType;
    private Integer schemaVersion;
    private String source;
    private Instant occurredAt;
    private String correlationId;
    private ChatEventPayload payload;
}
