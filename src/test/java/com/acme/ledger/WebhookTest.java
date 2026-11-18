package com.acme.ledger;

import com.acme.ledger.service.LedgerService;
import com.acme.ledger.tenant.TenantContext;
import com.acme.ledger.util.SignatureVerifier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.ResultActions;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "webhook.replay.enabled=false")
@AutoConfigureMockMvc
class WebhookTest extends ApiTestBase {

    @Value("${webhook.secret}")
    String secret;

    @Autowired
    LedgerService ledger;

    @Autowired
    JdbcTemplate jdbc;

    /** Deliberately odd spacing: the signature must be checked against the raw bytes, not re-serialised JSON. */
    static String rawBody(String eventId, String tenant) {
        return "{ \"eventId\" : \"" + eventId + "\",  \"tenantId\":\"" + tenant + "\" ,\n"
                + "  \"amount\":\"2500.00\", \"currency\":\"INR\",\"settledAt\":\"2026-09-15T10:32:00Z\" }";
    }

    ResultActions send(String body, String signatureHeader) throws Exception {
        return mvc.perform(post("/api/v1/webhooks/payments")
                .contentType("application/json")
                .header("X-Signature", signatureHeader)
                .content(body.getBytes(StandardCharsets.UTF_8)));
    }

    String sign(String body) {
        return "sha256=" + SignatureVerifier.hmacHex(secret, body.getBytes(StandardCharsets.UTF_8));
    }

    // ---- REQUIRED TEST 4: same notification delivered twice creates one entry ---------------

    @Test
    void sameNotificationDeliveredTwiceCreatesExactlyOneEntry() throws Exception {
        String tenant = newTenant();
        String eventId = "evt_" + UUID.randomUUID();
        String body = rawBody(eventId, tenant);

        send(body, sign(body)).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PROCESSED"));
        send(body, sign(body)).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DUPLICATE"));

        list(tenant).andExpect(jsonPath("$.totalElements").value(1));
        mvc.perform(get("/api/v1/accounts/1000-BANK/balance").header("X-Tenant-Id", tenant))
                .andExpect(jsonPath("$.balance").value("2500.0000")); // not 5000
        mvc.perform(get("/api/v1/accounts/4000-SALES/balance").header("X-Tenant-Id", tenant))
                .andExpect(jsonPath("$.balance").value("-2500.0000"));
    }

    @Test
    void invalidSignatureIsRejectedAndNothingIsWritten() throws Exception {
        String tenant = newTenant();
        String body = rawBody("evt_" + UUID.randomUUID(), tenant);

        send(body, "sha256=deadbeef").andExpect(status().isUnauthorized());
        send(body, "").andExpect(status().isUnauthorized());
        // signature of a different body = tampered payload
        send(body, sign(body + " ")).andExpect(status().isUnauthorized());

        list(tenant).andExpect(jsonPath("$.totalElements").value(0));
        Integer rows = jdbc.queryForObject("select count(*) from webhook_event where tenant_id = ?", Integer.class, tenant);
        assertThat(rows).isZero();
    }

    @Test
    void missingSignatureHeaderIsRejected() throws Exception {
        String body = rawBody("evt_" + UUID.randomUUID(), newTenant());
        mvc.perform(post("/api/v1/webhooks/payments").contentType("application/json")
                .content(body.getBytes(StandardCharsets.UTF_8))).andExpect(status().isUnauthorized());
    }

    @Test
    void unsupportedCurrencyIsStoredAsRejectedAndNoEntryIsCreated() throws Exception {
        String tenant = newTenant();
        String body = rawBody("evt_" + UUID.randomUUID(), tenant).replace("INR", "USD");

        send(body, sign(body)).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("REJECTED"));

        list(tenant).andExpect(jsonPath("$.totalElements").value(0));
        String status = jdbc.queryForObject("select status from webhook_event where tenant_id = ?", String.class, tenant);
        assertThat(status).isEqualTo("REJECTED");
    }

    @Test
    void signedButMalformedPayloadIsABadRequest() throws Exception {
        String body = "{\"eventId\":\"\",\"tenantId\":\"x\"}";
        send(body, sign(body)).andExpect(status().isBadRequest());
    }

    @Test
    void ledgerEntryFromWebhookUsesFixedAccounts() throws Exception {
        String tenant = newTenant();
        String body = rawBody("evt_" + UUID.randomUUID(), tenant);
        send(body, sign(body)).andExpect(status().isOk());

        var page = TenantContext.callAs(tenant, () -> ledger.getList(null, null, 0, 10));
        assertThat(page.content()).hasSize(1);
        assertThat(page.content().get(0).lines()).extracting("accountCode").containsExactly("1000-BANK", "4000-SALES");
    }
}
