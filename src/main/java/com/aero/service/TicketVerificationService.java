package com.aero.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Read-only status of a boarding pass for the public verification page that
 * a phone camera opens from the QR code (/bp/{token}). Same rules as the gate
 * scanner (FlightBooking: BoardingService.verify, AERO:
 * BoardingVerificationService.verify) but nothing is changed – marking a
 * passenger as boarded stays an ADMIN action.
 *
 * Only what is printed on the pass itself is shown (name, PNR, flight, route,
 * date, seat, boarding state) – never e-mail, phone, fare or other bookings.
 */
@Service
public class TicketVerificationService {

    /** VALID: may board. Every other status is shown as INVALID with its reason. */
    public enum Status { VALID, ALREADY_USED, EXPIRED, CANCELLED, NOT_CHECKED_IN, UNKNOWN }

    public record Ticket(Status status, String message, String system, Map<String, Object> details) {
        public boolean valid() { return status == Status.VALID; }
        public String verdict() { return valid() ? "VALID" : "INVALID"; }
    }

    private static final Pattern FB_TOKEN = Pattern.compile("^FBP-[A-HJ-NP-Z2-9]{24}$");
    private static final Pattern AERO_TOKEN = Pattern.compile("^AERO-BP-[A-Z0-9]{1,12}-[A-Z0-9]{8}$");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd MMM yyyy");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");

    private final JdbcTemplate jdbc;

    public TicketVerificationService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public static boolean looksLikeToken(String token) {
        return token != null && (FB_TOKEN.matcher(token).matches() || AERO_TOKEN.matcher(token).matches());
    }

    public Ticket inspect(String token, LocalDateTime now) {
        String t = token == null ? "" : token.trim();
        if (FB_TOKEN.matcher(t).matches()) return flightBooking(t, now);
        if (AERO_TOKEN.matcher(t).matches()) return aero(t, now);
        return unknown();
    }

    private static Ticket unknown() {
        return new Ticket(Status.UNKNOWN, "This QR code does not belong to a boarding pass of this airline.", null, Map.of());
    }

    private Ticket flightBooking(String token, LocalDateTime now) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT p.passenger_name, p.seat_number, p.checkin_status, p.boarded_at,
                       b.pnr, b.booking_status, f.flight_number, f.source, f.destination,
                       f.source_code, f.destination_code, f.departure_time
                FROM passengers p JOIN bookings b ON p.booking_id = b.booking_id
                JOIN flights f ON f.flight_id = b.flight_id
                WHERE p.boarding_token = ?""", token);
        if (rows.isEmpty()) return unknown();
        Map<String, Object> r = rows.get(0);
        LocalDateTime departure = ts(r.get("DEPARTURE_TIME"));
        LocalDateTime boardedAt = ts(r.get("BOARDED_AT"));
        Map<String, Object> d = details((String) r.get("PASSENGER_NAME"), (String) r.get("PNR"), (String) r.get("FLIGHT_NUMBER"),
                place((String) r.get("SOURCE_CODE"), (String) r.get("SOURCE")),
                place((String) r.get("DESTINATION_CODE"), (String) r.get("DESTINATION")),
                departure, (String) r.get("SEAT_NUMBER"), boardedAt);
        return evaluate("FlightBooking", d, (String) r.get("BOOKING_STATUS"), "CONFIRMED",
                "CHECKED_IN".equals(r.get("CHECKIN_STATUS")), departure, boardedAt, now);
    }

    private Ticket aero(String token, LocalDateTime now) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT c.verified_at, b.pnr, b.status, f.flight_number, f.depart_at,
                       f.origin_code, ao.city AS origin_city, f.destination_code, ad.city AS destination_city,
                       (SELECT LISTAGG(bp.full_name, ', ') WITHIN GROUP (ORDER BY bp.id)
                          FROM booking_passengers bp WHERE bp.booking_id = b.id) AS passengers,
                       (SELECT LISTAGG(bp.seat_number, ', ') WITHIN GROUP (ORDER BY bp.id)
                          FROM booking_passengers bp WHERE bp.booking_id = b.id) AS seats
                FROM checkins c
                JOIN aero_bookings b ON c.booking_id = b.id
                JOIN aero_flights f ON b.flight_id = f.id
                LEFT JOIN airports ao ON ao.code = f.origin_code
                LEFT JOIN airports ad ON ad.code = f.destination_code
                WHERE c.qr_token = ?""", token);
        if (rows.isEmpty()) return unknown();
        Map<String, Object> r = rows.get(0);
        LocalDateTime departure = ts(r.get("DEPART_AT"));
        LocalDateTime boardedAt = ts(r.get("VERIFIED_AT"));
        Map<String, Object> d = details((String) r.get("PASSENGERS"), (String) r.get("PNR"), (String) r.get("FLIGHT_NUMBER"),
                place((String) r.get("ORIGIN_CODE"), (String) r.get("ORIGIN_CITY")),
                place((String) r.get("DESTINATION_CODE"), (String) r.get("DESTINATION_CITY")),
                departure, (String) r.get("SEATS"), boardedAt);
        return evaluate("AERO", d, (String) r.get("STATUS"), "CHECKED_IN", true, departure, boardedAt, now);
    }

    private static Ticket evaluate(String system, Map<String, Object> d, String bookingStatus, String boardableStatus,
                                   boolean checkedIn, LocalDateTime departure, LocalDateTime boardedAt, LocalDateTime now) {
        if ("CANCELLED".equals(bookingStatus) || "EXPIRED".equals(bookingStatus)) {
            return new Ticket(Status.CANCELLED, "Booking " + d.get("pnr") + " is " + bookingStatus.toLowerCase()
                    + ". This boarding pass is not valid.", system, d);
        }
        if (!boardableStatus.equals(bookingStatus) || !checkedIn) {
            return new Ticket(Status.NOT_CHECKED_IN, "The passenger has not checked in. This boarding pass is not valid.", system, d);
        }
        if (boardedAt != null) {
            return new Ticket(Status.ALREADY_USED, "Already used: boarding was confirmed at " + boardedAt.format(TIME)
                    + " on " + boardedAt.format(DATE) + ".", system, d);
        }
        if (departure != null && !now.isBefore(departure)) {
            return new Ticket(Status.EXPIRED, "Expired: the flight departed at " + departure.format(TIME)
                    + " on " + departure.format(DATE) + ".", system, d);
        }
        return new Ticket(Status.VALID, "Valid boarding pass – not yet boarded.", system, d);
    }

    private static Map<String, Object> details(String passenger, String pnr, String flight, String from, String to,
                                               LocalDateTime departure, String seat, LocalDateTime boardedAt) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("passenger", passenger);
        d.put("pnr", pnr);
        d.put("flight", flight);
        d.put("from", from);
        d.put("to", to);
        d.put("date", departure == null ? null : departure.format(DATE));
        d.put("departure", departure == null ? null : departure.format(TIME));
        d.put("seat", seat);
        d.put("boarding", boardedAt == null ? "Not yet boarded" : "Boarded at " + boardedAt.format(TIME));
        return d;
    }

    private static String place(String code, String city) {
        if (code == null) return city;
        return city == null ? code : code + " – " + city;
    }

    private static LocalDateTime ts(Object o) {
        return o instanceof Timestamp t ? t.toLocalDateTime() : null;
    }
}
