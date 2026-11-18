package com.acme.ledger.exception;

import org.springframework.http.HttpStatus;

import java.util.Map;

public class ApiException extends RuntimeException {
    private final HttpStatus status;
    private final String code;
    private final Map<String, Object> extras;

    public ApiException(HttpStatus status, String code, String message) {
        this(status, code, message, Map.of());
    }

    public ApiException(HttpStatus status, String code, String message, Map<String, Object> extras) {
        super(message);
        this.status = status;
        this.code = code;
        this.extras = extras;
    }

    public HttpStatus status() { return status; }
    public String code() { return code; }
    public Map<String, Object> extras() { return extras; }
}
