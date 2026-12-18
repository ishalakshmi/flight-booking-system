package com.aero;

import com.aero.service.BookingService;
import com.aero.service.PublicUrlService;
import com.aero.service.QrCodeService;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Boarding-pass QR codes open the ticket verification page: the QR code (as
 * embedded in the PDF) holds APP_BASE_URL + /bp/{token}; GET /bp/{token} is
 * public and read-only (VALID / INVALID with the details printed on the pass);
 * confirming boarding is ADMIN only; the gate scanner accepts the URL.
 */
@SpringBootTest(classes = AeroApplication.class, properties = "aero.public-base-url=https://fly.example.com/")
class TicketVerificationTests {

    private static final String BASE = "https://fly.example.com";
    private static final AtomicInteger SEQ = new AtomicInteger(1);

    @Autowired private WebApplicationContext context;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private QrCodeService qr;
    @Autowired private BookingService aeroBookings;
    private MockMvc mvc;

    @BeforeEach
    public void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    private static RequestPostProcessor from(String ip) {
        return req -> { req.setRemoteAddr(ip); return req; };
    }

    /** Confirmed + checked-in FlightBooking booking (2 passengers) on a HYD → GOI flight in 5 hours. */
    private long[] checkedInFlightBooking() throws Exception {
        String number = "TV" + String.format("%04d", SEQ.getAndIncrement());
        LocalDateTime dep = LocalDateTime.now().plusHours(5).truncatedTo(ChronoUnit.MINUTES);
        jdbc.update("INSERT INTO flights (flight_number, source, destination, departure_time, arrival_time, total_seats, " +
                        "available_seats, price, seat_layout, source_code, destination_code) " +
                        "VALUES (?,'Hyderabad','Goa',?,?,60,60,3000,'ABC-DEF','HYD','GOI')",
                number, Timestamp.valueOf(dep), Timestamp.valueOf(dep.plusHours(1)));
        long flightId = jdbc.queryForObject("SELECT flight_id FROM flights WHERE flight_number = ?", Long.class, number);
        String body = mvc.perform(post("/api/bookings").with(user("admin").roles("ADMIN")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"private.traveller@example.com\",\"phone\":\"9811122233\",\"flightId\":" + flightId +
                                ",\"passengers\":[{\"passengerName\":\"Nila Varghese\",\"seatNumber\":\"A3\"}," +
                                "{\"passengerName\":\"Joel Varghese\",\"seatNumber\":\"B3\"}]}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        long bookingId = ((Number) JsonPath.read(body, "$.bookingId")).longValue();
        mvc.perform(post("/api/checkin/" + bookingId).with(user("admin").roles("ADMIN"))).andExpect(status().isOk());
        return new long[]{bookingId, flightId};
    }

    private List<String> tokens(long bookingId) {
        return jdbc.queryForList("SELECT boarding_token FROM passengers WHERE booking_id = ? ORDER BY passenger_id",
                String.class, bookingId);
    }

    private String pnr(long bookingId) {
        return jdbc.queryForObject("SELECT pnr FROM bookings WHERE booking_id = ?", String.class, bookingId);
    }

    @Test
    void qrCodesInThePdfAndThePngOpenTheVerificationPageOfTheConfiguredHost() throws Exception {
        long bookingId = checkedInFlightBooking()[0];
        String pnr = pnr(bookingId);
        List<String> tokens = tokens(bookingId);

        byte[] pdf = mvc.perform(get("/api/bookings/pnr/" + pnr + "/boarding-pass.pdf").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        // exactly the codes printed on the pass, one per passenger, each the verification URL of its own token
        assertThat(PdfQrCodes.decodeAll(pdf)).containsExactly(BASE + "/bp/" + tokens.get(0), BASE + "/bp/" + tokens.get(1));

        long pid = jdbc.queryForObject("SELECT MIN(passenger_id) FROM passengers WHERE booking_id = ?", Long.class, bookingId);
        byte[] png = mvc.perform(get("/api/bookings/pnr/" + pnr + "/passengers/" + pid + "/qr.png").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        assertThat(qr.decode(png)).contains(BASE + "/bp/" + tokens.get(0));
    }

    @Test
    void anyoneCanCheckAPassButOnlyStaffCanConfirmBoardingAndASecondUseIsInvalid() throws Exception {
        long bookingId = checkedInFlightBooking()[0];
        String pnr = pnr(bookingId);
        String token = tokens(bookingId).get(0);

        // a phone camera opens the URL: public, read-only, VALID with the details of this passenger only
        String html = mvc.perform(get("/bp/" + token).with(from("10.1.0.1")))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("X-Robots-Tag", containsString("noindex")))
                .andReturn().getResponse().getContentAsString();
        assertThat(html).contains(">VALID<", "Nila Varghese", pnr, "HYD – Hyderabad", "GOI – Goa", "A3", "Not yet boarded")
                .doesNotContain("Joel Varghese", "private.traveller@example.com", "9811122233", "Confirm boarding");
        assertThat(jdbc.queryForObject("SELECT boarded_at FROM passengers WHERE boarding_token = ?", Timestamp.class, token)).isNull();

        // confirming boarding: not for anonymous visitors or passengers
        mvc.perform(post("/bp/" + token + "/board").with(csrf())).andExpect(status().is3xxRedirection());
        mvc.perform(post("/bp/" + token + "/board").with(csrf()).with(user("ganesh").roles("USER"))).andExpect(status().isForbidden());
        mvc.perform(post("/bp/" + token + "/board").with(user("admin").roles("ADMIN"))).andExpect(status().isForbidden()); // no CSRF
        assertThat(jdbc.queryForObject("SELECT boarded_at FROM passengers WHERE boarding_token = ?", Timestamp.class, token)).isNull();

        // gate staff signed in on the phone see the button and confirm
        mvc.perform(get("/bp/" + token).with(user("admin").roles("ADMIN")).with(from("10.1.0.1")))
                .andExpect(content().string(containsString("Confirm boarding")));
        mvc.perform(post("/bp/" + token + "/board").with(csrf()).with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("VERIFIED")))
                .andExpect(content().string(containsString("Boarded at")));
        assertThat(jdbc.queryForObject("SELECT boarded_by FROM passengers WHERE boarding_token = ?", String.class, token)).isEqualTo("admin");

        // the same pass again: INVALID – already used
        mvc.perform(get("/bp/" + token).with(from("10.1.0.1")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(">INVALID<")))
                .andExpect(content().string(containsString("Already used")));
        mvc.perform(post("/bp/" + token + "/board").with(csrf()).with(user("admin").roles("ADMIN")))
                .andExpect(content().string(containsString("ALREADY_VERIFIED")));
    }

    @Test
    void gateScannerAcceptsTheVerificationUrlFromAnyHostAndOldBareTokens() throws Exception {
        long bookingId = checkedInFlightBooking()[0];
        List<String> tokens = tokens(bookingId);
        mvc.perform(post("/api/admin/boarding/scan").with(user("admin").roles("ADMIN")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"http://192.168.1.20:8080/bp/" + tokens.get(0) + "\"}"))
                .andExpect(jsonPath("$.outcome").value("VERIFIED"))
                .andExpect(jsonPath("$.code").value(not(containsString(tokens.get(0)))));   // never echoed in full
        mvc.perform(post("/api/admin/boarding/scan").with(user("admin").roles("ADMIN")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + tokens.get(1) + "\"}"))
                .andExpect(jsonPath("$.outcome").value("VERIFIED"));
        mvc.perform(post("/api/admin/boarding/scan").with(user("admin").roles("ADMIN")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"https://evil.example/bp/FBP-AAAAAAAAAAAAAAAAAAAAAAAA\"}"))
                .andExpect(jsonPath("$.outcome").value("INVALID"));
    }

    @Test
    void cancelledExpiredUnknownAndMalformedPassesAreInvalid() throws Exception {
        long[] cancelled = checkedInFlightBooking();
        String cancelledToken = tokens(cancelled[0]).get(0);
        jdbc.update("UPDATE bookings SET booking_status = 'CANCELLED', cancelled_at = CURRENT_TIMESTAMP WHERE booking_id = ?", cancelled[0]);
        mvc.perform(get("/bp/" + cancelledToken).with(from("10.2.0.1")))
                .andExpect(content().string(containsString(">INVALID<")))
                .andExpect(content().string(containsString("is cancelled")))
                .andExpect(content().string(not(containsString("Confirm boarding"))));

        long[] departed = checkedInFlightBooking();
        String departedToken = tokens(departed[0]).get(0);
        LocalDateTime past = LocalDateTime.now().minusHours(1);
        jdbc.update("UPDATE flights SET departure_time = ?, arrival_time = ? WHERE flight_id = ?",
                Timestamp.valueOf(past), Timestamp.valueOf(past.plusHours(1)), departed[1]);
        mvc.perform(get("/bp/" + departedToken).with(user("admin").roles("ADMIN")).with(from("10.2.0.1")))
                .andExpect(content().string(containsString(">INVALID<")))
                .andExpect(content().string(containsString("Expired")))
                .andExpect(content().string(not(containsString("Confirm boarding"))));

        mvc.perform(get("/bp/FBP-ZZZZZZZZZZZZZZZZZZZZZZZZ").with(from("10.2.0.1")))
                .andExpect(status().isNotFound()).andExpect(content().string(containsString(">INVALID<")));
        mvc.perform(get("/bp/not-a-token<script>").with(from("10.2.0.1")))
                .andExpect(status().isNotFound()).andExpect(content().string(not(containsString("<script>"))));
    }

    @Test
    void lookupsAreRateLimitedPerAddress() throws Exception {
        for (int i = 0; i < 30; i++) {
            mvc.perform(get("/bp/FBP-ZZZZZZZZZZZZZZZZZZZZZZZZ").with(from("10.3.0.9"))).andExpect(status().isNotFound());
        }
        mvc.perform(get("/bp/FBP-ZZZZZZZZZZZZZZZZZZZZZZZZ").with(from("10.3.0.9"))).andExpect(status().isTooManyRequests());
        mvc.perform(get("/bp/FBP-ZZZZZZZZZZZZZZZZZZZZZZZZ").with(from("10.3.0.10"))).andExpect(status().isNotFound());
    }

    @Test
    void aeroBoardingPassQrOpensTheSameVerificationPage() throws Exception {
        long aircraft = jdbc.queryForObject("SELECT MIN(id) FROM aircraft", Long.class);
        String number = "ATV" + SEQ.getAndIncrement();
        LocalDateTime dep = LocalDateTime.now().plusHours(6).truncatedTo(ChronoUnit.MINUTES);
        jdbc.update("INSERT INTO aero_flights (flight_number, airline, aircraft_id, origin_code, destination_code, depart_at, " +
                        "arrive_at, fare, capacity) VALUES (?, 'AERO Airways', ?, 'MAA', 'CCU', ?, ?, 4000, 30)",
                number, aircraft, Timestamp.valueOf(dep), Timestamp.valueOf(dep.plusHours(2)));
        long flightId = jdbc.queryForObject("SELECT id FROM aero_flights WHERE flight_number = ?", Long.class, number);
        String pnr = aeroBookings.createGroupBooking(flightId, "ganesh", "ganesh@example.com",
                List.of(new BookingService.PassengerRequest("Asha Pillai", 34, "2C", null, null, null, 0)), "ECONOMY");
        String token = aeroBookings.checkIn(pnr, LocalDateTime.now());

        byte[] pdf = mvc.perform(get("/boarding-pass/" + pnr + "/pdf").with(user("ganesh").roles("USER")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        assertThat(PdfQrCodes.decodeAll(pdf)).containsOnly(BASE + "/bp/" + token);

        mvc.perform(get("/bp/" + token).with(from("10.4.0.1")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(">VALID<")))
                .andExpect(content().string(containsString("Asha Pillai")))
                .andExpect(content().string(containsString("MAA – Chennai")))
                .andExpect(content().string(containsString("CCU – Kolkata")))
                .andExpect(content().string(containsString("2C")));

        // the AERO gate page accepts the scanned URL too
        mvc.perform(post("/admin/verify").with(csrf()).with(user("admin").roles("ADMIN")).param("token", BASE + "/bp/" + token))
                .andExpect(status().isOk()).andExpect(content().string(containsString("VERIFIED")));
        mvc.perform(get("/bp/" + token).with(from("10.4.0.1")))
                .andExpect(content().string(containsString(">INVALID<")))
                .andExpect(content().string(containsString("Already used")));
    }

    @Test
    void tokensAreExtractedFromScannedUrlsAndBareCodes() {
        assertThat(PublicUrlService.tokenFromScan(" https://fly.example.com/bp/FBP-ABC?utm=x#top ")).isEqualTo("FBP-ABC");
        assertThat(PublicUrlService.tokenFromScan("http://10.0.0.5:8080/app/bp/AERO-BP-K1-ABCDEF12/")).isEqualTo("AERO-BP-K1-ABCDEF12");
        assertThat(PublicUrlService.tokenFromScan("FBP-ABCDEF")).isEqualTo("FBP-ABCDEF");
        assertThat(PublicUrlService.tokenFromScan(null)).isEmpty();
        assertThat(new PublicUrlService("https://fly.example.com/").ticketVerificationUrl("FBP-X")).isEqualTo("https://fly.example.com/bp/FBP-X");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new PublicUrlService("fly.example.com"))
                .isInstanceOf(IllegalStateException.class);
    }
}
