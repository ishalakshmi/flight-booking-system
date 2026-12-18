package com.aero.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Gate verification of AERO boarding-pass QR codes.
 *
 * The QR code holds the check-in token ("AERO-BP-{PNR}-{8 chars}") issued by
 * BookingService.checkIn. A scan is accepted only when the token belongs to a
 * check-in, the booking is still CHECKED_IN (not cancelled), the flight has
 * not departed and the pass has not been verified before. The first
 * successful scan is recorded (verified_at / verified_by); repeats are rejected.
 */
@Service
public class BoardingVerificationService {

    public enum Outcome { VERIFIED, INVALID, REJECTED, ALREADY_VERIFIED }

    public record Result(Outcome outcome, String message, Map<String, Object> details) {
        public boolean valid() { return outcome == Outcome.VERIFIED; }
    }

    private static final Pattern TOKEN = Pattern.compile("^AERO-BP-[A-Z0-9]{1,12}-[A-Z0-9]{8}$");

    private final JdbcTemplate jdbc;

    public BoardingVerificationService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public Result verify(String rawToken, String verifiedBy, LocalDateTime now) {
        String token = rawToken == null ? "" : rawToken.trim();
        if (token.isEmpty()) {
            return new Result(Outcome.INVALID, "No QR code data was provided.", Map.of());
        }
        if (!TOKEN.matcher(token).matches()) {
            return new Result(Outcome.INVALID, "This is not an AERO boarding-pass QR code.", Map.of());
        }
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT c.id AS checkin_id, c.verified_at, c.verified_by, c.boarding_time,
                       b.pnr, b.status, f.flight_number, f.origin_code, f.destination_code, f.depart_at, f.gate,
                       (SELECT LISTAGG(bp.full_name, ', ') WITHIN GROUP (ORDER BY bp.id)
                          FROM booking_passengers bp WHERE bp.booking_id = b.id) AS passengers,
                       (SELECT LISTAGG(bp.seat_number, ', ') WITHIN GROUP (ORDER BY bp.id)
                          FROM booking_passengers bp WHERE bp.booking_id = b.id) AS seats
                FROM checkins c
                JOIN aero_bookings b ON c.booking_id = b.id
                JOIN aero_flights f ON b.flight_id = f.id
                WHERE c.qr_token = ?
                """, token);
        if (rows.isEmpty()) {
            return new Result(Outcome.INVALID, "Unknown boarding pass: no check-in matches this QR code.", Map.of());
        }
        Map<String, Object> r = rows.get(0);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("pnr", r.get("PNR"));
        details.put("passengers", r.get("PASSENGERS"));
        details.put("seats", r.get("SEATS"));
        details.put("flight", r.get("FLIGHT_NUMBER"));
        details.put("route", r.get("ORIGIN_CODE") + " → " + r.get("DESTINATION_CODE"));
        details.put("gate", r.get("GATE"));
        details.put("departure", ts(r.get("DEPART_AT")));
        details.put("boardingTime", ts(r.get("BOARDING_TIME")));
        details.put("bookingStatus", r.get("STATUS"));

        if ("CANCELLED".equals(r.get("STATUS"))) {
            return new Result(Outcome.REJECTED, "Booking " + r.get("PNR") + " is cancelled. Boarding refused.", details);
        }
        if (!"CHECKED_IN".equals(r.get("STATUS"))) {
            return new Result(Outcome.REJECTED, "Booking " + r.get("PNR") + " is " + r.get("STATUS")
                    + ", not checked in. Boarding refused.", details);
        }
        LocalDateTime departAt = ts(r.get("DEPART_AT"));
        if (departAt != null && !now.isBefore(departAt)) {
            return new Result(Outcome.REJECTED, "Flight " + r.get("FLIGHT_NUMBER") + " departed at "
                    + departAt + ". This boarding pass is no longer valid.", details);
        }
        if (r.get("VERIFIED_AT") != null) {
            details.put("verifiedAt", ts(r.get("VERIFIED_AT")));
            details.put("verifiedBy", r.get("VERIFIED_BY"));
            return new Result(Outcome.ALREADY_VERIFIED, "This boarding pass was already verified at "
                    + ts(r.get("VERIFIED_AT")) + " by " + r.get("VERIFIED_BY") + ". Duplicate scan refused.", details);
        }
        int updated = jdbc.update(
                "UPDATE checkins SET verified_at = ?, verified_by = ? WHERE id = ? AND verified_at IS NULL",
                Timestamp.valueOf(now), verifiedBy, ((Number) r.get("CHECKIN_ID")).longValue());
        if (updated != 1) {
            return new Result(Outcome.ALREADY_VERIFIED,
                    "This boarding pass was verified by another scan a moment ago. Duplicate scan refused.", details);
        }
        details.put("verifiedAt", now);
        details.put("verifiedBy", verifiedBy);
        return new Result(Outcome.VERIFIED, "Boarding pass valid. Passenger(s) may board.", details);
    }

    /** Most recent successful verifications, newest first. */
    public List<Map<String, Object>> recentVerifications(int limit) {
        return jdbc.queryForList("""
                SELECT b.pnr, f.flight_number, c.verified_at, c.verified_by
                FROM checkins c JOIN aero_bookings b ON c.booking_id = b.id JOIN aero_flights f ON b.flight_id = f.id
                WHERE c.verified_at IS NOT NULL ORDER BY c.verified_at DESC LIMIT ?
                """, limit);
    }

    private static LocalDateTime ts(Object o) {
        return o instanceof Timestamp t ? t.toLocalDateTime() : null;
    }
}
