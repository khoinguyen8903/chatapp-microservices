package com.chatapp.notification_service.event;

public class TransientNotificationException extends RuntimeException {
    public TransientNotificationException(String message) {
        super(message);
    }

    public TransientNotificationException(String message, Throwable cause) {
        super(message, cause);
    }
}
