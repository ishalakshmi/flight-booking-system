package com.aero.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Home-page search across both flight catalogues stored in the same database:
 * AERO flights (aero_flights, airport codes) and FlightBooking flights
 * (flights, city text + airport codes from migration V5). Every result links
 * to the booking workflow of its own catalogue. Only real database rows are
 * returned; flights that have departed or have fewer free seats than the
 * number of travellers are left out.
 */
@Service
public class FlightSearchService {

    public record Airport(String code, String city, String name) {
        public String label() { return code + " – " + city; }
    }

    public record Result(String catalogue, Long id, String flightNumber, String airline,
                         String originCode, String originCity, String destinationCode, String destinationCity,
                         LocalDateTime departAt, LocalDateTime arriveAt, BigDecimal fare, int availableSeats,
                         String status, String aircraftModel, String gate, String baggageAllowance,
                         String bookUrl, String trackUrl) {}

    private final JdbcTemplate jdbc;

    public FlightSearchService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Every airport, for the FROM and TO lists (same data for both). */
    public List<Airport> airports() {
        return jdbc.query("SELECT code, city, name FROM airports ORDER BY city, code",
                (rs, i) -> new Airport(rs.getString(1), rs.getString(2), rs.getString(3)));
    }

    /**
     * IATA code for a code ("MAA"), a city ("Chennai") or a known spelling
     * ("Bangalore"); null when nothing matches.
     */
    public String resolveAirport(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String v = value.trim();
        // "MAA – Chennai" (the label shown in the list) is accepted too
        int dash = v.indexOf('–');
        if (dash > 0) v = v.substring(0, dash).trim();
        List<String> codes = jdbc.queryForList("""
                SELECT code FROM airports WHERE code = UPPER(?)
                UNION ALL SELECT airport_code FROM airport_city_aliases WHERE alias = LOWER(?)
                UNION ALL SELECT code FROM airports WHERE LOWER(city) = LOWER(?)""", String.class, v, v, v);
        return codes.isEmpty() ? null : codes.get(0);
    }

    /**
     * @param originCode      airport code or null (any)
     * @param destinationCode airport code or null (any)
     * @param date            departure date or null (any upcoming date)
     * @param travellers      seats needed (1-9)
     * @param fareCategory    category code carried to the booking page (validated there)
     */
    public List<Result> search(String originCode, String destinationCode, LocalDate date, int travellers,
                               String fareCategory, LocalDateTime now) {
        List<Result> results = new ArrayList<>();
        String fareParam = fareCategory == null || fareCategory.isBlank() ? ""
                : "fare=" + URLEncoder.encode(fareCategory.trim().toUpperCase(), StandardCharsets.UTF_8);

        // ── AERO flights ─────────────────────────────────────────
        StringBuilder sql = new StringBuilder("""
                SELECT f.id, f.flight_number, f.airline, f.origin_code, ao.city AS origin_city,
                       f.destination_code, ad.city AS destination_city, f.depart_at, f.arrive_at, f.fare,
                       f.capacity - (SELECT COUNT(*) FROM aero_occupancy o WHERE o.flight_id = f.id) AS free_seats,
                       f.status, a.model AS aircraft_model, f.gate, f.baggage_allowance
                FROM aero_flights f
                JOIN aircraft a ON f.aircraft_id = a.id
                JOIN airports ao ON f.origin_code = ao.code
                JOIN airports ad ON f.destination_code = ad.code
                WHERE f.depart_at > ? AND UPPER(f.status) <> 'CANCELLED'""");
        List<Object> params = new ArrayList<>(List.of(Timestamp.valueOf(now)));
        addFilters(sql, params, "f.origin_code", "f.destination_code", "f.depart_at", originCode, destinationCode, date);
        jdbc.query(sql.toString(), rs -> {
            int free = Math.max(0, rs.getInt("free_seats"));
            if (free < travellers) return;
            long id = rs.getLong("id");
            results.add(new Result("AERO", id, rs.getString("flight_number"), rs.getString("airline"),
                    rs.getString("origin_code"), rs.getString("origin_city"),
                    rs.getString("destination_code"), rs.getString("destination_city"),
                    rs.getTimestamp("depart_at").toLocalDateTime(), rs.getTimestamp("arrive_at").toLocalDateTime(),
                    rs.getBigDecimal("fare"), free, rs.getString("status"), rs.getString("aircraft_model"),
                    rs.getString("gate"), rs.getString("baggage_allowance"),
                    "/flights/" + id + "/book" + (fareParam.isEmpty() ? "" : "?" + fareParam),
                    "/track/" + rs.getString("flight_number")));
        }, params.toArray());

        // ── FlightBooking flights (only those mapped to airports) ─
        sql = new StringBuilder("""
                SELECT f.flight_id, f.flight_number, f.source_code, ao.city AS origin_city,
                       f.destination_code, ad.city AS destination_city, f.departure_time, f.arrival_time,
                       f.price, f.available_seats
                FROM flights f
                JOIN airports ao ON f.source_code = ao.code
                JOIN airports ad ON f.destination_code = ad.code
                WHERE f.departure_time > ?""");
        params = new ArrayList<>(List.of(Timestamp.valueOf(now)));
        addFilters(sql, params, "f.source_code", "f.destination_code", "f.departure_time", originCode, destinationCode, date);
        jdbc.query(sql.toString(), rs -> {
            int free = rs.getInt("available_seats");
            if (free < travellers) return;
            long id = rs.getLong("flight_id");
            results.add(new Result("FLIGHTBOOKING", id, rs.getString("flight_number"), "FlightBooking",
                    rs.getString("source_code"), rs.getString("origin_city"),
                    rs.getString("destination_code"), rs.getString("destination_city"),
                    rs.getTimestamp("departure_time").toLocalDateTime(), rs.getTimestamp("arrival_time").toLocalDateTime(),
                    rs.getBigDecimal("price"), free, "SCHEDULED", null, null, null,
                    "/flightbooking/flight.html?id=" + id + (fareParam.isEmpty() ? "" : "&" + fareParam),
                    null));
        }, params.toArray());

        results.sort(Comparator.comparing(Result::departAt));
        return results;
    }

    private static void addFilters(StringBuilder sql, List<Object> params, String originCol, String destCol,
                                   String timeCol, String originCode, String destinationCode, LocalDate date) {
        if (originCode != null) {
            sql.append(" AND ").append(originCol).append(" = ?");
            params.add(originCode);
        }
        if (destinationCode != null) {
            sql.append(" AND ").append(destCol).append(" = ?");
            params.add(destinationCode);
        }
        if (date != null) {
            sql.append(" AND ").append(timeCol).append(" >= ? AND ").append(timeCol).append(" < ?");
            params.add(Timestamp.valueOf(date.atStartOfDay()));
            params.add(Timestamp.valueOf(date.plusDays(1).atStartOfDay()));
        }
    }
}
