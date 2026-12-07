package com.chatapp.notification_service;

import com.chatapp.notification_service.event.NotificationEventEnvelope;
import com.chatapp.notification_service.event.NotificationEventPayload;
import com.chatapp.notification_service.event.NotificationEventType;
import com.chatapp.notification_service.event.TransientNotificationException;
import com.chatapp.notification_service.service.EventDeduplicationService;
import com.chatapp.notification_service.service.NotificationService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.ListOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.kafka.test.utils.ContainerTestUtils;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@SpringBootTest(properties = {
        "app.kafka.enabled=true",
        "spring.kafka.listener.auto-startup=true",
        "spring.kafka.bootstrap-servers=${spring.embedded.kafka.brokers}",
        "app.kafka.concurrency=1",
        "app.kafka.retry.initial-interval-ms=100",
        "app.kafka.retry.multiplier=1.5",
        "app.kafka.retry.max-retries=2",
        "app.firebase.enabled=false"
})
@EmbeddedKafka(
        partitions = 3,
        topics = {
                "chatify.chat.notifications.v1",
                "chatify.friend.events.v1",
                "chatify.notifications.dlt.v1"
        }
)
class NotificationKafkaIntegrationTest {

    @Autowired
    private EmbeddedKafkaBroker embeddedKafka;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private EventDeduplicationService deduplicationService;

    @Autowired
    private KafkaListenerEndpointRegistry endpointRegistry;

    @MockitoBean
    private StringRedisTemplate redisTemplate;

    @MockitoSpyBean
    private NotificationService notificationService;

