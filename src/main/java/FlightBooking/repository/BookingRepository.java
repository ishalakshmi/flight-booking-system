package FlightBooking.repository;

import FlightBooking.model.Booking;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.SimpleJdbcInsert;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Repository
public class BookingRepository {

    private final JdbcTemplate jdbc;
    private final SimpleJdbcInsert insert;

    public BookingRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        this.insert = new SimpleJdbcInsert(jdbc)
                .withSchemaName("PUBLIC")
                .withTableName("bookings")
                .usingGeneratedKeyColumns("booking_id");
    }

    private final RowMapper<Booking> rowMapper = (rs, rowNum) -> {
        Booking b = new Booking();
        b.setBookingId(rs.getLong("booking_id"));
        b.setPassengerName(rs.getString("passenger_name"));
        b.setEmail(rs.getString("email"));
        b.setPhone(rs.getString("phone"));
        b.setFlightId(rs.getLong("flight_id"));
        b.setSeatNumber(rs.getString("seat_number"));
        b.setBookingStatus(rs.getString("booking_status"));
        b.setBookingTime(rs.getTimestamp("booking_time").toLocalDateTime());
        b.setCheckinStatus(rs.getString("checkin_status"));
        b.setPnr(rs.getString("pnr"));
        b.setCancelledAt(toLocalDateTime(rs.getTimestamp("cancelled_at")));
        b.setCheckinTime(toLocalDateTime(rs.getTimestamp("checkin_time")));
        return b;
    };

    public List<Booking> findAll() {
        return jdbc.query("SELECT * FROM bookings ORDER BY booking_id", rowMapper);
    }

    public Optional<Booking> findById(Long bookingId) {
        try {
            Booking b = jdbc.queryForObject(
                    "SELECT * FROM bookings WHERE booking_id = ?", rowMapper, bookingId);
            return Optional.ofNullable(b);
        } catch (EmptyResultDataAccessException e) {
            return Optional.empty();
        }
    }

    /**
     * Inserts a new booking and returns the generated booking_id.
     */
    public Long save(Booking booking) {
        Map<String, Object> params = new HashMap<>();
        params.put("passenger_name", booking.getPassengerName());
        params.put("email", booking.getEmail());
        params.put("phone", booking.getPhone());
        params.put("flight_id", booking.getFlightId());
        params.put("seat_number", booking.getSeatNumber());
        params.put("booking_status", booking.getBookingStatus() != null
                ? booking.getBookingStatus() : "CONFIRMED");
        params.put("booking_time", booking.getBookingTime() != null
                ? booking.getBookingTime() : LocalDateTime.now());
        params.put("checkin_status", booking.getCheckinStatus() != null
                ? booking.getCheckinStatus() : "NOT_CHECKED_IN");
        params.put("pnr", booking.getPnr());
        Number key = insert.executeAndReturnKey(params);
        return key.longValue();
    }

    public int updateCheckinStatus(Long bookingId, String status) {
        return jdbc.update(
                "UPDATE bookings SET checkin_status = ? WHERE booking_id = ?",
                status, bookingId);
    }

    // ── Phase 4 ───────────────────────────────────────────────────────────────

    public Optional<Booking> findByPnr(String pnr) {
        List<Booking> rows = jdbc.query(
                "SELECT * FROM bookings WHERE pnr = ?", rowMapper, pnr);
        return rows.stream().findFirst();
    }

    public boolean existsByPnr(String pnr) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM bookings WHERE pnr = ?", Integer.class, pnr);
        return count != null && count > 0;
    }

    /** Confirmed bookings on a flight (cancelled ones excluded). */
    public List<Booking> findConfirmedByFlightId(Long flightId) {
        return jdbc.query(
                "SELECT * FROM bookings WHERE flight_id = ? AND booking_status = 'CONFIRMED'",
                rowMapper, flightId);
    }

    /**
     * Moves a booking from CONFIRMED to CANCELLED. The status condition makes
     * this idempotent under concurrency: only one caller gets 1 row back.
     */
    public int markCancelled(Long bookingId, LocalDateTime cancelledAt) {
        return jdbc.update(
                "UPDATE bookings SET booking_status = 'CANCELLED', cancelled_at = ? " +
                "WHERE booking_id = ? AND booking_status = 'CONFIRMED'",
                Timestamp.valueOf(cancelledAt), bookingId);
    }

    /**
     * Checks a passenger in only if the booking is still CONFIRMED and not yet
     * checked in. Returns the number of rows updated (0 or 1).
     */
    public int markCheckedIn(Long bookingId, LocalDateTime checkinTime) {
        return jdbc.update(
                "UPDATE bookings SET checkin_status = 'CHECKED_IN', checkin_time = ? " +
                "WHERE booking_id = ? AND booking_status = 'CONFIRMED' " +
                "AND checkin_status = 'NOT_CHECKED_IN'",
                Timestamp.valueOf(checkinTime), bookingId);
    }

    private static LocalDateTime toLocalDateTime(Timestamp ts) {
        return ts == null ? null : ts.toLocalDateTime();
    }
}
