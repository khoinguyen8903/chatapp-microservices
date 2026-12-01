package com.chatapp.friend_service.exception;

public class InvalidFriendActionException extends RuntimeException {
    public InvalidFriendActionException(String message) {
        super(message);
    }
}
