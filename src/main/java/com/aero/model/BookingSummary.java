package com.aero.model;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public record BookingSummary(
    Long id,
    String pnr,
    Long flightId,
    String flightNumber,
    String originCode,
    String destinationCode,
    LocalDateTime departAt,
    String gate,
    String passengerNames,
    String seatNumbers,
    String travelClass,
    BigDecimal totalAmount,
    String status,
    String qrToken,
    String bagTags,
    String baggageSummary,
    String fareCategory,        // V5; null for bookings made before special fares
    BigDecimal discountAmount
) {}
