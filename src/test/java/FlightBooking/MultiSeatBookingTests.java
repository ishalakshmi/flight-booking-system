package FlightBooking;

import FlightBooking.model.Booking;
import FlightBooking.model.Passenger;
import FlightBooking.service.BookingService;
import com.aero.AeroApplication;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Multiple seats / passengers in ONE booking (one PNR): creation for 2-4
 * passengers, validation, all-or-nothing behaviour, concurrency, cancellation
 * releasing every seat, passenger-level check-in, manifest and dashboard.
 * Security is covered separately (UnifiedSecurityTests); these tests exercise
 * the business logic without the filter chain, like Phase4RegressionTests.
 */
@SpringBootTest(classes = AeroApplication.class)
class MultiSeatBookingTests {

    private static final AtomicInteger SEQ = new AtomicInteger(1);

    @Autowired private WebApplicationContext context;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private BookingService bookingService;
    private MockMvc mvc;

    @BeforeEach
    public void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private long createFlight(long minutesFromNow, int totalSeats, String layout, int price) {
        String number = "M" + String.format("%04d", SEQ.getAndIncrement());
        LocalDateTime dep = LocalDateTime.now().plusMinutes(minutesFromNow).truncatedTo(ChronoUnit.SECONDS);
        jdbc.update("INSERT INTO flights (flight_number, source, destination, departure_time, arrival_time, " +
                        "total_seats, available_seats, price, seat_layout) VALUES (?,?,?,?,?,?,?,?,?)",
                number, "MultiA", "MultiB", Timestamp.valueOf(dep), Timestamp.valueOf(dep.plusHours(2)),
                totalSeats, totalSeats, price, layout);
        return jdbc.queryForObject("SELECT flight_id FROM flights WHERE flight_number = ?", Long.class, number);
    }

    private long createFlight() {
        return createFlight(5 * 24 * 60, 60, "ABC-DEF", 1500);
    }

    private static String groupJson(long flightId, String... nameSeatPairs) {
        StringBuilder p = new StringBuilder();
        for (int i = 0; i < nameSeatPairs.length; i += 2) {
            if (p.length() > 0) p.append(',');
            p.append("{\"passengerName\":\"").append(nameSeatPairs[i])
             .append("\",\"seatNumber\":\"").append(nameSeatPairs[i + 1]).append("\"}");
        }
        return "{\"email\":\"group@example.com\",\"phone\":\"9876501234\",\"flightId\":" + flightId
                + ",\"passengers\":[" + p + "]}";
    }

    private int available(long flightId) {
        return jdbc.queryForObject("SELECT available_seats FROM flights WHERE flight_id = ?", Integer.class, flightId);
    }

    private int occupancy(long flightId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM occupancy WHERE flight_id = ?", Integer.class, flightId);
    }

    private int bookingsOn(long flightId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM bookings WHERE flight_id = ?", Integer.class, flightId);
    }

    private int passengersOn(long flightId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM passengers WHERE flight_id = ?", Integer.class, flightId);
    }

