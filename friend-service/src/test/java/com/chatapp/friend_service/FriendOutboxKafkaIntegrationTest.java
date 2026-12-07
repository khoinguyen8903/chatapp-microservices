package com.chatapp.friend_service;

import com.chatapp.friend_service.client.AuthClient;
import com.chatapp.friend_service.dto.FriendRequestDTO;
import com.chatapp.friend_service.outbox.OutboxEventRelay;
import com.chatapp.friend_service.service.FriendRequestService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = {
        "app.kafka.enabled=true",
        "spring.kafka.bootstrap-servers=${spring.embedded.kafka.brokers}",
        "app.outbox.poll-interval-ms=60000"
})
@EmbeddedKafka(partitions = 3, topics = {"chatify.friend.events.v1"})
class FriendOutboxKafkaIntegrationTest {

    @Autowired
    private EmbeddedKafkaBroker embeddedKafka;

    @Autowired
    private FriendRequestService friendRequestService;

    @Autowired
    private OutboxEventRelay outboxEventRelay;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @MockBean
    private AuthClient authClient;

    @AfterEach
    void cleanup() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void writesAtomicOutboxRowAndRelaysEnvelopeToKafka() throws Exception {
        jdbcTemplate.update("DELETE FROM outbox_events");

        when(authClient.getUserById("user-bob"))
                .thenReturn(new AuthClient.AuthUserResponse("user-bob", "bob", "Bob Tran", null));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("user-alice", "Alice Nguyen")
        );

        var created = friendRequestService.sendFriendRequest(new FriendRequestDTO("user-bob", "Hi Bob"));

        Integer pendingCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ? AND status = 'PENDING'",
                Integer.class,
                created.getId()
        );
        assertThat(pendingCount).isEqualTo(1);

        int relayed = outboxEventRelay.publishPendingBatch();
        assertThat(relayed).isEqualTo(1);

        Integer publishedCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ? AND status = 'PUBLISHED'",
                Integer.class,
                created.getId()
        );
        assertThat(publishedCount).isEqualTo(1);

        Map<String, Object> consumerProps = KafkaTestUtils.consumerProps("friend-outbox-test", "true", embeddedKafka);
        consumerProps.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        try (Consumer<String, String> consumer = new DefaultKafkaConsumerFactory<>(
                consumerProps, new StringDeserializer(), new StringDeserializer()).createConsumer()) {
            embeddedKafka.consumeFromAnEmbeddedTopic(consumer, "chatify.friend.events.v1");
            ConsumerRecord<String, String> record = KafkaTestUtils.getSingleRecord(
                    consumer, "chatify.friend.events.v1", Duration.ofSeconds(10));
            assertThat(record.key()).isEqualTo("user-bob");
            JsonNode root = objectMapper.readTree(record.value());
            assertThat(root.get("eventType").asText()).isEqualTo("FRIEND_REQUEST_SENT");
            assertThat(root.get("schemaVersion").asInt()).isEqualTo(1);
            assertThat(root.get("source").asText()).isEqualTo("friend-service");
            assertThat(root.get("payload").get("recipientId").asText()).isEqualTo("user-bob");
            assertThat(root.get("payload").get("senderName").asText()).isEqualTo("Alice Nguyen");
        }
    }

    @Test
    void failedRequestTransactionDoesNotLeaveOrphanOutboxRows() {
        jdbcTemplate.update("DELETE FROM outbox_events");
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("user-alice", "Alice Nguyen")
        );
        when(authClient.getUserById("missing")).thenThrow(new RuntimeException("Not found"));

        assertThatThrownBy(() -> friendRequestService.sendFriendRequest(new FriendRequestDTO("missing", "Hi")))
                .isInstanceOf(RuntimeException.class);

        Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM outbox_events", Integer.class);
        assertThat(count).isZero();
    }
}
