package com.chatapp.friend_service.outbox;

public interface FriendEventPublisher {

    void publishFriendRequestSent(String requestId, String senderId, String receiverId, String senderDisplayName);

    void publishFriendRequestAccepted(String requestId, String senderId, String acceptorId, String acceptorDisplayName);
}
