package com.chatapp.chat_service.service;

import com.chatapp.chat_service.model.ChatOutboxEvent;
import com.chatapp.chat_service.repository.ChatOutboxEventRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ChatEventPublisherTest {

    @Mock
    private ObjectProvider<KafkaTemplate<String, String>> kafkaTemplateProvider;

    @Mock
    private KafkaTemplate<String, String> kafkaTemplate;

    @Mock
    private ChatOutboxEventRepository outboxRepository;

    private ObjectMapper objectMapper;
    private ChatEventPublisher publisher;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
        publisher = new ChatEventPublisher(kafkaTemplateProvider, objectMapper, outboxRepository);
    }

    @Test
    @SuppressWarnings("unchecked")
    void fastPathPublishesValidEnvelopeWithoutTouchingFallbackOutbox() throws Exception {
        when(kafkaTemplateProvider.getIfAvailable()).thenReturn(kafkaTemplate);
        CompletableFuture<SendResult<String, String>> okFuture = CompletableFuture.completedFuture(mock(SendResult.class));
        when(kafkaTemplate.send(eq("chatify.chat.notifications.v1"), eq("user-b"), anyString()))
                .thenReturn(okFuture);

        publisher.publishMessageNotification("user-b", "user-a", "Alice", "Hi!", "room-1", "msg-1", "TEXT");

        ArgumentCaptor<String> jsonCaptor = ArgumentCaptor.forClass(String.class);
        verify(kafkaTemplate).send(eq("chatify.chat.notifications.v1"), eq("user-b"), jsonCaptor.capture());
        verify(outboxRepository, never()).save(org.mockito.ArgumentMatchers.any());

        JsonNode root = objectMapper.readTree(jsonCaptor.getValue());
        assertThat(root.get("eventType").asText()).isEqualTo("CHAT_MESSAGE_CREATED");
        assertThat(root.get("schemaVersion").asInt()).isEqualTo(1);
        assertThat(root.get("source").asText()).isEqualTo("chat-service");
        assertThat(root.get("payload").get("recipientId").asText()).isEqualTo("user-b");
        assertThat(root.get("payload").get("metadata").get("messageId").asText()).isEqualTo("msg-1");
    }

    @Test
    void persistsFallbackOutboxWhenKafkaSendFailsAsync() {
        when(kafkaTemplateProvider.getIfAvailable()).thenReturn(kafkaTemplate);
        CompletableFuture<SendResult<String, String>> failed = new CompletableFuture<>();
        failed.completeExceptionally(new RuntimeException("Broker down"));
        when(kafkaTemplate.send(eq("chatify.chat.notifications.v1"), eq("user-b"), anyString()))
                .thenReturn(failed);

        publisher.publishMessageNotification("user-b", "user-a", "Alice", "Hello", "room-1", "msg-2", "TEXT");

        ArgumentCaptor<ChatOutboxEvent> captor = ArgumentCaptor.forClass(ChatOutboxEvent.class);
        verify(outboxRepository).save(captor.capture());
        assertThat(captor.getValue().getStatus()).isEqualTo("PENDING");
        assertThat(captor.getValue().getPartitionKey()).isEqualTo("user-b");
        assertThat(captor.getValue().getTopic()).isEqualTo("chatify.chat.notifications.v1");
        assertThat(captor.getValue().getLastError()).contains("Broker down");
    }
}
