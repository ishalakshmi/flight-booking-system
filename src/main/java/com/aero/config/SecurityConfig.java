package com.aero.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.DelegatingPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.security.web.authentication.SavedRequestAwareAuthenticationSuccessHandler;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;

import java.util.Map;

/**
 * Unified security – browser pages (AERO Thymeleaf pages and the FlightBooking
 * static pages under /flightbooking/**).
 *
 * The REST API (/api/**) has its own chain with a higher priority, see
 * FlightBooking.config.FlightBookingSecurityConfig. Both chains share the users
 * table, the password encoder and the HTTP session, so one AERO sign-in (form
 * login at /login) is valid for the AERO admin pages, the FlightBooking admin
 * pages and the /api/admin/** endpoints they call.
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    /** Pages that only administrators may open. */
    static final String[] ADMIN_PAGES = {
            "/admin/**",
            "/flightbooking/admin.html",
            "/flightbooking/admin-manage.html",
            "/flightbooking/manifest.html",
            "/flightbooking/scanner.html"
    };

    @Bean
    public UserDetailsService userDetailsService(JdbcTemplate jdbcTemplate) {
        return username -> jdbcTemplate.query(
                "SELECT username, password, role FROM users WHERE username = ?",
                rs -> {
                    if (rs.next()) {
                        return User.withUsername(rs.getString("username"))
                                .password(rs.getString("password"))
                                .roles(rs.getString("role"))
                                .build();
                    }
                    throw new UsernameNotFoundException("User not found: " + username);
                },
                username
        );
    }

    /**
     * BCrypt only. Stored hashes carry the "{bcrypt}" prefix so the algorithm
     * can be upgraded later; plain-text "{noop}" passwords are rejected.
     */
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new DelegatingPasswordEncoder("bcrypt", Map.of("bcrypt", new BCryptPasswordEncoder()));
    }

    /**
     * After sign-in: the admin portal only accepts ADMIN accounts; a same-site
     * "redirect" parameter (e.g. back to checkout) is honoured; otherwise the
     * page that required the sign-in, or the home page.
     */
    private static AuthenticationSuccessHandler successHandler() {
        SavedRequestAwareAuthenticationSuccessHandler saved = new SavedRequestAwareAuthenticationSuccessHandler();
        saved.setDefaultTargetUrl("/");
        return (request, response, auth) -> {
            boolean admin = auth.getAuthorities().stream().anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
            boolean adminPortal = "admin".equals(request.getParameter("portal"));
            if (adminPortal && !admin) {
                new SecurityContextLogoutHandler().logout(request, response, auth);
                response.sendRedirect("/admin-login?error=notadmin");
                return;
            }
            String redirect = request.getParameter("redirect");
            if (redirect != null && SAFE_REDIRECT.matcher(redirect).matches()) {
                response.sendRedirect(redirect);
                return;
            }
            if (adminPortal) {
                response.sendRedirect("/flightbooking/admin.html");
                return;
            }
            saved.onAuthenticationSuccess(request, response, auth);
        };
    }

    /** Relative, same-site paths only (no "//host" or scheme): prevents open redirects. */
    private static final java.util.regex.Pattern SAFE_REDIRECT =
            java.util.regex.Pattern.compile("^/(?![/\\\\])[A-Za-z0-9/_.~?=&%+-]*$");

    @Bean
    @Order(2)
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
            .authorizeHttpRequests(auth -> auth
                // Ticket verification page opened from a boarding-pass QR code: anyone may LOOK
                // (read-only, details printed on the pass only); confirming boarding is staff only.
                .requestMatchers(org.springframework.http.HttpMethod.POST, "/bp/*/board").hasRole("ADMIN")
                .requestMatchers(org.springframework.http.HttpMethod.GET, "/bp/*").permitAll()
                // Boarding passes (HTML + PDF) are NOT public: they carry the boarding QR
                // credential, so they need sign-in and the owner/ADMIN check in the controllers.
                .requestMatchers("/", "/flights/**", "/track/**", "/css/**", "/js/**", "/images/**",
                        "/login", "/register", "/h2-console/**", "/api/public/**",
                        "/admin-login", "/forgot-password", "/reset-password", "/session/csrf",
                        "/error").permitAll()
                .requestMatchers(ADMIN_PAGES).hasRole("ADMIN")
                // public FlightBooking pages: flights, seat map, booking, manage booking
                .requestMatchers("/flightbooking", "/flightbooking/**").permitAll()
                .anyRequest().authenticated()
            )
            .formLogin(form -> form
                .loginPage("/login")
                .successHandler(successHandler())
                .failureHandler((request, response, ex) -> response.sendRedirect(
                        "admin".equals(request.getParameter("portal")) ? "/admin-login?error=true" : "/login?error=true"))
                .permitAll()
            )
            .logout(logout -> logout
                .logoutSuccessUrl("/")
                .permitAll()
            )
            .csrf(csrf -> csrf.ignoringRequestMatchers("/h2-console/**", "/api/**"))
            .headers(headers -> headers.frameOptions(frame -> frame.sameOrigin()));
        return http.build();
    }
}
