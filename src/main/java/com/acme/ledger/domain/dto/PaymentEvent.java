package com.acme.ledger.domain.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;
import java.time.Instant;

@JsonIgnoreProperties(ignoreUnknown = true)
public record PaymentEvent(String eventId, String tenantId, BigDecimal amount, String currency, Instant settledAt) { }
