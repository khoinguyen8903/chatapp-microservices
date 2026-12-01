package com.chatapp.friend_service.exception;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private ResponseEntity<Map<String, Object>> buildError(HttpStatus status, String errorLabel, String message) {
        Map<String, Object> error = new HashMap<>();
        error.put("timestamp", LocalDateTime.now());
        error.put("status", status.value());
        error.put("error", errorLabel);
        error.put("message", message);
        return new ResponseEntity<>(error, status);
    }

    @ExceptionHandler(AlreadyFriendsException.class)
    public ResponseEntity<Map<String, Object>> handleAlreadyFriendsException(AlreadyFriendsException ex) {
        return buildError(HttpStatus.CONFLICT, "Conflict", ex.getMessage());
    }

    @ExceptionHandler(RequestAlreadyExistsException.class)
    public ResponseEntity<Map<String, Object>> handleRequestAlreadyExistsException(RequestAlreadyExistsException ex) {
        return buildError(HttpStatus.CONFLICT, "Conflict", ex.getMessage());
    }

    @ExceptionHandler({UserNotFoundException.class, FriendRequestNotFoundException.class})
    public ResponseEntity<Map<String, Object>> handleNotFoundException(RuntimeException ex) {
        return buildError(HttpStatus.NOT_FOUND, "Not Found", ex.getMessage());
    }

    @ExceptionHandler({UserBlockedException.class, UnauthorizedFriendActionException.class})
    public ResponseEntity<Map<String, Object>> handleForbiddenException(RuntimeException ex) {
        return buildError(HttpStatus.FORBIDDEN, "Forbidden", ex.getMessage());
    }

    @ExceptionHandler(InvalidFriendActionException.class)
    public ResponseEntity<Map<String, Object>> handleInvalidFriendActionException(InvalidFriendActionException ex) {
        return buildError(HttpStatus.BAD_REQUEST, "Bad Request", ex.getMessage());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, Object>> handleValidationExceptions(MethodArgumentNotValidException ex) {
        Map<String, Object> error = new HashMap<>();
        Map<String, String> errors = new LinkedHashMap<>();
        ex.getBindingResult().getAllErrors().forEach((err) -> {
            String fieldName = err instanceof FieldError fe ? fe.getField() : err.getObjectName();
            String errorMessage = err.getDefaultMessage();
            errors.put(fieldName, errorMessage);
        });
        String summary = errors.values().stream()
                .filter(v -> v != null && !v.isBlank())
                .collect(Collectors.joining("; "));
        error.put("timestamp", LocalDateTime.now());
        error.put("status", HttpStatus.BAD_REQUEST.value());
        error.put("error", "Validation Error");
        error.put("message", summary.isEmpty() ? "Invalid request payload" : summary);
        error.put("errors", errors);
        return new ResponseEntity<>(error, HttpStatus.BAD_REQUEST);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> handleGlobalException(Exception ex) {
        return buildError(HttpStatus.INTERNAL_SERVER_ERROR, "Internal Server Error", ex.getMessage());
    }
}
