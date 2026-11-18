package com.acme.ledger.domain.dto;

import com.acme.ledger.enums.Direction;

import java.math.BigDecimal;

/** Input for one journal line, before it becomes a persistent JournalLine. */
public record LineSpec(String accountCode, BigDecimal amount, Direction direction) { }
