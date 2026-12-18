package com.aero.service;

import com.aero.model.BaggageRecord;
import com.aero.model.BookingSummary;
import com.aero.model.Flight;
import com.aero.repository.FlightRepository;
import FlightBooking.service.FareCategoryService;
import org.springframework.dao.DuplicateKeyException;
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
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

// Explicit bean name: FlightBooking.service.BookingService lives in the same context.
@Service("aeroBookingService")
public class BookingService {

    /** Upper limit of passengers (seats) in one AERO booking (AERO booking form rule). */
    public static final int MAX_PASSENGERS_PER_BOOKING = 3;
    /** AERO cabins: rows 1-5, seats A-F (the seat map on the booking form). */
    private static final java.util.regex.Pattern SEAT = java.util.regex.Pattern.compile("[1-5][A-F]");

    /** One traveller of an AERO booking, with their own seat, meal and baggage. */
    public record PassengerRequest(String fullName, int age, String seatNumber, Long mealId,
                                   String allergyInfo, String specialInstructions, int extraBaggageKg) {}

    private final JdbcTemplate jdbc;
    private final FlightRepository flightRepo;
    private final FareCategoryService fareCategories;

    public BookingService(JdbcTemplate jdbc, FlightRepository flightRepo, FareCategoryService fareCategories) {
        this.jdbc = jdbc;
        this.flightRepo = flightRepo;
        this.fareCategories = fareCategories;
    }

    @Transactional
    public String createBooking(Long flightId, String username, String email, String passengerName,
                                int age, String seatNumber, Long mealId, String allergyInfo,
                                String specialInstructions, String travelClass) {
        return createBooking(flightId, username, email, passengerName, age, seatNumber,
                mealId, allergyInfo, specialInstructions, travelClass, 0);
    }

    /** Original single-passenger booking – now a one-passenger group booking. */
    @Transactional
    public String createBooking(Long flightId, String username, String email, String passengerName,
                                int age, String seatNumber, Long mealId, String allergyInfo,
                                String specialInstructions, String travelClass, int extraBaggageKg) {
        return createGroupBooking(flightId, username, email,
                List.of(new PassengerRequest(passengerName, age, seatNumber, mealId,
                        allergyInfo, specialInstructions, extraBaggageKg)),
                travelClass);
    }

    /**
     * Books 1..3 passengers on one flight under ONE PNR, each with their own
     * seat, meal and extra baggage. All-or-nothing: if any seat is taken or any
     * passenger is invalid, nothing is booked; any failure rolls back the whole
     * transaction (the aero_occupancy primary key is the final guard).
     */
    @Transactional
    public String createGroupBooking(Long flightId, String username, String email,
                                     List<PassengerRequest> passengers, String travelClass) {
        return createGroupBooking(flightId, username, email, passengers, travelClass, null);
    }

    /**
     * As above, with a special-fare category (REGULAR, STUDENT, ARMED_FORCES,
     * SENIOR; null = REGULAR). The discount percentage is read from the
     * database and applies to the base ticket fares only – not to meals or
     * extra baggage. One category per booking.
     */
    @Transactional
    public String createGroupBooking(Long flightId, String username, String email,
                                     List<PassengerRequest> passengers, String travelClass, String fareCategory) {
        FareCategoryService.FareCategory category = fareCategories.resolve(fareCategory);
        if (passengers == null || passengers.isEmpty() || passengers.size() > MAX_PASSENGERS_PER_BOOKING) {
            throw new IllegalArgumentException("Please select between 1 and "
                    + MAX_PASSENGERS_PER_BOOKING + " passengers.");
        }
        // serialise bookings on this flight until commit
        jdbc.query("SELECT id FROM aero_flights WHERE id = ? FOR UPDATE", rs -> null, flightId);
        Flight flight = flightRepo.findById(flightId)
                .orElseThrow(() -> new IllegalArgumentException("Flight not found."));

        if (!flight.departAt().isAfter(LocalDateTime.now())) {
            throw new IllegalStateException("Booking is closed: flight has already departed.");
        }

        List<PassengerRequest> travellers = new ArrayList<>();
        Set<String> seats = new HashSet<>();
        for (int i = 0; i < passengers.size(); i++) {
            PassengerRequest p = passengers.get(i);
            int n = i + 1;
            String name = p.fullName() == null ? "" : p.fullName().trim();
            if (name.isBlank() || name.length() > 120) {
                throw new IllegalArgumentException("Enter a valid name for passenger " + n + ".");
            }
            if (p.age() < 1 || p.age() > 120) {
                throw new IllegalArgumentException("Enter a valid age for passenger " + n + ".");
            }
            String seat = p.seatNumber() == null ? "" : p.seatNumber().trim().toUpperCase();
            if (!SEAT.matcher(seat).matches()) {
                throw new IllegalArgumentException("Choose a valid seat for passenger " + n + ".");
            }
            if (!seats.add(seat)) {
                throw new IllegalArgumentException("Seat " + seat + " was selected more than once.");
            }
            if (p.extraBaggageKg() < 0 || p.extraBaggageKg() > 50) {
                throw new IllegalArgumentException(passengers.size() > 1
                        ? "Extra baggage must be between 0 and 50 kg for passenger " + n + "."
                        : "Extra baggage must be between 0 kg and 50 kg.");
            }
            travellers.add(new PassengerRequest(name, p.age(), seat, p.mealId(),
                    p.allergyInfo(), p.specialInstructions(), p.extraBaggageKg()));
        }

        for (PassengerRequest p : travellers) {
            Integer seatTaken = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM aero_occupancy WHERE flight_id = ? AND seat_number = ?",
                    Integer.class, flightId, p.seatNumber());
            if (seatTaken != null && seatTaken > 0) {
                throw new IllegalStateException("Seat " + p.seatNumber() + " is already occupied on this flight.");
            }
        }
        if (flight.availableSeats() < travellers.size()) {
            throw new IllegalStateException("Not enough seats are available for this group.");
        }

