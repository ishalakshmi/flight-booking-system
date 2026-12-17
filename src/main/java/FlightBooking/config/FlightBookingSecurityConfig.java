package FlightBooking.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Security for the FlightBooking application.
 *
 * Spring Security is on the classpath for the AERO application. Without this
 * class Spring Boot would lock every FlightBooking endpoint behind a generated
 * password. AERO's own SecurityConfig lives in com.aero and is not loaded here.
 *
 * WARNING: all endpoints, including /api/admin/**, are deliberately left OPEN
 * to match the tested Phase 4 behaviour. Secure /api/admin/** (for example
 * with an ADMIN role) before any production deployment.
 */
@Configuration
public class FlightBookingSecurityConfig {

    @Bean
    public SecurityFilterChain flightBookingSecurityFilterChain(HttpSecurity http) throws Exception {
        http
            .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
            // stateless JSON API, no browser sessions or forms -> CSRF tokens not used
            .csrf(csrf -> csrf.disable())
            // allow the H2 console, which uses frames
            .headers(headers -> headers.frameOptions(frame -> frame.sameOrigin()));
        return http.build();
    }
}
