package com.aero.model;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public record BaggageRecord(
    Long id,
    Long bookingId,
    String pnr,
    String passengerName,
    String flightNumber,
    String bagTag,
    BigDecimal cabinWeightKg,
    BigDecimal checkedWeightKg,
    int extraWeightKg,
    BigDecimal extraFee,
    String status,
    LocalDateTime updatedAt
) {}
