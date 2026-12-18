package FlightBooking.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Read-only aggregate queries for the admin dashboard. No email or phone
 * columns are selected so they never reach the admin responses.
 */
@Repository
public class AdminRepository {

    private final JdbcTemplate jdbc;

    public AdminRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Map<String, Object> summaryCounts() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("totalFlights", count("SELECT COUNT(*) FROM flights"));
        m.put("totalBookings", count("SELECT COUNT(*) FROM bookings"));
        m.put("confirmedBookings", count("SELECT COUNT(*) FROM bookings WHERE booking_status = 'CONFIRMED'"));
        m.put("cancelledBookings", count("SELECT COUNT(*) FROM bookings WHERE booking_status = 'CANCELLED'"));
        // Passenger-level figures: a multi-seat booking counts once per traveller.
        m.put("confirmedPassengers", count(
                "SELECT COUNT(*) FROM passengers p JOIN bookings b ON p.booking_id = b.booking_id " +
                "WHERE b.booking_status = 'CONFIRMED'"));
        m.put("checkedInPassengers", count(
                "SELECT COUNT(*) FROM passengers p JOIN bookings b ON p.booking_id = b.booking_id " +
                "WHERE b.booking_status = 'CONFIRMED' AND p.checkin_status = 'CHECKED_IN'"));
        m.put("pendingCheckins", count(
                "SELECT COUNT(*) FROM passengers p JOIN bookings b ON p.booking_id = b.booking_id " +
                "WHERE b.booking_status = 'CONFIRMED' AND p.checkin_status = 'NOT_CHECKED_IN'"));
        m.put("totalSeats", count("SELECT COALESCE(SUM(total_seats), 0) FROM flights"));
        m.put("totalAvailableSeats", count("SELECT COALESCE(SUM(available_seats), 0) FROM flights"));
        m.put("totalOccupiedSeats", count("SELECT COUNT(*) FROM occupancy"));
        return m;
    }

    /** Per-flight passenger statistics. */
    public List<Map<String, Object>> flightStatistics() {
        String sql = """
                SELECT f.flight_id, f.flight_number, f.source, f.destination,
                       f.departure_time, f.total_seats, f.available_seats,
                       (SELECT COUNT(*) FROM occupancy o WHERE o.flight_id = f.flight_id) AS occupied_seats,
                       (SELECT COUNT(*) FROM passengers p JOIN bookings b ON p.booking_id = b.booking_id
                            WHERE b.flight_id = f.flight_id
                            AND b.booking_status = 'CONFIRMED') AS confirmed_passengers,
                       (SELECT COUNT(*) FROM passengers p JOIN bookings b ON p.booking_id = b.booking_id
                            WHERE b.flight_id = f.flight_id
                            AND b.booking_status = 'CONFIRMED' AND p.checkin_status = 'CHECKED_IN') AS checked_in,
                       (SELECT COUNT(*) FROM bookings b WHERE b.flight_id = f.flight_id
                            AND b.booking_status = 'CANCELLED') AS cancelled_bookings
                FROM flights f
                ORDER BY f.departure_time, f.flight_id
                """;
        return jdbc.query(sql, (rs, i) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            int confirmed = rs.getInt("confirmed_passengers");
            int checkedIn = rs.getInt("checked_in");
            m.put("flightId", rs.getLong("flight_id"));
            m.put("flightNumber", rs.getString("flight_number"));
            m.put("source", rs.getString("source"));
            m.put("destination", rs.getString("destination"));
            m.put("departureTime", rs.getTimestamp("departure_time").toLocalDateTime());
            m.put("totalSeats", rs.getInt("total_seats"));
            m.put("availableSeats", rs.getInt("available_seats"));
            m.put("occupiedSeats", rs.getInt("occupied_seats"));
            m.put("confirmedPassengers", confirmed);
            m.put("checkedInPassengers", checkedIn);
            m.put("pendingCheckins", confirmed - checkedIn);
            m.put("cancelledBookings", rs.getInt("cancelled_bookings"));
            return m;
        });
    }

    /**
     * Bookings newest first, without contact details.
     *
     * @param status CONFIRMED / CANCELLED, or null for all
     * @param limit  maximum rows
     */
    public List<Map<String, Object>> bookings(String status, int limit) {
        StringBuilder sql = new StringBuilder("""
                SELECT b.booking_id, b.pnr, b.passenger_name, b.seat_number, b.booking_status,
                       b.checkin_status, b.booking_time, b.cancelled_at, b.checkin_time, b.total_fare,
                       f.flight_id, f.flight_number, f.source, f.destination, f.departure_time,
                       (SELECT COUNT(*) FROM passengers p WHERE p.booking_id = b.booking_id) AS passenger_count,
                       (SELECT LISTAGG(p.seat_number, ', ') WITHIN GROUP (ORDER BY p.passenger_id)
                          FROM passengers p WHERE p.booking_id = b.booking_id) AS seat_numbers
                FROM bookings b JOIN flights f ON b.flight_id = f.flight_id
                """);
        List<Object> params = new ArrayList<>();
        if (status != null) {
            sql.append(" WHERE b.booking_status = ?");
            params.add(status);
        }
        sql.append(" ORDER BY b.booking_time DESC, b.booking_id DESC LIMIT ?");
        params.add(limit);
        return jdbc.query(sql.toString(), (rs, i) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("bookingId", rs.getLong("booking_id"));
            m.put("pnr", rs.getString("pnr"));
            m.put("passengerName", rs.getString("passenger_name"));
            m.put("flightId", rs.getLong("flight_id"));
            m.put("flightNumber", rs.getString("flight_number"));
            m.put("route", rs.getString("source") + " -> " + rs.getString("destination"));
            m.put("departureTime", rs.getTimestamp("departure_time").toLocalDateTime());
            m.put("seatNumber", rs.getString("seat_number"));
            m.put("passengerCount", rs.getInt("passenger_count"));
            m.put("seatNumbers", rs.getString("seat_numbers"));
            m.put("totalFare", rs.getBigDecimal("total_fare"));
            m.put("bookingStatus", rs.getString("booking_status"));
            m.put("checkinStatus", rs.getString("checkin_status"));
            m.put("bookingTime", rs.getTimestamp("booking_time").toLocalDateTime());
            var cancelled = rs.getTimestamp("cancelled_at");
            m.put("cancelledAt", cancelled == null ? null : cancelled.toLocalDateTime());
            var checkin = rs.getTimestamp("checkin_time");
            m.put("checkinTime", checkin == null ? null : checkin.toLocalDateTime());
            return m;
        }, params.toArray());
    }

    private long count(String sql) {
        Long n = jdbc.queryForObject(sql, Long.class);
        return n == null ? 0 : n;
    }
}
