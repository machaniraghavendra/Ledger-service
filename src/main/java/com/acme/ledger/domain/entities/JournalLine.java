package com.acme.ledger.domain.entities;

import com.acme.ledger.enums.Direction;
import com.acme.ledger.tenant.TenantIsolationGuard;
import com.acme.ledger.tenant.TenantOwned;
import jakarta.persistence.*;
import lombok.Getter;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.TenantId;

import java.math.BigDecimal;
import java.util.UUID;

@Entity
@Table(name = "journal_line")
@Immutable
@Getter
@EntityListeners(TenantIsolationGuard.class)
public class JournalLine implements TenantOwned {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    /** Filled and filtered automatically by Hibernate; application code never sets it. */
    @TenantId
    @Column(name = "tenant_id", nullable = false, updatable = false)
    private String tenantId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "entry_id", nullable = false, updatable = false)
    private JournalEntry entry;

    @Column(name = "line_no", nullable = false, updatable = false)
    private int lineNo;

    @Column(name = "account_code", nullable = false, updatable = false, length = 64)
    private String accountCode;

    @Column(nullable = false, updatable = false, precision = 19, scale = 4)
    private BigDecimal amount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 6)
    private Direction direction;

    protected JournalLine() { }

    JournalLine(JournalEntry entry, int lineNo, String accountCode, BigDecimal amount, Direction direction) {
        this.entry = entry;
        this.lineNo = lineNo;
        this.accountCode = accountCode;
        this.amount = amount;
        this.direction = direction;
    }

    @Override public String getTenantId() { return tenantId; }
}