    private KafkaTemplate<String, String> testProducer;
    private Map<String, String> redisStore;
    private List<String> dltRecentList;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redisStore = new ConcurrentHashMap<>();
        dltRecentList = new CopyOnWriteArrayList<>();

        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        ListOperations<String, String> listOps = mock(ListOperations.class);

        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOps);
        lenient().when(redisTemplate.opsForList()).thenReturn(listOps);

        lenient().when(valueOps.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenAnswer(inv -> redisStore.putIfAbsent(inv.getArgument(0), inv.getArgument(1)) == null);
        lenient().when(redisTemplate.delete(anyString()))
                .thenAnswer(inv -> redisStore.remove(inv.getArgument(0)) != null);
        lenient().when(valueOps.increment(anyString()))
                .thenAnswer(inv -> {
                    String key = inv.getArgument(0);
                    String updated = redisStore.merge(key, "1",
                            (oldVal, one) -> String.valueOf(Long.parseLong(oldVal) + 1L));
                    return Long.parseLong(updated);
                });
        lenient().when(valueOps.get(anyString()))
                .thenAnswer(inv -> redisStore.get(inv.getArgument(0)));

        lenient().when(listOps.leftPush(anyString(), anyString()))
                .thenAnswer(inv -> {
                    dltRecentList.add(0, inv.getArgument(1));
                    return (long) dltRecentList.size();
                });
        lenient().doNothing().when(listOps).trim(anyString(), anyLong(), anyLong());
        lenient().when(listOps.range(anyString(), anyLong(), anyLong()))
                .thenAnswer(inv -> new ArrayList<>(dltRecentList));

        reset(notificationService);

        if (testProducer == null) {
            testProducer = new KafkaTemplate<>(new DefaultKafkaProducerFactory<>(Map.of(
                    ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, embeddedKafka.getBrokersAsString(),
                    ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                    ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class
            )));
        }

        for (MessageListenerContainer container : endpointRegistry.getListenerContainers()) {
            String[] topics = container.getContainerProperties().getTopics();
            int expectedPartitions = (topics != null && topics.length > 0 ? topics.length : 1)
                    * embeddedKafka.getPartitionsPerTopic();
            ContainerTestUtils.waitForAssignment(container, expectedPartitions);
        }
    }

    @Test
    void consumesChatAndFriendEventsAndMapsEventTypes() throws Exception {
        NotificationEventEnvelope chatEvent = envelope(
                UUID.randomUUID().toString(),
                NotificationEventType.CHAT_MESSAGE_CREATED,
                "chat-service",
                "user-b"
        );
        NotificationEventEnvelope friendEvent = envelope(
                UUID.randomUUID().toString(),
                NotificationEventType.FRIEND_REQUEST_SENT,
                "friend-service",
                "user-b"
        );

        testProducer.send("chatify.chat.notifications.v1", "user-b", objectMapper.writeValueAsString(chatEvent)).get(5, TimeUnit.SECONDS);
        testProducer.send("chatify.friend.events.v1", "user-b", objectMapper.writeValueAsString(friendEvent)).get(5, TimeUnit.SECONDS);

        verify(notificationService, timeout(8000).times(2)).dispatchEvent(any(NotificationEventEnvelope.class));
        assertThat(deduplicationService.getMetricsSnapshot().get("processed")).isEqualTo(2L);
        assertThat(deduplicationService.getMetricsSnapshot().get("dlt")).isEqualTo(0L);
    }

    @Test
    void deduplicatesRepeatedEventIdUsingRedis() throws Exception {
        String sharedEventId = UUID.randomUUID().toString();
        NotificationEventEnvelope event = envelope(
                sharedEventId,
                NotificationEventType.FRIEND_REQUEST_ACCEPTED,
                "friend-service",
                "user-a"
        );
        String json = objectMapper.writeValueAsString(event);

        testProducer.send("chatify.friend.events.v1", "user-a", json).get(5, TimeUnit.SECONDS);
        testProducer.send("chatify.friend.events.v1", "user-a", json).get(5, TimeUnit.SECONDS);

        long deadline = System.currentTimeMillis() + 8000L;
        while (System.currentTimeMillis() < deadline) {
            if (Long.valueOf(1L).equals(deduplicationService.getMetricsSnapshot().get("deduplicated"))) {
                break;
            }
            Thread.sleep(50);
        }

        verify(notificationService, times(1)).dispatchEvent(any(NotificationEventEnvelope.class));
        assertThat(deduplicationService.getMetricsSnapshot().get("processed")).isEqualTo(1L);
        assertThat(deduplicationService.getMetricsSnapshot().get("deduplicated")).isEqualTo(1L);
    }

    @Test
    void releasesDedupLockOnTransientErrorAndSucceedsOnRetry() throws Exception {
        AtomicInteger attempts = new AtomicInteger(0);
        doAnswer(inv -> {
            if (attempts.incrementAndGet() == 1) {
                throw new TransientNotificationException("Simulated transient FCM 503");
            }
            return null;
        }).when(notificationService).dispatchEvent(any(NotificationEventEnvelope.class));

        NotificationEventEnvelope event = envelope(
                UUID.randomUUID().toString(),
                NotificationEventType.CHAT_MESSAGE_CREATED,
                "chat-service",
                "user-retry"
        );
        testProducer.send("chatify.chat.notifications.v1", "user-retry", objectMapper.writeValueAsString(event)).get(5, TimeUnit.SECONDS);

        verify(notificationService, timeout(8000).times(2)).dispatchEvent(any(NotificationEventEnvelope.class));
        assertThat(deduplicationService.getMetricsSnapshot().get("processed")).isEqualTo(1L);
        assertThat(deduplicationService.getMetricsSnapshot().get("dlt")).isEqualTo(0L);
    }

    @Test
    void routesPoisonPillDirectlyToDeadLetterTopicWithoutBlockingValidEvents() throws Exception {
        doNothing().when(notificationService).dispatchEvent(any(NotificationEventEnvelope.class));

        // 1. Poison pill (malformed JSON)
        testProducer.send("chatify.chat.notifications.v1", "bad-key", "{broken-json").get(5, TimeUnit.SECONDS);

        // 2. Subsequent valid message
        NotificationEventEnvelope valid = envelope(
                UUID.randomUUID().toString(),
                NotificationEventType.CHAT_MESSAGE_CREATED,
                "chat-service",
                "user-valid"
        );
        testProducer.send("chatify.chat.notifications.v1", "user-valid", objectMapper.writeValueAsString(valid)).get(5, TimeUnit.SECONDS);

        verify(notificationService, timeout(8000).times(1)).dispatchEvent(any(NotificationEventEnvelope.class));

        long deadline = System.currentTimeMillis() + 8000L;
        while (System.currentTimeMillis() < deadline) {
            if (Long.valueOf(1L).equals(deduplicationService.getMetricsSnapshot().get("dlt"))) {
                break;
            }
            Thread.sleep(50);
        }

        assertThat(deduplicationService.getMetricsSnapshot().get("dlt")).isEqualTo(1L);
        assertThat(deduplicationService.getMetricsSnapshot().get("processed")).isEqualTo(1L);
        assertThat(dltRecentList).hasSize(1);
    }

    private NotificationEventEnvelope envelope(String eventId,
                                               NotificationEventType type,
                                               String source,
                                               String recipientId) {
        return NotificationEventEnvelope.builder()
                .eventId(eventId)
                .eventType(type)
                .schemaVersion(1)
                .source(source)
                .occurredAt(Instant.now())
                .correlationId("corr-" + eventId)
                .payload(NotificationEventPayload.builder()
                        .recipientId(recipientId)
                        .senderId("sender-1")
                        .senderName("Alice")
                        .title("Alice")
                        .body("Hello from test")
                        .roomId("room-1")
                        .metadata(Map.of("source", source))
                        .build())
                .build();
    }
}
