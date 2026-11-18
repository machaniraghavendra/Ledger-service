package com.acme.ledger.exception;

/** Thrown when an entity of another tenant was loaded. Mapped to 404 so existence is never confirmed. */
public class TenantIsolationException extends RuntimeException {
    public TenantIsolationException(String message) {
        super(message);
    }
}
