package com.aero;

import com.aero.service.BoardingVerificationService;
import com.aero.service.BookingService;
import com.aero.service.QrCodeService;
import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.sql.Timestamp;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * AERO requirements 8-10: PDF boarding pass, QR generation, QR scanning and
 * verification at the gate – through the real security chain.
 */
@SpringBootTest
class AeroBoardingFeaturesTests {


    @Autowired private WebApplicationContext context;
    @Autowired private BookingService bookingService;
    @Autowired private QrCodeService qrCodeService;
    @Autowired private JdbcTemplate jdbc;
    private MockMvc mvc;

    @BeforeEach
    public void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    /** Books a seat on AERO101 (departs 3 h after start-up, check-in open) and checks in. Returns [pnr, token]. */
    private String[] bookAndCheckIn(String name) {
        String seat = TestSeats.free(jdbc, 1L, 1)[0];
        String pnr = bookingService.createBooking(1L, "ganesh", "ganesh@example.com", name, 30, seat,
                null, null, null, "ECONOMY");
        String token = bookingService.checkIn(pnr, LocalDateTime.now());
        return new String[]{pnr, token};
    }

    private BoardingVerificationService.Result verifyUpload(byte[] image) throws Exception {
        MvcResult r = mvc.perform(multipart("/admin/verify")
                        .file(new MockMultipartFile("qrImage", "qr.png", "image/png", image))
                        .with(csrf()).with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(view().name("verify"))
                .andReturn();
        return (BoardingVerificationService.Result) java.util.Objects.requireNonNull(r.getModelAndView(),
                "verify page returned no model").getModel().get("result");
    }

    private BoardingVerificationService.Result verifyText(String token) throws Exception {
        MvcResult r = mvc.perform(post("/admin/verify").param("token", token)
                        .with(csrf()).with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk()).andReturn();
        return (BoardingVerificationService.Result) java.util.Objects.requireNonNull(r.getModelAndView(),
                "verify page returned no model").getModel().get("result");
    }

    // ── Requirement 8: PDF boarding pass ─────────────────────────────────────

    @Test
    void pdfBoardingPassContainsPassengerFlightPnrSeatAndBoardingInfo() throws Exception {
        String pnr = bookAndCheckIn("Priya Raman")[0];
        String seat = jdbc.queryForObject("SELECT bp.seat_number FROM booking_passengers bp JOIN aero_bookings b " +
                "ON bp.booking_id = b.id WHERE b.pnr = ?", String.class, pnr);

        MvcResult r = mvc.perform(get("/boarding-pass/" + pnr + "/pdf").with(user("ganesh").roles("USER")))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_PDF))
                .andExpect(header().string("Content-Disposition",
                        "attachment; filename=\"AERO-boarding-pass-" + pnr + ".pdf\""))
                .andReturn();
        byte[] pdf = r.getResponse().getContentAsByteArray();
        assertThat(new String(pdf, 0, 5)).isEqualTo("%PDF-");

