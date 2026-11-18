package com.acme.ledger.service;

import com.acme.ledger.domain.dto.*;
import com.acme.ledger.domain.entities.WebhookEvent;
import com.acme.ledger.enums.WebhookStatus;
import com.acme.ledger.exception.ApiException;
import com.acme.ledger.repo.WebhookEventRepository;
import com.acme.ledger.tenant.TenantContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static com.acme.ledger.constants.LedgerConstants.SYSTEM_KEY_PREFIX;

/**
 * Inbox pattern:  verified request -> durable inbox row -> process -> mark processed.
 * The inbox row is written BEFORE any ledger work, so a notification can never vanish.
 */
@Service
@Slf4j
public class WebhookService {

    private final WebhookEventRepository webhookEventRepository;
    private final LedgerService ledgerService;
    private final ObjectMapper mapper;
    private final String currency;
    private final int maxAttempts;
    private final int minAgeSeconds;

    public WebhookService(WebhookEventRepository webhookEventRepository, LedgerService ledgerService,
                          ObjectMapper mapper,
                          @Value("${webhook.currency}") String currency,
                          @Value("${webhook.replay.max-attempts}") int maxAttempts,
                          @Value("${webhook.replay.min-age-seconds}") int minAgeSeconds) {
        this.webhookEventRepository = webhookEventRepository;
        this.ledgerService = ledgerService;
        this.mapper = mapper;
        this.currency = currency;
        this.maxAttempts = maxAttempts;
        this.minAgeSeconds = minAgeSeconds;
    }

    private record Stored(UUID id, WebhookStatus status) {
    }

    /**
     * Called by the controller AFTER the HMAC signature has been verified.
     */
    public WebhookOutcome receive(byte[] rawBody) {
        PaymentEvent event = parseAndValidate(rawBody);
        // The tenant comes from the signed body, so it is trustworthy.
        return TenantContext.callAs(event.tenantId(), () -> {
            Stored stored = store(event, new String(rawBody, StandardCharsets.UTF_8));
            return process(stored.id());
        });
    }

    /**
     * Step 1: persist the notification. A duplicate delivery hits UNIQUE(tenant_id, event_id) and reuses the row.
     */
    private Stored store(PaymentEvent event, String payload) {
        try {
            WebhookEvent saved = webhookEventRepository.saveAndFlush(WebhookEvent.received(event.eventId(), payload));
            return new Stored(saved.getId(), saved.getStatus());
        } catch (DataIntegrityViolationException duplicate) {
            Stored existing = webhookEventRepository.findByEventId(event.eventId())
                    .map(w -> new Stored(w.getId(), w.getStatus())).orElse(null);
            if (existing == null) {
                throw duplicate;
            }
            return existing;
        }
    }

    /**
     * Step 2: turn the stored notification into a journal entry. Also used by the replay job.
     */
    public WebhookOutcome process(UUID id) {
        WebhookEvent row = webhookEventRepository.findById(id).orElseThrow();
        if (row.getStatus() == WebhookStatus.PROCESSED) {
            return new WebhookOutcome(WebhookOutcome.Status.DUPLICATE, row.getJournalEntryId());
        }
        if (row.getStatus() == WebhookStatus.REJECTED) {
            return new WebhookOutcome(WebhookOutcome.Status.REJECTED, null);
        }
        try {
            PaymentEvent event = mapper.readValue(row.getPayload(), PaymentEvent.class);
            if (!currency.equalsIgnoreCase(event.currency())) {
                update(id, w ->
                        w.markRejected("Unsupported currency " + event.currency() + ", expected " + currency));
                log.warn("Webhook {} rejected: unsupported currency {}", event.eventId(), event.currency());
                return new WebhookOutcome(WebhookOutcome.Status.REJECTED, null);
            }
            // Idempotency key derived from the provider's eventId: even two concurrent processors create one entry.
            PostResult result = ledgerService.create(SYSTEM_KEY_PREFIX + "webhook:" + event.eventId(),
                    LedgerEntryRequest.toLedgerEntryRequest(event));
            UUID entryId = result.entry().id();
            update(id, w -> w.markProcessed(entryId));
            return new WebhookOutcome(WebhookOutcome.Status.PROCESSED, entryId);
        } catch (Exception e) {
            log.error("Processing webhook row {} failed; it is stored and will be replayed", id, e);
            update(id, w -> w.markFailed(e.getClass().getSimpleName() + ": " + e.getMessage()));
            return new WebhookOutcome(WebhookOutcome.Status.PENDING_RETRY, null);
        }
    }

    /**
     * Recovery: retry every stored notification that is still RECEIVED or FAILED.
     * This is the one place that must look across tenants, so it uses plain JDBC on purpose (the
     *
     * @TenantId restriction only applies to Hibernate), then processes each row inside that row's tenant.
     */
    public int replayPending() {
        OffsetDateTime cutoff = OffsetDateTime.now(ZoneOffset.UTC).minusSeconds(minAgeSeconds);
        List<String[]> pending = webhookEventRepository.findPending(maxAttempts, cutoff);
        int done = 0;
        for (String[] row : pending) {
            try {
                WebhookOutcome outcome = TenantContext.callAs(row[1], () -> process(UUID.fromString(row[0])));
                if (outcome.status() == WebhookOutcome.Status.PROCESSED) {
                    done++;
                }
            } catch (Exception e) {
                log.error("Replay of webhook row {} failed", row[0], e);
            }
        }
        if (!pending.isEmpty()) {
            log.info("Webhook replay: {} pending, {} recovered", pending.size(), done);
        }
        return done;
    }

    private void update(UUID id, Consumer<WebhookEvent> change) {
        webhookEventRepository.findById(id).ifPresent(event -> {
            change.accept(event);
            webhookEventRepository.saveAndFlush(event);
        });
    }

    private PaymentEvent parseAndValidate(byte[] rawBody) {
        PaymentEvent e;
        try {
            e = mapper.readValue(rawBody, PaymentEvent.class);
        } catch (Exception ex) {
            log.warn("Signed webhook with unparsable body: {}", new String(rawBody, StandardCharsets.UTF_8));
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_WEBHOOK_PAYLOAD", "Body is not valid JSON for a payment event");
        }
        if (e.eventId() == null || e.eventId().isBlank() || e.eventId().length() > 128
                || !TenantContext.isValid(e.tenantId()) || e.currency() == null || e.settledAt() == null
                || e.amount() == null || e.amount().signum() <= 0 || e.amount().stripTrailingZeros().scale() > 4) {
            log.warn("Signed webhook with invalid fields: {}", new String(rawBody, StandardCharsets.UTF_8));
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_WEBHOOK_PAYLOAD",
                    "eventId, tenantId, currency, settledAt and a positive amount (max 4 decimals) are required");
        }
        return e;
    }
}
