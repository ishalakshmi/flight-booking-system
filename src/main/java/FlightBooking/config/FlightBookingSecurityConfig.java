package FlightBooking.config;

import FlightBooking.repository.BookingRepository;
import FlightBooking.security.ManageTokenService;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import java.util.Optional;
import java.util.function.Function;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.function.BiPredicate;

/**
 * Unified security – REST API chain (/api/**), evaluated before AERO's page
 * chain (com.aero.config.SecurityConfig).
 *
 * <ul>
 *   <li><b>Public:</b> flight list / search / details, seat map, occupancy,
 *       create booking, and POST /api/bookings/manage (PNR + last name).</li>
 *   <li><b>Booking owner (manage token) or ADMIN:</b> PNR lookup and cancel
 *       by PNR (token must be for that PNR), check-in of the booking or one
 *       passenger (token must be for that booking ID). The token comes from
 *       /api/bookings/manage or from creating the booking, header X-Manage-Token.</li>
 *   <li><b>ADMIN only:</b> /api/admin/**, all bookings, booking by ID, cancel by
 *       ID, passenger manifest.</li>
 *   <li>No credentials → <b>401</b>; signed in without the right → <b>403</b>
 *       (JSON, same shape as GlobalExceptionHandler, no browser pop-up).</li>
 * </ul>
 * Credentials: the AERO login session (same origin) or HTTP Basic for staff
 * API clients; users and BCrypt hashes come from AERO's users table.
 */
@Configuration
public class FlightBookingSecurityConfig {

    @Bean
    @Order(1)
    public SecurityFilterChain flightBookingApiSecurityFilterChain(HttpSecurity http, ManageTokenService tokens,
                                                                  BookingRepository bookings) throws Exception {
        AuthenticationEntryPoint unauthorized = (request, response, ex) ->
                writeError(response, HttpStatus.UNAUTHORIZED,
                        "Authentication required: verify the booking with its PNR and last name, or sign in as an administrator.");
        AccessDeniedHandler forbidden = (request, response, ex) ->
                writeError(response, HttpStatus.FORBIDDEN,
                        "Access denied: this needs the ADMIN role or a valid manage token for this booking.");

        AuthorizationManager<RequestAuthorizationContext> pnrOwnerOrAdmin = ownerOrAdmin(tokens,
                (grant, ctx) -> grant.pnr().equalsIgnoreCase(ctx.getVariables().get("pnr")),
                ctx -> bookings.findOwnerByPnr(ctx.getVariables().get("pnr")));
        AuthorizationManager<RequestAuthorizationContext> bookingOwnerOrAdmin = ownerOrAdmin(tokens,
                (grant, ctx) -> String.valueOf(grant.bookingId()).equals(ctx.getVariables().get("bookingId")),
                ctx -> parseId(ctx.getVariables().get("bookingId")).flatMap(bookings::findOwnerById));

        http
            .securityMatcher("/api/**")
            .authorizeHttpRequests(auth -> auth
                .requestMatchers(HttpMethod.POST, "/api/bookings/manage").permitAll()
                // payment provider callbacks: authenticated by their HMAC signature, not by a session
                .requestMatchers(HttpMethod.POST, "/api/payments/webhook/**").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/checkout/quote").permitAll()
                // website checkout, payments and "My Trips" need a signed-in account
                .requestMatchers("/api/checkout", "/api/checkout/**", "/api/payments/**", "/api/my/**").authenticated()
                // direct booking confirms WITHOUT online payment: staff only (offline / counter payment)
                .requestMatchers(HttpMethod.POST, "/api/bookings").hasRole("ADMIN")
                .requestMatchers("/api/admin/**").hasRole("ADMIN")
                // all bookings / booking by sequential ID expose email + phone
                .requestMatchers(HttpMethod.GET, "/api/bookings", "/api/bookings/{id}").hasRole("ADMIN")
                // cancelling by a guessable ID is an operator action
                .requestMatchers(HttpMethod.POST, "/api/bookings/{id}/cancel").hasRole("ADMIN")
                // the manifest lists every passenger with their PNR
                .requestMatchers(HttpMethod.GET, "/api/flights/{id}/manifest").hasRole("ADMIN")
                // passenger self-service: only the verified booking
                .requestMatchers(HttpMethod.GET, "/api/bookings/pnr/{pnr}", "/api/bookings/pnr/{pnr}/**").access(pnrOwnerOrAdmin)
                .requestMatchers(HttpMethod.POST, "/api/bookings/pnr/{pnr}/cancel").access(pnrOwnerOrAdmin)
                .requestMatchers(HttpMethod.POST, "/api/checkin/{bookingId}",
                        "/api/checkin/{bookingId}/passengers/{passengerId}").access(bookingOwnerOrAdmin)
                .anyRequest().permitAll()
            )
            .httpBasic(basic -> basic.authenticationEntryPoint(unauthorized))
            .exceptionHandling(ex -> ex
                .authenticationEntryPoint(unauthorized)
                .accessDeniedHandler(forbidden))
            // optional CORS allowlist (FlightBookingCorsConfig); empty by default
            .cors(Customizer.withDefaults())
            // JSON API without cookie-only state changes for passengers (they use the
            // X-Manage-Token header, which a cross-site form cannot send)
            .csrf(csrf -> csrf.disable());
        return http.build();
    }

    /**
     * ADMIN, or the signed-in account that made the booking, or a manage token
     * (PNR + last name) for exactly this booking.
     */
    private static AuthorizationManager<RequestAuthorizationContext> ownerOrAdmin(
            ManageTokenService tokens, BiPredicate<ManageTokenService.Grant, RequestAuthorizationContext> matches,
            Function<RequestAuthorizationContext, Optional<String>> ownerOf) {
        return (authentication, ctx) -> {
            Authentication auth = authentication.get();
            boolean signedIn = auth != null && auth.isAuthenticated() && !(auth instanceof AnonymousAuthenticationToken);
            boolean admin = signedIn && auth.getAuthorities().stream()
                    .anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
            if (admin) {
                return new AuthorizationDecision(true);
            }
            if (signedIn && ownerOf.apply(ctx).map(owner -> owner.equals(auth.getName())).orElse(false)) {
                return new AuthorizationDecision(true);
            }
            return new AuthorizationDecision(tokens.verify(ctx.getRequest().getHeader(ManageTokenService.HEADER))
                    .map(grant -> matches.test(grant, ctx))
                    .orElse(false));
        };
    }

    private static Optional<Long> parseId(String s) {
        try {
            return Optional.of(Long.parseLong(s));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    private static void writeError(HttpServletResponse response, HttpStatus status, String message)
            throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write("{\"timestamp\":\"" + LocalDateTime.now() + "\",\"status\":" + status.value()
                + ",\"error\":\"" + status.getReasonPhrase() + "\",\"message\":\"" + message + "\"}");
    }
}
