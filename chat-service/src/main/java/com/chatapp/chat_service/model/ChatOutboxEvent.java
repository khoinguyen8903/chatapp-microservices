package com.chatapp.chat_service.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "chat_outbox_events")
@CompoundIndex(name = "idx_chat_outbox_poll", def = "{'status': 1, 'nextAttemptAt': 1, 'createdAt': 1}")
public class ChatOutboxEvent {

    @Id
    private String id;
    private String topic;
    private String partitionKey;
    private String payload;
    private String status;
    private int retryCount;
    private Instant nextAttemptAt;
    private String lastError;
    private Instant createdAt;

    @Indexed(expireAfter = "7d")
    private Instant publishedAt;
}
