package com.acme.ledger.domain.dto;

/** replayed = true means the idempotency key was already used and the original entry is returned. */
public record PostResult(EntryResponse entry, boolean replayed) { }
