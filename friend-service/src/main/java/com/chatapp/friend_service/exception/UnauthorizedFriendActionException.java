package com.chatapp.friend_service.exception;

public class UnauthorizedFriendActionException extends RuntimeException {
    public UnauthorizedFriendActionException(String message) {
        super(message);
    }
}
