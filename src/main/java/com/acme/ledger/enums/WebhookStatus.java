package com.acme.ledger.enums;

public enum WebhookStatus {
    /** Stored, not yet turned into a journal entry. */
    RECEIVED,
    /** Journal entry created. */
    PROCESSED,
    /** Processing failed; the replay job will retry. */
    FAILED,
    /** Permanently not processable (e.g. unsupported currency); kept for a human to review. */
    REJECTED
}
