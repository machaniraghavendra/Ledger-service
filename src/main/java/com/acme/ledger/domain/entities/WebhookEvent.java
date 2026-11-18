package com.acme.ledger.domain.entities;

import com.acme.ledger.enums.WebhookStatus;
import com.acme.ledger.tenant.TenantIsolationGuard;
import com.acme.ledger.tenant.TenantOwned;
import jakarta.persistence.*;
import lombok.Getter;
import org.hibernate.annotations.TenantId;

import java.time.Instant;
import java.util.UUID;

/**
 * Inbox row: the durable record of a verified webhook delivery. Raw payload is kept so it can always be replayed.
 */
@Entity
@Table(name = "webhook_event")
@EntityListeners(TenantIsolationGuard.class)
@Getter
public class WebhookEvent implements TenantOwned {

    @PrePersist
    public void prePersist() {
        if (receivedAt == null) receivedAt = Instant.now();
        if (updatedAt == null) updatedAt = Instant.now();
    }

    @PreUpdate
    public void preUpdate() {
        updatedAt = Instant.now();
    }

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @TenantId
    @Column(name = "tenant_id", nullable = false, updatable = false)
    private String tenantId;

    @Column(name = "event_id", nullable = false, updatable = false, length = 128)
    private String eventId;

    @Column(nullable = false, updatable = false, length = 16000)
    private String payload;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private WebhookStatus status;

    @Column(nullable = false)
    private int attempts;

    @Column(name = "last_error", length = 1000)
    private String lastError;

    @Column(name = "journal_entry_id")
    private UUID journalEntryId;

    @Column(name = "received_at", nullable = false, updatable = false)
    private Instant receivedAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected WebhookEvent() {
    }

    public static WebhookEvent received(String eventId, String payload) {
        WebhookEvent e = new WebhookEvent();
        e.eventId = eventId;
        e.payload = payload;
        e.status = WebhookStatus.RECEIVED;
        e.attempts = 0;
        return e;
    }

    public void markProcessed(UUID entryId) {
        this.status = WebhookStatus.PROCESSED;
        this.journalEntryId = entryId;
        this.lastError = null;
    }

    public void markFailed(String error) {
        this.status = WebhookStatus.FAILED;
        this.attempts++;
        this.lastError = error == null ? null : (error.length() > 1000 ? error.substring(0, 1000) : error);
    }

    public void markRejected(String reason) {
        this.status = WebhookStatus.REJECTED;
        this.lastError = reason == null ? null : (reason.length() > 1000 ? reason.substring(0, 1000) : reason);
    }

    @Override
    public String getTenantId() {
        return tenantId;
    }
}
