package com.acme.ledger.controller;

import com.acme.ledger.util.SignatureVerifier;
import com.acme.ledger.exception.ApiException;
import com.acme.ledger.domain.dto.WebhookOutcome;
import com.acme.ledger.service.WebhookService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

import static com.acme.ledger.constants.LedgerConstants.MAX_BODY_BYTES;

@RestController
@RequestMapping("/api/v1/webhooks")
public class WebhookController {

    private final SignatureVerifier verifier;
    private final WebhookService webhooks;

    public WebhookController(SignatureVerifier verifier, WebhookService webhooks) {
        this.verifier = verifier;
        this.webhooks = webhooks;
    }

    /**
     * The body is bound as raw bytes (byte[]) so the HMAC is computed over exactly what the provider
     * signed. Binding to an object first and re-serialising would change the bytes.
     */
    @PostMapping("/payments")
    public ResponseEntity<Map<String, Object>> receive(@RequestBody byte[] rawBody,
            @RequestHeader(value = "X-Signature", required = false) String signature) {

        // 1. Authenticate first. Nothing is parsed, stored or logged as trusted before this passes.
        if (!verifier.isValid(rawBody, signature)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("code", "INVALID_SIGNATURE"));
        }
        if (rawBody.length > MAX_BODY_BYTES) {
            throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "PAYLOAD_TOO_LARGE", "Body too large");
        }

        // 2. Store durably, then process. We reply only AFTER the database work is finished.
        WebhookOutcome outcome = webhooks.receive(rawBody);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", outcome.status().name());
        if (outcome.journalEntryId() != null) {
            body.put("journalEntryId", outcome.journalEntryId());
        }
        // 200: done (or already done). 202: safely stored, will be completed by the replay job.
        HttpStatus http = outcome.status() == WebhookOutcome.Status.PENDING_RETRY ? HttpStatus.ACCEPTED : HttpStatus.OK;
        return ResponseEntity.status(http).body(body);
    }
}