        BigDecimal total = BigDecimal.ZERO;
        BigDecimal baseFares = BigDecimal.ZERO;
        List<BigDecimal> extraFees = new ArrayList<>();
        for (int i = 0; i < travellers.size(); i++) {
            PassengerRequest p = travellers.get(i);
            BigDecimal mealPrice = BigDecimal.ZERO;
            if (p.mealId() != null) {
                BigDecimal found = jdbc.query("SELECT price FROM meals WHERE id = ? AND available = TRUE",
                        rs -> rs.next() ? rs.getBigDecimal(1) : null, p.mealId());
                if (found == null) {
                    throw new IllegalArgumentException("Selected meal is unavailable for passenger " + (i + 1) + ".");
                }
                mealPrice = found;
            }
            BigDecimal extraFee = flight.extraBaggageRatePerKg().multiply(BigDecimal.valueOf(p.extraBaggageKg()));
            extraFees.add(extraFee);
            total = total.add(flight.fare()).add(mealPrice).add(extraFee);
            baseFares = baseFares.add(flight.fare());
        }
        BigDecimal discount = FareCategoryService.discountOn(baseFares, category);
        total = total.subtract(discount);
        String pnr = generateUniquePnr();

        Long userId = null;
        if (username != null) {
            userId = jdbc.query("SELECT id FROM users WHERE username = ?",
                    rs -> rs.next() ? rs.getLong(1) : null, username);
        }

