package com.aero.model;

import java.time.LocalDateTime;

public record TrackingRecord(
    Long flightId,
    String flightNumber,
    String airline,
    String aircraftReg,
    String aircraftModel,
    String originCode,
    double originLat,
    double originLng,
    String destinationCode,
    double destLat,
    double destLng,
    double latitude,
    double longitude,
    int altitudeFt,
    int groundSpeedKts,
    int headingDeg,
    int verticalSpeedFpm,
    String dataSource,
    String status,
    LocalDateTime recordedAt
) {}
