package com.aero.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * Creates or updates an ADMIN account from environment configuration
 * (AERO_ADMIN_USERNAME / AERO_ADMIN_PASSWORD) so no production credential has
 * to live in source code or SQL scripts. The password is stored as a BCrypt
 * hash and is never logged. Does nothing when either value is blank.
 */
@Component
@Order(0)
public class AdminAccountInitializer implements ApplicationRunner {

    static final int MIN_PASSWORD_LENGTH = 12;
    private static final Logger log = LoggerFactory.getLogger(AdminAccountInitializer.class);

    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwordEncoder;
    private final String username;
    private final String password;

    public AdminAccountInitializer(JdbcTemplate jdbc, PasswordEncoder passwordEncoder,
                                   @Value("${aero.admin.username:}") String username,
                                   @Value("${aero.admin.password:}") String password) {
        this.jdbc = jdbc;
        this.passwordEncoder = passwordEncoder;
        this.username = username == null ? "" : username.trim();
        this.password = password == null ? "" : password;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (username.isEmpty() || password.isEmpty()) {
            log.info("Admin bootstrap skipped (AERO_ADMIN_USERNAME / AERO_ADMIN_PASSWORD not set).");
            return;
        }
        if (password.length() < MIN_PASSWORD_LENGTH) {
            throw new IllegalStateException("AERO_ADMIN_PASSWORD must be at least "
                    + MIN_PASSWORD_LENGTH + " characters.");
        }
        String hash = passwordEncoder.encode(password);
        int updated = jdbc.update("UPDATE users SET password = ?, role = 'ADMIN' WHERE username = ?", hash, username);
        if (updated == 0) {
            jdbc.update("INSERT INTO users (username, password, full_name, email, role) VALUES (?, ?, ?, ?, 'ADMIN')",
                    username, hash, "Administrator", username + "@admin.invalid");
            log.info("Admin account '{}' created from environment configuration.", username);
        } else {
            log.info("Admin account '{}' updated from environment configuration.", username);
        }
    }
}
