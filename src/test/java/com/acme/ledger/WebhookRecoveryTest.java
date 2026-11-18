package com.acme.ledger;

import com.acme.ledger.domain.dto.LedgerEntryRequest;
import com.acme.ledger.service.LedgerService;
import com.acme.ledger.service.WebhookService;
import com.acme.ledger.tenant.TenantContext;
import com.acme.ledger.util.SignatureVerifier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Failure scenario: creating the journal entry fails. The payment must not vanish and must be recoverable. */
@SpringBootTest(properties = {"webhook.replay.enabled=false", "webhook.replay.min-age-seconds=0"})
@AutoConfigureMockMvc
class WebhookRecoveryTest extends ApiTestBase {

    @Value("${webhook.secret}")
    String secret;

    @SpyBean
    LedgerService ledger;

    @Autowired
    WebhookService webhooks;

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void failedProcessingIsStoredThenRecoveredByTheReplayJob() throws Exception {
        String tenant = newTenant();
        String body = "{\"eventId\":\"evt_" + UUID.randomUUID() + "\",\"tenantId\":\"" + tenant
                + "\",\"amount\":\"750.00\",\"currency\":\"INR\",\"settledAt\":\"2026-09-15T10:32:00Z\"}";
        String signature = "sha256=" + SignatureVerifier.hmacHex(secret, body.getBytes(StandardCharsets.UTF_8));

        // first attempt to create the entry fails, later calls behave normally
        doThrow(new IllegalStateException("simulated outage")).doCallRealMethod().when(ledger).create(any(String.class), any(LedgerEntryRequest.class));

        // 202: safely stored, not yet booked
        mvc.perform(post("/api/v1/webhooks/payments").contentType("application/json")
                        .header("X-Signature", signature).content(body.getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("PENDING_RETRY"));

        assertThat(statusOf(tenant)).isEqualTo("FAILED");
        list(tenant).andExpect(jsonPath("$.totalElements").value(0));

        // the replay job picks it up and books it
        int recovered = webhooks.replayPending();
        assertThat(recovered).isGreaterThanOrEqualTo(1);

        assertThat(statusOf(tenant)).isEqualTo("PROCESSED");
        list(tenant).andExpect(jsonPath("$.totalElements").value(1));

        // replaying again changes nothing
        webhooks.replayPending();
        list(tenant).andExpect(jsonPath("$.totalElements").value(1));
        assertThat(TenantContext.current()).isEmpty();
    }

    private String statusOf(String tenant) {
        return jdbc.queryForObject("select status from webhook_event where tenant_id = ?", String.class, tenant);
    }
}
