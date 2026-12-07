package com.chatapp.chat_service.service;

import com.chatapp.chat_service.model.ChatOutboxEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.concurrent.TimeUnit;

@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.kafka.enabled", havingValue = "true")
public class ChatOutboxRelay {

    private static final int BATCH_LIMIT = 50;

    private final MongoTemplate mongoTemplate;
    private final KafkaTemplate<String, String> kafkaTemplate;

    @Value("${app.outbox.max-retries:10}")
    private int maxRetries = 10;

    @Scheduled(fixedDelayString = "${app.outbox.poll-interval-ms:3000}")
    public void relayFallbackEvents() {
        for (int i = 0; i < BATCH_LIMIT; i++) {
            ChatOutboxEvent claimed = claimNextPendingEvent();
            if (claimed == null) {
                break;
            }
            try {
                kafkaTemplate.send(claimed.getTopic(), claimed.getPartitionKey(), claimed.getPayload())
                        .get(5, TimeUnit.SECONDS);
                markPublished(claimed.getId());
            } catch (Exception ex) {
                markFailedAttempt(claimed, ex.getMessage());
            }
        }
    }

    private ChatOutboxEvent claimNextPendingEvent() {
        Instant now = Instant.now();
        Query query = Query.query(Criteria.where("status").is("PENDING")
                        .and("nextAttemptAt").lte(now))
                .with(Sort.by(Sort.Direction.ASC, "createdAt"))
                .limit(1);
        Update update = new Update().set("status", "PROCESSING");
        return mongoTemplate.findAndModify(
                query,
                update,
                FindAndModifyOptions.options().returnNew(true),
                ChatOutboxEvent.class
        );
    }

    private void markPublished(String id) {
        Query query = Query.query(Criteria.where("_id").is(id));
        Update update = new Update()
                .set("status", "PUBLISHED")
                .set("publishedAt", Instant.now())
                .unset("lastError");
        mongoTemplate.updateFirst(query, update, ChatOutboxEvent.class);
    }

    private void markFailedAttempt(ChatOutboxEvent event, String error) {
        int nextRetry = event.getRetryCount() + 1;
        String nextStatus = nextRetry >= maxRetries ? "FAILED" : "PENDING";
        long backoffSeconds = Math.min(300L, (1L << Math.min(nextRetry, 8)) * 3L);
        Instant nextAttempt = Instant.now().plusSeconds(backoffSeconds);

        Query query = Query.query(Criteria.where("_id").is(event.getId()));
        Update update = new Update()
                .set("status", nextStatus)
                .set("retryCount", nextRetry)
                .set("nextAttemptAt", nextAttempt)
                .set("lastError", error != null && error.length() > 1000 ? error.substring(0, 1000) : error);
        mongoTemplate.updateFirst(query, update, ChatOutboxEvent.class);
        log.warn("Chat fallback outbox relay failed [id={}, retry={}, status={}, error={}]",
                event.getId(), nextRetry, nextStatus, error);
    }
}
