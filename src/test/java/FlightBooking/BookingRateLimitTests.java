package FlightBooking;

import com.aero.AeroApplication;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Booking creation is limited per client address (here: 3 per minute). */
@SpringBootTest(classes = AeroApplication.class, properties = {
        "flightbooking.rate-limit.bookings-per-minute=3",
        "spring.datasource.url=jdbc:h2:mem:ratelimittest;DB_CLOSE_DELAY=-1;MODE=PostgreSQL"})
class BookingRateLimitTests {

    @Autowired private WebApplicationContext context;

    private int book(MockMvc mvc, String ip, String seat) throws Exception {
        RequestPostProcessor from = r -> { r.setRemoteAddr(ip); return r; };
        return mvc.perform(post("/api/bookings").with(from)
                        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic("admin", "admin123"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"passengerName\":\"Rate Test\",\"email\":\"r@example.com\",\"phone\":\"9876500555\"," +
                                 "\"flightId\":1,\"seatNumber\":\"" + seat + "\"}"))
                .andReturn().getResponse().getStatus();
    }

    @Test
    void bookingsArePerAddressRateLimited() throws Exception {
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        assertThat(book(mvc, "10.1.1.1", "C20")).isEqualTo(201);
        assertThat(book(mvc, "10.1.1.1", "C21")).isEqualTo(201);
        assertThat(book(mvc, "10.1.1.1", "C22")).isEqualTo(201);
        assertThat(book(mvc, "10.1.1.1", "C23")).isEqualTo(429);
        assertThat(book(mvc, "10.2.2.2", "C24")).isEqualTo(201);   // other clients unaffected
    }
}
