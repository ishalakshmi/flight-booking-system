package com.aero;

import com.aero.service.BookingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.time.LocalDateTime;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * AERO booking actions belong to the booking's owner: other signed-in users
 * cannot check in, cancel or open the boarding pass (answered like an unknown
 * PNR); ADMIN can; anonymous users are sent to the login page.
 */
@SpringBootTest
class AeroOwnershipTests {

    private static final AtomicInteger ROW = new AtomicInteger(20);

    @Autowired private WebApplicationContext context;
    @Autowired private BookingService bookingService;
    @Autowired private JdbcTemplate jdbc;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    private String ganeshBooking() {
        return bookingService.createBooking(3L, "ganesh", "ganesh@example.com", "Owner Test", 30,
                ROW.getAndIncrement() + "A", null, null, null, "ECONOMY");
    }

    private String bookingStatus(String pnr) {
        return jdbc.queryForObject("SELECT status FROM aero_bookings WHERE pnr = ?", String.class, pnr);
    }

    @Test
    void newPnrsUseTheLongerAlphabet() {
        assertThat(ganeshBooking()).matches("^AERO[A-HJ-NP-Z2-9]{6}$");
    }

    @Test
    void anotherUserCannotCheckInCancelOrOpenTheBoardingPass() throws Exception {
        String pnr = ganeshBooking();
        MvcResult ci = mvc.perform(post("/bookings/" + pnr + "/checkin").with(csrf()).with(user("mallory").roles("USER")))
                .andExpect(redirectedUrl("/my-trips")).andReturn();
        assertThat(ci.getFlashMap().get("error")).isEqualTo("Booking not found.");
        MvcResult cx = mvc.perform(post("/bookings/" + pnr + "/cancel").with(csrf()).with(user("mallory").roles("USER")))
                .andExpect(redirectedUrl("/my-trips")).andReturn();
        assertThat(cx.getFlashMap().get("error")).isEqualTo("Booking not found.");
        assertThat(bookingStatus(pnr)).isEqualTo("CONFIRMED");

        bookingService.checkIn(pnr, LocalDateTime.now());
        mvc.perform(get("/boarding-pass/" + pnr).with(user("mallory").roles("USER"))).andExpect(status().isNotFound());
        mvc.perform(get("/boarding-pass/" + pnr + "/pdf").with(user("mallory").roles("USER"))).andExpect(status().isNotFound());
        // anonymous visitors must sign in first
        mvc.perform(get("/boarding-pass/" + pnr)).andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrlPattern("**/login"));
        mvc.perform(get("/boarding-pass/" + pnr + "/pdf")).andExpect(status().is3xxRedirection());
    }

    @Test
    void theOwnerAndAdministratorsCanAct() throws Exception {
        String pnr = ganeshBooking();
        MvcResult ci = mvc.perform(post("/bookings/" + pnr + "/checkin").with(csrf()).with(user("ganesh").roles("USER")))
                .andReturn();
        assertThat((String) ci.getFlashMap().get("success")).startsWith("Check-in complete");
        assertThat(bookingStatus(pnr)).isEqualTo("CHECKED_IN");
        mvc.perform(get("/boarding-pass/" + pnr).with(user("ganesh").roles("USER"))).andExpect(status().isOk());
        mvc.perform(get("/boarding-pass/" + pnr + "/pdf").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk()).andExpect(content().contentType("application/pdf"));

        String other = ganeshBooking();
        MvcResult cx = mvc.perform(post("/bookings/" + other + "/cancel").with(csrf()).with(user("admin").roles("ADMIN")))
                .andReturn();
        assertThat((String) cx.getFlashMap().get("success")).contains("cancelled");
        assertThat(bookingStatus(other)).isEqualTo("CANCELLED");
    }
}
