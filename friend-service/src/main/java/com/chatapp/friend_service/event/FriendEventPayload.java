package com.chatapp.friend_service.event;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Map;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class FriendEventPayload {
    private String recipientId;
    private String senderId;
    private String senderName;
    private String title;
    private String body;
    private String roomId;
    private Map<String, String> metadata;
}
