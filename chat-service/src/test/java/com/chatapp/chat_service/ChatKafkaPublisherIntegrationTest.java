package com.chatapp.chat_service;

import com.chatapp.chat_service.enums.MessageType;
import com.chatapp.chat_service.model.ChatMessage;
import com.chatapp.chat_service.model.ChatOutboxEvent;
import com.chatapp.chat_service.model.ChatRoom;
import com.chatapp.chat_service.repository.ChatOutboxEventRepository;
import com.chatapp.chat_service.repository.ChatRoomRepository;
import com.chatapp.chat_service.service.ChatMessageService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.kafka.test.utils.KafkaTestUtils;

import java.time.Duration;
import java.util.Date;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "JWT_SECRET=local-signing-key-used-only-for-context-tests",
        "app.kafka.enabled=true",
        "spring.kafka.bootstrap-servers=${spring.embedded.kafka.brokers}"
})
@EmbeddedKafka(partitions = 3, topics = {"chatify.chat.notifications.v1"})
class ChatKafkaPublisherIntegrationTest {

    @Autowired
    private EmbeddedKafkaBroker embeddedKafka;

    @Autowired
    private ChatMessageService chatMessageService;

    @Autowired
    private ChatRoomRepository chatRoomRepository;

    @Autowired
    private ChatOutboxEventRepository outboxEventRepository;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void publishesNotificationOnlyForUnmutedGroupMembersToEmbeddedKafka() throws Exception {
        outboxEventRepository.deleteAll();
        chatRoomRepository.deleteById("kafka-group-room");

        ChatRoom room = ChatRoom.builder()
                .id("kafka-group-room")
                .chatId("kafka-group-room")
                .senderId("user-a")
                .recipientId("kafka-group-room")
                .isGroup(true)
                .memberIds(List.of("user-a", "user-b", "user-c"))
                .muteSettings(Map.of("user-c", true))
                .build();
        chatRoomRepository.save(room);

        ChatMessage message = ChatMessage.builder()
                .chatId("kafka-group-room")
                .senderId("user-a")
                .recipientId("kafka-group-room")
                .type(MessageType.TEXT)
                .content("Hello Kafka!")
                .timestamp(new Date())
                .build();

        chatMessageService.save(message, "Alice");

        Map<String, Object> consumerProps = KafkaTestUtils.consumerProps("chat-publisher-test", "true", embeddedKafka);
        consumerProps.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        try (Consumer<String, String> consumer = new DefaultKafkaConsumerFactory<>(
                consumerProps, new StringDeserializer(), new StringDeserializer()).createConsumer()) {
            embeddedKafka.consumeFromAnEmbeddedTopic(consumer, "chatify.chat.notifications.v1");
            ConsumerRecord<String, String> record = KafkaTestUtils.getSingleRecord(
                    consumer, "chatify.chat.notifications.v1", Duration.ofSeconds(10));
            assertThat(record.key()).isEqualTo("user-b");
            JsonNode root = objectMapper.readTree(record.value());
            assertThat(root.get("eventType").asText()).isEqualTo("CHAT_MESSAGE_CREATED");
            assertThat(root.get("payload").get("recipientId").asText()).isEqualTo("user-b");
            assertThat(root.get("payload").get("body").asText()).isEqualTo("Hello Kafka!");
        }

        List<ChatOutboxEvent> fallbackRows = outboxEventRepository.findAll();
        assertThat(fallbackRows).isEmpty();
    }
}
