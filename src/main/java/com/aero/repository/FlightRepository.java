
package com.aero.repository;

import com.aero.model.Flight;
import com.aero.model.Meal;
import com.aero.model.SafetyAdvisory;
import com.aero.model.TrackingRecord;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

// Explicit bean name: FlightBooking.repository.FlightRepository lives in the same context.
@Repository("aeroFlightRepository")
public class FlightRepository {

    private final JdbcTemplate jdbc;

    public FlightRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static final String BASE_SELECT = """
        SELECT f.id, f.flight_number, f.airline, f.aircraft_id,
               a.model AS aircraft_model, a.registration AS aircraft_reg,
               f.origin_code, ao.city AS origin_city,
               f.destination_code, ad.city AS destination_city,
               f.depart_at, f.arrive_at, f.gate, f.fare, f.capacity,
               (SELECT COUNT(*) FROM aero_occupancy o WHERE o.flight_id = f.id) AS occupied_seats,
               f.status, f.cabin_baggage_kg, f.checked_baggage_kg,
               f.extra_baggage_rate_per_kg, f.baggage_allowance
        FROM aero_flights f
        JOIN aircraft a ON f.aircraft_id = a.id
        JOIN airports ao ON f.origin_code = ao.code
        JOIN airports ad ON f.destination_code = ad.code
        """;

    public List<Flight> findAll() {
        return jdbc.query(
            BASE_SELECT + " ORDER BY f.depart_at ASC",
            (rs, i) -> mapFlight(rs)
        );
    }

    // Existing search method - retained for compatibility.
    public List<Flight> search(String origin, String destination) {
        return search(origin, destination, null);
    }

    // New search method with departure-date filtering.
    public List<Flight> search(
            String origin,
            String destination,
            LocalDate departureDate) {

        String o = origin == null ? "" : origin.trim().toUpperCase();
        String d = destination == null ? "" : destination.trim().toUpperCase();

        StringBuilder sql = new StringBuilder(BASE_SELECT);
        List<Object> parameters = new ArrayList<>();

        List<String> conditions = new ArrayList<>();

        if (!o.isEmpty()) {
            conditions.add("UPPER(f.origin_code) LIKE ?");
            parameters.add("%" + o + "%");
        }

        if (!d.isEmpty()) {
            conditions.add("UPPER(f.destination_code) LIKE ?");
            parameters.add("%" + d + "%");
        }

        if (departureDate != null) {
            conditions.add("f.depart_at >= ?");
            conditions.add("f.depart_at < ?");

            parameters.add(Timestamp.valueOf(departureDate.atStartOfDay()));
            parameters.add(Timestamp.valueOf(departureDate.plusDays(1).atStartOfDay()));
        }

        if (!conditions.isEmpty()) {
            sql.append(" WHERE ");
            sql.append(String.join(" AND ", conditions));
        }

        sql.append(" ORDER BY f.depart_at ASC");

        return jdbc.query(
            sql.toString(),
            (rs, i) -> mapFlight(rs),
            parameters.toArray()
        );
    }

    public Optional<Flight> findById(Long id) {
        return jdbc.query(
            BASE_SELECT + " WHERE f.id = ?",
            (rs, i) -> mapFlight(rs),
            id
        ).stream().findFirst();
    }

    public List<String> findOccupiedSeats(Long flightId) {
        return jdbc.queryForList(
            "SELECT seat_number FROM aero_occupancy WHERE flight_id = ?",
            String.class,
            flightId
        );
    }

    public List<Meal> findAllMeals() {
        return jdbc.query(
            """
            SELECT id, name, category, description, price,
                   ingredients, available, image_url
            FROM meals
            WHERE available = TRUE
            """,
            (rs, i) -> new Meal(
                rs.getLong("id"),
                rs.getString("name"),
                rs.getString("category"),
                rs.getString("description"),
                rs.getBigDecimal("price"),
                rs.getString("ingredients"),
                rs.getBoolean("available"),
                rs.getString("image_url")
            )
        );
    }

    public List<SafetyAdvisory> findAllSafetyAdvisories() {
        return jdbc.query(
            """
            SELECT id, category, title, content, severity, source_label
            FROM safety_advisories
            ORDER BY id ASC
            """,
            (rs, i) -> new SafetyAdvisory(
                rs.getLong("id"),
                rs.getString("category"),
                rs.getString("title"),
                rs.getString("content"),
                rs.getString("severity"),
                rs.getString("source_label")
            )
        );
    }

    public Optional<TrackingRecord> findTrackingByFlightNumber(
            String flightNumber) {

        String sql = """
            SELECT f.id AS flight_id, f.flight_number, f.airline,
                   a.registration, a.model,
                   f.origin_code, ao.latitude AS olat,
                   ao.longitude AS olng,
                   f.destination_code, ad.latitude AS dlat,
                   ad.longitude AS dlng,
                   t.latitude, t.longitude, t.altitude_ft,
                   t.ground_speed_kts, t.heading_deg,
                   t.vertical_speed_fpm, t.data_source,
                   f.status, t.recorded_at
            FROM aero_flights f
            JOIN aircraft a ON f.aircraft_id = a.id
            JOIN airports ao ON f.origin_code = ao.code
            JOIN airports ad ON f.destination_code = ad.code
            JOIN flight_tracking_records t ON t.flight_id = f.id
            WHERE UPPER(f.flight_number) = UPPER(?)
            ORDER BY t.recorded_at DESC
            LIMIT 1
            """;

        return jdbc.query(
            sql,
            (rs, i) -> new TrackingRecord(
                rs.getLong("flight_id"),
                rs.getString("flight_number"),
                rs.getString("airline"),
                rs.getString("registration"),
                rs.getString("model"),
                rs.getString("origin_code"),
                rs.getDouble("olat"),
                rs.getDouble("olng"),
                rs.getString("destination_code"),
                rs.getDouble("dlat"),
                rs.getDouble("dlng"),
                rs.getDouble("latitude"),
                rs.getDouble("longitude"),
                rs.getInt("altitude_ft"),
                rs.getInt("ground_speed_kts"),
                rs.getInt("heading_deg"),
                rs.getInt("vertical_speed_fpm"),
                rs.getString("data_source"),
                rs.getString("status"),
                rs.getTimestamp("recorded_at").toLocalDateTime()
            ),
            flightNumber
        ).stream().findFirst();
    }

    private Flight mapFlight(java.sql.ResultSet rs)
            throws java.sql.SQLException {

        return new Flight(
            rs.getLong("id"),
            rs.getString("flight_number"),
            rs.getString("airline"),
            rs.getLong("aircraft_id"),
            rs.getString("aircraft_model"),
            rs.getString("aircraft_reg"),
            rs.getString("origin_code"),
            rs.getString("origin_city"),
            rs.getString("destination_code"),
            rs.getString("destination_city"),
            rs.getTimestamp("depart_at").toLocalDateTime(),
            rs.getTimestamp("arrive_at").toLocalDateTime(),
            rs.getString("gate"),
            rs.getBigDecimal("fare"),
            rs.getInt("capacity"),
            rs.getInt("occupied_seats"),
            rs.getString("status"),
            rs.getInt("cabin_baggage_kg"),
            rs.getInt("checked_baggage_kg"),
            rs.getBigDecimal("extra_baggage_rate_per_kg"),
            rs.getString("baggage_allowance")
        );
    }
}
