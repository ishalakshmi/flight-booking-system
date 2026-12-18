package FlightBooking;

import FlightBooking.model.Booking;
import FlightBooking.service.BookingService;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import com.aero.AeroApplication;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Full regression of existing (Phase 1-3) and Phase 4 features against the
 * real Spring context and H2 database. Tests that need specific departure
 * times insert their own flights relative to "now", so they never depend on
 * the date the suite is run.
 */
@SpringBootTest(classes = AeroApplication.class)
class Phase4RegressionTests {

    private static final AtomicInteger FLIGHT_SEQ = new AtomicInteger(1);

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private BookingService bookingService;

    private MockMvc mvc;

    @BeforeEach
    public void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    // ═════════════════════════════════════════════════════════════════════════
    // helpers
    // ═════════════════════════════════════════════════════════════════════════

    /** Inserts a flight departing {@code minutesFromNow} minutes from now. */
    private long createFlight(long minutesFromNow, int totalSeats, String layout) {
        String number = "T" + String.format("%04d", FLIGHT_SEQ.getAndIncrement());
        LocalDateTime dep = LocalDateTime.now().plusMinutes(minutesFromNow).truncatedTo(ChronoUnit.SECONDS);
        jdbc.update("INSERT INTO flights (flight_number, source, destination, departure_time, arrival_time, " +
                        "total_seats, available_seats, price, seat_layout) VALUES (?,?,?,?,?,?,?,?,?)",
                number, "TestCityA", "TestCityB", Timestamp.valueOf(dep), Timestamp.valueOf(dep.plusHours(2)),
                totalSeats, totalSeats, 1000, layout);
        return jdbc.queryForObject("SELECT flight_id FROM flights WHERE flight_number = ?", Long.class, number);
    }

    private long createFlight(long minutesFromNow) {
        return createFlight(minutesFromNow, 60, "ABC-DEF");
    }

    private String bookingJson(String name, String email, String phone, Object flightId, String seat) {
        return """
                {"passengerName":%s,"email":%s,"phone":%s,"flightId":%s,"seatNumber":%s}
                """.formatted(q(name), q(email), q(phone), flightId, q(seat));
    }

    private static String q(String s) {
        return s == null ? "null" : "\"" + s + "\"";
    }

    private MvcResult postBooking(long flightId, String seat) throws Exception {
        return mvc.perform(post("/api/bookings").contentType(MediaType.APPLICATION_JSON)
                        .content(bookingJson("Test Passenger", "test@example.com", "9876500000", flightId, seat)))
                .andReturn();
    }

    /** Books a seat and returns [bookingId, pnr]. */
    private Object[] book(long flightId, String seat, String name) throws Exception {
        MvcResult r = mvc.perform(post("/api/bookings").contentType(MediaType.APPLICATION_JSON)
                        .content(bookingJson(name, "p@example.com", "9876500001", flightId, seat)))
                .andExpect(status().isCreated())
                .andReturn();
        String body = r.getResponse().getContentAsString();
        Number id = JsonPath.read(body, "$.bookingId");
        String pnr = JsonPath.read(body, "$.pnr");
        return new Object[]{id.longValue(), pnr};
    }

    private int availableSeats(long flightId) {
        return jdbc.queryForObject("SELECT available_seats FROM flights WHERE flight_id = ?", Integer.class, flightId);
    }

    private int occupancyCount(long flightId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM occupancy WHERE flight_id = ?", Integer.class, flightId);
    }

    private long count(String sql) {
        return jdbc.queryForObject(sql, Long.class);
    }

    // ═════════════════════════════════════════════════════════════════════════
    // Seed data preserved
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    void seedDataIsPreservedAndHasPnrs() {
        assertThat(count("SELECT COUNT(*) FROM flights WHERE flight_number IN ('AI101','AI202','AI303','AI404','AI505')"))
                .isEqualTo(5);
        assertThat(count("SELECT COUNT(*) FROM bookings WHERE email IN " +
                "('arun@gmail.com','priya@gmail.com','rahul@gmail.com','sneha@gmail.com','vijay@gmail.com')"))
                .isEqualTo(5);
        // every confirmed / checked-in / cancelled booking has a PNR; only unpaid seat holds
        // (PENDING_PAYMENT, EXPIRED) have none yet – the PNR is issued with the verified payment
        assertThat(count("SELECT COUNT(*) FROM bookings WHERE pnr IS NULL " +
                "AND booking_status NOT IN ('PENDING_PAYMENT', 'EXPIRED')")).isZero();
        assertThat(jdbc.queryForObject("SELECT pnr FROM bookings WHERE email = 'arun@gmail.com'", String.class))
                .isEqualTo("KM4R7T");
    }

