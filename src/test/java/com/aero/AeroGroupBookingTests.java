package com.aero;

import com.aero.service.BoardingVerificationService;
import com.aero.service.BookingService;
import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * AERO booking form with several passengers and seats under one PNR, through
 * the real form endpoint (CSRF + signed-in user), and the downstream features:
 * My Trips, check-in, PDF boarding pass (one page per passenger), QR
 * verification and cancellation. Uses AERO303 (departs 24 h after start-up).
 */
@SpringBootTest
class AeroGroupBookingTests {

    private static final long FLIGHT = 3L;                       // AERO303

    @Autowired private WebApplicationContext context;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private BookingService bookingService;
    @Autowired private BoardingVerificationService verificationService;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    /** Fresh row of seats for each test: "11A", "11B", ... */
    private String[] seats(int n) {
        return TestSeats.free(jdbc, FLIGHT, n);
    }

    private MockHttpServletRequestBuilder form(String[] names, String[] seats) {
        MockHttpServletRequestBuilder b = post("/flights/" + FLIGHT + "/book")
                .with(csrf()).with(user("ganesh").roles("USER"))
                .param("contactEmail", "ganesh@example.com").param("travelClass", "ECONOMY");
        for (int i = 0; i < names.length; i++) {
            b.param("passengerName", names[i]).param("age", String.valueOf(20 + i))
             .param("seatNumber", seats[i])
             .param("mealId", i == 0 ? "1" : "")                    // first passenger orders meal 1
             .param("extraBaggageKg", i == 0 ? "5" : "0")           // and 5 kg extra baggage
             .param("allergyInfo", i == 0 ? "Peanuts, sesame" : "")
             .param("specialInstructions", "");
        }
        return b;
    }

    private String pnrFromFlash(MvcResult r) {
        String msg = (String) r.getFlashMap().get("success");
        assertThat(msg).as("success flash, error was: %s", r.getFlashMap().get("error")).isNotNull();
        return msg.substring(msg.indexOf("AERO"));
    }