        String text;
        try (PdfReader reader = new PdfReader(pdf)) {
            assertThat(reader.getNumberOfPages()).isEqualTo(1);
            text = new PdfTextExtractor(reader).getTextFromPage(1);
        }
        assertThat(text).contains("Priya Raman", pnr, "AERO101", "MAA", "DEL", seat, "A04", "BOARDING", "GATE",
                "CHECKED IN", "BG-" + pnr + "-01");
    }

    @Test
    void pdfHasOnePagePerPassengerOfTheBooking() throws Exception {
        String pnr = bookAndCheckIn("Lead Passenger")[0];
        Long bookingId = jdbc.queryForObject("SELECT id FROM aero_bookings WHERE pnr = ?", Long.class, pnr);
        jdbc.update("INSERT INTO booking_passengers (booking_id, full_name, age, seat_number, checked_in) " +
                "VALUES (?, 'Second Passenger', 12, '29F', TRUE)", bookingId);

        byte[] pdf = mvc.perform(get("/boarding-pass/" + pnr + "/pdf").with(user("ganesh").roles("USER")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        try (PdfReader reader = new PdfReader(pdf)) {
            assertThat(reader.getNumberOfPages()).isEqualTo(2);
            PdfTextExtractor ex = new PdfTextExtractor(reader);
            assertThat(ex.getTextFromPage(1)).contains("Lead Passenger").doesNotContain("Second Passenger");
            assertThat(ex.getTextFromPage(2)).contains("Second Passenger", "29F", "(2/2)");
        }
    }

    @Test
    void pdfIsOnlyIssuedAfterCheckIn() throws Exception {
        String pnr = bookingService.createBooking(1L, "ganesh", "ganesh@example.com", "Not Yet", 30,
                TestSeats.free(jdbc, 1L, 1)[0], null, null, null, "ECONOMY");
        mvc.perform(get("/boarding-pass/" + pnr + "/pdf").with(user("ganesh").roles("USER")))
                .andExpect(status().isConflict())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("after check-in")));
        mvc.perform(get("/boarding-pass/AERONOPE00/pdf").with(user("ganesh").roles("USER"))).andExpect(status().isNotFound());
    }

    @Test
    void htmlBoardingPassStillWorksAndLinksToPdf() throws Exception {
        String pnr = bookAndCheckIn("Html Pass")[0];
        mvc.perform(get("/boarding-pass/" + pnr).with(user("ganesh").roles("USER")))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("data:image/png;base64,")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("/boarding-pass/" + pnr + "/pdf")));
    }

    // ── Requirement 9: QR generation ─────────────────────────────────────────

    @Test
    void qrCodeEncodesTheCheckInTokenOfTheBooking() {
        String[] b = bookAndCheckIn("Qr Owner");
        assertThat(b[1]).startsWith("AERO-BP-" + b[0] + "-");
        byte[] png = qrCodeService.generateQrPng(b[1], 300);
        assertThat(png).startsWith(0x89, 'P', 'N', 'G');
        assertThat(qrCodeService.decode(png)).contains(b[1]);                 // round trip
        assertThat(qrCodeService.generateQrBase64(b[1], 200)).isNotBlank();   // existing API unchanged
    }

    // ── Requirement 10: QR scanning and verification ─────────────────────────

    @Test
    void scanningAValidBoardingPassVerifiesItOnceAndRejectsDuplicates() throws Exception {
        String[] b = bookAndCheckIn("Gate Passenger");
        byte[] qr = qrCodeService.generateQrPng(b[1], 300);

        BoardingVerificationService.Result first = verifyUpload(qr);
        assertThat(first.outcome()).isEqualTo(BoardingVerificationService.Outcome.VERIFIED);
        assertThat(first.details()).containsEntry("pnr", b[0]).containsEntry("passengers", "Gate Passenger")
                .containsEntry("verifiedBy", "admin");
        assertThat(jdbc.queryForObject("SELECT verified_by FROM checkins WHERE qr_token = ?", String.class, b[1]))
                .isEqualTo("admin");

        assertThat(verifyUpload(qr).outcome()).isEqualTo(BoardingVerificationService.Outcome.ALREADY_VERIFIED);
        assertThat(verifyText(b[1]).outcome()).isEqualTo(BoardingVerificationService.Outcome.ALREADY_VERIFIED);
    }

    @Test
    void invalidQrCodesAreRejected() throws Exception {
        assertThat(verifyText("hello world").outcome()).isEqualTo(BoardingVerificationService.Outcome.INVALID);
        assertThat(verifyText("AERO-BP-AERO000000-ABCDEFGH").outcome())          // right format, no such check-in
                .isEqualTo(BoardingVerificationService.Outcome.INVALID);
        assertThat(verifyUpload(qrCodeService.generateQrPng("https://example.com/not-a-pass", 300)).outcome())
                .isEqualTo(BoardingVerificationService.Outcome.INVALID);
        BoardingVerificationService.Result notImage = verifyUpload("not an image".getBytes());
        assertThat(notImage.outcome()).isEqualTo(BoardingVerificationService.Outcome.INVALID);
        assertThat(notImage.message()).contains("No readable QR code");
    }

    @Test
    void cancelledBookingsAndDepartedFlightsAreRejected() throws Exception {
        String[] cancelled = bookAndCheckIn("Cancelled After Checkin");
        bookingService.cancelBooking(cancelled[0], "test");
        BoardingVerificationService.Result r = verifyText(cancelled[1]);
        assertThat(r.outcome()).isEqualTo(BoardingVerificationService.Outcome.REJECTED);
        assertThat(r.message()).contains("cancelled");

        String[] departed = bookAndCheckIn("Missed Flight");
        // move only this booking onto a flight that has already departed
        jdbc.update("INSERT INTO aero_flights (flight_number, airline, aircraft_id, origin_code, destination_code, " +
                        "depart_at, arrive_at, gate, fare, capacity) VALUES ('AEROGONE', 'AERO Airways', 1, 'MAA', 'DEL', ?, ?, 'Z9', 1000, 30)",
                Timestamp.valueOf(LocalDateTime.now().minusHours(1)), Timestamp.valueOf(LocalDateTime.now().plusHours(1)));
        jdbc.update("UPDATE aero_bookings SET flight_id = (SELECT id FROM aero_flights WHERE flight_number = 'AEROGONE') " +
                "WHERE pnr = ?", departed[0]);
        BoardingVerificationService.Result d = verifyText(departed[1]);
        assertThat(d.outcome()).isEqualTo(BoardingVerificationService.Outcome.REJECTED);
        assertThat(d.message()).contains("departed");
    }

    @Test
    void verificationPageIsAdminOnlyAndCsrfProtected() throws Exception {
        mvc.perform(get("/admin/verify")).andExpect(status().is3xxRedirection());
        mvc.perform(get("/admin/verify").with(user("ganesh").roles("USER"))).andExpect(status().isForbidden());
        mvc.perform(get("/admin/verify").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Boarding Pass QR Verification")));
        mvc.perform(post("/admin/verify").param("token", "x").with(user("admin").roles("ADMIN")))
                .andExpect(status().isForbidden());   // no CSRF token
    }
}
