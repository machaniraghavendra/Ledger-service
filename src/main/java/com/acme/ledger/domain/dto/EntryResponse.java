package com.acme.ledger.domain.dto;

import com.acme.ledger.enums.Direction;
import com.acme.ledger.domain.entities.JournalEntry;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Money is rendered as a string so no client ever turns it into a floating point number.
 */
public record EntryResponse(
        UUID id,
        LocalDate entryDate,
        String description,
        Instant postedAt,
        UUID reversalOfId,
        UUID reversedById,
        List<LineResponse> lines) {

    public record LineResponse(int lineNo, String accountCode, String amount, Direction direction) {
    }

    public static EntryResponse from(JournalEntry e, UUID reversedById) {
        List<LineResponse> lines = e.getLines().stream()
                .map(l -> new LineResponse(l.getLineNo(), l.getAccountCode(), l.getAmount().toPlainString(), l.getDirection()))
                .toList();
        return new EntryResponse(e.getId(), e.getEntryDate(), e.getDescription(), e.getPostedAt(),
                e.getReversalOfId(), reversedById, lines);
    }
}
