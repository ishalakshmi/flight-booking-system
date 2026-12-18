package FlightBooking.repository;

import FlightBooking.model.Flight;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public class FlightRepository {

    private final JdbcTemplate jdbc;

    public FlightRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private final RowMapper<Flight> rowMapper = (rs, rowNum) -> {
        Flight f = new Flight();
        f.setFlightId(rs.getLong("flight_id"));
        f.setFlightNumber(rs.getString("flight_number"));
        f.setSource(rs.getString("source"));
        f.setDestination(rs.getString("destination"));
        f.setDepartureTime(rs.getTimestamp("departure_time").toLocalDateTime());
        f.setArrivalTime(rs.getTimestamp("arrival_time").toLocalDateTime());
        f.setTotalSeats(rs.getInt("total_seats"));
        f.setAvailableSeats(rs.getInt("available_seats"));
        f.setPrice(rs.getBigDecimal("price"));
        f.setSeatLayout(rs.getString("seat_layout"));
        f.setSourceCode(rs.getString("source_code"));
        f.setDestinationCode(rs.getString("destination_code"));
        return f;
    };

    public List<Flight> findAll() {
        return jdbc.query("SELECT * FROM flights ORDER BY flight_id", rowMapper);
    }

    public Optional<Flight> findById(Long flightId) {
        try {
            Flight f = jdbc.queryForObject(
                    "SELECT * FROM flights WHERE flight_id = ?", rowMapper, flightId);
            return Optional.ofNullable(f);
        } catch (EmptyResultDataAccessException e) {
            return Optional.empty();
        }
    }

    /**
     * Search by source, destination and departure date (date portion only).
     * Any parameter that is null or blank is ignored. Source and destination
     * accept a city name ("Delhi", "New Delhi") or an IATA code ("DEL"): a
     * value that resolves to an airport matches the flight's airport code,
     * and the stored city text always matches as before.
     */
    public List<Flight> search(String source, String destination, String departureDate) {
        StringBuilder sql = new StringBuilder("SELECT * FROM flights WHERE 1=1");
        List<Object> params = new java.util.ArrayList<>();

        if (source != null && !source.isBlank()) {
            appendPlace(sql, params, "source", source.trim());
        }
        if (destination != null && !destination.isBlank()) {
            appendPlace(sql, params, "destination", destination.trim());
        }
        if (departureDate != null && !departureDate.isBlank()) {
            sql.append(" AND CAST(departure_time AS DATE) = CAST(? AS DATE)");
            params.add(departureDate.trim());
        }
        sql.append(" ORDER BY departure_time");
        return jdbc.query(sql.toString(), rowMapper, params.toArray());
    }

    private void appendPlace(StringBuilder sql, List<Object> params, String column, String value) {
        String code = resolveAirportCode(value);
        if (code == null) {
            sql.append(" AND LOWER(").append(column).append(") = LOWER(?)");
            params.add(value);
        } else {
            sql.append(" AND (").append(column).append("_code = ? OR LOWER(").append(column).append(") = LOWER(?))");
            params.add(code);
            params.add(value);
        }
    }

    /**
     * IATA code for an airport code, a known city alias or an airport's city;
     * null when the value matches no airport.
     */
    public String resolveAirportCode(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String v = value.trim();
        List<String> codes = jdbc.queryForList("""
                SELECT code FROM airports WHERE code = UPPER(?)
                UNION ALL SELECT airport_code FROM airport_city_aliases WHERE alias = LOWER(?)
                UNION ALL SELECT code FROM airports WHERE LOWER(city) = LOWER(?)""", String.class, v, v, v);
        return codes.isEmpty() ? null : codes.get(0);
    }

    public int updateAvailableSeats(Long flightId, int delta) {
        return jdbc.update(
                "UPDATE flights SET available_seats = available_seats + ? WHERE flight_id = ?",
                delta, flightId);
    }

    // ── Phase 4 ───────────────────────────────────────────────────────────────

    /**
     * Reads the flight and takes a row lock on it until the surrounding
     * transaction ends. Booking and cancellation both lock the flight first,
     * so concurrent requests for the same flight are serialised.
     */
    public Optional<Flight> findByIdForUpdate(Long flightId) {
        List<Flight> rows = jdbc.query(
                "SELECT * FROM flights WHERE flight_id = ? FOR UPDATE", rowMapper, flightId);
        return rows.stream().findFirst();
    }

    /** Takes one seat only if one is left. Returns rows updated (0 or 1). */
    public int decrementAvailableSeatIfAny(Long flightId) {
        return jdbc.update(
                "UPDATE flights SET available_seats = available_seats - 1 " +
                "WHERE flight_id = ? AND available_seats > 0",
                flightId);
    }

    /** Takes {@code seats} seats only if that many are left. Returns rows updated (0 or 1). */
    public int decrementAvailableSeats(Long flightId, int seats) {
        return jdbc.update(
                "UPDATE flights SET available_seats = available_seats - ? " +
                "WHERE flight_id = ? AND available_seats >= ?",
                seats, flightId, seats);
    }

    /** Gives {@code seats} seats back, never exceeding total_seats. Returns rows updated (0 or 1). */
    public int incrementAvailableSeats(Long flightId, int seats) {
        return jdbc.update(
                "UPDATE flights SET available_seats = available_seats + ? " +
                "WHERE flight_id = ? AND available_seats + ? <= total_seats",
                seats, flightId, seats);
    }

    /** Gives one seat back, never exceeding total_seats. Returns rows updated (0 or 1). */
    public int incrementAvailableSeatIfBelowTotal(Long flightId) {
        return jdbc.update(
                "UPDATE flights SET available_seats = available_seats + 1 " +
                "WHERE flight_id = ? AND available_seats < total_seats",
                flightId);
    }
}
