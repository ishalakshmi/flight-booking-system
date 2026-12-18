package com.aero;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.authenticated;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.unauthenticated;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Registration, sign-in portals, forgot / reset password, and the admin portal APIs. */
@SpringBootTest
@ExtendWith(OutputCaptureExtension.class)
class AccountAndAdminPortalTests {

    @Autowired private WebApplicationContext context;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PasswordEncoder encoder;
    private MockMvc mvc;

    @BeforeEach
    public void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    private void register(String username, String email, String password) throws Exception {
        mvc.perform(post("/register").with(csrf()).param("username", username).param("fullName", "Test " + username)
                        .param("email", email).param("password", password).param("confirmPassword", password))
                .andExpect(redirectedUrl("/login?registered"));
    }

    @Test
    void newUsersCanRegisterAndSignInWithBcryptStoredPasswords() throws Exception {
        register("nisha_k", "nisha@example.com", "Travel2027");
        String hash = jdbc.queryForObject("SELECT password FROM users WHERE username = 'nisha_k'", String.class);
        assertThat(hash).startsWith("{bcrypt}$2").doesNotContain("Travel2027");
        assertThat(jdbc.queryForObject("SELECT role FROM users WHERE username = 'nisha_k'", String.class)).isEqualTo("USER");
        mvc.perform(formLogin("/login").user("nisha_k").password("Travel2027")).andExpect(authenticated().withRoles("USER"));

        // validation and duplicates
        mvc.perform(post("/register").with(csrf()).param("username", "nisha_k").param("fullName", "Other")
                        .param("email", "other@example.com").param("password", "Travel2027").param("confirmPassword", "Travel2027"))
                .andExpect(status().isOk()).andExpect(model().attribute("error", containsString("already registered")));
        mvc.perform(post("/register").with(csrf()).param("username", "weak_pw").param("fullName", "Weak")
                        .param("email", "weak@example.com").param("password", "short").param("confirmPassword", "short"))
                .andExpect(model().attribute("error", containsString("8-72 characters")));
        mvc.perform(post("/register").with(csrf()).param("username", "mismatch").param("fullName", "Mis Match")
                        .param("email", "mm@example.com").param("password", "Travel2027").param("confirmPassword", "Travel2028"))
                .andExpect(model().attribute("error", containsString("do not match")));
        mvc.perform(post("/register").param("username", "nocsrf").param("fullName", "No Csrf")
                        .param("email", "nc@example.com").param("password", "Travel2027").param("confirmPassword", "Travel2027"))
                .andExpect(status().isForbidden());
    }

    @Test
    void adminPortalAcceptsOnlyAdministratorsAndSafeRedirectsAreHonoured() throws Exception {
        mvc.perform(post("/login").with(csrf()).param("username", "ganesh").param("password", "user123").param("portal", "admin"))
                .andExpect(redirectedUrl("/admin-login?error=notadmin"))
                .andExpect(unauthenticated());
        mvc.perform(post("/login").with(csrf()).param("username", "admin").param("password", "admin123").param("portal", "admin"))
                .andExpect(redirectedUrl("/flightbooking/admin.html"));
        mvc.perform(post("/login").with(csrf()).param("username", "admin").param("password", "bad").param("portal", "admin"))
                .andExpect(redirectedUrl("/admin-login?error=true"));
        // back to the booking the user was making; external targets are ignored (no open redirect)
        mvc.perform(post("/login").with(csrf()).param("username", "ganesh").param("password", "user123")
                        .param("redirect", "/flightbooking/flight.html?id=6&resume=1"))
                .andExpect(redirectedUrl("/flightbooking/flight.html?id=6&resume=1"));
        mvc.perform(post("/login").with(csrf()).param("username", "ganesh").param("password", "user123")
                        .param("redirect", "//evil.example/steal"))
                .andExpect(redirectedUrl("/"));
        mvc.perform(get("/api/me").with(user("ganesh").roles("USER")))
                .andExpect(jsonPath("$.authenticated").value(true)).andExpect(jsonPath("$.admin").value(false));
        mvc.perform(get("/api/me")).andExpect(jsonPath("$.authenticated").value(false));
    }