        KeyHolder kh = new GeneratedKeyHolder();
        Long finalUserId = userId;
        BigDecimal finalTotal = total;
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                "INSERT INTO aero_bookings (pnr, flight_id, user_id, contact_email, total_amount, travel_class, status, " +
                "fare_category, discount_percent, discount_amount) VALUES (?,?,?,?,?,?,?,?,?,?)",
                Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, pnr);
            ps.setLong(2, flightId);
            if (finalUserId != null) ps.setLong(3, finalUserId); else ps.setNull(3, java.sql.Types.BIGINT);
            ps.setString(4, email);
            ps.setBigDecimal(5, finalTotal);
            ps.setString(6, travelClass != null ? travelClass : "ECONOMY");
            ps.setString(7, "CONFIRMED");
            ps.setString(8, category.code());
            ps.setBigDecimal(9, category.discountPercent());
            ps.setBigDecimal(10, discount);
            return ps;
        }, kh);
        Long bookingId = generatedId(kh, "booking");

        List<String> bagTags = new ArrayList<>();
        for (int i = 0; i < travellers.size(); i++) {
            PassengerRequest p = travellers.get(i);
            KeyHolder pkh = new GeneratedKeyHolder();
            jdbc.update(con -> {
                PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO booking_passengers (booking_id, full_name, age, seat_number, extra_baggage_kg, checked_in) VALUES (?,?,?,?,?,FALSE)",
                    Statement.RETURN_GENERATED_KEYS);
                ps.setLong(1, bookingId);
                ps.setString(2, p.fullName());
                ps.setInt(3, p.age());
                ps.setString(4, p.seatNumber());
                ps.setInt(5, p.extraBaggageKg());
                return ps;
            }, pkh);
            Long passengerId = generatedId(pkh, "passenger");

            try {
                jdbc.update("INSERT INTO aero_occupancy (flight_id, seat_number, segment, booking_id) VALUES (?, ?, 'MAIN', ?)",
                        flightId, p.seatNumber(), bookingId);
            } catch (DuplicateKeyException e) {
                throw new IllegalStateException("Seat " + p.seatNumber() + " is already occupied on this flight.");
            }

            if (p.mealId() != null) {
                jdbc.update("INSERT INTO passenger_meal_preferences (booking_passenger_id, meal_id, quantity, allergy_info, special_instructions) VALUES (?, ?, 1, ?, ?)",
                        passengerId, p.mealId(), p.allergyInfo(), p.specialInstructions());
            }

            String bagTag = "BG-" + pnr + "-" + String.format("%02d", i + 1);
            bagTags.add(bagTag);
            jdbc.update(
                "INSERT INTO baggage_records (booking_id, booking_passenger_id, bag_tag, cabin_weight_kg, checked_weight_kg, extra_weight_kg, extra_fee, status) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, 'ALLOWANCE_RESERVED')",
                bookingId, passengerId, bagTag,
                BigDecimal.valueOf(flight.cabinBaggageKg()),
                BigDecimal.valueOf(flight.checkedBaggageKg() + p.extraBaggageKg()),
                p.extraBaggageKg(), extraFees.get(i));
        }

        String seatText = travellers.size() == 1
                ? "Seat " + travellers.get(0).seatNumber() + ", Bag Tag " + bagTags.get(0)
                : travellers.size() + " passengers, Seats "
                  + String.join(", ", travellers.stream().map(PassengerRequest::seatNumber).toList())
                  + ", Bag Tags " + String.join(", ", bagTags);
        jdbc.update("INSERT INTO notifications (user_id, title, message, type) VALUES (?, ?, ?, 'SUCCESS')",
                userId, "Booking Confirmed: " + pnr,
                "Confirmed for " + flight.flightNumber() + " (" + seatText + ").");
        return pnr;
    }

    // "AERO" + 6 characters from a 32-symbol alphabet (no 0/O/1/I): ~1.07 billion
    // combinations instead of the former 6 hex digits (~16.7 million). Existing
    // PNRs keep working; the column holds up to 12 characters.
    private static final String PNR_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final java.security.SecureRandom RANDOM = new java.security.SecureRandom();

    private String generateUniquePnr() {
        for (int attempt = 0; attempt < 20; attempt++) {
            StringBuilder sb = new StringBuilder("AERO");
            for (int i = 0; i < 6; i++) sb.append(PNR_ALPHABET.charAt(RANDOM.nextInt(PNR_ALPHABET.length())));
            String pnr = sb.toString();
            Integer exists = jdbc.queryForObject("SELECT COUNT(*) FROM aero_bookings WHERE pnr = ?", Integer.class, pnr);
            if (exists == null || exists == 0) return pnr;   // the UNIQUE constraint is the final guard
        }
        throw new IllegalStateException("Could not generate a unique booking reference. Please retry.");
    }

    /**
     * Ownership rule for AERO booking actions (check-in, cancel, boarding pass):
     * the signed-in user who made the booking, or an ADMIN.
     */
    public boolean canAccess(String pnr, org.springframework.security.core.Authentication auth) {
        if (auth == null || !auth.isAuthenticated() || pnr == null) {
            return false;
        }
        if (auth.getAuthorities().stream().anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()))) {
            return true;
        }
        Integer owned = jdbc.queryForObject(
                "SELECT COUNT(*) FROM aero_bookings b JOIN users u ON b.user_id = u.id " +
                "WHERE UPPER(b.pnr) = UPPER(?) AND u.username = ?", Integer.class, pnr.trim(), auth.getName());
        return owned != null && owned > 0;
    }

    private static Long generatedId(KeyHolder kh, String what) {
        return kh.getKeyList().stream()
            .map(keys -> keys.get("ID"))
            .filter(java.util.Objects::nonNull)
            .map(Number.class::cast)
            .findFirst()
            .orElseThrow(() -> new IllegalStateException("Failed to retrieve generated " + what + " ID"))
            .longValue();
    }

    @Transactional
    public String checkIn(String pnr, LocalDateTime now) {
        var row = jdbc.queryForMap(
            "SELECT b.id, b.status, f.depart_at FROM aero_bookings b JOIN aero_flights f ON b.flight_id = f.id WHERE b.pnr = ?", pnr);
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
        jdbc.update("UPDATE aero_bookings SET status = 'CHECKED_IN' WHERE id = ?", bookingId);
        jdbc.update("UPDATE booking_passengers SET checked_in = TRUE WHERE booking_id = ?", bookingId);
        jdbc.update("UPDATE baggage_records SET status = 'CHECKED_IN', updated_at = CURRENT_TIMESTAMP WHERE booking_id = ?", bookingId);
        return qrToken;
    }

    @Transactional
    public void cancelBooking(String pnr, String reason) {
        var row = jdbc.queryForMap(
            "SELECT b.id, f.depart_at FROM aero_bookings b JOIN aero_flights f ON b.flight_id = f.id WHERE b.pnr = ?", pnr);
        Long bookingId = ((Number) row.get("ID")).longValue();
        LocalDateTime departAt = ((java.sql.Timestamp) row.get("DEPART_AT")).toLocalDateTime();
        if (!departAt.isAfter(LocalDateTime.now())) {
            throw new IllegalStateException("Cancellation closes after departure.");
        }
        jdbc.update("DELETE FROM aero_occupancy WHERE booking_id = ?", bookingId);
        jdbc.update("UPDATE aero_bookings SET status = 'CANCELLED' WHERE id = ?", bookingId);
        jdbc.update("UPDATE baggage_records SET status = 'CANCELLED', updated_at = CURRENT_TIMESTAMP WHERE booking_id = ?", bookingId);
        jdbc.update("INSERT INTO cancellations (booking_id, reason) VALUES (?, ?)", bookingId, reason);
    }

    public List<BaggageRecord> findAllBaggageRecords() {
        String sql = """
            SELECT br.id, br.booking_id, b.pnr, bp.full_name, f.flight_number,
                   br.bag_tag, br.cabin_weight_kg, br.checked_weight_kg,
                   br.extra_weight_kg, br.extra_fee, br.status, br.updated_at
            FROM baggage_records br
            JOIN aero_bookings b ON br.booking_id = b.id
            JOIN booking_passengers bp ON br.booking_passenger_id = bp.id
            JOIN aero_flights f ON b.flight_id = f.id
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

    /*
     * Passenger names, seats and bag tags are aggregated in scalar subqueries
     * (one row per booking). Joining booking_passengers and baggage_records in
     * the outer query would multiply the rows and repeat every name once per
     * bag tag as soon as a booking has more than one passenger.
     */
    private static final String SUMMARY_SELECT = """
        SELECT b.id, b.pnr, b.flight_id, f.flight_number, f.origin_code, f.destination_code,
               f.depart_at, f.gate,
               (SELECT LISTAGG(bp.full_name, ', ') WITHIN GROUP (ORDER BY bp.id)
                  FROM booking_passengers bp WHERE bp.booking_id = b.id) AS passenger_names,
               (SELECT LISTAGG(bp.seat_number, ', ') WITHIN GROUP (ORDER BY bp.id)
                  FROM booking_passengers bp WHERE bp.booking_id = b.id) AS seat_numbers,
               b.travel_class, b.total_amount, b.status, b.fare_category, b.discount_amount,
               (SELECT MAX(c.qr_token) FROM checkins c WHERE c.booking_id = b.id) AS qr_token,
               (SELECT LISTAGG(br.bag_tag, ', ') WITHIN GROUP (ORDER BY br.id)
                  FROM baggage_records br WHERE br.booking_id = b.id) AS bag_tags,
               (SELECT MAX(CONCAT(br.cabin_weight_kg, ' kg cabin / ', br.checked_weight_kg, ' kg checked (', br.status, ')'))
                  FROM baggage_records br WHERE br.booking_id = b.id) AS baggage_summary
        FROM aero_bookings b
        JOIN aero_flights f ON b.flight_id = f.id
        """;

    private static BookingSummary mapSummary(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new BookingSummary(
            rs.getLong("id"), rs.getString("pnr"), rs.getLong("flight_id"),
            rs.getString("flight_number"), rs.getString("origin_code"), rs.getString("destination_code"),
            rs.getTimestamp("depart_at").toLocalDateTime(), rs.getString("gate"),
            rs.getString("passenger_names"), rs.getString("seat_numbers"),
            rs.getString("travel_class"), rs.getBigDecimal("total_amount"),
            rs.getString("status"), rs.getString("qr_token"),
            rs.getString("bag_tags"), rs.getString("baggage_summary"),
            rs.getString("fare_category"), rs.getBigDecimal("discount_amount"));
    }

    public List<BookingSummary> findBookingsByUser(String username) {
        return jdbc.query(SUMMARY_SELECT + """
            JOIN users u ON b.user_id = u.id
            WHERE u.username = ?
            ORDER BY b.created_at DESC
            """, (rs, i) -> mapSummary(rs), username);
    }

    public Optional<BookingSummary> findByPnr(String pnr) {
        return jdbc.query(SUMMARY_SELECT + " WHERE UPPER(b.pnr) = UPPER(?)",
                (rs, i) -> mapSummary(rs), pnr).stream().findFirst();
    }
}
