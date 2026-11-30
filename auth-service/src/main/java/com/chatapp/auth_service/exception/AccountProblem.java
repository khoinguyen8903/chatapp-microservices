package com.chatapp.auth_service.exception;

import org.springframework.http.HttpStatus;

public class AccountProblem extends IllegalArgumentException {
    private final HttpStatus status;
    public AccountProblem(HttpStatus status, String detail) {
        super(detail);
        this.status = status;
    }
    public HttpStatus status() { return status; }
}