    @Test
    void forgotPasswordSendsASingleUseTimeLimitedLink(CapturedOutput output) throws Exception {
        register("omar_reset", "omar@example.com", "Original2027");
        // unknown and known addresses get the same page
        mvc.perform(post("/forgot-password").with(csrf()).param("email", "nobody@example.com"))
                .andExpect(model().attribute("sent", true));
        mvc.perform(post("/forgot-password").with(csrf()).param("email", "OMAR@example.com"))
                .andExpect(model().attribute("sent", true));
        Matcher m = Pattern.compile("user 'omar_reset': \\S+/reset-password\\?token=([A-Za-z0-9_-]+)").matcher(output.getAll());
        assertThat(m.find()).as("reset link written to the development log").isTrue();
        String token = m.group(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM password_reset_tokens WHERE token_hash = ?", Integer.class, token))
                .as("only the hash is stored").isZero();

        mvc.perform(get("/reset-password").param("token", token)).andExpect(model().attribute("valid", true));
        mvc.perform(post("/reset-password").with(csrf()).param("token", token)
                        .param("password", "Changed2027").param("confirmPassword", "Changed2027"))
                .andExpect(redirectedUrl("/login?reset"));
        mvc.perform(formLogin("/login").user("omar_reset").password("Changed2027")).andExpect(authenticated());
        mvc.perform(formLogin("/login").user("omar_reset").password("Original2027")).andExpect(unauthenticated());
        // single use
        mvc.perform(post("/reset-password").with(csrf()).param("token", token)
                        .param("password", "Again2027x").param("confirmPassword", "Again2027x"))
                .andExpect(model().attribute("error", containsString("invalid or has expired")));

        // expired tokens are refused
        mvc.perform(post("/forgot-password").with(csrf()).param("email", "omar@example.com"));
        Matcher m2 = Pattern.compile("user 'omar_reset': \\S+/reset-password\\?token=([A-Za-z0-9_-]+)").matcher(output.getAll());
        String latest = null;
        while (m2.find()) latest = m2.group(1);
        jdbc.update("UPDATE password_reset_tokens SET expires_at = ? WHERE username = 'omar_reset' AND used_at IS NULL",
                Timestamp.valueOf(LocalDateTime.now().minusMinutes(1)));
        mvc.perform(get("/reset-password").param("token", latest)).andExpect(model().attribute("valid", false));
    }

    @Test
    void adminPortalApisManageFlightsSeatsPassengersMealsAndAuditTheDatabase() throws Exception {
        String flight = "{\"flightNumber\":\"ZZ901\",\"source\":\"Kochi\",\"destination\":\"Pune\"," +
                "\"departureTime\":\"" + LocalDateTime.now().plusDays(10).withNano(0) + "\",\"arrivalTime\":\"" +
                LocalDateTime.now().plusDays(10).plusHours(2).withNano(0) + "\",\"totalSeats\":\"12\",\"price\":\"3100\",\"seatLayout\":\"AB-CD\"}";
        mvc.perform(post("/api/admin/flights").with(user("ganesh").roles("USER")).contentType(MediaType.APPLICATION_JSON).content(flight))
                .andExpect(status().isForbidden());
        String created = mvc.perform(post("/api/admin/flights").with(user("admin").roles("ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON).content(flight))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.availableSeats").value(12))
                .andReturn().getResponse().getContentAsString();
        long id = ((Number) com.jayway.jsonpath.JsonPath.read(created, "$.flightId")).longValue();
        mvc.perform(post("/api/admin/flights").with(user("admin").roles("ADMIN")).contentType(MediaType.APPLICATION_JSON).content(flight))
                .andExpect(status().isConflict());
        mvc.perform(put("/api/admin/flights/" + id).with(user("admin").roles("ADMIN")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"price\":\"3300.50\"}"))
                .andExpect(jsonPath("$.price").value(3300.5));

        mvc.perform(get("/api/admin/flights/4/seats").with(user("admin").roles("ADMIN")))
                .andExpect(jsonPath("$.seats[?(@.seatNumber=='B2')].pnr").value(org.hamcrest.Matchers.contains("SD5C9Q")))
                .andExpect(jsonPath("$.seats[?(@.seatNumber=='B2')].status").value(org.hamcrest.Matchers.contains("BOOKED")))
                .andExpect(jsonPath("$.seats[?(@.seatNumber=='A3')].status").value(org.hamcrest.Matchers.contains("AVAILABLE")));
        mvc.perform(get("/api/admin/passengers").param("q", "arun").with(user("admin").roles("ADMIN")))
                .andExpect(jsonPath("$[0].PNR").value("KM4R7T"));
        mvc.perform(put("/api/admin/meals/VEG").with(user("admin").roles("ADMIN")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"price\":\"275\",\"available\":true}"))
                .andExpect(jsonPath("$.PRICE").value(275));
        mvc.perform(put("/api/admin/meals/VEG").with(user("admin").roles("ADMIN")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"price\":\"250\",\"available\":true}"));

        mvc.perform(get("/api/admin/database/audit").with(user("admin").roles("ADMIN")))
                .andExpect(jsonPath("$.schemaVersion").value(6))
                .andExpect(jsonPath("$.consistency.flightsWithInconsistentSeatCount").value(0))
                .andExpect(jsonPath("$.consistency.confirmedOrCancelledBookingsWithoutPnr").value(0))
                .andExpect(jsonPath("$.consistency.duplicatePnrs").value(0))
                .andExpect(jsonPath("$.consistency.successfulPaymentsOnUnconfirmedBookings").value(0))
                .andExpect(jsonPath("$.consistency.duplicateActiveSeats").value(0))
                .andExpect(jsonPath("$.consistency.seatsHeldByCancelledOrExpiredBookings").value(0))
                .andExpect(jsonPath("$.consistency.confirmedBookingsWithoutSeats").value(0))
                .andExpect(jsonPath("$.tables[?(@.table=='PAYMENTS')]").isNotEmpty());
        mvc.perform(get("/api/admin/database/audit").with(user("ganesh").roles("USER"))).andExpect(status().isForbidden());
        assertThat(encoder.matches("admin123", jdbc.queryForObject("SELECT password FROM users WHERE username='admin'", String.class))).isTrue();
    }
}
