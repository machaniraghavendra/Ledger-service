package com.acme.ledger.domain.dto;

import com.acme.ledger.enums.Direction;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

import static com.acme.ledger.constants.LedgerConstants.BANK_ACCOUNT;
import static com.acme.ledger.constants.LedgerConstants.REVENUE_ACCOUNT;

/** Shape-only validation (required fields, sizes). The business rule "debits = credits" lives in the domain. */
public record LedgerEntryRequest(
        @NotNull LocalDate entryDate,
        @NotBlank @Size(max = 255) String description,
        @NotNull @Size(min = 2, max = 100) List<@NotNull @Valid LineRequest> lines) {

    public record LineRequest(
            @NotBlank @Size(max = 64) String accountCode,
            @NotNull @DecimalMin(value = "0.0001") @Digits(integer = 15, fraction = 4) BigDecimal amount,
            @NotNull Direction direction) { }

    public static LedgerEntryRequest toLedgerEntryRequest(PaymentEvent e) {
        return new LedgerEntryRequest(
                e.settledAt().atZone(ZoneOffset.UTC).toLocalDate(),
                "Payment settled (event " + e.eventId() + ")",
                List.of(new LedgerEntryRequest.LineRequest(BANK_ACCOUNT, e.amount(), Direction.DEBIT),
                        new LedgerEntryRequest.LineRequest(REVENUE_ACCOUNT, e.amount(), Direction.CREDIT)));
    }
}
