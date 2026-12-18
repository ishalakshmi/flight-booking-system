package FlightBooking.controller;

import FlightBooking.exception.ResourceNotFoundException;
import FlightBooking.model.Flight;
import FlightBooking.model.SeatLayout;
import FlightBooking.service.FlightService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Admin portal APIs (all under /api/admin/**, ADMIN only): flight management,
 * seat occupancy with passengers, passenger search, meal prices and a live
 * database audit.
 */
@RestController
@RequestMapping("/api/admin")
public class AdminManagementController {

    private static final Pattern FLIGHT_NO = Pattern.compile("^[A-Z0-9]{2,8}$");
    private static final Pattern CITY = Pattern.compile("^[\\p{L}][\\p{L} .'-]{1,99}$");

    private final JdbcTemplate jdbc;
    private final FlightService flightService;

    public AdminManagementController(JdbcTemplate jdbc, FlightService flightService) {
        this.jdbc = jdbc;
        this.flightService = flightService;
    }

    // ── flights ──────────────────────────────────────────────────────────────

    // POST /api/admin/flights { flightNumber, source, destination, departureTime, arrivalTime, totalSeats, price, seatLayout }
    @PostMapping("/flights")
    @Transactional
    public ResponseEntity<Flight> createFlight(@RequestBody Map<String, Object> body) {
        String number = str(body, "flightNumber").toUpperCase();
        if (!FLIGHT_NO.matcher(number).matches()) {
            throw new IllegalArgumentException("Flight number must be 2-8 letters or digits.");
        }
        String source = str(body, "source");
        String destination = str(body, "destination");
        if (!CITY.matcher(source).matches() || !CITY.matcher(destination).matches() || source.equalsIgnoreCase(destination)) {
            throw new IllegalArgumentException("Enter two different city names.");
        }
        LocalDateTime dep = time(body, "departureTime");
        LocalDateTime arr = time(body, "arrivalTime");
        if (!arr.isAfter(dep)) {
            throw new IllegalArgumentException("Arrival must be after departure.");
        }
        if (!dep.isAfter(LocalDateTime.now())) {
            throw new IllegalArgumentException("Departure must be in the future.");
        }
        int seats = intVal(body, "totalSeats");
        if (seats < 1 || seats > 600) {
            throw new IllegalArgumentException("Total seats must be between 1 and 600.");
        }
        BigDecimal price = money(body, "price");
        String layout = SeatLayout.parse(body.get("seatLayout") == null ? null : body.get("seatLayout").toString()).getLayout();
        Integer exists = jdbc.queryForObject("SELECT COUNT(*) FROM flights WHERE flight_number = ?", Integer.class, number);
        if (exists != null && exists > 0) {
            throw new IllegalStateException("Flight " + number + " already exists.");
        }
        // Airport codes come from the shared airports list; a city that is not
        // mapped keeps a NULL code and stays searchable by its name.
        String sourceCode = flightService.resolveAirportCode(source);
        String destinationCode = flightService.resolveAirportCode(destination);
        if (sourceCode != null && sourceCode.equals(destinationCode)) {
            throw new IllegalArgumentException("Source and destination are the same airport (" + sourceCode + ").");
        }
        jdbc.update("INSERT INTO flights (flight_number, source, destination, departure_time, arrival_time, total_seats, " +
                        "available_seats, price, seat_layout, source_code, destination_code) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                number, source, destination, Timestamp.valueOf(dep), Timestamp.valueOf(arr), seats, seats, price, layout,
                sourceCode, destinationCode);
        Long id = jdbc.queryForObject("SELECT flight_id FROM flights WHERE flight_number = ?", Long.class, number);
        return ResponseEntity.status(HttpStatus.CREATED).body(flightService.getFlightById(id));
    }

    // PUT /api/admin/flights/{id} { price?, departureTime?, arrivalTime? } – seats and layout stay unchanged
    @PutMapping("/flights/{id}")
    @Transactional
    public Flight updateFlight(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        Flight f = flightService.getFlightById(id);
        BigDecimal price = body.containsKey("price") ? money(body, "price") : f.getPrice();
        LocalDateTime dep = body.containsKey("departureTime") ? time(body, "departureTime") : f.getDepartureTime();
        LocalDateTime arr = body.containsKey("arrivalTime") ? time(body, "arrivalTime") : f.getArrivalTime();
        if (!arr.isAfter(dep)) {
            throw new IllegalArgumentException("Arrival must be after departure.");
        }
        jdbc.update("UPDATE flights SET price = ?, departure_time = ?, arrival_time = ? WHERE flight_id = ?",
                price, Timestamp.valueOf(dep), Timestamp.valueOf(arr), id);
        return flightService.getFlightById(id);
    }

    // GET /api/admin/flights/{id}/seats – every seat with its booking and passenger
    @GetMapping("/flights/{id}/seats")
    public Map<String, Object> seats(@PathVariable Long id) {
        Flight f = flightService.getFlightById(id);
        SeatLayout layout = SeatLayout.parse(f.getSeatLayout());
        Map<String, Map<String, Object>> taken = new LinkedHashMap<>();
        jdbc.queryForList("""
                SELECT o.seat_number, b.booking_id, b.pnr, b.booking_status, p.passenger_name, p.checkin_status, p.meal_preference
                FROM occupancy o JOIN bookings b ON b.booking_id = o.booking_id
                LEFT JOIN passengers p ON p.booking_id = o.booking_id AND p.seat_number = o.seat_number
                WHERE o.flight_id = ?""", id).forEach(r -> taken.put((String) r.get("SEAT_NUMBER"), r));
        List<Map<String, Object>> seats = new ArrayList<>();
        for (String seat : layout.allSeats(f.getTotalSeats())) {
            Map<String, Object> s = new LinkedHashMap<>();
            Map<String, Object> t = taken.get(seat);
            s.put("seatNumber", seat);
            s.put("seatType", layout.typeOf(seat));
            s.put("status", t == null ? "AVAILABLE" : "PENDING_PAYMENT".equals(t.get("BOOKING_STATUS")) ? "HELD" : "BOOKED");
            if (t != null) {
                s.put("bookingId", t.get("BOOKING_ID"));
                s.put("pnr", t.get("PNR"));            // null while the seats are only held
                s.put("passengerName", t.get("PASSENGER_NAME"));
                s.put("bookingStatus", t.get("BOOKING_STATUS"));
                s.put("checkinStatus", t.get("CHECKIN_STATUS"));
                s.put("meal", t.get("MEAL_PREFERENCE"));
            }
            seats.add(s);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("flight", f);
        m.put("occupied", taken.size());
        m.put("seats", seats);
        return m;
    }

    // ── passengers ───────────────────────────────────────────────────────────

    // GET /api/admin/passengers?q=kumar – by name, PNR or seat
    @GetMapping("/passengers")
    public List<Map<String, Object>> passengers(@RequestParam(defaultValue = "") String q) {
        String like = "%" + q.trim().toLowerCase() + "%";
        return jdbc.queryForList("""
                SELECT p.passenger_id, p.passenger_name, p.seat_number, p.meal_preference, p.checkin_status,
                       p.checkin_time, p.boarded_at, b.booking_id, b.pnr, b.booking_status, b.email, b.user_account,
                       f.flight_number, f.source, f.destination, f.departure_time
                FROM passengers p JOIN bookings b ON b.booking_id = p.booking_id JOIN flights f ON f.flight_id = b.flight_id
                WHERE LOWER(p.passenger_name) LIKE ? OR LOWER(b.pnr) LIKE ? OR LOWER(p.seat_number) LIKE ?
                ORDER BY f.departure_time, f.flight_number, p.seat_number LIMIT 200""", like, like, like);
    }

    // ── meals ────────────────────────────────────────────────────────────────

    // PUT /api/admin/meals/{code} { price, available }
    @PutMapping("/meals/{code}")
    public Map<String, Object> updateMeal(@PathVariable String code, @RequestBody Map<String, Object> body) {
        BigDecimal price = money(body, "price");
        boolean available = !Boolean.FALSE.equals(body.get("available"));
        if ("NONE".equalsIgnoreCase(code) && (price.signum() != 0 || !available)) {
            throw new IllegalArgumentException("'No meal' is always available and free.");
        }
        if (jdbc.update("UPDATE meal_options SET price = ?, available = ? WHERE code = ?", price, available,
                code.toUpperCase()) != 1) {
            throw new ResourceNotFoundException("Meal option " + code + " not found.");
        }
        return jdbc.queryForMap("SELECT code, name, price, available FROM meal_options WHERE code = ?", code.toUpperCase());
    }

    // ── database audit ───────────────────────────────────────────────────────

    // GET /api/admin/database/audit – tables, row counts and consistency checks (0 = consistent)
    @GetMapping("/database/audit")
    public Map<String, Object> audit() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("database", jdbc.queryForObject("SELECT DATABASE()", String.class));
        m.put("schemaVersion", jdbc.queryForObject("SELECT MAX(version) FROM schema_version", Integer.class));
        List<Map<String, Object>> tables = new ArrayList<>();
        for (String t : jdbc.queryForList("SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA = 'PUBLIC' " +
                "ORDER BY TABLE_NAME", String.class)) {
            tables.add(Map.of("table", t, "rows", jdbc.queryForObject("SELECT COUNT(*) FROM \"" + t.replace("\"", "") + "\"", Long.class)));
        }
        m.put("tables", tables);
        Map<String, Object> checks = new LinkedHashMap<>();
        checks.put("flightsWithInconsistentSeatCount", count("SELECT COUNT(*) FROM flights f WHERE f.available_seats + " +
                "(SELECT COUNT(*) FROM occupancy o WHERE o.flight_id = f.flight_id) <> f.total_seats"));
        checks.put("seatsHeldByCancelledOrExpiredBookings", count("SELECT COUNT(*) FROM occupancy o JOIN bookings b " +
                "ON b.booking_id = o.booking_id WHERE b.booking_status IN ('CANCELLED', 'EXPIRED')"));
        checks.put("confirmedBookingsWithoutSeats", count("SELECT COUNT(*) FROM bookings b WHERE b.booking_status = 'CONFIRMED' " +
                "AND NOT EXISTS (SELECT 1 FROM occupancy o WHERE o.booking_id = b.booking_id)"));
        checks.put("bookingsWithoutPassengers", count("SELECT COUNT(*) FROM bookings b WHERE NOT EXISTS " +
                "(SELECT 1 FROM passengers p WHERE p.booking_id = b.booking_id)"));
        checks.put("duplicateActiveSeats", count("SELECT COUNT(*) FROM (SELECT flight_id, seat_number FROM occupancy " +
                "GROUP BY flight_id, seat_number HAVING COUNT(*) > 1)"));
        checks.put("expiredHoldsNotReleased", count("SELECT COUNT(*) FROM bookings WHERE booking_status = 'PENDING_PAYMENT' " +
                "AND hold_expires_at < CURRENT_TIMESTAMP"));
        checks.put("confirmedOrCancelledBookingsWithoutPnr", count("SELECT COUNT(*) FROM bookings WHERE pnr IS NULL " +
                "AND booking_status NOT IN ('PENDING_PAYMENT', 'EXPIRED')"));
        checks.put("duplicatePnrs", count("SELECT COUNT(*) FROM (SELECT pnr FROM bookings WHERE pnr IS NOT NULL " +
                "GROUP BY pnr HAVING COUNT(*) > 1)"));
        checks.put("successfulPaymentsOnUnconfirmedBookings", count("SELECT COUNT(*) FROM payments p JOIN bookings b " +
                "ON b.booking_id = p.booking_id WHERE p.status = 'SUCCESS' AND b.booking_status IN ('PENDING_PAYMENT', 'EXPIRED')"));
        checks.put("aeroSeatsWithoutPassenger", count("SELECT COUNT(*) FROM aero_occupancy o WHERE NOT EXISTS " +
                "(SELECT 1 FROM booking_passengers bp WHERE bp.booking_id = o.booking_id AND bp.seat_number = o.seat_number)"));
        m.put("consistency", checks);
        m.put("bookingsByStatus", jdbc.queryForList("SELECT booking_status AS status, COUNT(*) AS n FROM bookings GROUP BY booking_status"));
        m.put("paymentsByStatus", jdbc.queryForList("SELECT status, COUNT(*) AS n FROM payments GROUP BY status"));
        m.put("aeroBookingsByStatus", jdbc.queryForList("SELECT status, COUNT(*) AS n FROM aero_bookings GROUP BY status"));
        return m;
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private long count(String sql) {
        Long n = jdbc.queryForObject(sql, Long.class);
        return n == null ? 0 : n;
    }

    private static String str(Map<String, Object> body, String key) {
        Object v = body.get(key);
        if (v == null || v.toString().isBlank()) {
            throw new IllegalArgumentException(key + " is required.");
        }
        return v.toString().trim();
    }

    private static LocalDateTime time(Map<String, Object> body, String key) {
        try {
            return LocalDateTime.parse(str(body, key)).withNano(0);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException(key + " must look like 2027-01-10T06:00.");
        }
    }

    private static int intVal(Map<String, Object> body, String key) {
        try {
            return Integer.parseInt(str(body, key));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(key + " must be a whole number.");
        }
    }

    private static BigDecimal money(Map<String, Object> body, String key) {
        try {
            BigDecimal v = new BigDecimal(str(body, key));
            if (v.signum() < 0 || v.scale() > 2 || v.compareTo(new BigDecimal("1000000")) > 0) {
                throw new NumberFormatException();
            }
            return v;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(key + " must be an amount between 0 and 1000000 with at most 2 decimals.");
        }
    }
}
