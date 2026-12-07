package com.chatapp.chat_service.service;

import com.chatapp.chat_service.event.ChatEventEnvelope;
import com.chatapp.chat_service.event.ChatEventPayload;
import com.chatapp.chat_service.model.ChatOutboxEvent;
import com.chatapp.chat_service.repository.ChatOutboxEventRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

@Slf4j
@Service
@RequiredArgsConstructor
public class ChatEventPublisher {

    private final ObjectProvider<KafkaTemplate<String, String>> kafkaTemplateProvider;
    private final ObjectMapper objectMapper;
    private final ChatOutboxEventRepository outboxRepository;

    @Value("${app.kafka.topics.chat:chatify.chat.notifications.v1}")
    private String chatTopic = "chatify.chat.notifications.v1";

    public void publishMessageNotification(String recipientId,
                                           String senderId,
                                           String senderName,
                                           String body,
                                           String roomId,
                                           String messageId,
                                           String messageType) {
        if (recipientId == null || recipientId.isBlank()) {
            return;
        }
        String safeSender = (senderName != null && !senderName.isBlank()) ? senderName : "Người lạ";
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("messageId", messageId != null ? messageId : "");
        metadata.put("messageType", messageType != null ? messageType : "TEXT");

        String eventId = UUID.randomUUID().toString();
        ChatEventEnvelope envelope = ChatEventEnvelope.builder()
                .eventId(eventId)
                .eventType("CHAT_MESSAGE_CREATED")
                .schemaVersion(1)
                .source("chat-service")
                .occurredAt(Instant.now())
                .correlationId(messageId)
                .payload(ChatEventPayload.builder()
                        .recipientId(recipientId)
                        .senderId(senderId)
                        .senderName(safeSender)
                        .title(safeSender)
                        .body(body != null ? body : "Bạn có tin nhắn mới")
                        .roomId(roomId != null ? roomId : "")
                        .metadata(metadata)
                        .build())
                .build();

        String json;
        try {
            json = objectMapper.writeValueAsString(envelope);
        } catch (JsonProcessingException e) {
            log.error("Failed to serialize chat notification event [messageId={}]: {}", messageId, e.getMessage());
            return;
        }

        String targetTopic = (chatTopic != null && !chatTopic.isBlank())
                ? chatTopic
                : "chatify.chat.notifications.v1";

        KafkaTemplate<String, String> kafkaTemplate = kafkaTemplateProvider.getIfAvailable();
        if (kafkaTemplate == null) {
            persistFallback(eventId, targetTopic, recipientId, json, "KafkaTemplate unavailable (Kafka disabled)");
            return;
        }

        try {
            CompletableFuture<SendResult<String, String>> future =
                    kafkaTemplate.send(targetTopic, recipientId, json);
            future.whenComplete((result, ex) -> {
                if (ex != null) {
                    log.warn("Kafka fast-path send failed for [eventId={}, recipient={}]; persisting fallback outbox: {}",
                            eventId, recipientId, ex.getMessage());
                    persistFallback(eventId, targetTopic, recipientId, json, ex.getMessage());
                }
            });
        } catch (Exception ex) {
            log.warn("Kafka send threw synchronously for [eventId={}, recipient={}]; persisting fallback outbox: {}",
                    eventId, recipientId, ex.getMessage());
            persistFallback(eventId, targetTopic, recipientId, json, ex.getMessage());
        }
    }

    private void persistFallback(String eventId, String topic, String partitionKey, String payload, String error) {
        try {
            ChatOutboxEvent fallback = ChatOutboxEvent.builder()
                    .id(eventId)
                    .topic(topic)
                    .partitionKey(partitionKey)
                    .payload(payload)
                    .status("PENDING")
                    .retryCount(0)
                    .nextAttemptAt(Instant.now().plusSeconds(3))
                    .lastError(truncate(error))
                    .createdAt(Instant.now())
                    .build();
            outboxRepository.save(fallback);
        } catch (Exception dbEx) {
            log.error("Failed to persist chat fallback outbox event [eventId={}]: {}", eventId, dbEx.getMessage(), dbEx);
        }
    }

    private String truncate(String msg) {
        if (msg == null) {
            return "Unknown Kafka error";
        }
        return msg.length() > 1000 ? msg.substring(0, 1000) : msg;
    }
}
