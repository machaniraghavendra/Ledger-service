package com.acme.ledger.service;

import com.acme.ledger.domain.dto.*;
import com.acme.ledger.domain.entities.JournalEntry;
import com.acme.ledger.enums.Direction;
import com.acme.ledger.exception.ApiException;
import com.acme.ledger.exception.TenantIsolationException;
import com.acme.ledger.repo.JournalEntryRepository;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static com.acme.ledger.constants.LedgerConstants.*;

@Service
public class LedgerService {

    private final JournalEntryRepository journalEntryRepository;

    public LedgerService(JournalEntryRepository journalEntryRepository) {
        this.journalEntryRepository = journalEntryRepository;
    }

    /**
     * Idempotent create. Safe when the same request arrives concurrently on several threads or instances:
     * the database UNIQUE(tenant_id, idempotency_key) constraint lets exactly one insert win, and every
     * loser re-reads the winner's entry and returns it.
     */
    @Transactional(propagation = Propagation.REQUIRED, rollbackFor = Exception.class)
    public PostResult create(String idempotentKey, LedgerEntryRequest ledgerEntryRequest) {
        String hash = fingerprint(ledgerEntryRequest);
        try {
            // Fast path: a plain retry of something that already succeeded.
            Optional<PostResult> existing = journalEntryRepository
                    .findByIdempotencyKey(idempotentKey).map(e -> replayOf(e, hash));
            if (existing.isPresent()) {
                return existing.get();
            }
            JournalEntry entry = JournalEntry.build(ledgerEntryRequest.entryDate(), ledgerEntryRequest.description(), idempotentKey,
                    hash, Instant.now(), null, ledgerEntryRequest.lines());
            // Flush now so a unique-constraint violation surfaces inside this try block.
            journalEntryRepository.saveAndFlush(entry);
            return new PostResult(EntryResponse.from(entry, null), false);
        } catch (DataIntegrityViolationException | ConcurrencyFailureException exception) {
            // Another request with the same key committed between our check and our insert.
            Optional<PostResult> persistedEntry = journalEntryRepository
                    .findByIdempotencyKey(idempotentKey).map(e -> replayOf(e, hash));
            if (persistedEntry.isPresent()) {
                return persistedEntry.get();
            }
            throw exception;
        }
    }

    /**
     * Creates the mirror entry. Reversing the same entry twice is rejected with 409 (see README).
     */
    public EntryResponse reverse(UUID id) {
        try {
            JournalEntry original = journalEntryRepository.findById(id).orElseThrow(LedgerService::notFound);
            journalEntryRepository.findByReversalOfId(id).ifPresent(r -> {
                throw alreadyReversed(r.getId());
            });
            JournalEntry reversal = JournalEntry.reversalOf(original, LocalDate.now(), Instant.now(),
                    SYSTEM_KEY_PREFIX + "reversal:" + id, sha256("reversal-of:" + id));
            journalEntryRepository.saveAndFlush(reversal);
            return EntryResponse.from(reversal, null);
        } catch (DataIntegrityViolationException | ConcurrencyFailureException race) {
            // Two reversals raced; the database let only one through.
            Optional<UUID> winner = journalEntryRepository.findByReversalOfId(id).map(JournalEntry::getId);
            if (winner.isPresent()) {
                throw alreadyReversed(winner.get());
            }
            throw race;
        }
    }

    @Transactional(readOnly = true)
    public EntryResponse get(UUID id) {
        JournalEntry entry = journalEntryRepository.findById(id).orElseThrow(LedgerService::notFound);
        UUID reversedBy = journalEntryRepository.findByReversalOfId(id).map(JournalEntry::getId).orElse(null);
        return EntryResponse.from(entry, reversedBy);
    }

    @Transactional(readOnly = true)
    public PageResponse<EntryResponse> getList(LocalDate from, LocalDate to, int page, int size) {
        if (page < 0 || size < 1 || size > 100) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PAGE", "page must be >= 0 and size between 1 and 100");
        }
        if (from != null && to != null && from.isAfter(to)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_RANGE", "'from' must not be after 'to'");
        }
        Pageable pageable = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "postedAt").and(Sort.by("id")));
        Page<JournalEntry> result = journalEntryRepository.findByEntryDateBetween(
                from == null ? MIN_DATE : from, to == null ? MAX_DATE : to, pageable);
        return new PageResponse<>(result.getContent().stream().map(e -> EntryResponse.from(e, null)).toList(),
                result.getNumber(), result.getSize(), result.getTotalElements(), result.getTotalPages());
    }

    @Transactional(readOnly = true)
    public BalanceResponse getBalanceByAccountCode(String accountCode, LocalDate asOf) {
        BigDecimal sum = journalEntryRepository.balance(accountCode, asOf == null ? MAX_DATE : asOf, Direction.DEBIT);
        BigDecimal amount = (sum == null ? BigDecimal.ZERO : sum).setScale(MONEY_SCALE, RoundingMode.FLOOR);
        return new BalanceResponse(accountCode, asOf, amount.toPlainString());
    }

    // ---------------------------------------------------------------- helpers

    private PostResult replayOf(JournalEntry entry, String hash) {
        if (!entry.getRequestHash().equals(hash)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "IDEMPOTENCY_KEY_REUSED",
                    "This Idempotency-Key was already used with a different request body");
        }
        return new PostResult(EntryResponse.from(entry, null), true);
    }

    private static ApiException alreadyReversed(UUID reversalId) {
        return new ApiException(HttpStatus.CONFLICT, "ALREADY_REVERSED",
                "This entry has already been reversed by entry " + reversalId,
                Map.of("reversalEntryId", reversalId.toString()));
    }

    private static TenantIsolationException notFound() {
        // Same exception type the tenant guard throws, so "missing" and "someone else's" look identical (404).
        return new TenantIsolationException("not found");
    }

    /**
     * Hash of the business content of a request, used to detect a key being reused for a different request.
     */
    static String fingerprint(LedgerEntryRequest ledgerEntryRequest) {
        StringBuilder sb = new StringBuilder().append(ledgerEntryRequest.entryDate()).append('|')
                .append(ledgerEntryRequest.description());
        for (LedgerEntryRequest.LineRequest lineRequest : ledgerEntryRequest.lines()) {
            sb.append('|').append(lineRequest.accountCode()).append(':')
                    .append(lineRequest.amount().stripTrailingZeros().toPlainString())
                    .append(':').append(lineRequest.direction());
        }
        return sha256(sb.toString());
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
