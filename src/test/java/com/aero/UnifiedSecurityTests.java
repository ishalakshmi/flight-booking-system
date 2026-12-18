package com.aero;

import com.aero.config.AdminAccountInitializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.authenticated;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.unauthenticated;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Unified security for AERO pages, FlightBooking pages and the REST API,
 * with the real filter chains, users table and BCrypt encoder.
 */
@SpringBootTest
class UnifiedSecurityTests {

    @Autowired private WebApplicationContext context;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PasswordEncoder passwordEncoder;
    private MockMvc mvc;

    @BeforeEach
    public void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    // ── /api/admin/** : 401 / 403 / 200 ──────────────────────────────────────

    @Test
    void unauthenticatedAdminApiRequestsGet401() throws Exception {
        for (String url : List.of("/api/admin/dashboard", "/api/admin/flights", "/api/admin/bookings")) {
            mvc.perform(get(url))
                    .andExpect(status().isUnauthorized())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                    .andExpect(jsonPath("$.status").value(401))
                    .andExpect(jsonPath("$.message", containsString("sign in")))
                    .andExpect(header().doesNotExist("WWW-Authenticate"));   // no browser password pop-up
        }
    }

    @Test
    void normalUserAdminApiRequestsGet403() throws Exception {
        mvc.perform(get("/api/admin/dashboard").with(user("ganesh").roles("USER")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.message", containsString("ADMIN")));
        // real credentials of the seeded USER account
        mvc.perform(get("/api/admin/dashboard").with(httpBasic("ganesh", "user123")))
                .andExpect(status().isForbidden());
    }

    @Test
    void adminGetsAdminApiResponses() throws Exception {
        mvc.perform(get("/api/admin/dashboard").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalFlights").isNumber());
        // real credentials checked against the BCrypt hash in the users table
        mvc.perform(get("/api/admin/bookings").with(httpBasic("admin", "admin123")))
                .andExpect(status().isOk());
        mvc.perform(get("/api/admin/flights").with(httpBasic("admin", "wrong-password")))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void otherPersonalDataAndOperatorEndpointsNeedAdmin() throws Exception {
        mvc.perform(get("/api/bookings")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/bookings/1")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/bookings/1/cancel")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/flights/1/manifest")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/flights/1/manifest").with(user("ganesh").roles("USER"))).andExpect(status().isForbidden());

        mvc.perform(get("/api/bookings").with(user("admin").roles("ADMIN"))).andExpect(status().isOk());
        mvc.perform(get("/api/flights/1/manifest").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.flight.flightNumber").value("AI101"));
    }

    // ── public passenger APIs stay public ────────────────────────────────────

    @Test
    void publicPassengerApisRemainAccessibleWithoutLogin() throws Exception {
        mvc.perform(get("/api/flights")).andExpect(status().isOk());
        mvc.perform(get("/api/flights/search").param("source", "Mumbai")).andExpect(status().isOk());
        mvc.perform(get("/api/flights/1")).andExpect(status().isOk());
        mvc.perform(get("/api/flights/1/seats")).andExpect(status().isOk());
        // PNR lookup is self-service after PNR + last-name verification (ManageBookingSecurityTests)
        mvc.perform(post("/api/bookings/manage").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pnr\":\"KM4R7T\",\"lastName\":\"Kumar\"}"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/occupancy/1")).andExpect(status().isOk());
        // own flight departing in 5 days: the test must not depend on a seed flight's schedule
        java.time.LocalDateTime dep = java.time.LocalDateTime.now().plusDays(5).withNano(0);
        jdbc.update("INSERT INTO flights (flight_number, source, destination, departure_time, arrival_time, " +
                        "total_seats, available_seats, price, seat_layout) VALUES ('SEC001','SecA','SecB',?,?,60,60,1000,'ABC-DEF')",
                java.sql.Timestamp.valueOf(dep), java.sql.Timestamp.valueOf(dep.plusHours(2)));
        long flightId = jdbc.queryForObject("SELECT flight_id FROM flights WHERE flight_number = 'SEC001'", Long.class);
        mvc.perform(post("/api/bookings").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"public@example.com\",\"phone\":\"9876512345\",\"flightId\":" + flightId + "," +
                                 "\"passengers\":[{\"passengerName\":\"Public One\",\"seatNumber\":\"F2\"}," +
                                 "{\"passengerName\":\"Public Two\",\"seatNumber\":\"E2\"}]}"))
                .andExpect(status().isUnauthorized());   // direct booking (no payment): staff only
        // the website flow: a price quote is public, the checkout (seat hold + payment) needs an account
        mvc.perform(post("/api/checkout/quote").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"flightId\":" + flightId + ",\"meals\":[\"VEG\",\"NONE\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2350.0));   // 2 x 1000 + VEG 250 + 5 % of 2000
        mvc.perform(post("/api/checkout").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/pricing")).andExpect(status().isOk()).andExpect(jsonPath("$.meals.length()").value(3));
    }

    // ── passwords: BCrypt only ───────────────────────────────────────────────

    @Test
    void passwordsAreStoredAsBcryptHashes() {
        List<String> stored = jdbc.queryForList("SELECT password FROM users", String.class);
        assertThat(stored).isNotEmpty().allSatisfy(p -> assertThat(p).startsWith("{bcrypt}$2"));
        assertThat(stored).noneMatch(p -> p.contains("{noop}") || p.contains("admin123") || p.contains("user123"));
        String adminHash = jdbc.queryForObject("SELECT password FROM users WHERE username = 'admin'", String.class);
        assertThat(passwordEncoder.matches("admin123", adminHash)).isTrue();
        assertThat(passwordEncoder.matches("wrong", adminHash)).isFalse();
        // plain-text {noop} passwords are not accepted by the encoder
        assertThatThrownBy(() -> passwordEncoder.matches("x", "{noop}x")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void adminAccountCanBeBootstrappedFromEnvironmentWithBcrypt() throws Exception {
        new AdminAccountInitializer(jdbc, passwordEncoder, "ops-admin", "a-long-ops-password-42")
                .run(new DefaultApplicationArguments());
        String hash = jdbc.queryForObject("SELECT password FROM users WHERE username = 'ops-admin'", String.class);
        assertThat(hash).startsWith("{bcrypt}$2").doesNotContain("a-long-ops-password-42");
        assertThat(jdbc.queryForObject("SELECT role FROM users WHERE username = 'ops-admin'", String.class))
                .isEqualTo("ADMIN");
        mvc.perform(get("/api/admin/dashboard").with(httpBasic("ops-admin", "a-long-ops-password-42")))
                .andExpect(status().isOk());

        assertThatThrownBy(() -> new AdminAccountInitializer(jdbc, passwordEncoder, "weak-admin", "short")
                .run(new DefaultApplicationArguments()))
                .hasMessageContaining("at least 12 characters");
        // nothing configured -> nothing happens
        new AdminAccountInitializer(jdbc, passwordEncoder, "", "").run(new DefaultApplicationArguments());
    }

    // ── AERO form login, logout and admin pages (existing behaviour) ─────────

    @Test
    void aeroFormLoginWithBcryptPasswords() throws Exception {
        mvc.perform(formLogin("/login").user("admin").password("admin123"))
                .andExpect(authenticated().withUsername("admin").withRoles("ADMIN"))
                .andExpect(redirectedUrl("/"));
        mvc.perform(formLogin("/login").user("ganesh").password("user123"))
                .andExpect(authenticated().withRoles("USER"));
        mvc.perform(formLogin("/login").user("admin").password("nope"))
                .andExpect(unauthenticated())
                .andExpect(redirectedUrl("/login?error=true"));
        mvc.perform(post("/logout").with(csrf()).with(user("admin").roles("ADMIN")))
                .andExpect(redirectedUrl("/"));
    }

    @Test
    void aeroPagesKeepTheirAccessRules() throws Exception {
        mvc.perform(get("/")).andExpect(status().isOk());
        mvc.perform(get("/flights/search")).andExpect(status().isOk());
        mvc.perform(get("/login")).andExpect(status().isOk());
        mvc.perform(get("/my-trips")).andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrlPattern("**/login"));
        mvc.perform(get("/admin")).andExpect(status().is3xxRedirection());
        mvc.perform(get("/admin").with(user("ganesh").roles("USER"))).andExpect(status().isForbidden());
        mvc.perform(get("/admin").with(user("admin").roles("ADMIN"))).andExpect(status().isOk());
        // AERO pages still require CSRF tokens on forms
        mvc.perform(post("/bookings/AEROXXXX/cancel").with(user("ganesh").roles("USER")))
                .andExpect(status().isForbidden());
    }

    // ── FlightBooking pages: public vs admin ─────────────────────────────────

    @Test
    void flightBookingAdminPagesNeedAdminAndPublicPagesAreOpen() throws Exception {
        for (String page : List.of("/flightbooking/index.html", "/flightbooking/flight.html", "/flightbooking/booking.html")) {
            mvc.perform(get(page)).andExpect(status().isOk());
        }
        for (String page : List.of("/flightbooking/admin.html", "/flightbooking/manifest.html")) {
            mvc.perform(get(page)).andExpect(status().is3xxRedirection()).andExpect(redirectedUrlPattern("**/login"));
            mvc.perform(get(page).with(user("ganesh").roles("USER"))).andExpect(status().isForbidden());
            mvc.perform(get(page).with(user("admin").roles("ADMIN"))).andExpect(status().isOk());
        }
    }

    @Test
    void oneAeroLoginSessionAlsoAuthorisesTheAdminApi() throws Exception {
        MvcResult login = mvc.perform(formLogin("/login").user("admin").password("admin123"))
                .andExpect(authenticated()).andReturn();
        MockHttpSession session = (MockHttpSession) login.getRequest().getSession(false);
        mvc.perform(get("/api/admin/dashboard").session(session)).andExpect(status().isOk());
        mvc.perform(get("/flightbooking/admin.html").session(session)).andExpect(status().isOk());

        MvcResult userLogin = mvc.perform(formLogin("/login").user("ganesh").password("user123")).andReturn();
        MockHttpSession userSession = (MockHttpSession) userLogin.getRequest().getSession(false);
        mvc.perform(get("/api/admin/dashboard").session(userSession)).andExpect(status().isForbidden());
    }
}
