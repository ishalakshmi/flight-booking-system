package FlightBooking.repository;

import FlightBooking.model.Booking;
import FlightBooking.model.Passenger;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.SimpleJdbcInsert;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Repository
public class BookingRepository {

    private final JdbcTemplate jdbc;
    private final SimpleJdbcInsert insert;
    private final SimpleJdbcInsert passengerInsert;

    public BookingRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        this.insert = new SimpleJdbcInsert(jdbc)
                .withSchemaName("PUBLIC")
                .withTableName("bookings")
                .usingGeneratedKeyColumns("booking_id");
        this.passengerInsert = new SimpleJdbcInsert(jdbc)
                .withSchemaName("PUBLIC")
                .withTableName("passengers")
                .usingGeneratedKeyColumns("passenger_id");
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
        b.setTotalFare(rs.getBigDecimal("total_fare"));
        b.setUserAccount(rs.getString("user_account"));
        b.setHoldExpiresAt(toLocalDateTime(rs.getTimestamp("hold_expires_at")));
        b.setBaseFare(rs.getBigDecimal("base_fare"));
        b.setMealTotal(rs.getBigDecimal("meal_total"));
        b.setTaxTotal(rs.getBigDecimal("tax_total"));
        b.setFeeTotal(rs.getBigDecimal("fee_total"));
        b.setFareCategory(rs.getString("fare_category"));
        b.setDiscountPercent(rs.getBigDecimal("discount_percent"));
        b.setDiscountAmount(rs.getBigDecimal("discount_amount"));
        return b;
    };

    private final RowMapper<Passenger> passengerMapper = (rs, rowNum) -> {
        Passenger p = new Passenger();
        p.setPassengerId(rs.getLong("passenger_id"));
        p.setBookingId(rs.getLong("booking_id"));
        p.setFlightId(rs.getLong("flight_id"));
        p.setPassengerName(rs.getString("passenger_name"));
        p.setSeatNumber(rs.getString("seat_number"));
        p.setCheckinStatus(rs.getString("checkin_status"));
        p.setCheckinTime(toLocalDateTime(rs.getTimestamp("checkin_time")));
        p.setMealPreference(rs.getString("meal_preference"));
        p.setMealPrice(rs.getBigDecimal("meal_price"));
        p.setBoardingToken(rs.getString("boarding_token"));
        p.setBoardedAt(toLocalDateTime(rs.getTimestamp("boarded_at")));
        return p;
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
        params.put("total_fare", booking.getTotalFare());
        params.put("user_account", booking.getUserAccount());
        params.put("hold_expires_at", booking.getHoldExpiresAt() == null ? null : Timestamp.valueOf(booking.getHoldExpiresAt()));
        params.put("base_fare", booking.getBaseFare());
        params.put("meal_total", booking.getMealTotal());
        params.put("tax_total", booking.getTaxTotal());
        params.put("fee_total", booking.getFeeTotal());
        params.put("fare_category", booking.getFareCategory());
        params.put("discount_percent", booking.getDiscountPercent());
        params.put("discount_amount", booking.getDiscountAmount());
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

    // ── Multi-passenger bookings ─────────────────────────────────────────────

    /** Inserts one passenger row of a booking and returns its passenger_id. */
    public Long savePassenger(Long bookingId, Long flightId, Passenger p) {
        Map<String, Object> params = new HashMap<>();
        params.put("booking_id", bookingId);
        params.put("flight_id", flightId);
        params.put("passenger_name", p.getPassengerName());
        params.put("seat_number", p.getSeatNumber());
        params.put("checkin_status", "NOT_CHECKED_IN");
        params.put("meal_preference", p.getMealPreference() == null ? "NONE" : p.getMealPreference());
        params.put("meal_price", p.getMealPrice() == null ? java.math.BigDecimal.ZERO : p.getMealPrice());
        return passengerInsert.executeAndReturnKey(params).longValue();
    }

    public List<Passenger> findPassengersByBookingId(Long bookingId) {
        return jdbc.query("SELECT * FROM passengers WHERE booking_id = ? ORDER BY passenger_id",
                passengerMapper, bookingId);
    }

    /** All passengers grouped by booking_id (used when listing many bookings). */
    public Map<Long, List<Passenger>> findAllPassengersGroupedByBooking() {
        Map<Long, List<Passenger>> byBooking = new LinkedHashMap<>();
        jdbc.query("SELECT * FROM passengers ORDER BY booking_id, passenger_id", passengerMapper)
                .forEach(p -> byBooking.computeIfAbsent(p.getBookingId(), k -> new ArrayList<>()).add(p));
        return byBooking;
    }

    /** Passengers of CONFIRMED bookings on a flight, with the booking PNR. */
    public List<Map<String, Object>> findConfirmedPassengerRowsByFlightId(Long flightId) {
        return jdbc.queryForList(
                "SELECT p.passenger_id, p.passenger_name, p.seat_number, p.checkin_status, p.checkin_time, " +
                "       b.booking_id, b.pnr, " +
                "       (SELECT COUNT(*) FROM passengers p2 WHERE p2.booking_id = b.booking_id) AS passengers_in_booking " +
                "FROM passengers p JOIN bookings b ON p.booking_id = b.booking_id " +
                "WHERE b.flight_id = ? AND b.booking_status = 'CONFIRMED'",
                flightId);
    }

    /** Checks one passenger in if not already. Returns rows updated (0 or 1). */
    public int markPassengerCheckedIn(Long passengerId, LocalDateTime checkinTime) {
        return jdbc.update(
                "UPDATE passengers SET checkin_status = 'CHECKED_IN', checkin_time = ? " +
                "WHERE passenger_id = ? AND checkin_status = 'NOT_CHECKED_IN'",
                Timestamp.valueOf(checkinTime), passengerId);
    }

    /** Checks in every passenger of the booking who is not yet checked in. */
    public int markAllPassengersCheckedIn(Long bookingId, LocalDateTime checkinTime) {
        return jdbc.update(
                "UPDATE passengers SET checkin_status = 'CHECKED_IN', checkin_time = ? " +
                "WHERE booking_id = ? AND checkin_status = 'NOT_CHECKED_IN'",
                Timestamp.valueOf(checkinTime), bookingId);
    }

    public int countPassengersNotCheckedIn(Long bookingId) {
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM passengers WHERE booking_id = ? AND checkin_status = 'NOT_CHECKED_IN'",
                Integer.class, bookingId);
        return n == null ? 0 : n;
    }

    // ── online checkout / payment holds ──────────────────────────────────────

    /** PENDING_PAYMENT -> CONFIRMED. Returns rows updated (0 when not pending any more). */
    /**
     * PENDING_PAYMENT -> CONFIRMED and issue the PNR (a hold created before V4
     * keeps the PNR it already has). Returns rows updated (0 when not pending any more).
     */
    public int markConfirmedFromPending(Long bookingId, String newPnr) {
        return jdbc.update("UPDATE bookings SET booking_status = 'CONFIRMED', hold_expires_at = NULL, " +
                "pnr = COALESCE(pnr, ?) WHERE booking_id = ? AND booking_status = 'PENDING_PAYMENT'", newPnr, bookingId);
    }

    /** PENDING_PAYMENT -> EXPIRED. Returns rows updated (0 when not pending any more). */
    public int markExpiredFromPending(Long bookingId) {
        return jdbc.update("UPDATE bookings SET booking_status = 'EXPIRED' " +
                "WHERE booking_id = ? AND booking_status = 'PENDING_PAYMENT'", bookingId);
    }

    /** Extends a seat hold (never shortens it). */
    public int extendHold(Long bookingId, LocalDateTime until) {
        return jdbc.update("UPDATE bookings SET hold_expires_at = ? WHERE booking_id = ? " +
                "AND booking_status = 'PENDING_PAYMENT' AND (hold_expires_at IS NULL OR hold_expires_at < ?)",
                Timestamp.valueOf(until), bookingId, Timestamp.valueOf(until));
    }

    /** IDs of seat holds whose payment window has passed. */
    public List<Long> findExpiredHolds(LocalDateTime now) {
        return jdbc.queryForList("SELECT booking_id FROM bookings WHERE booking_status = 'PENDING_PAYMENT' " +
                "AND hold_expires_at IS NOT NULL AND hold_expires_at <= ?", Long.class, Timestamp.valueOf(now));
    }

    public List<Booking> findByUserAccount(String username) {
        return jdbc.query("SELECT * FROM bookings WHERE user_account = ? ORDER BY booking_time DESC, booking_id DESC",
                rowMapper, username);
    }

    public Optional<String> findOwnerByPnr(String pnr) {
        return jdbc.query("SELECT user_account FROM bookings WHERE pnr = ?",
                (rs, i) -> rs.getString(1), pnr == null ? "" : pnr.trim().toUpperCase()).stream().filter(java.util.Objects::nonNull).findFirst();
    }

    public Optional<String> findOwnerById(Long bookingId) {
        return jdbc.query("SELECT user_account FROM bookings WHERE booking_id = ?",
                (rs, i) -> rs.getString(1), bookingId).stream().filter(java.util.Objects::nonNull).findFirst();
    }

    /** Issues a boarding token once per passenger (kept if already issued). */
    public void issueBoardingToken(Long passengerId, String token) {
        jdbc.update("UPDATE passengers SET boarding_token = ? WHERE passenger_id = ? AND boarding_token IS NULL",
                token, passengerId);
    }

    private static LocalDateTime toLocalDateTime(Timestamp ts) {
        return ts == null ? null : ts.toLocalDateTime();
    }
}
