package com.aero;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * In the unified application the FlightBooking frontend
 * (classpath:/flightbooking-static/) is published only under /flightbooking/**.
 * It must not shadow AERO's root paths, and AERO keeps serving its own
 * classpath:/static/ files (/css/aero.css).
 */
@SpringBootTest
class AeroStaticIsolationTest {

    @Autowired
    private WebApplicationContext context;

    private MockMvc mvc;

    @BeforeEach
    public void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    @Test
    void aeroStillServesItsOwnStylesheet() throws Exception {
        mvc.perform(get("/css/aero.css")).andExpect(status().isOk());
    }

    @Test
    void flightBookingScriptsAreNotServedByAero() throws Exception {
        mvc.perform(get("/js/api.js")).andExpect(status().isNotFound());
        mvc.perform(get("/css/app.css")).andExpect(status().isNotFound());
    }
}
