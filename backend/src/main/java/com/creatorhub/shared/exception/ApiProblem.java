package com.creatorhub.shared.exception;

import org.springframework.http.HttpStatus;

import java.time.Duration;

public final class ApiProblem extends RuntimeException {
    private final HttpStatus status;
    private final String code;
    private final Duration retryAfter;

    public ApiProblem(HttpStatus status, String code, String detail) {
        this(status, code, detail, null);
    }

    public ApiProblem(HttpStatus status, String code, String detail, Duration retryAfter) {
        super(detail);
        this.status = status;
        this.code = code;
        this.retryAfter = retryAfter;
    }

    public HttpStatus status() { return status; }
    public String code() { return code; }
    public Duration retryAfter() { return retryAfter; }
}
