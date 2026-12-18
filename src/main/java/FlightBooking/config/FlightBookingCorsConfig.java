package FlightBooking.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.Arrays;

/**
 * Optional CORS for the FlightBooking REST API.
 *
 * In the unified application every page (AERO and FlightBooking) is served
 * from the same origin as /api/**, so no CORS is needed and none is enabled by
 * default. Only when {@code flightbooking.cors.allowed-origins} lists exact
 * origins (for example a local static dev server) are those origins allowed.
 * Wildcards are rejected and no credentials are allowed cross-origin.
 */
@Configuration
public class FlightBookingCorsConfig implements WebMvcConfigurer {

    private final String[] allowedOrigins;

    public FlightBookingCorsConfig(
            @Value("${flightbooking.cors.allowed-origins:}") String allowedOrigins) {
        this.allowedOrigins = Arrays.stream(allowedOrigins.split(","))
                .map(String::trim)
                .filter(o -> !o.isEmpty())
                .peek(o -> {
                    if (o.contains("*")) {
                        throw new IllegalStateException(
                                "flightbooking.cors.allowed-origins must list exact origins, not '" + o + "'.");
                    }
                })
                .toArray(String[]::new);
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        if (allowedOrigins.length == 0) {
            return;
        }
        registry.addMapping("/api/**")
                .allowedOrigins(allowedOrigins)
                .allowedMethods("GET", "POST", "OPTIONS")
                .allowedHeaders("Content-Type", "Accept")
                .allowCredentials(false)
                .maxAge(3600);
    }
}
