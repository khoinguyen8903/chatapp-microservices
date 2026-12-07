package com.chatapp.friend_service.event;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class FriendEventEnvelope {
    private String eventId;
    private String eventType;
    private Integer schemaVersion;
    private String source;
    private Instant occurredAt;
    private String correlationId;
    private FriendEventPayload payload;
}
