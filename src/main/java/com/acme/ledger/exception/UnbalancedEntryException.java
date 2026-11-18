package com.acme.ledger.exception;

import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.util.Map;

public class UnbalancedEntryException extends ApiException {
    public UnbalancedEntryException(BigDecimal debits, BigDecimal credits) {
        super(HttpStatus.UNPROCESSABLE_ENTITY, "UNBALANCED_ENTRY",
                "Total debits (" + debits.toPlainString() + ") must equal total credits ("
                        + credits.toPlainString() + ")",
                Map.of("totalDebits", debits.toPlainString(), "totalCredits", credits.toPlainString()));
    }
}
