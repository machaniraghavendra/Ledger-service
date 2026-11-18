package com.acme.ledger.domain.entities;

import com.acme.ledger.domain.dto.LedgerEntryRequest;
import com.acme.ledger.enums.Direction;
import com.acme.ledger.exception.ApiException;
import com.acme.ledger.exception.UnbalancedEntryException;
import com.acme.ledger.tenant.TenantIsolationGuard;
import com.acme.ledger.tenant.TenantOwned;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.BatchSize;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.TenantId;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static com.acme.ledger.constants.LedgerConstants.MONEY_SCALE;

/**
 * Aggregate root. The ONLY way to create an entry is {@link #build}, and {@link #build} refuses to
 * build an entry whose debits and credits differ. Because the rule lives in the domain object,
 * the REST API, the reversal flow and the webhook flow all get it for free and none can skip it.
 * Hibernate's @Immutable makes sure a saved entry is never updated.
 */
@Entity
@Immutable
@Table(
        name = "journal_entry",
        uniqueConstraints = {
                @UniqueConstraint(
                        name = "uk_journal_entry_tenant_idempotency",
                        columnNames = {"tenant_id", "idempotency_key"}
                )
        }
)
@Getter
@Setter
@EntityListeners(TenantIsolationGuard.class)
public class JournalEntry implements TenantOwned {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @TenantId
    @Column(name = "tenant_id", nullable = false, updatable = false)
    private String tenantId;

    @Column(name = "entry_date", nullable = false, updatable = false)
    private LocalDate entryDate;

    @Column(nullable = false, updatable = false)
    private String description;

    @Column(name = "idempotency_key", nullable = false, updatable = false, length = 128)
    private String idempotencyKey;

    @Column(name = "request_hash", nullable = false, updatable = false, length = 64)
    private String requestHash;

    @Column(name = "posted_at", nullable = false, updatable = false)
    private Instant postedAt;

    @Column(name = "reversal_of_id", updatable = false)
    private UUID reversalOfId;

    @OneToMany(mappedBy = "entry", cascade = CascadeType.PERSIST)
    @OrderBy("lineNo ASC")
    @BatchSize(size = 50)
    private List<JournalLine> lines = new ArrayList<>();

    protected JournalEntry() {
    }

    /**
     * Validates and builds a new entry. Throws UnbalancedEntryException if debits != credits.
     */
    public static JournalEntry build(LocalDate entryDate, String description, String idempotencyKey,
                                     String requestHash, Instant postedAt, UUID reversalOfId,
                                     List<LedgerEntryRequest.LineRequest> specs) {
        validateBalanced(specs);
        JournalEntry entry = new JournalEntry();
        entry.entryDate = entryDate;
        entry.description = description;
        entry.idempotencyKey = idempotencyKey;
        entry.requestHash = requestHash;
        entry.postedAt = postedAt;
        entry.reversalOfId = reversalOfId;
        int lineNo = 1;
        for (LedgerEntryRequest.LineRequest s : specs) {
            entry.lines.add(new JournalLine(entry, lineNo++, s.accountCode(),
                    s.amount().setScale(MONEY_SCALE, RoundingMode.UNNECESSARY), s.direction()));
        }
        return entry;
    }

    /**
     * Builds the mirror image of an existing entry: same lines, debit and credit swapped.
     */
    public static JournalEntry reversalOf(JournalEntry original, LocalDate date, Instant postedAt,
                                          String idempotencyKey, String requestHash) {
        List<LedgerEntryRequest.LineRequest> swapped = original.getLines().stream()
                .map(l -> new LedgerEntryRequest.LineRequest(l.getAccountCode(),
                        l.getAmount(), l.getDirection().opposite()))
                .toList();
        String text = "Reversal of " + original.getId() + ": " + original.getDescription();
        if (text.length() > 255) {
            text = text.substring(0, 255);
        }
        return build(date, text, idempotencyKey, requestHash, postedAt, original.getId(), swapped);
    }

    private static void validateBalanced(List<LedgerEntryRequest.LineRequest> specs) {
        if (specs == null || specs.size() < 2) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "TOO_FEW_LINES",
                    "A journal entry needs at least two lines");
        }
        BigDecimal debits = BigDecimal.ZERO;
        BigDecimal credits = BigDecimal.ZERO;
        for (LedgerEntryRequest.LineRequest s : specs) {
            BigDecimal a = s.amount();
            if (a == null || a.signum() <= 0 || a.stripTrailingZeros().scale() > MONEY_SCALE) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_AMOUNT",
                        "Amounts must be positive with at most " + MONEY_SCALE + " decimal places");
            }
            if (s.direction() == Direction.DEBIT) {
                debits = debits.add(a);
            } else {
                credits = credits.add(a);
            }
        }
        // compareTo, never equals: 100.0 and 100.00 are equal amounts.
        if (debits.compareTo(credits) != 0) {
            throw new UnbalancedEntryException(debits, credits);
        }
    }

    @Override
    public String getTenantId() {
        return tenantId;
    }

    public List<JournalLine> getLines() {
        return Collections.unmodifiableList(lines);
    }
}
