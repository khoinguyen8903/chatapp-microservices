package com.chatapp.chat_service.repository;

import com.chatapp.chat_service.model.ChatOutboxEvent;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.time.Instant;
import java.util.List;

public interface ChatOutboxEventRepository extends MongoRepository<ChatOutboxEvent, String> {

    List<ChatOutboxEvent> findTop50ByStatusAndNextAttemptAtLessThanEqualOrderByCreatedAtAsc(
            String status, Instant now);
}
