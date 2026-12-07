package com.chatapp.friend_service.outbox;

import com.chatapp.friend_service.event.FriendEventEnvelope;
import com.chatapp.friend_service.event.FriendEventPayload;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class OutboxFriendEventPublisher implements FriendEventPublisher {

    private static final String INSERT_OUTBOX_SQL = """
            INSERT INTO outbox_events (id, aggregate_type, aggregate_id, topic, partition_key, event_type, payload)
            VALUES (?, ?, ?, ?, ?, ?, ?)
            """;

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    @Value("${app.kafka.topics.friend:chatify.friend.events.v1}")
    private String friendTopic;

    @Override
    public void publishFriendRequestSent(String requestId, String senderId, String receiverId, String senderDisplayName) {
        String safeSender = (senderDisplayName != null && !senderDisplayName.isBlank())
                ? senderDisplayName
                : "Lời mời kết bạn";
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("requestId", requestId != null ? requestId : "");
        metadata.put("senderId", senderId != null ? senderId : "");

        FriendEventEnvelope envelope = FriendEventEnvelope.builder()
                .eventId(UUID.randomUUID().toString())
                .eventType("FRIEND_REQUEST_SENT")
                .schemaVersion(1)
                .source("friend-service")
                .occurredAt(Instant.now())
                .correlationId(requestId)
                .payload(FriendEventPayload.builder()
                        .recipientId(receiverId)
                        .senderId(senderId)
                        .senderName(safeSender)
                        .title("Lời mời kết bạn mới")
                        .body("Đã gửi cho bạn một lời mời kết bạn")
                        .roomId("")
                        .metadata(metadata)
                        .build())
                .build();

        enqueue("FRIEND_REQUEST", requestId, receiverId, envelope);
    }

    @Override
    public void publishFriendRequestAccepted(String requestId, String senderId, String acceptorId, String acceptorDisplayName) {
        String safeAcceptor = (acceptorDisplayName != null && !acceptorDisplayName.isBlank())
                ? acceptorDisplayName
                : "Kết bạn thành công";
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("requestId", requestId != null ? requestId : "");
        metadata.put("friendId", acceptorId != null ? acceptorId : "");

        FriendEventEnvelope envelope = FriendEventEnvelope.builder()
                .eventId(UUID.randomUUID().toString())
                .eventType("FRIEND_REQUEST_ACCEPTED")
                .schemaVersion(1)
                .source("friend-service")
                .occurredAt(Instant.now())
                .correlationId(requestId)
                .payload(FriendEventPayload.builder()
                        .recipientId(senderId)
                        .senderId(acceptorId)
                        .senderName(safeAcceptor)
                        .title("Đã chấp nhận kết bạn")
                        .body("Đã chấp nhận lời mời kết bạn của bạn")
                        .roomId("")
                        .metadata(metadata)
                        .build())
                .build();

        enqueue("FRIEND_REQUEST", requestId, senderId, envelope);
    }

    private void enqueue(String aggregateType, String aggregateId, String partitionKey, FriendEventEnvelope envelope) {
        String json;
        try {
            json = objectMapper.writeValueAsString(envelope);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize friend event envelope", e);
        }

        UUID eventUuid = UUID.fromString(envelope.getEventId());
        String safeAggregateId = aggregateId != null ? aggregateId : eventUuid.toString();
        String targetTopic = (friendTopic != null && !friendTopic.isBlank())
                ? friendTopic
                : "chatify.friend.events.v1";

        // Write via JdbcTemplate inside the active DB transaction so Hibernate SQL logs stay clean
        jdbcTemplate.update(
                INSERT_OUTBOX_SQL,
                eventUuid,
                aggregateType,
                safeAggregateId,
                targetTopic,
                partitionKey,
                envelope.getEventType(),
                json
        );
        log.debug("Enqueued transactional outbox event [eventId={}, type={}, key={}]",
                envelope.getEventId(), envelope.getEventType(), partitionKey);
    }
}
