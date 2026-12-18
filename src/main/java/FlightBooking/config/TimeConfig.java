package FlightBooking.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

/**
 * Single source of "now" for all time-based business rules (booking cut-off,
 * cancellation cut-off, check-in window).
 *
 * Departure times are stored as TIMESTAMP (no zone) and are interpreted in the
 * server's default time zone, so the clock uses the same zone.
 */
/** Also enables scheduled jobs (seat-hold expiry, see PaymentService). */
@Configuration
@org.springframework.scheduling.annotation.EnableScheduling
public class TimeConfig {

    @Bean
    public Clock clock() {
        return Clock.systemDefaultZone();
    }
}
