package FlightBooking;

import com.aero.AeroApplication;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.hamcrest.Matchers.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * The FlightBooking web frontend inside the unified application: served under
 * /flightbooking/** on the same server (port 8080) as AERO, calling /api/**
 * on the same origin. No CORS is enabled by default.
 */
@SpringBootTest(classes = AeroApplication.class)
class Phase6FrontendIntegrationTests {

    @Autowired
    private WebApplicationContext context;

    private MockMvc mvc;

    @BeforeEach
    public void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    @Test
    void allFrontendPagesAreServed() throws Exception {
        for (String page : new String[]{"/flightbooking/index.html", "/flightbooking/flight.html",
                "/flightbooking/booking.html"}) {
            mvc.perform(get(page))
                    .andExpect(status().isOk())
                    .andExpect(content().contentTypeCompatibleWith("text/html"))
                    .andExpect(content().string(containsString("js/api.js")));
        }
        // admin pages: served to administrators (access rules: UnifiedSecurityTests)
        for (String page : new String[]{"/flightbooking/admin.html", "/flightbooking/manifest.html"}) {
            mvc.perform(get(page).with(user("admin").roles("ADMIN")))
                    .andExpect(status().isOk())
                    .andExpect(content().string(containsString("js/api.js")));
        }
    }

    @Test
    void flightBookingEntryRedirectsToFlightListAndRootIsAeroHome() throws Exception {
        mvc.perform(get("/flightbooking")).andExpect(redirectedUrl("/flightbooking/index.html"));
        mvc.perform(get("/flightbooking/")).andExpect(redirectedUrl("/flightbooking/index.html"));
        mvc.perform(get("/"))
                .andExpect(status().isOk())
                .andExpect(view().name("index"))
                .andExpect(content().string(containsString("AERO")))
                .andExpect(content().string(containsString("/flightbooking/index.html")));   // link to FlightBooking
    }

    @Test
    void scriptsAndStylesOfBothFrontendsAreServed() throws Exception {
        for (String asset : new String[]{"/js/api.js", "/js/ui.js", "/js/flights.js", "/js/flight.js",
                "/js/booking.js", "/js/admin.js", "/js/manifest.js", "/css/app.css"}) {
            mvc.perform(get("/flightbooking" + asset)).andExpect(status().isOk());
        }
        mvc.perform(get("/css/aero.css")).andExpect(status().isOk());   // AERO's own stylesheet, same server
    }

    @Test
    void apiClientUsesTheSameOrigin() throws Exception {
        mvc.perform(get("/flightbooking/js/api.js"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("FB_API_BASE")))
                .andExpect(content().string(containsString("'same-origin'")))
                .andExpect(content().string(not(containsString("localhost:8081"))))
                .andExpect(content().string(not(containsString(":8080"))));
        mvc.perform(get("/flightbooking/js/flight.js"))
                .andExpect(content().string(containsString("passengers:")));        // multi-seat payload
        mvc.perform(get("/flightbooking/js/api.js"))
                .andExpect(content().string(containsString("checkInPassenger")));   // passenger check-in
    }

    @Test
    void noCorsIsGrantedByDefault() throws Exception {
        mvc.perform(options("/api/bookings")
                        .header(HttpHeaders.ORIGIN, "http://localhost:5500")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST"))
                .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
        mvc.perform(get("/api/flights").header(HttpHeaders.ORIGIN, "http://evil.example"))
                .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
    }

    @Test
    void sameOriginApiCallsStillWork() throws Exception {
        mvc.perform(get("/api/flights"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].flightNumber", notNullValue()));
    }
}