    private String createGroup(long flightId, String... nameSeatPairs) throws Exception {
        return mvc.perform(post("/api/bookings").contentType(MediaType.APPLICATION_JSON)
                        .content(groupJson(flightId, nameSeatPairs)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
    }

    /** Nothing was written for the flight: no booking, passenger, occupancy, seat change. */
    private void assertNothingBooked(long flightId, int totalSeats) {
        assertThat(bookingsOn(flightId)).isZero();
        assertThat(passengersOn(flightId)).isZero();
        assertThat(occupancy(flightId)).isZero();
        assertThat(available(flightId)).isEqualTo(totalSeats);
    }

    // ── creation: 2, 3 and 4 passengers ──────────────────────────────────────

    @ParameterizedTest(name = "{0} passengers in one booking")
    @ValueSource(ints = {2, 3, 4})
    void bookSeveralPassengersUnderOnePnr(int n) throws Exception {
        long flightId = createFlight();
        String[] pairs = new String[n * 2];
        List<String> seats = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            pairs[i * 2] = "Traveller " + (char) ('A' + i);
            pairs[i * 2 + 1] = (i + 1) + "b";               // alias format, normalised to B1..Bn
            seats.add("B" + (i + 1));
        }
        String body = createGroup(flightId, pairs);

        String pnr = JsonPath.read(body, "$.pnr");
        assertThat(pnr).matches("^[A-HJ-NP-Z2-9]{6}$");
        assertThat((Integer) JsonPath.read(body, "$.passengerCount")).isEqualTo(n);
        List<String> returnedSeats = JsonPath.read(body, "$.passengers[*].seatNumber");
        assertThat(returnedSeats).containsExactlyElementsOf(seats);
        // tickets 1500 x n + 5 % tax on tickets (flightbooking.pricing.tax-percent), no meals
        assertThat(new BigDecimal(JsonPath.read(body, "$.totalFare").toString()))
                .isEqualByComparingTo(BigDecimal.valueOf(1575L * n));
        assertThat(new BigDecimal(JsonPath.read(body, "$.baseFare").toString())).isEqualByComparingTo(BigDecimal.valueOf(1500L * n));
        assertThat(new BigDecimal(JsonPath.read(body, "$.taxTotal").toString())).isEqualByComparingTo(BigDecimal.valueOf(75L * n));
        assertThat((String) JsonPath.read(body, "$.seatNumber")).isEqualTo("B1");          // lead passenger
        assertThat((String) JsonPath.read(body, "$.passengerName")).isEqualTo("Traveller A");

        assertThat(bookingsOn(flightId)).isEqualTo(1);
        assertThat(passengersOn(flightId)).isEqualTo(n);
        assertThat(occupancy(flightId)).isEqualTo(n);
        assertThat(available(flightId)).isEqualTo(60 - n);

        // PNR lookup returns every passenger with seat and seat type
        mvc.perform(get("/api/bookings/pnr/" + pnr))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.booking.passengers.length()").value(n))
                .andExpect(jsonPath("$.booking.passengers[*].seatNumber", contains(seats.toArray())))
                .andExpect(jsonPath("$.booking.passengers[0].passengerName").value("Traveller A"))
                .andExpect(jsonPath("$.booking.passengers[0].seatType").value("MIDDLE"))
                .andExpect(jsonPath("$.booking.passengers[*].checkinStatus", everyItem(is("NOT_CHECKED_IN"))));

        // seat map shows every seat as booked
        mvc.perform(get("/api/flights/" + flightId + "/seats"))
                .andExpect(jsonPath("$.bookedSeats").value(n))
                .andExpect(jsonPath("$.seats[?(@.seatNumber=='B" + n + "')].status", contains("BOOKED")));
    }

    @Test
    void singleSeatRequestsStillWorkAndCreateOnePassengerRow() throws Exception {
        long flightId = createFlight();
        mvc.perform(post("/api/bookings").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"passengerName\":\"Solo Flyer\",\"email\":\"solo@example.com\"," +
                                 "\"phone\":\"9876500099\",\"flightId\":" + flightId + ",\"seatNumber\":\"7a\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.seatNumber").value("A7"))
                .andExpect(jsonPath("$.passengerCount").value(1))
                .andExpect(jsonPath("$.passengers[0].passengerName").value("Solo Flyer"))
                .andExpect(jsonPath("$.totalFare").value(1575.0));   // 1500 + 5 % tax
        assertThat(passengersOn(flightId)).isEqualTo(1);
    }