    // ═════════════════════════════════════════════════════════════════════════
    // FLIGHTS
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    void retrieveAllFlights() throws Exception {
        mvc.perform(get("/api/flights"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()", greaterThanOrEqualTo(5)))
                .andExpect(jsonPath("$[*].flightNumber", hasItems("AI101", "AI202", "AI303", "AI404", "AI505")));
    }

    @Test
    void searchFlights() throws Exception {
        mvc.perform(get("/api/flights/search")
                        .param("source", "mumbai").param("destination", "Delhi").param("departureDate", "2027-01-10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].flightNumber").value("AI101"));
        mvc.perform(get("/api/flights/search").param("source", "Nowhere"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void retrieveFlightById() throws Exception {
        mvc.perform(get("/api/flights/1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.flightNumber").value("AI101"))
                .andExpect(jsonPath("$.seatLayout").value("ABC-DEF"));
    }

    @Test
    void rejectInvalidFlightIds() throws Exception {
        mvc.perform(get("/api/flights/99999")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message", containsString("Flight not found")));
        mvc.perform(get("/api/flights/abc")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/flights/99999/seats")).andExpect(status().isNotFound());
        mvc.perform(get("/api/flights/99999/manifest")).andExpect(status().isNotFound());
        mvc.perform(post("/api/bookings").contentType(MediaType.APPLICATION_JSON)
                        .content(bookingJson("Valid Name", "v@example.com", "9876543210", 99999, "A1")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("Flight not found")));
    }

    // ═════════════════════════════════════════════════════════════════════════
    // BOOKINGS + PNR
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    void createValidBookingUpdatesBookingOccupancyAndSeats() throws Exception {
        long flightId = createFlight(5 * 24 * 60);
        int before = availableSeats(flightId);

        mvc.perform(post("/api/bookings").contentType(MediaType.APPLICATION_JSON)
                        .content(bookingJson("Meera Nair", "meera@example.com", "+91 98765 43210", flightId, "3c")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.bookingId").isNumber())
                .andExpect(jsonPath("$.pnr", matchesPattern("^[A-HJ-NP-Z2-9]{6}$")))
                .andExpect(jsonPath("$.seatNumber").value("C3"))           // normalised from "3c"
                .andExpect(jsonPath("$.bookingStatus").value("CONFIRMED"))
                .andExpect(jsonPath("$.checkinStatus").value("NOT_CHECKED_IN"))
                .andExpect(jsonPath("$.phone").value("+919876543210"));

        assertThat(availableSeats(flightId)).isEqualTo(before - 1);
        assertThat(occupancyCount(flightId)).isEqualTo(1);
    }

    @Test
    void generatedPnrsAreUnique() throws Exception {
        long flightId = createFlight(5 * 24 * 60);
        Set<String> pnrs = new HashSet<>();
        for (int i = 1; i <= 15; i++) {               // A1..F1, A2..F2, A3..C3 (60-seat flight has 10 rows)
            String seat = "ABCDEF".charAt((i - 1) % 6) + String.valueOf((i - 1) / 6 + 1);
            pnrs.add((String) book(flightId, seat, "Unique Pnr")[1]);
        }
        assertThat(pnrs).hasSize(15);
        assertThat(count("SELECT COUNT(*) FROM bookings WHERE pnr IS NOT NULL"))
                .isEqualTo(count("SELECT COUNT(DISTINCT pnr) FROM bookings"));
    }

    @Test
    void searchBookingByPnrReturnsPassengerAndFlight() throws Exception {
        long flightId = createFlight(5 * 24 * 60);
        Object[] b = book(flightId, "B3", "Kavya Iyer");
        String pnr = (String) b[1];

        mvc.perform(get("/api/bookings/pnr/" + pnr.toLowerCase()))   // case-insensitive
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pnr").value(pnr))
                .andExpect(jsonPath("$.booking.passengerName").value("Kavya Iyer"))
                .andExpect(jsonPath("$.booking.seatNumber").value("B3"))
                .andExpect(jsonPath("$.flight.flightId").value(flightId))
                .andExpect(jsonPath("$.flight.source").value("TestCityA"));

        // seeded booking
        mvc.perform(get("/api/bookings/pnr/KM4R7T"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.booking.passengerName").value("Arun Kumar"))
                .andExpect(jsonPath("$.flight.flightNumber").value("AI101"));
    }

    @Test
    void rejectInvalidPnr() throws Exception {
        mvc.perform(get("/api/bookings/pnr/ZZZZZZ"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message", containsString("No booking found for PNR")));
        mvc.perform(post("/api/bookings/pnr/ZZZZZZ/cancel")).andExpect(status().isNotFound());
        mvc.perform(get("/api/bookings/99999")).andExpect(status().isNotFound());
    }

    @Test
    void rejectInvalidPassengerDetails() throws Exception {
        long flightId = createFlight(5 * 24 * 60);
        String[][] invalid = {
                {null, "a@example.com", "9876543210", "A1"},          // missing name
                {"   ", "a@example.com", "9876543210", "A1"},         // blank name
                {"R2D2", "a@example.com", "9876543210", "A1"},        // digits in name
                {"Valid Name", "not-an-email", "9876543210", "A1"},   // bad email
                {"Valid Name", "a@b", "9876543210", "A1"},            // no TLD
                {"Valid Name", "a@example.com", "12ab", "A1"},        // bad phone
                {"Valid Name", "a@example.com", "123", "A1"},         // too short
                {"Valid Name", "a@example.com", "9876543210", ""},    // missing seat
                {"Valid Name", "a@example.com", "9876543210", "XYZ"}, // malformed seat
                {"Valid Name", "a@example.com", "9876543210", "G1"},  // column not in ABC-DEF
                {"Valid Name", "a@example.com", "9876543210", "A11"}, // row beyond 60 seats / 6 = 10 rows
        };
        for (String[] c : invalid) {
            mvc.perform(post("/api/bookings").contentType(MediaType.APPLICATION_JSON)
                            .content(bookingJson(c[0], c[1], c[2], flightId, c[3])))
                    .andExpect(status().isBadRequest());
        }
        // missing flightId and malformed JSON
        mvc.perform(post("/api/bookings").contentType(MediaType.APPLICATION_JSON)
                        .content(bookingJson("Valid Name", "a@example.com", "9876543210", null, "A1")))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/bookings").contentType(MediaType.APPLICATION_JSON).content("{bad json"))
                .andExpect(status().isBadRequest());

        assertThat(occupancyCount(flightId)).isZero();
        assertThat(availableSeats(flightId)).isEqualTo(60);
    }

    @Test
    void rejectDuplicateSeatBookingIncludingAliasFormat() throws Exception {
        long flightId = createFlight(5 * 24 * 60);
        book(flightId, "D4", "First Person");

        assertThat(postBooking(flightId, "D4").getResponse().getStatus()).isEqualTo(409);
        assertThat(postBooking(flightId, "4D").getResponse().getStatus()).isEqualTo(409); // same seat, other format
        assertThat(occupancyCount(flightId)).isEqualTo(1);
        assertThat(availableSeats(flightId)).isEqualTo(59);
    }

    @Test
    void rejectBookingForDepartedFlight() throws Exception {
        long flightId = createFlight(-60);
        MvcResult r = postBooking(flightId, "A1");
        assertThat(r.getResponse().getStatus()).isEqualTo(409);
        assertThat(r.getResponse().getContentAsString()).contains("departed");
        assertThat(occupancyCount(flightId)).isZero();
    }

    @Test
    void rejectBookingWhenNoSeatsAvailable() throws Exception {
        long flightId = createFlight(5 * 24 * 60, 4, "AB-CD");   // one row: A1 B1 C1 D1
        for (String s : List.of("A1", "B1", "C1", "D1")) {
            book(flightId, s, "Full Flight");
        }
        assertThat(availableSeats(flightId)).isZero();

        MvcResult r = postBooking(flightId, "A2");
        assertThat(r.getResponse().getStatus()).isEqualTo(409);
        assertThat(r.getResponse().getContentAsString()).contains("No seats available");
    }

    @Test
    void concurrentBookingsForSameSeatAllocateItOnce() throws Exception {
        long flightId = createFlight(5 * 24 * 60);
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            final int n = i;
            Callable<Boolean> task = () -> {
                start.await();
                Booking b = new Booking();
                b.setPassengerName("Racer " + (char) ('A' + n));
                b.setEmail("racer" + n + "@example.com");
                b.setPhone("98765000" + (10 + n));
                b.setFlightId(flightId);
                b.setSeatNumber("E5");
                try {
                    bookingService.createBooking(b);
                    return true;
                } catch (RuntimeException e) {
                    return false;
                }
            };
            results.add(pool.submit(task));
        }
        start.countDown();
        int successes = 0;
        for (Future<Boolean> f : results) {
            if (f.get()) successes++;
        }
        pool.shutdown();

        assertThat(successes).isEqualTo(1);
        assertThat(occupancyCount(flightId)).isEqualTo(1);
        assertThat(availableSeats(flightId)).isEqualTo(59);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM bookings WHERE flight_id = ?", Integer.class, flightId))
                .isEqualTo(1);
    }

    // ═════════════════════════════════════════════════════════════════════════
    // CANCELLATION
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    void cancelConfirmedBookingByIdRestoresSeatExactlyOnce() throws Exception {
        long flightId = createFlight(5 * 24 * 60);
        Object[] b = book(flightId, "F2", "Cancel Me");
        long bookingId = (Long) b[0];
        assertThat(availableSeats(flightId)).isEqualTo(59);

        mvc.perform(post("/api/bookings/" + bookingId + "/cancel"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bookingStatus").value("CANCELLED"))
                .andExpect(jsonPath("$.releasedSeat").value("F2"))
                .andExpect(jsonPath("$.availableSeats").value(60))
                .andExpect(jsonPath("$.cancelledAt").isNotEmpty());

        assertThat(availableSeats(flightId)).isEqualTo(60);
        assertThat(occupancyCount(flightId)).isZero();

        // duplicate cancellation – by ID and by PNR – rejected, seats unchanged
        mvc.perform(post("/api/bookings/" + bookingId + "/cancel"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message", containsString("already cancelled")));
        mvc.perform(post("/api/bookings/pnr/" + b[1] + "/cancel"))
                .andExpect(status().isConflict());
        assertThat(availableSeats(flightId)).isEqualTo(60);

        // released seat can be booked again
        book(flightId, "F2", "Next Person");
        assertThat(availableSeats(flightId)).isEqualTo(59);
    }

    @Test
    void cancelByPnr() throws Exception {
        long flightId = createFlight(5 * 24 * 60);
        Object[] b = book(flightId, "A3", "Pnr Cancel");
        mvc.perform(post("/api/bookings/pnr/" + b[1] + "/cancel"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pnr").value(b[1]))
                .andExpect(jsonPath("$.bookingStatus").value("CANCELLED"));
        assertThat(availableSeats(flightId)).isEqualTo(60);
        assertThat(occupancyCount(flightId)).isZero();
    }

    @Test
    void rejectCancellationAfterDeparture() throws Exception {
        long flightId = createFlight(5 * 24 * 60);
        Object[] b = book(flightId, "B2", "Too Late");
        jdbc.update("UPDATE flights SET departure_time = ? WHERE flight_id = ?",
                Timestamp.valueOf(LocalDateTime.now().minusMinutes(10)), flightId);

        mvc.perform(post("/api/bookings/" + b[0] + "/cancel"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message", containsString("departed")));
        assertThat(jdbc.queryForObject("SELECT booking_status FROM bookings WHERE booking_id = ?", String.class, b[0]))
                .isEqualTo("CONFIRMED");
        assertThat(occupancyCount(flightId)).isEqualTo(1);
        assertThat(availableSeats(flightId)).isEqualTo(59);
    }

    @Test
    void concurrentCancellationsRestoreSeatOnce() throws Exception {
        long flightId = createFlight(5 * 24 * 60);
        long bookingId = (Long) book(flightId, "C7", "Double Cancel")[0];
        ExecutorService pool = Executors.newFixedThreadPool(6);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            results.add(pool.submit(() -> {
                start.await();
                try {
                    bookingService.cancelBooking(bookingId);
                    return true;
                } catch (RuntimeException e) {
                    return false;
                }
            }));
        }
        start.countDown();
        int ok = 0;
        for (Future<Boolean> f : results) if (f.get()) ok++;
        pool.shutdown();

        assertThat(ok).isEqualTo(1);
        assertThat(availableSeats(flightId)).isEqualTo(60);
    }

    // ═════════════════════════════════════════════════════════════════════════
    // CHECK-IN
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    void checkInDuringValidWindowThenRejectDuplicate() throws Exception {
        long flightId = createFlight(24 * 60);   // departs in 24 h
        long bookingId = (Long) book(flightId, "A1", "Window Flyer")[0];

        mvc.perform(post("/api/checkin/" + bookingId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Check-in successful."))
                .andExpect(jsonPath("$.checkinStatus").value("CHECKED_IN"))
                .andExpect(jsonPath("$.checkinTime").isNotEmpty());

        assertThat(jdbc.queryForObject("SELECT checkin_status FROM bookings WHERE booking_id = ?", String.class, bookingId))
                .isEqualTo("CHECKED_IN");

        mvc.perform(post("/api/checkin/" + bookingId))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message", containsString("already checked in")));
    }

    @Test
    void checkInWindowBoundaries() throws Exception {
        // 47h59m before departure -> just inside the window
        long inside = createFlight(48 * 60 - 1);
        mvc.perform(post("/api/checkin/" + book(inside, "A1", "Edge Inside")[0]))
                .andExpect(status().isOk());

        // 1h01m before departure -> still open
        long lateButOk = createFlight(61);
        mvc.perform(post("/api/checkin/" + book(lateButOk, "A1", "Edge Late")[0]))
                .andExpect(status().isOk());
    }

    @Test
    void rejectCheckInBefore48HourWindow() throws Exception {
        long flightId = createFlight(72 * 60);
        long bookingId = (Long) book(flightId, "B1", "Too Early")[0];
        mvc.perform(post("/api/checkin/" + bookingId))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message", containsString("has not opened yet")));

        // seeded flights depart 2027-01-10 – also more than 48 h away today
        mvc.perform(post("/api/checkin/1")).andExpect(status().isConflict());
        assertThat(jdbc.queryForObject("SELECT checkin_status FROM bookings WHERE booking_id = ?", String.class, bookingId))
                .isEqualTo("NOT_CHECKED_IN");
    }

    @Test
    void rejectCheckInWithinFinalHour() throws Exception {
        long flightId = createFlight(5 * 24 * 60);
        long bookingId = (Long) book(flightId, "C1", "Last Minute")[0];
        jdbc.update("UPDATE flights SET departure_time = ? WHERE flight_id = ?",
                Timestamp.valueOf(LocalDateTime.now().plusMinutes(30)), flightId);

        mvc.perform(post("/api/checkin/" + bookingId))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message", containsString("closed at")));

        jdbc.update("UPDATE flights SET departure_time = ? WHERE flight_id = ?",
                Timestamp.valueOf(LocalDateTime.now().minusMinutes(30)), flightId);
        mvc.perform(post("/api/checkin/" + bookingId))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message", containsString("departed")));
    }

    @Test
    void rejectCheckInForCancelledBooking() throws Exception {
        long flightId = createFlight(24 * 60);
        long bookingId = (Long) book(flightId, "D1", "Cancelled Flyer")[0];
        mvc.perform(post("/api/bookings/" + bookingId + "/cancel")).andExpect(status().isOk());

        mvc.perform(post("/api/checkin/" + bookingId))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message", containsString("cancelled")));
    }

    @Test
    void rejectCheckInForUnknownBooking() throws Exception {
        mvc.perform(post("/api/checkin/99999")).andExpect(status().isNotFound());
    }

    // ═════════════════════════════════════════════════════════════════════════
    // SEAT MAP
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    void seatMapShowsTypesAndStatuses() throws Exception {
        long flightId = createFlight(5 * 24 * 60, 60, "ABC-DEF");
        book(flightId, "B1", "Middle Seat");

        String body = mvc.perform(get("/api/flights/" + flightId + "/seats").param("selected", "1c"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalSeats").value(60))
                .andExpect(jsonPath("$.rows").value(10))
                .andExpect(jsonPath("$.seatsPerRow").value(6))
                .andExpect(jsonPath("$.bookedSeats").value(1))
                .andExpect(jsonPath("$.availableSeats").value(59))
                .andExpect(jsonPath("$.seats.length()").value(60))
                .andExpect(jsonPath("$.selectedSeat").value("C1"))
                .andExpect(jsonPath("$.selectedSeatAvailable").value(true))
                .andReturn().getResponse().getContentAsString();

        Map<String, Map<String, Object>> seats = new java.util.HashMap<>();
        List<Map<String, Object>> list = JsonPath.read(body, "$.seats");
        list.forEach(s -> seats.put((String) s.get("seatNumber"), s));

        assertThat(seats.get("A1").get("seatType")).isEqualTo("WINDOW");
        assertThat(seats.get("B1").get("seatType")).isEqualTo("MIDDLE");
        assertThat(seats.get("C1").get("seatType")).isEqualTo("AISLE");
        assertThat(seats.get("D1").get("seatType")).isEqualTo("AISLE");
        assertThat(seats.get("E1").get("seatType")).isEqualTo("MIDDLE");
        assertThat(seats.get("F10").get("seatType")).isEqualTo("WINDOW");

        assertThat(seats.get("B1").get("status")).isEqualTo("BOOKED");
        assertThat(seats.get("B1").get("available")).isEqualTo(false);
        assertThat(seats.get("C1").get("status")).isEqualTo("SELECTED");
        assertThat(seats.get("A1").get("status")).isEqualTo("AVAILABLE");
        assertThat(seats.get("A1").get("available")).isEqualTo(true);
    }

    @Test
    void seatMapSupportsDifferentCapacitiesAndLayouts() throws Exception {
        // AI505: 160 seats, AB-CD layout, seed booking on C1
        mvc.perform(get("/api/flights/5/seats"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.seatLayout").value("AB-CD"))
                .andExpect(jsonPath("$.rows").value(40))
                .andExpect(jsonPath("$.seats.length()").value(160))
                .andExpect(jsonPath("$.seats[?(@.seatNumber=='B1')].seatType", contains("AISLE")))
                .andExpect(jsonPath("$.seats[?(@.seatNumber=='C1')].status", contains("BOOKED")))
                .andExpect(jsonPath("$.seats[?(@.seatNumber=='D40')].seatType", contains("WINDOW")))
                .andExpect(jsonPath("$.availableByType.MIDDLE").value(0));

        // AI404: 150 seats, 6 abreast -> 25 rows
        mvc.perform(get("/api/flights/4/seats"))
                .andExpect(jsonPath("$.rows").value(25))
                .andExpect(jsonPath("$.seats.length()").value(150))
                .andExpect(jsonPath("$.seats[?(@.seatNumber=='B2')].status", contains("BOOKED")));

        // partial final row: 10 seats, 4 abreast -> rows 1-3, row 3 has A3 and B3 only
        long odd = createFlight(5 * 24 * 60, 10, "AB-CD");
        mvc.perform(get("/api/flights/" + odd + "/seats"))
                .andExpect(jsonPath("$.rows").value(3))
                .andExpect(jsonPath("$.seats.length()").value(10))
                .andExpect(jsonPath("$.seats[9].seatNumber").value("B3"));
        assertThat(postBooking(odd, "C3").getResponse().getStatus()).isEqualTo(400);
    }

    @Test
    void seatMapStaysInSyncWithOccupancyAfterBookingAndCancellation() throws Exception {
        long flightId = createFlight(5 * 24 * 60);
        long bookingId = (Long) book(flightId, "E3", "Sync Check")[0];
        mvc.perform(get("/api/flights/" + flightId + "/seats").param("selected", "E3"))
                .andExpect(jsonPath("$.seats[?(@.seatNumber=='E3')].status", contains("BOOKED")))
                .andExpect(jsonPath("$.selectedSeatAvailable").value(false));

        mvc.perform(post("/api/bookings/" + bookingId + "/cancel")).andExpect(status().isOk());
        mvc.perform(get("/api/flights/" + flightId + "/seats"))
                .andExpect(jsonPath("$.seats[?(@.seatNumber=='E3')].status", contains("AVAILABLE")))
                .andExpect(jsonPath("$.bookedSeats").value(0));

        mvc.perform(get("/api/flights/" + flightId + "/seats").param("selected", "Z9"))
                .andExpect(status().isBadRequest());
    }

    // ═════════════════════════════════════════════════════════════════════════
    // PASSENGER MANIFEST
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    void manifestListsConfirmedPassengersSortedBySeat() throws Exception {
        long flightId = createFlight(24 * 60);
        book(flightId, "C2", "Charlie Two");
        long a1 = (Long) book(flightId, "A1", "Alpha One")[0];
        long b1 = (Long) book(flightId, "B1", "Bravo One")[0];
        book(flightId, "A2", "Alpha Two");

        mvc.perform(post("/api/bookings/" + b1 + "/cancel")).andExpect(status().isOk());
        mvc.perform(post("/api/checkin/" + a1)).andExpect(status().isOk());

        mvc.perform(get("/api/flights/" + flightId + "/manifest"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.flight.flightId").value(flightId))
                .andExpect(jsonPath("$.totalPassengers").value(3))
                .andExpect(jsonPath("$.checkedIn").value(1))
                .andExpect(jsonPath("$.notCheckedIn").value(2))
                .andExpect(jsonPath("$.passengers[*].seatNumber", contains("A1", "A2", "C2")))
                .andExpect(jsonPath("$.passengers[*].passengerName", not(hasItem("Bravo One"))))
                .andExpect(jsonPath("$.passengers[0].checkinStatus").value("CHECKED_IN"))
                .andExpect(jsonPath("$.passengers[1].checkinStatus").value("NOT_CHECKED_IN"))
                .andExpect(jsonPath("$.passengers[0].pnr").isNotEmpty())
                .andExpect(jsonPath("$.passengers[0].email").doesNotExist())
                .andExpect(jsonPath("$.passengers[0].phone").doesNotExist());
    }

    @Test
    void manifestForFlightWithNoPassengers() throws Exception {
        long flightId = createFlight(24 * 60);
        mvc.perform(get("/api/flights/" + flightId + "/manifest"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalPassengers").value(0))
                .andExpect(jsonPath("$.passengers.length()").value(0))
                .andExpect(jsonPath("$.message").value("No confirmed passengers on this flight."));
    }

    // ═════════════════════════════════════════════════════════════════════════
    // ADMIN
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    void dashboardCountsMatchDatabase() throws Exception {
        // make sure every status is represented
        long flightId = createFlight(24 * 60);
        long checked = (Long) book(flightId, "A1", "Admin Checked")[0];
        long cancelled = (Long) book(flightId, "B1", "Admin Cancelled")[0];
        book(flightId, "C1", "Admin Pending");
        mvc.perform(post("/api/checkin/" + checked)).andExpect(status().isOk());
        mvc.perform(post("/api/bookings/" + cancelled + "/cancel")).andExpect(status().isOk());

        mvc.perform(get("/api/admin/dashboard"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalFlights").value(count("SELECT COUNT(*) FROM flights")))
                .andExpect(jsonPath("$.totalBookings").value(count("SELECT COUNT(*) FROM bookings")))
                .andExpect(jsonPath("$.confirmedBookings").value(
                        count("SELECT COUNT(*) FROM bookings WHERE booking_status='CONFIRMED'")))
                .andExpect(jsonPath("$.cancelledBookings").value(
                        count("SELECT COUNT(*) FROM bookings WHERE booking_status='CANCELLED'")))
                // passenger-level since multi-seat bookings (identical to the booking-level
                // count for single-seat bookings)
                .andExpect(jsonPath("$.checkedInPassengers").value(
                        count("SELECT COUNT(*) FROM passengers p JOIN bookings b ON p.booking_id = b.booking_id " +
                              "WHERE b.booking_status='CONFIRMED' AND p.checkin_status='CHECKED_IN'")))
                .andExpect(jsonPath("$.pendingCheckins").value(
                        count("SELECT COUNT(*) FROM passengers p JOIN bookings b ON p.booking_id = b.booking_id " +
                              "WHERE b.booking_status='CONFIRMED' AND p.checkin_status='NOT_CHECKED_IN'")))
                .andExpect(jsonPath("$.totalAvailableSeats").value(count("SELECT SUM(available_seats) FROM flights")))
                .andExpect(jsonPath("$.totalOccupiedSeats").value(count("SELECT COUNT(*) FROM occupancy")))
                .andExpect(jsonPath("$.flightWisePassengerCounts.length()").value(count("SELECT COUNT(*) FROM flights")))
                .andExpect(jsonPath("$.recentBookings.length()").value(10));

        // seats are consistent: available + occupied == total
        assertThat(count("SELECT SUM(available_seats) FROM flights") + count("SELECT COUNT(*) FROM occupancy"))
                .isEqualTo(count("SELECT SUM(total_seats) FROM flights"));
    }

    @Test
    void adminFlightStatisticsPerFlight() throws Exception {
        long flightId = createFlight(24 * 60);
        long a = (Long) book(flightId, "A1", "Stat One")[0];
        long b = (Long) book(flightId, "B1", "Stat Two")[0];
        book(flightId, "C1", "Stat Three");
        mvc.perform(post("/api/checkin/" + a)).andExpect(status().isOk());
        mvc.perform(post("/api/bookings/" + b + "/cancel")).andExpect(status().isOk());

        String p = "$[?(@.flightId==" + flightId + ")]";
        mvc.perform(get("/api/admin/flights"))
                .andExpect(status().isOk())
                .andExpect(jsonPath(p + ".confirmedPassengers", contains(2)))
                .andExpect(jsonPath(p + ".checkedInPassengers", contains(1)))
                .andExpect(jsonPath(p + ".pendingCheckins", contains(1)))
                .andExpect(jsonPath(p + ".cancelledBookings", contains(1)))
                .andExpect(jsonPath(p + ".occupiedSeats", contains(2)))
                .andExpect(jsonPath(p + ".availableSeats", contains(58)))
                .andExpect(jsonPath("$[?(@.flightNumber=='AI101')].confirmedPassengers", contains(1)));
    }

    @Test
    void adminRecentBookingsNewestFirstWithoutContactDetails() throws Exception {
        long flightId = createFlight(5 * 24 * 60);
        String pnr = (String) book(flightId, "F9", "Newest Booking")[1];

        mvc.perform(get("/api/admin/bookings").param("limit", "5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(5))
                .andExpect(jsonPath("$[0].pnr").value(pnr))
                .andExpect(jsonPath("$[0].passengerName").value("Newest Booking"))
                .andExpect(jsonPath("$[0].email").doesNotExist())
                .andExpect(jsonPath("$[0].phone").doesNotExist());

        mvc.perform(get("/api/admin/dashboard"))
                .andExpect(jsonPath("$.recentBookings[0].pnr").value(pnr));

        mvc.perform(get("/api/admin/bookings").param("status", "cancelled"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].bookingStatus", everyItem(is("CANCELLED"))));
        mvc.perform(get("/api/admin/bookings").param("status", "BOGUS")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/admin/bookings").param("limit", "0")).andExpect(status().isBadRequest());
    }

    // ═════════════════════════════════════════════════════════════════════════
    // Existing occupancy endpoints still work
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    void occupancyEndpointsStillWork() throws Exception {
        mvc.perform(get("/api/occupancy/check").param("flightId", "1").param("seatNumber", "A1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.booked").value(true));
        mvc.perform(get("/api/occupancy/check").param("flightId", "1").param("seatNumber", "1a"))
                .andExpect(jsonPath("$.booked").value(true));
        mvc.perform(get("/api/occupancy/1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].seatNumber").value("A1"));
        mvc.perform(get("/api/bookings")).andExpect(status().isOk());
    }
}
