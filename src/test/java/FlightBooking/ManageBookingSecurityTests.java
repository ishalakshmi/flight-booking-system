package FlightBooking;

import FlightBooking.exception.GlobalExceptionHandler;
import FlightBooking.security.ManageTokenService;
import com.aero.AeroApplication;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Passenger self-service security: PNR lookup, cancellation and check-in need
 * either a manage token for THAT booking (from PNR + last name, or from making
 * the booking) or the ADMIN role. Runs through the real security chain.
 */
@SpringBootTest(classes = AeroApplication.class)
class ManageBookingSecurityTests {

    private static final String H = ManageTokenService.HEADER;
    private static final AtomicInteger SEQ = new AtomicInteger(1);
    private static final AtomicInteger IP = new AtomicInteger(10);

    @Autowired private WebApplicationContext context;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ManageTokenService tokens;
    private MockMvc mvc;
    private RequestPostProcessor client;   // each test is its own client address (rate limiter)

    @BeforeEach
    public void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        String ip = "10.20.30." + IP.getAndIncrement();
        client = r -> { r.setRemoteAddr(ip); return r; };
    }

    private long flight(long minutesFromNow) {
        String number = "S" + String.format("%04d", SEQ.getAndIncrement());
        LocalDateTime dep = LocalDateTime.now().plusMinutes(minutesFromNow).truncatedTo(ChronoUnit.SECONDS);
        jdbc.update("INSERT INTO flights (flight_number, source, destination, departure_time, arrival_time, total_seats, " +
                "available_seats, price, seat_layout) VALUES (?,'SecA','SecB',?,?,60,60,1000,'ABC-DEF')",
                number, Timestamp.valueOf(dep), Timestamp.valueOf(dep.plusHours(2)));
        return jdbc.queryForObject("SELECT flight_id FROM flights WHERE flight_number = ?", Long.class, number);
    }

    /** Books 2 travellers anonymously; returns the response body. */
    private String book(long flightId) throws Exception {
        // direct booking is the staff path (no online payment): ADMIN only
        return mvc.perform(post("/api/bookings").with(client)
                        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic("admin", "admin123"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"sec@example.com\",\"phone\":\"9876500777\",\"flightId\":" + flightId +
                                 ",\"passengers\":[{\"passengerName\":\"Anita Rao Menon\",\"seatNumber\":\"A1\"}," +
                                 "{\"passengerName\":\"Ravi Shankar\",\"seatNumber\":\"B1\"}]}"))
                .andExpect(status().isCreated())
                .andExpect(header().exists(H))
                .andExpect(jsonPath("$.manageToken").isString())
                .andReturn().getResponse().getContentAsString();
    }

    private MvcResult manage(String pnr, String lastName) throws Exception {
        return mvc.perform(post("/api/bookings/manage").with(client).contentType(MediaType.APPLICATION_JSON)
                .content("{\"pnr\":\"" + pnr + "\",\"lastName\":\"" + lastName + "\"}")).andReturn();
    }

    // ── no token, no access ──────────────────────────────────────────────────

    @Test
    void anonymousCallersCanNoLongerReadCancelOrCheckInBookings() throws Exception {
        mvc.perform(get("/api/bookings/pnr/KM4R7T")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/bookings/pnr/KM4R7T/cancel")).andExpect(status().isUnauthorized());
        // check-in by a guessable ID: refused before any business logic, so no PNR can leak
        mvc.perform(post("/api/checkin/1"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().string(not(containsString("KM4R7T"))));
        mvc.perform(post("/api/checkin/1/passengers/1")).andExpect(status().isUnauthorized());
        assertThat(jdbc.queryForObject("SELECT booking_status FROM bookings WHERE pnr = 'KM4R7T'", String.class))
                .isEqualTo("CONFIRMED");
        // a signed-in non-admin without a token is refused as well
        mvc.perform(get("/api/bookings/pnr/KM4R7T").with(user("ganesh").roles("USER"))).andExpect(status().isForbidden());
    }

    @Test
    void publicOccupancyNoLongerExposesBookingIds() throws Exception {
        mvc.perform(get("/api/occupancy/1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].seatNumber").value("A1"))
                .andExpect(jsonPath("$[0].bookingId").doesNotExist());
    }

    // ── PNR + last name verification ─────────────────────────────────────────

    @Test
    void pnrAndLastNameGiveAccessToThatBookingOnly() throws Exception {
        MvcResult ok = manage("km4r7t", "  kumar ");   // case and spacing do not matter
        assertThat(ok.getResponse().getStatus()).isEqualTo(200);
        String token = JsonPath.read(ok.getResponse().getContentAsString(), "$.manageToken");
        assertThat(ok.getResponse().getContentAsString()).contains("\"passengerName\":\"Arun Kumar\"");

        mvc.perform(get("/api/bookings/pnr/KM4R7T").header(H, token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.booking.passengerName").value("Arun Kumar"));
        // the same token does not open another booking
        mvc.perform(get("/api/bookings/pnr/PS8D2W").header(H, token)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/checkin/2").header(H, token)).andExpect(status().isUnauthorized());
        // a forged or altered token is useless
        mvc.perform(get("/api/bookings/pnr/KM4R7T").header(H, token.substring(0, token.length() - 2) + "xx"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void wrongLastNameAndUnknownPnrLookTheSame() throws Exception {
        MvcResult wrongName = manage("KM4R7T", "Sharma");
        MvcResult unknown = manage("ZZZZZZ", "Kumar");
        assertThat(wrongName.getResponse().getStatus()).isEqualTo(404);
        assertThat(unknown.getResponse().getStatus()).isEqualTo(404);
        String m1 = JsonPath.read(wrongName.getResponse().getContentAsString(), "$.message");
        String m2 = JsonPath.read(unknown.getResponse().getContentAsString(), "$.message");
        assertThat(m1).isEqualTo(m2).isEqualTo("No booking matches this PNR and last name.");
        assertThat(manage("KM4R7T", "").getResponse().getStatus()).isEqualTo(400);
    }

    @Test
    void anyTravellersLastNameWorksForAGroupBooking() throws Exception {
        String body = book(flight(5 * 24 * 60));
        String pnr = JsonPath.read(body, "$.pnr");
        assertThat(manage(pnr, "Shankar").getResponse().getStatus()).isEqualTo(200);
        assertThat(manage(pnr, "rao menon").getResponse().getStatus()).isEqualTo(200);   // multi-word surname
        assertThat(manage(pnr, "Menon").getResponse().getStatus()).isEqualTo(200);
        assertThat(manage(pnr, "Rao").getResponse().getStatus()).isEqualTo(404);         // a middle name is not a last name
    }

    // ── full passenger journey with the token from booking ───────────────────

    @Test
    void bookerManagesTheBookingWithTheTokenFromBooking() throws Exception {
        String body = book(flight(24 * 60));              // check-in window open
        String pnr = JsonPath.read(body, "$.pnr");
        String token = JsonPath.read(body, "$.manageToken");
        long bookingId = ((Number) JsonPath.read(body, "$.bookingId")).longValue();
        long pid = ((Number) JsonPath.read(body, "$.passengers[0].passengerId")).longValue();

        mvc.perform(get("/api/bookings/pnr/" + pnr).header(H, token)).andExpect(status().isOk());
        mvc.perform(post("/api/checkin/" + bookingId + "/passengers/" + pid).header(H, token)).andExpect(status().isOk());
        mvc.perform(post("/api/checkin/" + bookingId).header(H, token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.checkinStatus").value("CHECKED_IN"));
        mvc.perform(post("/api/bookings/pnr/" + pnr + "/cancel").header(H, token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.bookingStatus").value("CANCELLED"));
        // the token of this booking cannot touch someone else's booking
        mvc.perform(post("/api/bookings/pnr/KM4R7T/cancel").header(H, token)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/checkin/1").header(H, token)).andExpect(status().isUnauthorized());
    }

    @Test
    void administratorsNeedNoToken() throws Exception {
        mvc.perform(get("/api/bookings/pnr/VK2F8H").with(user("admin").roles("ADMIN"))).andExpect(status().isOk());
        mvc.perform(get("/api/bookings/pnr/VK2F8H").with(org.springframework.security.test.web.servlet.request
                .SecurityMockMvcRequestPostProcessors.httpBasic("admin", "admin123"))).andExpect(status().isOk());
    }

    // ── tokens, rate limit, error hygiene ────────────────────────────────────

    @Test
    void tokensExpire() {
        Instant start = Instant.parse("2026-12-18T10:00:00Z");
        ManageTokenService issuer = new ManageTokenService("a-test-secret-that-is-at-least-32-chars!", 30,
                Clock.fixed(start, ZoneId.of("UTC")));
        String token = issuer.issue(42, "ABC234");
        assertThat(issuer.verify(token)).contains(new ManageTokenService.Grant(42, "ABC234"));
        ManageTokenService later = new ManageTokenService("a-test-secret-that-is-at-least-32-chars!", 30,
                Clock.fixed(start.plus(Duration.ofMinutes(31)), ZoneId.of("UTC")));
        assertThat(later.verify(token)).isEmpty();
        ManageTokenService otherKey = new ManageTokenService("another-secret-that-is-at-least-32-chars", 30,
                Clock.fixed(start, ZoneId.of("UTC")));
        assertThat(otherKey.verify(token)).isEmpty();
        assertThat(tokens.verify("garbage")).isEmpty();
        assertThat(tokens.verify(null)).isEmpty();
    }

    @Test
    void repeatedWrongLastNamesAreRateLimited() throws Exception {
        for (int i = 0; i < 10; i++) {
            assertThat(manage("KM4R7T", "Guess" + (char) ('A' + i)).getResponse().getStatus()).isEqualTo(404);
        }
        MvcResult blocked = manage("KM4R7T", "Kumar");    // even the right name is refused now
        assertThat(blocked.getResponse().getStatus()).isEqualTo(429);
        assertThat(blocked.getResponse().getContentAsString()).contains("Too many unsuccessful attempts");
        // another client address is not affected
        client = r -> { r.setRemoteAddr("10.99.99.99"); return r; };
        assertThat(manage("KM4R7T", "Kumar").getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void unexpectedErrorsDoNotLeakInternals() {
        var response = new GlobalExceptionHandler().handleGeneral(
                new IllegalStateException("SELECT * FROM users WHERE password = 'x'"));
        Map<String, Object> body = response.getBody();
        assertThat(response.getStatusCode().value()).isEqualTo(500);
        assertThat((String) body.get("message")).startsWith("An unexpected error occurred. Reference: ")
                .doesNotContain("SELECT").doesNotContain("password");
    }
}
