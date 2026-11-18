package com.acme.ledger.controller;

import com.acme.ledger.exception.ApiException;
import com.acme.ledger.service.LedgerService;
import com.acme.ledger.domain.dto.PostResult;
import com.acme.ledger.domain.dto.LedgerEntryRequest;
import com.acme.ledger.domain.dto.EntryResponse;
import com.acme.ledger.domain.dto.PageResponse;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.time.LocalDate;
import java.util.UUID;

import static com.acme.ledger.constants.LedgerConstants.SYSTEM_KEY_PREFIX;

@RestController
@RequestMapping("/api/v1/journal-entries")
public class JournalEntryController {

    private final LedgerService ledger;

    public JournalEntryController(LedgerService ledger) {
        this.ledger = ledger;
    }

    @PostMapping
    public ResponseEntity<EntryResponse> create(@RequestHeader("Idempotency-Key") String idempotencyKey,
                                                @Valid @RequestBody LedgerEntryRequest request) {
        String key = idempotencyKey.trim();
        if (key.isEmpty() || key.length() > 128 || key.startsWith(SYSTEM_KEY_PREFIX)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_IDEMPOTENCY_KEY",
                    "Idempotency-Key must be 1-128 characters and must not start with '" + SYSTEM_KEY_PREFIX + "'");
        }
        PostResult result = ledger.create(idempotencyKey, request);

        ResponseEntity.BodyBuilder response = result.replayed()
                ? ResponseEntity.ok()
                : ResponseEntity.created(URI.create("/api/v1/journal-entries/" + result.entry().id()));
        return response.header("Idempotent-Replay", String.valueOf(result.replayed())).body(result.entry());
    }

    @PostMapping("/{id}/reverse")
    public ResponseEntity<EntryResponse> reverse(@PathVariable UUID id) {
        EntryResponse reversal = ledger.reverse(id);
        return ResponseEntity.created(URI.create("/api/v1/journal-entries/" + reversal.id())).body(reversal);
    }

    @GetMapping
    public ResponseEntity<PageResponse<EntryResponse>> list(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(ledger.getList(from, to, page, size));
    }

    @GetMapping("/{id}")
    public ResponseEntity<EntryResponse> get(@PathVariable UUID id) {
        return ResponseEntity.ok(ledger.get(id));
    }
}
