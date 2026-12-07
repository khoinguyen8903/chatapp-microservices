package com.chatapp.notification_service.event;

public enum NotificationEventType {
    CHAT_MESSAGE_CREATED("chat_msg"),
    FRIEND_REQUEST_SENT("friend_request"),
    FRIEND_REQUEST_ACCEPTED("friend_accepted");

    private final String fcmType;

    NotificationEventType(String fcmType) {
        this.fcmType = fcmType;
    }

    public String toFcmType() {
        return fcmType;
    }
}
