package com.acme.ledger;

import com.jayway.jsonpath.JsonPath;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Shared helpers. Every test uses a fresh random tenant, so tests never see each other's data. */
public abstract class ApiTestBase {

    @Autowired
    protected MockMvc mvc;

    protected static String newTenant() {
        return "t-" + UUID.randomUUID().toString().substring(0, 8);
    }

    protected static String entryBody(String debit, String credit) {
        return """
                {"entryDate":"2026-09-15","description":"Customer payment received","lines":[
                  {"accountCode":"1000-BANK","amount":"%s","direction":"DEBIT"},
                  {"accountCode":"4000-SALES","amount":"%s","direction":"CREDIT"}]}
                """.formatted(debit, credit);
    }

    protected ResultActions createEntry(String tenant, String key, String body) throws Exception {
        return mvc.perform(post("/api/v1/journal-entries")
                .header("X-Tenant-Id", tenant)
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    protected ResultActions list(String tenant) throws Exception {
        return mvc.perform(get("/api/v1/journal-entries").header("X-Tenant-Id", tenant));
    }

    protected static String idOf(ResultActions result) throws Exception {
        return JsonPath.read(result.andReturn().getResponse().getContentAsString(), "$.id");
    }
}
