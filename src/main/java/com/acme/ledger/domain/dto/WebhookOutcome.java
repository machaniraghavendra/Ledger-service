package com.acme.ledger.domain.dto;

import java.util.UUID;

public record WebhookOutcome(Status status, UUID journalEntryId) {
    public enum Status {
        /** Entry created now. */
        PROCESSED,
        /** Already processed earlier; nothing new was written. */
        DUPLICATE,
        /** Stored safely but processing failed; the replay job will retry. */
        PENDING_RETRY,
        /** Stored but permanently unprocessable; needs a human. */
        REJECTED
    }
}
