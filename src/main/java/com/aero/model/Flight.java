package com.aero.model;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public record Flight(
    Long id,
    String flightNumber,
    String airline,
    Long aircraftId,
    String aircraftModel,
    String aircraftReg,
    String originCode,
    String originCity,
    String destinationCode,
    String destinationCity,
    LocalDateTime departAt,
    LocalDateTime arriveAt,
    String gate,
    BigDecimal fare,
    int capacity,
    int occupiedSeats,
    String status,
    int cabinBaggageKg,
    int checkedBaggageKg,
    BigDecimal extraBaggageRatePerKg,
    String baggageAllowance
) {
    public int availableSeats() {
        return Math.max(0, capacity - occupiedSeats);
    }
}