    private int occupied(String pnr) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM aero_occupancy o JOIN aero_bookings b ON o.booking_id = b.id " +
                "WHERE b.pnr = ?", Integer.class, pnr);
    }

    @Test
    void bookThreePassengersThroughTheFormUnderOnePnr() throws Exception {
        String[] seats = seats(3);
        MvcResult r = mvc.perform(form(new String[]{"Kumar, Ganesh", "Meena Kumar", "Arjun Kumar"}, seats))
                .andExpect(redirectedUrl("/my-trips")).andReturn();
        String pnr = pnrFromFlash(r);
        assertThat((String) r.getFlashMap().get("success")).contains("3 passenger(s)");

        assertThat(jdbc.queryForList("SELECT bp.full_name FROM booking_passengers bp JOIN aero_bookings b ON bp.booking_id = b.id " +
                "WHERE b.pnr = ? ORDER BY bp.id", String.class, pnr))
                .containsExactly("Kumar, Ganesh", "Meena Kumar", "Arjun Kumar");   // comma kept, not split
        assertThat(occupied(pnr)).isEqualTo(3);
        assertThat(jdbc.queryForList("SELECT br.bag_tag FROM baggage_records br JOIN aero_bookings b ON br.booking_id = b.id " +
                "WHERE b.pnr = ? ORDER BY br.id", String.class, pnr))
                .containsExactly("BG-" + pnr + "-01", "BG-" + pnr + "-02", "BG-" + pnr + "-03");
        assertThat(jdbc.queryForObject("SELECT allergy_info FROM passenger_meal_preferences m JOIN booking_passengers bp " +
                "ON m.booking_passenger_id = bp.id JOIN aero_bookings b ON bp.booking_id = b.id WHERE b.pnr = ?", String.class, pnr))
                .isEqualTo("Peanuts, sesame");

        // total = 3 x fare + meal 1 + 5 kg x extra-baggage rate
        BigDecimal fare = jdbc.queryForObject("SELECT fare FROM aero_flights WHERE id = ?", BigDecimal.class, FLIGHT);
        BigDecimal rate = jdbc.queryForObject("SELECT extra_baggage_rate_per_kg FROM aero_flights WHERE id = ?", BigDecimal.class, FLIGHT);
        BigDecimal meal = jdbc.queryForObject("SELECT price FROM meals WHERE id = 1", BigDecimal.class);
        assertThat(jdbc.queryForObject("SELECT total_amount FROM aero_bookings WHERE pnr = ?", BigDecimal.class, pnr))
                .isEqualByComparingTo(fare.multiply(BigDecimal.valueOf(3)).add(meal).add(rate.multiply(BigDecimal.valueOf(5))));

        // My Trips lists every passenger and seat exactly once
        String trips = mvc.perform(get("/my-trips").with(user("ganesh").roles("USER")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(trips).contains("Kumar, Ganesh, Meena Kumar, Arjun Kumar")
                .contains(String.join(", ", seats));
    }

    @Test
    void anOccupiedSeatRejectsTheWholeGroup() throws Exception {
        String[] seats = seats(3);
        bookingService.createBooking(FLIGHT, "ganesh", "g@example.com", "First Come", 30, seats[1],
                null, null, null, "ECONOMY");
        int bookingsBefore = jdbc.queryForObject("SELECT COUNT(*) FROM aero_bookings", Integer.class);

        MvcResult r = mvc.perform(form(new String[]{"Late One", "Late Two", "Late Three"}, seats))
                .andExpect(redirectedUrl("/flights/" + FLIGHT + "/book")).andReturn();
        assertThat((String) r.getFlashMap().get("error")).contains("Seat " + seats[1] + " is already occupied");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM aero_bookings", Integer.class)).isEqualTo(bookingsBefore);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM aero_occupancy WHERE flight_id = ? AND seat_number IN (?, ?)",
                Integer.class, FLIGHT, seats[0], seats[2])).isZero();
    }

    @Test
    void invalidGroupsAreRejectedWithoutWritingAnything() throws Exception {
        int before = jdbc.queryForObject("SELECT COUNT(*) FROM aero_bookings", Integer.class);
        String[] s = seats(2);
        // same seat twice
        MvcResult dup = mvc.perform(form(new String[]{"Twin One", "Twin Two"}, new String[]{s[0], s[0].toLowerCase()})).andReturn();
        assertThat((String) dup.getFlashMap().get("error")).contains("was selected more than once");
        // a passenger without a seat
        MvcResult missing = mvc.perform(post("/flights/" + FLIGHT + "/book").with(csrf()).with(user("ganesh").roles("USER"))
                .param("contactEmail", "g@example.com").param("passengerName", "A Person", "B Person")
                .param("age", "30", "31").param("seatNumber", s[1])).andReturn();
        assertThat((String) missing.getFlashMap().get("error")).contains("do not match");
        // blank name
        MvcResult blank = mvc.perform(form(new String[]{"Valid Name", "  "}, s)).andReturn();
        assertThat((String) blank.getFlashMap().get("error")).contains("Enter a valid name for passenger 2");
        // too many passengers
        assertThatThrownBy(() -> bookingService.createGroupBooking(FLIGHT, "ganesh", "g@example.com",
                java.util.Collections.nCopies(10, new BookingService.PassengerRequest("X Y", 30, "1A", null, null, null, 0)), "ECONOMY"))
                .hasMessageContaining("between 1 and 3");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM aero_bookings", Integer.class)).isEqualTo(before);
    }

    @Test
    void groupCheckInPdfQrAndCancellationCoverEveryPassenger() throws Exception {
        String[] seats = seats(2);
        String pnr = pnrFromFlash(mvc.perform(form(new String[]{"Pdf Lead", "Pdf Second"}, seats)).andReturn());

        String token = bookingService.checkIn(pnr, LocalDateTime.now());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM booking_passengers bp JOIN aero_bookings b ON bp.booking_id = b.id " +
                "WHERE b.pnr = ? AND bp.checked_in = TRUE", Integer.class, pnr)).isEqualTo(2);

        byte[] pdf = mvc.perform(get("/boarding-pass/" + pnr + "/pdf").with(user("ganesh").roles("USER"))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        PdfReader reader = new PdfReader(pdf);
        assertThat(reader.getNumberOfPages()).isEqualTo(2);
        PdfTextExtractor ex = new PdfTextExtractor(reader);
        assertThat(ex.getTextFromPage(1)).contains("Pdf Lead", seats[0], "BG-" + pnr + "-01", "(1/2)");
        assertThat(ex.getTextFromPage(2)).contains("Pdf Second", seats[1], "BG-" + pnr + "-02", "(2/2)");
        reader.close();

        mvc.perform(get("/boarding-pass/" + pnr).with(user("ganesh").roles("USER"))).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Pdf Lead, Pdf Second")));

        BoardingVerificationService.Result v = verificationService.verify(token, "admin", LocalDateTime.now());
        assertThat(v.outcome()).isEqualTo(BoardingVerificationService.Outcome.VERIFIED);
        assertThat(v.details()).containsEntry("passengers", "Pdf Lead, Pdf Second")
                .containsEntry("seats", String.join(", ", seats));

        // a separate group booking is cancelled: every seat released
        String[] other = seats(3);
        String cancelPnr = pnrFromFlash(mvc.perform(form(new String[]{"Cx One", "Cx Two", "Cx Three"}, other)).andReturn());
        assertThat(occupied(cancelPnr)).isEqualTo(3);
        bookingService.cancelBooking(cancelPnr, "test");
        assertThat(occupied(cancelPnr)).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM aero_bookings WHERE pnr = ?", String.class, cancelPnr))
                .isEqualTo("CANCELLED");
        // released seats can be booked again
        pnrFromFlash(mvc.perform(form(new String[]{"Rebook One"}, new String[]{other[0]})).andReturn());
    }

    @Test
    void singlePassengerFormSubmissionStillWorks() throws Exception {
        String seat = seats(1)[0];
        MvcResult r = mvc.perform(post("/flights/" + FLIGHT + "/book").with(csrf()).with(user("ganesh").roles("USER"))
                        .param("passengerName", "Solo Traveller").param("age", "40").param("contactEmail", "g@example.com")
                        .param("seatNumber", seat).param("mealId", "").param("travelClass", "BUSINESS").param("extraBaggageKg", "0"))
                .andExpect(redirectedUrl("/my-trips")).andReturn();
        String pnr = pnrFromFlash(r);
        assertThat((String) r.getFlashMap().get("success")).isEqualTo("Group booking confirmed for 1 passenger(s). Your PNR is " + pnr);
        assertThat(jdbc.queryForObject("SELECT travel_class FROM aero_bookings WHERE pnr = ?", String.class, pnr)).isEqualTo("BUSINESS");
        assertThat(jdbc.queryForObject("SELECT message FROM notifications WHERE title = ?", String.class, "Booking Confirmed: " + pnr))
                .isEqualTo("Confirmed for AERO303 (Seat " + seat + ", Bag Tag BG-" + pnr + "-01).");
        assertThat(List.of(occupied(pnr))).containsExactly(1);
    }

    @Test
    void currentBookingFormFieldNamesAreAccepted() throws Exception {
        // field names posted by templates/book.html (passengerNames, ages, seatNumbers, ...)
        String[] s = seats(2);
        MvcResult r = mvc.perform(post("/flights/" + FLIGHT + "/book").with(csrf()).with(user("ganesh").roles("USER"))
                        .param("contactEmail", "ganesh@example.com").param("travelClass", "PREMIUM_ECONOMY")
                        .param("passengerNames", "Form One", "Form Two").param("ages", "34", "8")
                        .param("seatNumbers", s[0], s[1]).param("mealIdValues", "2", "")
                        .param("extraBaggageKgs", "0", "3").param("allergyInfos", "", "Milk")
                        .param("specialInstructions", "", ""))
                .andExpect(redirectedUrl("/my-trips")).andReturn();
        String pnr = pnrFromFlash(r);
        assertThat((String) r.getFlashMap().get("success")).contains("2 passenger(s)");
        assertThat(jdbc.queryForList("SELECT bp.full_name FROM booking_passengers bp JOIN aero_bookings b ON bp.booking_id = b.id " +
                "WHERE b.pnr = ? ORDER BY bp.id", String.class, pnr)).containsExactly("Form One", "Form Two");
        assertThat(occupied(pnr)).isEqualTo(2);
    }

    @Test
    void seatsOutsideTheCabinUnavailableMealsAndTooManyPassengersAreRejected() throws Exception {
        String[] s = seats(1);
        MvcResult outside = mvc.perform(form(new String[]{"Back Row"}, new String[]{"6A"})).andReturn();
        assertThat((String) outside.getFlashMap().get("error")).isEqualTo("Choose a valid seat for passenger 1.");
        jdbc.update("UPDATE meals SET available = FALSE WHERE id = 1");
        try {
            MvcResult meal = mvc.perform(form(new String[]{"Meal Person"}, s)).andReturn();   // form() orders meal 1
            assertThat((String) meal.getFlashMap().get("error")).isEqualTo("Selected meal is unavailable for passenger 1.");
        } finally {
            jdbc.update("UPDATE meals SET available = TRUE WHERE id = 1");
        }
        String[] four = seats(4);
        MvcResult tooMany = mvc.perform(form(new String[]{"P One", "P Two", "P Three", "P Four"}, four)).andReturn();
        assertThat((String) tooMany.getFlashMap().get("error")).isEqualTo("Please select between 1 and 3 passengers.");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM aero_occupancy WHERE flight_id = ? AND seat_number IN (?,?,?,?,?)",
                Integer.class, FLIGHT, s[0], four[0], four[1], four[2], four[3])).isZero();
    }

    @Test
    void bookingPageRendersTheMultiPassengerForm() throws Exception {
        mvc.perform(get("/flights/" + FLIGHT + "/book").with(user("ganesh").roles("USER")))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("id=\"passengerCount\"")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("name=\"passengerNames\"")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("name=\"seatNumbers\"")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("3 Passengers")));
    }
}
