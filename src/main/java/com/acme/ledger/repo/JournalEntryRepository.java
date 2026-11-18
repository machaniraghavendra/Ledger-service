package com.acme.ledger.repo;

import com.acme.ledger.enums.Direction;
import com.acme.ledger.domain.entities.JournalEntry;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

/**
 * Notice: no method mentions the tenant. That is the point. Hibernate's @TenantId adds the
 * tenant restriction to all of these, so a developer who forgets about tenants is still safe.
 */
public interface JournalEntryRepository extends JpaRepository<JournalEntry, UUID> {

    Optional<JournalEntry> findByIdempotencyKey(String idempotencyKey);

    Optional<JournalEntry> findByReversalOfId(UUID reversalOfId);

    Page<JournalEntry> findByEntryDateBetween(LocalDate from, LocalDate to, Pageable pageable);

    /** debits - credits for one account up to a date; null when the account has no lines. */
    @Query("""
            select sum(case when l.direction = :debit then l.amount else (l.amount * -1) end)
            from JournalLine l
            where l.accountCode = :code and l.entry.entryDate <= :asOf
            """)
    BigDecimal balance(@Param("code") String code, @Param("asOf") LocalDate asOf,
                       @Param("debit") Direction debit);
}
