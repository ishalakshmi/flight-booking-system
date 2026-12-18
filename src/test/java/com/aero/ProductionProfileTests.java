package com.aero;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The prod profile with configuration supplied the way production supplies it
 * (environment-style properties). DB_INIT_MODE=always is used here only to
 * create a throw-away in-memory schema for the test.
 */
@SpringBootTest(properties = {
        "DB_URL=jdbc:h2:mem:prodprofiletest;DB_CLOSE_DELAY=-1;MODE=PostgreSQL",
        "DB_USERNAME=sa",
        "DB_INIT_MODE=always",
        "AERO_ADMIN_USERNAME=prod-ops",
        "AERO_ADMIN_PASSWORD=prod-only-strong-password-2026"
})
@ActiveProfiles("prod")
class ProductionProfileTests {

    @Autowired private ApplicationContext context;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PasswordEncoder passwordEncoder;
    @Value("${spring.h2.console.enabled}") private boolean h2Console;
    @Value("${server.servlet.session.cookie.secure}") private boolean secureCookie;
    @Value("${server.error.include-stacktrace}") private String stacktrace;
    @Value("${spring.thymeleaf.cache}") private boolean thymeleafCache;

    @Test
    void prodProfileUsesEnvironmentDatabaseAndHardenedSettings() {
        assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class)).isEqualToIgnoringCase("PRODPROFILETEST");
        assertThat(h2Console).isFalse();
        assertThat(context.containsBean("h2Console")).isFalse();
        assertThat(secureCookie).isTrue();
        assertThat(stacktrace).isEqualTo("never");
        assertThat(thymeleafCache).isTrue();
    }

    @Test
    void allMigrationsApplyToADatabaseCreatedWithoutDemoData() {
        // V5 must not assume the demo airports (MAA, DEL, ...) exist
        assertThat(jdbc.queryForObject("SELECT MAX(version) FROM schema_version", Integer.class)).isEqualTo(6);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fare_categories", Integer.class)).isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM airports WHERE code IN ('CCU','HYD','GOI','PNQ','JAI')",
                Integer.class)).isEqualTo(5);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM airport_city_aliases a LEFT JOIN airports p " +
                "ON p.code = a.airport_code WHERE p.code IS NULL", Integer.class)).isZero();
    }

    @Test
    void adminAccountComesFromTheEnvironmentAsBcrypt() {
        String hash = jdbc.queryForObject("SELECT password FROM users WHERE username = 'prod-ops'", String.class);
        assertThat(hash).startsWith("{bcrypt}$2");
        assertThat(passwordEncoder.matches("prod-only-strong-password-2026", hash)).isTrue();
        assertThat(jdbc.queryForObject("SELECT role FROM users WHERE username = 'prod-ops'", String.class))
                .isEqualTo("ADMIN");
    }
}