    @Test
    void seededBookingsWereMigratedToOnePassengerEach() {
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM bookings b WHERE NOT EXISTS " +
                "(SELECT 1 FROM passengers p WHERE p.booking_id = b.booking_id)", Integer.class)).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT p.passenger_name FROM passengers p JOIN bookings b ON p.booking_id = b.booking_id " +
                "WHERE b.pnr = 'KM4R7T'", String.class)).isEqualTo("Arun Kumar");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM bookings WHERE total_fare IS NULL", Integer.class))
                .isZero();
    }

    // ── validation: whole request rejected, nothing written ──────────────────

    @Test
    void rejectInvalidPassengerCount() throws Exception {
        long flightId = createFlight();
        mvc.perform(post("/api/bookings").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"g@example.com\",\"phone\":\"9876501234\",\"flightId\":" + flightId
                                 + ",\"passengers\":[]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("At least one passenger")));

        String[] ten = new String[20];
        for (int i = 0; i < 10; i++) { ten[i * 2] = "Person " + (char) ('A' + i); ten[i * 2 + 1] = "C" + (i + 1); }
        mvc.perform(post("/api/bookings").contentType(MediaType.APPLICATION_JSON).content(groupJson(flightId, ten)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("at most 9 passengers")));

        // single-seat fields mixed with a passengers list is ambiguous
        mvc.perform(post("/api/bookings").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"passengerName\":\"Mixed Up\",\"email\":\"g@example.com\",\"phone\":\"9876501234\"," +
                                 "\"flightId\":" + flightId + ",\"passengers\":[{\"passengerName\":\"Other Person\",\"seatNumber\":\"A1\"}]}"))
                .andExpect(status().isBadRequest());
        assertNothingBooked(flightId, 60);
    }

    @Test
    void rejectDuplicateSeatsInOneRequest() throws Exception {
        long flightId = createFlight();
        mvc.perform(post("/api/bookings").contentType(MediaType.APPLICATION_JSON)
                        .content(groupJson(flightId, "First Twin", "D5", "Second Twin", "5d")))   // same seat, two formats
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("selected more than once")));
        assertNothingBooked(flightId, 60);
    }

    @Test
    void rejectInvalidDetailsOfAnyPassenger() throws Exception {
        long flightId = createFlight();
        mvc.perform(post("/api/bookings").contentType(MediaType.APPLICATION_JSON)
                        .content(groupJson(flightId, "Valid Person", "A1", "R2D2", "B1")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", startsWith("Passenger 2:")));
        mvc.perform(post("/api/bookings").contentType(MediaType.APPLICATION_JSON)
                        .content(groupJson(flightId, "Valid Person", "A1", "Other Person", "G1")))   // no column G
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/bookings").contentType(MediaType.APPLICATION_JSON)
                        .content(groupJson(flightId, "Valid Person", "A1").replace("group@example.com", "bad-email")))
                .andExpect(status().isBadRequest());
        assertNothingBooked(flightId, 60);
    }

    @Test
    void rejectWholeBookingWhenAnySelectedSeatIsOccupied() throws Exception {
        long flightId = createFlight();
        createGroup(flightId, "Early Bird", "B2");
        assertThat(available(flightId)).isEqualTo(59);

        mvc.perform(post("/api/bookings").contentType(MediaType.APPLICATION_JSON)
                        .content(groupJson(flightId, "Late One", "A2", "Late Two", "B2", "Late Three", "C2")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message", containsString("B2")));

        // A2 and C2 were NOT booked: only the first booking exists
        assertThat(bookingsOn(flightId)).isEqualTo(1);
        assertThat(passengersOn(flightId)).isEqualTo(1);
        assertThat(occupancy(flightId)).isEqualTo(1);
        assertThat(available(flightId)).isEqualTo(59);
        mvc.perform(get("/api/occupancy/check").param("flightId", String.valueOf(flightId)).param("seatNumber", "A2"))
                .andExpect(jsonPath("$.booked").value(false));
    }

    @Test
    void rejectWhenFewerSeatsLeftThanPassengers() throws Exception {
        long flightId = createFlight(5 * 24 * 60, 4, "AB-CD", 900);   // A1 B1 C1 D1
        createGroup(flightId, "Seat One", "A1", "Seat Two", "B1");
        mvc.perform(post("/api/bookings").contentType(MediaType.APPLICATION_JSON)
                        .content(groupJson(flightId, "Extra One", "C1", "Extra Two", "D1", "Extra Three", "A2")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message", containsString("Only 2 seat(s) available")));
        assertThat(available(flightId)).isEqualTo(2);
        assertThat(occupancy(flightId)).isEqualTo(2);
    }

    @Test
    void rejectGroupBookingOnDepartedFlight() throws Exception {
        long flightId = createFlight(-30, 60, "ABC-DEF", 1000);
        mvc.perform(post("/api/bookings").contentType(MediaType.APPLICATION_JSON)
                        .content(groupJson(flightId, "Too Late", "A1", "Also Late", "B1")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message", containsString("departed")));
        assertNothingBooked(flightId, 60);
    }

    // ── concurrency ──────────────────────────────────────────────────────────

    @Test
    void concurrentOverlappingGroupBookingsNeverShareASeat() throws Exception {
        long flightId = createFlight();
        // every request wants seat E1 plus a seat of its own -> at most one can win E1
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            final int n = i;
            results.add(pool.submit(() -> {
                start.await();
                Booking b = new Booking();
                b.setEmail("race" + n + "@example.com");
                b.setPhone("98765011" + (10 + n));
                b.setFlightId(flightId);
                b.setPassengers(List.of(new Passenger("Racer Shared", "E1"),
                        new Passenger("Racer Own", "F" + (n + 1))));
                try {
                    bookingService.createBooking(b);
                    return true;
                } catch (RuntimeException e) {
                    return false;
                }
            }));
        }
        start.countDown();
        int successes = 0;
        for (Future<Boolean> f : results) if (f.get()) successes++;
        pool.shutdown();

        assertThat(successes).isEqualTo(1);
        assertThat(occupancy(flightId)).isEqualTo(2);
        assertThat(passengersOn(flightId)).isEqualTo(2);
        assertThat(bookingsOn(flightId)).isEqualTo(1);
        assertThat(available(flightId)).isEqualTo(58);
        // no seat is held twice
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM (SELECT seat_number FROM occupancy WHERE flight_id = ? " +
                "GROUP BY seat_number HAVING COUNT(*) > 1)", Integer.class, flightId)).isZero();
    }

    // ── cancellation releases every seat ─────────────────────────────────────

    @Test
    void cancellingAMultiPassengerBookingReleasesAllSeats() throws Exception {
        long flightId = createFlight();
        String body = createGroup(flightId, "Cancel One", "A4", "Cancel Two", "B4", "Cancel Three", "C4");
        String pnr = JsonPath.read(body, "$.pnr");
        assertThat(available(flightId)).isEqualTo(57);

        mvc.perform(post("/api/bookings/pnr/" + pnr + "/cancel"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bookingStatus").value("CANCELLED"))
                .andExpect(jsonPath("$.releasedSeats", contains("A4", "B4", "C4")))
                .andExpect(jsonPath("$.releasedSeat").value("A4, B4, C4"))
                .andExpect(jsonPath("$.availableSeats").value(60))
                .andExpect(jsonPath("$.message", containsString("Seats A4, B4, C4 have been released")));

        assertThat(available(flightId)).isEqualTo(60);
        assertThat(occupancy(flightId)).isZero();

        // repeated cancellation rejected, seat count unchanged
        mvc.perform(post("/api/bookings/pnr/" + pnr + "/cancel"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message", containsString("already cancelled")));
        assertThat(available(flightId)).isEqualTo(60);

        // the released seats can be booked again
        createGroup(flightId, "Next One", "A4", "Next Two", "C4");
        assertThat(available(flightId)).isEqualTo(58);
    }

    // ── passenger-level check-in ─────────────────────────────────────────────

    @Test
    void passengersCanCheckInIndividuallyOrAllTogether() throws Exception {
        long flightId = createFlight(24 * 60, 60, "ABC-DEF", 1200);   // check-in window open
        String body = createGroup(flightId, "Check One", "A1", "Check Two", "B1", "Check Three", "C1");
        long bookingId = ((Number) JsonPath.read(body, "$.bookingId")).longValue();
        List<Integer> ids = JsonPath.read(body, "$.passengers[*].passengerId");

        mvc.perform(post("/api/checkin/" + bookingId + "/passengers/" + ids.get(0)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.passenger.checkinStatus").value("CHECKED_IN"))
                .andExpect(jsonPath("$.checkinStatus").value("NOT_CHECKED_IN"));   // others still pending

        mvc.perform(post("/api/checkin/" + bookingId + "/passengers/" + ids.get(0)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message", containsString("already checked in")));

        // booking-level check-in completes the remaining passengers
        mvc.perform(post("/api/checkin/" + bookingId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.checkinStatus").value("CHECKED_IN"))
                .andExpect(jsonPath("$.passengers[*].checkinStatus", everyItem(is("CHECKED_IN"))));

        mvc.perform(post("/api/checkin/" + bookingId)).andExpect(status().isConflict());
        mvc.perform(post("/api/checkin/" + bookingId + "/passengers/999999")).andExpect(status().isNotFound());
    }

    @Test
    void lastIndividualCheckInMarksTheBookingCheckedIn() throws Exception {
        long flightId = createFlight(24 * 60, 60, "ABC-DEF", 1200);
        String body = createGroup(flightId, "Pair One", "D1", "Pair Two", "E1");
        long bookingId = ((Number) JsonPath.read(body, "$.bookingId")).longValue();
        List<Integer> ids = JsonPath.read(body, "$.passengers[*].passengerId");

        mvc.perform(post("/api/checkin/" + bookingId + "/passengers/" + ids.get(0))).andExpect(status().isOk());
        mvc.perform(post("/api/checkin/" + bookingId + "/passengers/" + ids.get(1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.checkinStatus").value("CHECKED_IN"));
    }

    @Test
    void cancelledOrClosedBookingsCannotCheckInPassengers() throws Exception {
        long flightId = createFlight(24 * 60, 60, "ABC-DEF", 1200);
        String body = createGroup(flightId, "Gone One", "A3", "Gone Two", "B3");
        long bookingId = ((Number) JsonPath.read(body, "$.bookingId")).longValue();
        long pid = ((Number) JsonPath.read(body, "$.passengers[1].passengerId")).longValue();
        mvc.perform(post("/api/bookings/pnr/" + JsonPath.read(body, "$.pnr") + "/cancel")).andExpect(status().isOk());
        mvc.perform(post("/api/checkin/" + bookingId + "/passengers/" + pid))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message", containsString("cancelled")));

        long early = createFlight(5 * 24 * 60, 60, "ABC-DEF", 1200);   // window not open yet
        String b2 = createGroup(early, "Early One", "A1", "Early Two", "B1");
        mvc.perform(post("/api/checkin/" + JsonPath.read(b2, "$.bookingId") + "/passengers/"
                        + JsonPath.read(b2, "$.passengers[0].passengerId")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message", containsString("has not opened yet")));
    }

    // ── manifest and dashboard show every passenger ──────────────────────────

    @Test
    void manifestListsEveryPassengerOfAGroupBooking() throws Exception {
        long flightId = createFlight(24 * 60, 60, "ABC-DEF", 1200);
        String body = createGroup(flightId, "Group Window", "F3", "Group Middle", "E3", "Group Aisle", "D3");
        String pnr = JsonPath.read(body, "$.pnr");
        long first = ((Number) JsonPath.read(body, "$.passengers[0].passengerId")).longValue();
        mvc.perform(post("/api/checkin/" + JsonPath.read(body, "$.bookingId") + "/passengers/" + first))
                .andExpect(status().isOk());

        mvc.perform(get("/api/flights/" + flightId + "/manifest"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalPassengers").value(3))
                .andExpect(jsonPath("$.checkedIn").value(1))
                .andExpect(jsonPath("$.notCheckedIn").value(2))
                .andExpect(jsonPath("$.passengers[*].seatNumber", contains("D3", "E3", "F3")))
                .andExpect(jsonPath("$.passengers[*].seatType", contains("AISLE", "MIDDLE", "WINDOW")))
                .andExpect(jsonPath("$.passengers[*].pnr", everyItem(is(pnr))))
                .andExpect(jsonPath("$.passengers[*].passengersInBooking", everyItem(is(3))))
                .andExpect(jsonPath("$.passengers[?(@.seatNumber=='F3')].checkinStatus", contains("CHECKED_IN")))
                .andExpect(jsonPath("$.passengers[0].email").doesNotExist());
    }

    @Test
    void dashboardCountsTravellersNotBookings() throws Exception {
        long flightId = createFlight(24 * 60, 60, "ABC-DEF", 1200);
        long confirmedBefore = jdbc.queryForObject(
                "SELECT COUNT(*) FROM passengers p JOIN bookings b ON p.booking_id = b.booking_id " +
                "WHERE b.booking_status = 'CONFIRMED'", Long.class);
        String pnr = JsonPath.read(
                createGroup(flightId, "Count One", "A6", "Count Two", "B6", "Count Three", "C6", "Count Four", "D6"),
                "$.pnr");

        mvc.perform(get("/api/admin/dashboard"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.confirmedPassengers").value(confirmedBefore + 4));
        mvc.perform(get("/api/admin/flights"))
                .andExpect(jsonPath("$[?(@.flightId==" + flightId + ")].confirmedPassengers", contains(4)))
                .andExpect(jsonPath("$[?(@.flightId==" + flightId + ")].occupiedSeats", contains(4)))
                .andExpect(jsonPath("$[?(@.flightId==" + flightId + ")].availableSeats", contains(56)));
        mvc.perform(get("/api/admin/bookings").param("limit", "500"))
                .andExpect(jsonPath("$[?(@.pnr=='" + pnr + "')].passengerCount", contains(4)))
                .andExpect(jsonPath("$[?(@.pnr=='" + pnr + "')].seatNumbers", contains("A6, B6, C6, D6")))
                .andExpect(jsonPath("$[?(@.pnr=='" + pnr + "')].totalFare", contains(5040.0)));
    }

    @Test
    void seatTotalsStayConsistentAcrossTheWholeDatabase() {
        // available + occupied == total for every flight, after all the above
        List<String> broken = jdbc.queryForList(
                "SELECT f.flight_number FROM flights f WHERE f.available_seats + " +
                "(SELECT COUNT(*) FROM occupancy o WHERE o.flight_id = f.flight_id) <> f.total_seats", String.class);
        assertThat(broken).as("flights with inconsistent seat counts: %s",
                broken.stream().collect(Collectors.joining(", "))).isEmpty();
    }
}
