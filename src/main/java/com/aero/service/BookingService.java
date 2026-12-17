package com.aero.service;

import com.aero.model.BaggageRecord;
import com.aero.model.BookingSummary;
import com.aero.model.Flight;
import com.aero.repository.FlightRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class BookingService {

    private final JdbcTemplate jdbc;
    private final FlightRepository flightRepo;

    public BookingService(JdbcTemplate jdbc, FlightRepository flightRepo) {
        this.jdbc = jdbc;
        this.flightRepo = flightRepo;
    }

    @Transactional
    public String createBooking(Long flightId, String username, String email, String passengerName,
                                int age, String seatNumber, Long mealId, String allergyInfo,
                                String specialInstructions, String travelClass) {
        return createBooking(flightId, username, email, passengerName, age, seatNumber,
                mealId, allergyInfo, specialInstructions, travelClass, 0);
    }

    @Transactional
    public String createBooking(Long flightId, String username, String email, String passengerName,
                                int age, String seatNumber, Long mealId, String allergyInfo,
                                String specialInstructions, String travelClass, int extraBaggageKg) {
        Flight flight = flightRepo.findById(flightId)
                .orElseThrow(() -> new IllegalArgumentException("Flight not found."));

        if (!flight.departAt().isAfter(LocalDateTime.now())) {
            throw new IllegalStateException("Booking is closed: flight has already departed.");
        }
        if (extraBaggageKg < 0 || extraBaggageKg > 50) {
            throw new IllegalArgumentException("Extra baggage must be between 0 kg and 50 kg.");
        }

        Integer seatTaken = jdbc.queryForObject(
                "SELECT COUNT(*) FROM occupancy WHERE flight_id = ? AND seat_number = ?",
                Integer.class, flightId, seatNumber);
        if (seatTaken != null && seatTaken > 0) {
            throw new IllegalStateException("Seat " + seatNumber + " is already occupied on this flight.");
        }

        BigDecimal mealPrice = BigDecimal.ZERO;
        if (mealId != null) {
            BigDecimal found = jdbc.queryForObject("SELECT price FROM meals WHERE id = ?", BigDecimal.class, mealId);
            if (found != null) mealPrice = found;
        }
        BigDecimal extraBaggageFee = flight.extraBaggageRatePerKg().multiply(BigDecimal.valueOf(extraBaggageKg));
        BigDecimal total = flight.fare().add(mealPrice).add(extraBaggageFee);
        String pnr = "AERO" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();

        Long userId = null;
        if (username != null) {
            userId = jdbc.query("SELECT id FROM users WHERE username = ?",
                    rs -> rs.next() ? rs.getLong(1) : null, username);
        }

        KeyHolder kh = new GeneratedKeyHolder();
        Long finalUserId = userId;
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                "INSERT INTO bookings (pnr, flight_id, user_id, contact_email, total_amount, travel_class, status) VALUES (?,?,?,?,?,?,?)",
                Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, pnr);
            ps.setLong(2, flightId);
            if (finalUserId != null) ps.setLong(3, finalUserId); else ps.setNull(3, java.sql.Types.BIGINT);
            ps.setString(4, email);
            ps.setBigDecimal(5, total);
            ps.setString(6, travelClass != null ? travelClass : "ECONOMY");
            ps.setString(7, "CONFIRMED");
            return ps;
        }, kh);
        Long bookingId = kh.getKeyList().stream()
            .map(keys -> keys.get("ID"))
            .filter(java.util.Objects::nonNull)
            .map(Number.class::cast)
            .findFirst()
            .orElseThrow(() -> new IllegalStateException("Failed to retrieve generated booking ID"))
            .longValue();

        KeyHolder pkh = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                "INSERT INTO booking_passengers (booking_id, full_name, age, seat_number, extra_baggage_kg, checked_in) VALUES (?,?,?,?,?,FALSE)",
                Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, bookingId);
            ps.setString(2, passengerName);
            ps.setInt(3, age);
            ps.setString(4, seatNumber);
            ps.setInt(5, extraBaggageKg);
            return ps;
        }, pkh);
        Long passengerId = pkh.getKeyList().stream()
            .map(keys -> keys.get("ID"))
            .filter(java.util.Objects::nonNull)
            .map(Number.class::cast)
            .findFirst()
            .orElseThrow(() -> new IllegalStateException("Failed to retrieve generated passenger ID"))
            .longValue();

        jdbc.update("INSERT INTO occupancy (flight_id, seat_number, segment, booking_id) VALUES (?, ?, 'MAIN', ?)",
                flightId, seatNumber, bookingId);

        if (mealId != null) {
            jdbc.update("INSERT INTO passenger_meal_preferences (booking_passenger_id, meal_id, quantity, allergy_info, special_instructions) VALUES (?, ?, 1, ?, ?)",
                    passengerId, mealId, allergyInfo, specialInstructions);
        }

        String bagTag = "BG-" + pnr + "-01";
        jdbc.update(
            "INSERT INTO baggage_records (booking_id, booking_passenger_id, bag_tag, cabin_weight_kg, checked_weight_kg, extra_weight_kg, extra_fee, status) " +
            "VALUES (?, ?, ?, ?, ?, ?, ?, 'ALLOWANCE_RESERVED')",
            bookingId, passengerId, bagTag,
            BigDecimal.valueOf(flight.cabinBaggageKg()),
            BigDecimal.valueOf(flight.checkedBaggageKg() + extraBaggageKg),
            extraBaggageKg, extraBaggageFee);

        jdbc.update("INSERT INTO notifications (user_id, title, message, type) VALUES (?, ?, ?, 'SUCCESS')",
                userId, "Booking Confirmed: " + pnr,
                "Confirmed for " + flight.flightNumber() + " (Seat " + seatNumber + ", Bag Tag " + bagTag + ").");
        return pnr;
    }

    @Transactional
    public String checkIn(String pnr, LocalDateTime now) {
        var row = jdbc.queryForMap(
            "SELECT b.id, b.status, f.depart_at FROM bookings b JOIN flights f ON b.flight_id = f.id WHERE b.pnr = ?", pnr);
        Long bookingId = ((Number) row.get("ID")).longValue();
        String status = (String) row.get("STATUS");
        LocalDateTime departAt = ((java.sql.Timestamp) row.get("DEPART_AT")).toLocalDateTime();

        if (!"CONFIRMED".equals(status)) {
            throw new IllegalStateException("Only a CONFIRMED booking can check in. Current status: " + status);
        }
        long minutesUntilDeparture = Duration.between(now, departAt).toMinutes();
        if (minutesUntilDeparture > 48 * 60) {
            throw new IllegalStateException("Check-in opens 48 hours before departure.");
        }
        if (minutesUntilDeparture < 60) {
            throw new IllegalStateException("Check-in is closed (closes 1 hour before departure).");
        }

        String qrToken = "AERO-BP-" + pnr + "-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        jdbc.update("INSERT INTO checkins (booking_id, checked_in_at, boarding_time, qr_token) VALUES (?, ?, ?, ?)",
                bookingId, now, departAt.minusMinutes(45), qrToken);
        jdbc.update("UPDATE bookings SET status = 'CHECKED_IN' WHERE id = ?", bookingId);
        jdbc.update("UPDATE booking_passengers SET checked_in = TRUE WHERE booking_id = ?", bookingId);
        jdbc.update("UPDATE baggage_records SET status = 'CHECKED_IN', updated_at = CURRENT_TIMESTAMP WHERE booking_id = ?", bookingId);
        return qrToken;
    }

    @Transactional
    public void cancelBooking(String pnr, String reason) {
        var row = jdbc.queryForMap(
            "SELECT b.id, f.depart_at FROM bookings b JOIN flights f ON b.flight_id = f.id WHERE b.pnr = ?", pnr);
        Long bookingId = ((Number) row.get("ID")).longValue();
        LocalDateTime departAt = ((java.sql.Timestamp) row.get("DEPART_AT")).toLocalDateTime();
        if (!departAt.isAfter(LocalDateTime.now())) {
            throw new IllegalStateException("Cancellation closes after departure.");
        }
        jdbc.update("DELETE FROM occupancy WHERE booking_id = ?", bookingId);
        jdbc.update("UPDATE bookings SET status = 'CANCELLED' WHERE id = ?", bookingId);
        jdbc.update("UPDATE baggage_records SET status = 'CANCELLED', updated_at = CURRENT_TIMESTAMP WHERE booking_id = ?", bookingId);
        jdbc.update("INSERT INTO cancellations (booking_id, reason) VALUES (?, ?)", bookingId, reason);
    }

    public List<BaggageRecord> findAllBaggageRecords() {
        String sql = """
            SELECT br.id, br.booking_id, b.pnr, bp.full_name, f.flight_number,
                   br.bag_tag, br.cabin_weight_kg, br.checked_weight_kg,
                   br.extra_weight_kg, br.extra_fee, br.status, br.updated_at
            FROM baggage_records br
            JOIN bookings b ON br.booking_id = b.id
            JOIN booking_passengers bp ON br.booking_passenger_id = bp.id
            JOIN flights f ON b.flight_id = f.id
            ORDER BY br.updated_at DESC
            """;
        return jdbc.query(sql, (rs, i) -> new BaggageRecord(
            rs.getLong("id"), rs.getLong("booking_id"), rs.getString("pnr"),
            rs.getString("full_name"), rs.getString("flight_number"),
            rs.getString("bag_tag"), rs.getBigDecimal("cabin_weight_kg"),
            rs.getBigDecimal("checked_weight_kg"), rs.getInt("extra_weight_kg"),
            rs.getBigDecimal("extra_fee"), rs.getString("status"),
            rs.getTimestamp("updated_at").toLocalDateTime()
        ));
    }

    public void updateBaggageStatus(Long baggageId, String status) {
        jdbc.update("UPDATE baggage_records SET status = ?, updated_at = CURRENT_TIMESTAMP WHERE id = ?", status, baggageId);
    }

    public List<BookingSummary> findBookingsByUser(String username) {
        String sql = """
            SELECT b.id, b.pnr, b.flight_id, f.flight_number, f.origin_code, f.destination_code,
                   f.depart_at, f.gate,
                   GROUP_CONCAT(bp.full_name SEPARATOR ', ') AS passenger_names,
                   GROUP_CONCAT(bp.seat_number SEPARATOR ', ') AS seat_numbers,
                   b.travel_class, b.total_amount, b.status, c.qr_token,
                   GROUP_CONCAT(br.bag_tag SEPARATOR ', ') AS bag_tags,
                   MAX(CONCAT(br.cabin_weight_kg, ' kg cabin / ', br.checked_weight_kg, ' kg checked (', br.status, ')')) AS baggage_summary
            FROM bookings b
            JOIN flights f ON b.flight_id = f.id
            JOIN booking_passengers bp ON bp.booking_id = b.id
            LEFT JOIN baggage_records br ON br.booking_id = b.id
            LEFT JOIN checkins c ON c.booking_id = b.id
            LEFT JOIN users u ON b.user_id = u.id
            WHERE u.username = ?
            GROUP BY b.id, b.pnr, b.flight_id, f.flight_number, f.origin_code, f.destination_code,
                     f.depart_at, f.gate, b.travel_class, b.total_amount, b.status, c.qr_token
            ORDER BY b.created_at DESC
            """;
        return jdbc.query(sql, (rs, i) -> new BookingSummary(
            rs.getLong("id"), rs.getString("pnr"), rs.getLong("flight_id"),
            rs.getString("flight_number"), rs.getString("origin_code"), rs.getString("destination_code"),
            rs.getTimestamp("depart_at").toLocalDateTime(), rs.getString("gate"),
            rs.getString("passenger_names"), rs.getString("seat_numbers"),
            rs.getString("travel_class"), rs.getBigDecimal("total_amount"),
            rs.getString("status"), rs.getString("qr_token"),
            rs.getString("bag_tags"), rs.getString("baggage_summary")
        ), username);
    }

    public Optional<BookingSummary> findByPnr(String pnr) {
        String sql = """
            SELECT b.id, b.pnr, b.flight_id, f.flight_number, f.origin_code, f.destination_code,
                   f.depart_at, f.gate,
                   GROUP_CONCAT(bp.full_name SEPARATOR ', ') AS passenger_names,
                   GROUP_CONCAT(bp.seat_number SEPARATOR ', ') AS seat_numbers,
                   b.travel_class, b.total_amount, b.status, c.qr_token,
                   GROUP_CONCAT(br.bag_tag SEPARATOR ', ') AS bag_tags,
                   MAX(CONCAT(br.cabin_weight_kg, ' kg cabin / ', br.checked_weight_kg, ' kg checked (', br.status, ')')) AS baggage_summary
            FROM bookings b
            JOIN flights f ON b.flight_id = f.id
            JOIN booking_passengers bp ON bp.booking_id = b.id
            LEFT JOIN baggage_records br ON br.booking_id = b.id
            LEFT JOIN checkins c ON c.booking_id = b.id
            WHERE UPPER(b.pnr) = UPPER(?)
            GROUP BY b.id, b.pnr, b.flight_id, f.flight_number, f.origin_code, f.destination_code,
                     f.depart_at, f.gate, b.travel_class, b.total_amount, b.status, c.qr_token
            """;
        return jdbc.query(sql, (rs, i) -> new BookingSummary(
            rs.getLong("id"), rs.getString("pnr"), rs.getLong("flight_id"),
            rs.getString("flight_number"), rs.getString("origin_code"), rs.getString("destination_code"),
            rs.getTimestamp("depart_at").toLocalDateTime(), rs.getString("gate"),
            rs.getString("passenger_names"), rs.getString("seat_numbers"),
            rs.getString("travel_class"), rs.getBigDecimal("total_amount"),
            rs.getString("status"), rs.getString("qr_token"),
            rs.getString("bag_tags"), rs.getString("baggage_summary")
        ), pnr).stream().findFirst();
    }
}
