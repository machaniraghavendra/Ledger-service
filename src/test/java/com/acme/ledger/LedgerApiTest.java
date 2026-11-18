package com.acme.ledger;

import com.acme.ledger.enums.Direction;
import com.acme.ledger.domain.dto.LineSpec;
import com.acme.ledger.service.LedgerService;
import com.acme.ledger.domain.dto.PostCommand;
import com.acme.ledger.domain.dto.PostResult;
import com.acme.ledger.tenant.TenantContext;
import com.acme.ledger.domain.dto.EntryResponse;
import com.acme.ledger.domain.dto.PageResponse;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "webhook.replay.enabled=false")
@AutoConfigureMockMvc
class LedgerApiTest extends ApiTestBase {

    @Autowired
    LedgerService ledger;

    // ---- REQUIRED TEST 1: unbalanced entries are rejected -----------------------------------

    @Test
    void unbalancedEntryIsRejectedAndNothingIsStored() throws Exception {
        String tenant = newTenant();

        createEntry(tenant, UUID.randomUUID().toString(), entryBody("100.00", "99.99"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("UNBALANCED_ENTRY"));

        list(tenant).andExpect(jsonPath("$.totalElements").value(0));
    }

    @Test
    void equalAmountsWithDifferentScaleAreBalanced() throws Exception {
        // 100.0 and 100.00 are the same amount: proves we compare with compareTo, not equals
        createEntry(newTenant(), UUID.randomUUID().toString(), entryBody("100.0", "100.00"))
                .andExpect(status().isCreated());
    }

    // ---- REQUIRED TEST 2: same request twice creates one entry ------------------------------

    @Test
    void sameRequestTwiceCreatesOnlyOneEntry() throws Exception {
        String tenant = newTenant();
        String key = UUID.randomUUID().toString();

        String firstId = idOf(createEntry(tenant, key, entryBody("10000.00", "10000.00"))
                .andExpect(status().isCreated())
                .andExpect(header().string("Idempotent-Replay", "false")));

        createEntry(tenant, key, entryBody("10000.00", "10000.00"))
                .andExpect(status().isOk())
                .andExpect(header().string("Idempotent-Replay", "true"))
                .andExpect(jsonPath("$.id").value(firstId));

        list(tenant).andExpect(jsonPath("$.totalElements").value(1));
    }

    @Test
    void sameKeyWithDifferentBodyIsRejected() throws Exception {
        String tenant = newTenant();
        String key = UUID.randomUUID().toString();
        createEntry(tenant, key, entryBody("10.00", "10.00")).andExpect(status().isCreated());

        createEntry(tenant, key, entryBody("20.00", "20.00"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));
    }

    // ---- reversal, balance, validation -------------------------------------------------------

    @Test
    void reversalMirrorsTheEntryLinksBothAndCanOnlyHappenOnce() throws Exception {
        String tenant = newTenant();
        String originalId = idOf(createEntry(tenant, UUID.randomUUID().toString(), entryBody("10000.00", "10000.00")));

        mvc.perform(get("/api/v1/accounts/1000-BANK/balance").header("X-Tenant-Id", tenant))
                .andExpect(jsonPath("$.balance").value("10000.0000"));

        String reversalId = idOf(mvc.perform(post("/api/v1/journal-entries/" + originalId + "/reverse")
                        .header("X-Tenant-Id", tenant))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reversalOfId").value(originalId))
                .andExpect(jsonPath("$.lines[0].accountCode").value("1000-BANK"))
                .andExpect(jsonPath("$.lines[0].direction").value("CREDIT"))
                .andExpect(jsonPath("$.lines[1].direction").value("DEBIT")));

        // net effect is zero, both entries remain readable and linked
        mvc.perform(get("/api/v1/accounts/1000-BANK/balance").header("X-Tenant-Id", tenant))
                .andExpect(jsonPath("$.balance").value("0.0000"));
        mvc.perform(get("/api/v1/journal-entries/" + originalId).header("X-Tenant-Id", tenant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reversedById").value(reversalId))
                .andExpect(jsonPath("$.lines[0].direction").value("DEBIT"));

        // second reversal: 409 and the existing reversal is named
        mvc.perform(post("/api/v1/journal-entries/" + originalId + "/reverse").header("X-Tenant-Id", tenant))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ALREADY_REVERSED"))
                .andExpect(jsonPath("$.reversalEntryId").value(reversalId));
        list(tenant).andExpect(jsonPath("$.totalElements").value(2));
    }

    @Test
    void balanceHonoursTheAsOfDate() throws Exception {
        String tenant = newTenant();
        createEntry(tenant, UUID.randomUUID().toString(), entryBody("500.00", "500.00")); // dated 2026-09-15

        mvc.perform(get("/api/v1/accounts/1000-BANK/balance?asOf=2026-09-14").header("X-Tenant-Id", tenant))
                .andExpect(jsonPath("$.balance").value("0.0000"));
        mvc.perform(get("/api/v1/accounts/1000-BANK/balance?asOf=2026-09-15").header("X-Tenant-Id", tenant))
                .andExpect(jsonPath("$.balance").value("500.0000"));
        mvc.perform(get("/api/v1/accounts/4000-SALES/balance").header("X-Tenant-Id", tenant))
                .andExpect(jsonPath("$.balance").value("-500.0000"));
    }

    @Test
    void listFiltersByDateRange() throws Exception {
        String tenant = newTenant();
        createEntry(tenant, UUID.randomUUID().toString(), entryBody("5.00", "5.00")); // 2026-09-15

        mvc.perform(get("/api/v1/journal-entries?from=2026-09-01&to=2026-09-30").header("X-Tenant-Id", tenant))
                .andExpect(jsonPath("$.totalElements").value(1));
        mvc.perform(get("/api/v1/journal-entries?from=2026-10-01&to=2026-10-31").header("X-Tenant-Id", tenant))
                .andExpect(jsonPath("$.totalElements").value(0));
    }

    @Test
    void missingIdempotencyKeyMissingTenantAndBadInputAreClientErrors() throws Exception {
        String tenant = newTenant();
        mvc.perform(post("/api/v1/journal-entries").header("X-Tenant-Id", tenant)
                        .contentType("application/json").content(entryBody("1.00", "1.00")))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/journal-entries")).andExpect(status().isBadRequest());
        createEntry(tenant, "k1", entryBody("-5.00", "-5.00")).andExpect(status().isBadRequest());
        createEntry(tenant, "sys:reversal:x", entryBody("1.00", "1.00")).andExpect(status().isBadRequest());
        createEntry(tenant, "k2", "{\"entryDate\":\"2026-09-15\",\"description\":\"one line\",\"lines\":[]}")
                .andExpect(status().isBadRequest());
    }
}
