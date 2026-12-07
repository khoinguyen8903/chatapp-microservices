package com.chatapp.notification_service.consumer;

import com.chatapp.notification_service.event.NonRetryableNotificationException;
import com.chatapp.notification_service.event.NotificationEventEnvelope;
import com.chatapp.notification_service.event.NotificationEventPayload;
import com.chatapp.notification_service.event.TransientNotificationException;
import com.chatapp.notification_service.service.EventDeduplicationService;
import com.chatapp.notification_service.service.NotificationService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.kafka.enabled", havingValue = "true")
public class NotificationEventConsumer {

    private final ObjectMapper objectMapper;
    private final EventDeduplicationService deduplicationService;
    private final NotificationService notificationService;

    @KafkaListener(
            topics = {"${app.kafka.topics.chat:chatify.chat.notifications.v1}", "${app.kafka.topics.friend:chatify.friend.events.v1}"},
            groupId = "${spring.kafka.consumer.group-id:notification-service-v1}",
            containerFactory = "kafkaListenerContainerFactory"
    )
    public void onNotificationEvent(ConsumerRecord<String, String> record) {
        String rawPayload = record.value();
        if (rawPayload == null || rawPayload.isBlank()) {
            throw new NonRetryableNotificationException("Received empty/null Kafka record value");
        }

        NotificationEventEnvelope envelope;
        try {
            envelope = objectMapper.readValue(rawPayload, NotificationEventEnvelope.class);
        } catch (JsonProcessingException e) {
            throw new NonRetryableNotificationException("Malformed JSON notification event", e);
        }

        validateEnvelope(envelope);
        String eventId = envelope.getEventId();

        if (!deduplicationService.tryAcquire(eventId)) {
            deduplicationService.recordDeduplicated();
            log.info("Skipping duplicate notification event [eventId={}, type={}, topic={}, partition={}, offset={}]",
                    eventId, envelope.getEventType(), record.topic(), record.partition(), record.offset());
            return;
        }

        try {
            notificationService.dispatchEvent(envelope);
            deduplicationService.recordProcessed(envelope.getEventType());
            log.debug("Processed notification event [eventId={}, type={}, recipient={}, partition={}, offset={}]",
                    eventId, envelope.getEventType(), envelope.getPayload().getRecipientId(),
                    record.partition(), record.offset());
        } catch (TransientNotificationException ex) {
            // Release dedup lock so exponential backoff retries can execute the event again
            deduplicationService.release(eventId);
            throw ex;
        }
    }

    @KafkaListener(
            topics = "${app.kafka.topics.dlt:chatify.notifications.dlt.v1}",
            groupId = "${app.kafka.dlt-group-id:notification-dlt-auditor-v1}",
            containerFactory = "dltKafkaListenerContainerFactory"
    )
    public void onDeadLetterEvent(
            ConsumerRecord<String, String> record,
            @Header(name = KafkaHeaders.DLT_ORIGINAL_TOPIC, required = false) String originalTopic,
            @Header(name = KafkaHeaders.DLT_EXCEPTION_FQCN, required = false) String exceptionFqcn,
            @Header(name = KafkaHeaders.DLT_EXCEPTION_MESSAGE, required = false) String exceptionMessage) {

        log.error("DLT audit captured failed event [originalTopic={}, key={}, partition={}, offset={}, exception={}, message={}]",
                originalTopic, record.key(), record.partition(), record.offset(), exceptionFqcn, exceptionMessage);

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("capturedAt", Instant.now().toString());
        summary.put("originalTopic", originalTopic);
        summary.put("key", record.key());
        summary.put("partition", record.partition());
        summary.put("offset", record.offset());
        summary.put("exceptionClass", exceptionFqcn);
        summary.put("exceptionMessage", exceptionMessage);

        try {
            deduplicationService.recordDlt(objectMapper.writeValueAsString(summary));
        } catch (JsonProcessingException e) {
            deduplicationService.recordDlt("{\"exceptionClass\":\"" + exceptionFqcn + "\"}");
        }
    }

    private void validateEnvelope(NotificationEventEnvelope envelope) {
        if (envelope == null) {
            throw new NonRetryableNotificationException("Notification envelope must not be null");
        }
        if (envelope.getEventId() == null || envelope.getEventId().isBlank()) {
            throw new NonRetryableNotificationException("Notification eventId is required");
        }
        if (envelope.getEventType() == null) {
            throw new NonRetryableNotificationException("Notification eventType is required");
        }
        NotificationEventPayload payload = envelope.getPayload();
        if (payload == null || payload.getRecipientId() == null || payload.getRecipientId().isBlank()) {
            throw new NonRetryableNotificationException("Notification payload.recipientId is required");
        }
    }
}
