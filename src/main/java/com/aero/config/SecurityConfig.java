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
            "/flightbooking/manifest.html"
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

    @Bean
    @Order(2)
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
            .authorizeHttpRequests(auth -> auth
                // Boarding passes (HTML + PDF) are NOT public: they carry the boarding QR
                // credential, so they need sign-in and the owner/ADMIN check in the controllers.
                .requestMatchers("/", "/flights/**", "/track/**", "/css/**", "/js/**", "/images/**",
                        "/login", "/register", "/h2-console/**", "/api/public/**",
                        "/error").permitAll()
                .requestMatchers(ADMIN_PAGES).hasRole("ADMIN")
                // public FlightBooking pages: flights, seat map, booking, manage booking
                .requestMatchers("/flightbooking", "/flightbooking/**").permitAll()
                .anyRequest().authenticated()
            )
            .formLogin(form -> form
                .loginPage("/login")
                .defaultSuccessUrl("/", false)
                .failureUrl("/login?error=true")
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
