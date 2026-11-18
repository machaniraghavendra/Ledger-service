package com.acme.ledger;

import com.acme.ledger.domain.entities.JournalEntry;
import com.acme.ledger.repo.JournalEntryRepository;
import com.acme.ledger.tenant.TenantContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "webhook.replay.enabled=false")
@AutoConfigureMockMvc
class TenantIsolationTest extends ApiTestBase {

    @Autowired
    JournalEntryRepository repository;

    // ---- REQUIRED TEST 3: one tenant cannot reach another tenant's data -----------------------

    @Test
    void tenantBCannotReadReverseOrSeeTenantAData() throws Exception {
        String a = newTenant();
        String b = newTenant();
        String entryId = idOf(createEntry(a, UUID.randomUUID().toString(), entryBody("1000.00", "1000.00")));

        // READ: 404, identical to a non-existent id, so existence is not confirmed
        mvc.perform(get("/api/v1/journal-entries/" + entryId).header("X-Tenant-Id", b))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/journal-entries/" + UUID.randomUUID()).header("X-Tenant-Id", b))
                .andExpect(status().isNotFound());

        // REVERSE: 404, and A's entry stays un-reversed
        mvc.perform(post("/api/v1/journal-entries/" + entryId + "/reverse").header("X-Tenant-Id", b))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/journal-entries/" + entryId).header("X-Tenant-Id", a))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reversedById").isEmpty());

        // LIST and BALANCE see nothing of A
        list(b).andExpect(jsonPath("$.totalElements").value(0));
        mvc.perform(get("/api/v1/accounts/1000-BANK/balance").header("X-Tenant-Id", b))
                .andExpect(jsonPath("$.balance").value("0.0000"));

        // A's own view is untouched
        list(a).andExpect(jsonPath("$.totalElements").value(1));
        mvc.perform(get("/api/v1/accounts/1000-BANK/balance").header("X-Tenant-Id", a))
                .andExpect(jsonPath("$.balance").value("1000.0000"));
    }

    @Test
    void sameIdempotencyKeyInTwoTenantsCreatesTwoSeparateEntries() throws Exception {
        String a = newTenant();
        String b = newTenant();
        String key = "shared-key-123";

        String idA = idOf(createEntry(a, key, entryBody("10.00", "10.00")).andExpect(status().isCreated()));
        String idB = idOf(createEntry(b, key, entryBody("99.00", "99.00")).andExpect(status().isCreated()));

        assertThat(idA).isNotEqualTo(idB);
    }

    /** The "forgetful developer" scenario: repository methods that never mention a tenant are still safe. */
    @Test
    void repositoryMethodsThatForgetTheTenantStillCannotLeakData() throws Exception {
        String a = newTenant();
        String b = newTenant();
        UUID entryId = UUID.fromString(idOf(createEntry(a, UUID.randomUUID().toString(), entryBody("7.00", "7.00"))));

        List<JournalEntry> all = TenantContext.callAs(b, () -> repository.findAll());
        assertThat(all).isEmpty();
        assertThat(TenantContext.callAs(b, () -> repository.count())).isZero();

        boolean leaked;
        try {
            leaked = TenantContext.callAs(b, () -> repository.findById(entryId)).isPresent();
        } catch (RuntimeException guardTriggered) {
            leaked = false; // the @PostLoad guard refused to hand over the foreign entity
        }
        assertThat(leaked).isFalse();

        // no tenant in context at all: reads find nothing
        assertThat(repository.findAll()).isEmpty();
    }
}
