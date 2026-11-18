package com.acme.ledger.domain.dto;

import java.time.LocalDate;
import java.util.List;

public record PostCommand(LocalDate entryDate, String description, String idempotencyKey, List<LineSpec> lines) { }
