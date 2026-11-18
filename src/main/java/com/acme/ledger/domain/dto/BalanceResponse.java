package com.acme.ledger.domain.dto;

import java.time.LocalDate;

public record BalanceResponse(String accountCode, LocalDate asOf, String balance) { }
