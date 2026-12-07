package com.chatapp.friend_service.outbox;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OutboxEventRelayTest {

    @Mock
    private JdbcTemplate jdbcTemplate;

    @Mock
    private TransactionTemplate transactionTemplate;

    @Mock
    private KafkaTemplate<String, String> kafkaTemplate;

    private OutboxEventRelay relay;

    @BeforeEach
    void setUp() {
        relay = new OutboxEventRelay(jdbcTemplate, transactionTemplate, kafkaTemplate);
    }

    @Test
    @SuppressWarnings("unchecked")
    void publishesPendingRowAndMarksPublishedOnAck() {
        UUID id = UUID.randomUUID();
        OutboxEventRelay.OutboxRow row = new OutboxEventRelay.OutboxRow(
                id, "chatify.friend.events.v1", "user-b", "{\"eventId\":\"1\"}", 0
        );
        when(jdbcTemplate.query(eq(OutboxEventRelay.SELECT_PENDING_SQL), any(RowMapper.class)))
                .thenReturn(List.of(row));
        CompletableFuture<SendResult<String, String>> okFuture = CompletableFuture.completedFuture(mock(SendResult.class));
        when(kafkaTemplate.send("chatify.friend.events.v1", "user-b", "{\"eventId\":\"1\"}"))
                .thenReturn(okFuture);

        int count = relay.publishPendingBatch();

        assertThat(count).isEqualTo(1);
        verify(jdbcTemplate).update(eq(OutboxEventRelay.MARK_PUBLISHED_SQL), any(Timestamp.class), eq(id));
    }

    @Test
    @SuppressWarnings("unchecked")
    void schedulesBackoffRetryWhenKafkaSendFails() {
        UUID id = UUID.randomUUID();
        OutboxEventRelay.OutboxRow row = new OutboxEventRelay.OutboxRow(
                id, "chatify.friend.events.v1", "user-b", "{\"eventId\":\"2\"}", 1
        );
        when(jdbcTemplate.query(eq(OutboxEventRelay.SELECT_PENDING_SQL), any(RowMapper.class)))
                .thenReturn(List.of(row));
        CompletableFuture<SendResult<String, String>> failed = new CompletableFuture<>();
        failed.completeExceptionally(new RuntimeException("Broker unavailable"));
        when(kafkaTemplate.send("chatify.friend.events.v1", "user-b", "{\"eventId\":\"2\"}"))
                .thenReturn(failed);

        int count = relay.publishPendingBatch();

        assertThat(count).isEqualTo(1);
        verify(jdbcTemplate).update(
                eq(OutboxEventRelay.MARK_FAILED_ATTEMPT_SQL),
                eq(2),
                eq("PENDING"),
                any(Timestamp.class),
                anyString(),
                eq(id)
        );
    }

    @Test
    @SuppressWarnings("unchecked")
    void marksPermanentFailedWhenMaxRetriesReached() {
        UUID id = UUID.randomUUID();
        OutboxEventRelay.OutboxRow row = new OutboxEventRelay.OutboxRow(
                id, "chatify.friend.events.v1", "user-b", "{\"eventId\":\"3\"}", 9
        );
        when(jdbcTemplate.query(eq(OutboxEventRelay.SELECT_PENDING_SQL), any(RowMapper.class)))
                .thenReturn(List.of(row));
        CompletableFuture<SendResult<String, String>> failed = new CompletableFuture<>();
        failed.completeExceptionally(new RuntimeException("Permanent failure"));
        when(kafkaTemplate.send("chatify.friend.events.v1", "user-b", "{\"eventId\":\"3\"}"))
                .thenReturn(failed);

        relay.publishPendingBatch();

        verify(jdbcTemplate).update(
                eq(OutboxEventRelay.MARK_FAILED_ATTEMPT_SQL),
                eq(10),
                eq("FAILED"),
                any(Timestamp.class),
                anyString(),
                eq(id)
        );
    }

    @Test
    @SuppressWarnings("unchecked")
    void relayPendingEventsExecutesInsideTransactionTemplate() {
        when(transactionTemplate.execute(any())).thenAnswer(inv -> {
            TransactionCallback<Integer> cb = inv.getArgument(0);
            when(jdbcTemplate.query(eq(OutboxEventRelay.SELECT_PENDING_SQL), any(RowMapper.class)))
                    .thenReturn(List.of());
            return cb.doInTransaction(mock(TransactionStatus.class));
        });

        relay.relayPendingEvents();

        verify(transactionTemplate).execute(any());
    }
}
