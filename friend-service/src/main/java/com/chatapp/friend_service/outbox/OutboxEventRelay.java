package com.chatapp.friend_service.outbox;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.kafka.enabled", havingValue = "true")
public class OutboxEventRelay {

    static final String SELECT_PENDING_SQL = """
            SELECT id, topic, partition_key, payload, retry_count
            FROM outbox_events
            WHERE status = 'PENDING' AND next_attempt_at <= NOW()
            ORDER BY created_at ASC
            LIMIT 50
            FOR UPDATE SKIP LOCKED
            """;

    static final String MARK_PUBLISHED_SQL = """
            UPDATE outbox_events
            SET status = 'PUBLISHED', published_at = ?, last_error = NULL
            WHERE id = ?
            """;

    static final String MARK_FAILED_ATTEMPT_SQL = """
            UPDATE outbox_events
            SET retry_count = ?, status = ?, next_attempt_at = ?, last_error = ?
            WHERE id = ?
            """;

    static final String CLEANUP_PUBLISHED_SQL = """
            DELETE FROM outbox_events
            WHERE status = 'PUBLISHED' AND published_at < ?
            """;

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final KafkaTemplate<String, String> kafkaTemplate;

    @Value("${app.outbox.max-retries:10}")
    private int maxRetries = 10;

    @Scheduled(fixedDelayString = "${app.outbox.poll-interval-ms:1000}")
    public void relayPendingEvents() {
        int batchCount;
        do {
            Integer processed = transactionTemplate.execute(status -> publishPendingBatch());
            batchCount = processed != null ? processed : 0;
        } while (batchCount == 50);
    }

    public int publishPendingBatch() {
        List<OutboxRow> rows = jdbcTemplate.query(
                SELECT_PENDING_SQL,
                (rs, rowNum) -> new OutboxRow(
                        rs.getObject("id", UUID.class),
                        rs.getString("topic"),
                        rs.getString("partition_key"),
                        rs.getString("payload"),
                        rs.getInt("retry_count")
                )
        );

        for (OutboxRow row : rows) {
            try {
                kafkaTemplate.send(row.topic(), row.partitionKey(), row.payload()).get(5, TimeUnit.SECONDS);
                jdbcTemplate.update(MARK_PUBLISHED_SQL, Timestamp.from(Instant.now()), row.id());
            } catch (Exception ex) {
                int nextRetry = row.retryCount() + 1;
                String nextStatus = nextRetry >= maxRetries ? "FAILED" : "PENDING";
                long backoffSeconds = Math.min(300L, (1L << Math.min(nextRetry, 8)) * 2L);
                Instant nextAttempt = Instant.now().plusSeconds(backoffSeconds);
                String error = truncateError(ex.getMessage());

                jdbcTemplate.update(
                        MARK_FAILED_ATTEMPT_SQL,
                        nextRetry,
                        nextStatus,
                        Timestamp.from(nextAttempt),
                        error,
                        row.id()
                );
                log.warn("Outbox relay failed [id={}, retry={}, status={}, error={}]",
                        row.id(), nextRetry, nextStatus, error);
            }
        }
        return rows.size();
    }

    @Scheduled(cron = "0 0 3 * * *")
    public void cleanupPublishedEvents() {
        Instant cutoff = Instant.now().minus(7, ChronoUnit.DAYS);
        int deleted = jdbcTemplate.update(CLEANUP_PUBLISHED_SQL, Timestamp.from(cutoff));
        if (deleted > 0) {
            log.info("Cleaned up {} old PUBLISHED outbox events", deleted);
        }
    }

    private String truncateError(String message) {
        if (message == null) {
            return "Unknown error";
        }
        return message.length() > 1000 ? message.substring(0, 1000) : message;
    }

    public record OutboxRow(UUID id, String topic, String partitionKey, String payload, int retryCount) {
    }
}
