package com.aero.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

/**
 * Self-service accounts: registration (role USER, BCrypt) and password reset
 * with single-use, time-limited tokens. Only the SHA-256 hash of a reset token
 * is stored; the token itself exists only in the link sent to the user.
 *
 * Delivery of the reset link ({@code aero.account.reset-delivery}):
 * <ul>
 *   <li>{@code smtp} – e-mailed through the configured SMTP server
 *       ({@code spring.mail.*}, {@code aero.mail.from}). The link is built from
 *       {@code aero.public-base-url}, never from the request's Host header, and
 *       the mail is sent on a background thread after the token is committed, so
 *       the response time does not reveal whether an address is registered.</li>
 *   <li>{@code log} – written to the server log (development only; refused in
 *       the prod profile).</li>
 *   <li>{@code none} – nothing is delivered.</li>
 * </ul>
 * Either way the web response never reveals whether an e-mail address is registered.
 */
@Service
public class AccountService {

    private static final Logger log = LoggerFactory.getLogger(AccountService.class);
    private static final Pattern USERNAME = Pattern.compile("^[A-Za-z0-9._-]{3,30}$");
    private static final Pattern EMAIL = Pattern.compile("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$");

    private final JdbcTemplate jdbc;
    private final PasswordEncoder encoder;
    private final SecureRandom random = new SecureRandom();
    private final Duration resetValidity;
    private final String resetDelivery;
    private final String publicBaseUrl;
    private final String mailFrom;
    private final JavaMailSender mailSender;
    private final ExecutorService mailExecutor;

    public AccountService(JdbcTemplate jdbc, PasswordEncoder encoder, ObjectProvider<JavaMailSender> mailSenders,
                          Environment env,
                          @Value("${aero.account.reset-minutes:30}") long resetMinutes,
                          @Value("${aero.account.reset-delivery:none}") String resetDelivery,
                          @Value("${aero.public-base-url:}") String publicBaseUrl,
                          @Value("${aero.mail.from:}") String mailFrom,
                          @Value("${spring.mail.host:}") String mailHost) {
        this.jdbc = jdbc;
        this.encoder = encoder;
        this.resetValidity = Duration.ofMinutes(resetMinutes);
        this.resetDelivery = resetDelivery == null ? "none" : resetDelivery.trim().toLowerCase();
        String base = publicBaseUrl == null ? "" : publicBaseUrl.trim();
        this.publicBaseUrl = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        this.mailFrom = mailFrom == null ? "" : mailFrom.trim();

        switch (this.resetDelivery) {
            case "smtp" -> {
                this.mailSender = mailSenders.getIfAvailable();
                if (mailSender == null || mailHost == null || mailHost.isBlank()) {
                    throw new IllegalStateException("aero.account.reset-delivery=smtp needs an SMTP server: set MAIL_HOST "
                            + "(and MAIL_PORT, MAIL_USERNAME, MAIL_PASSWORD).");
                }
                if (!EMAIL.matcher(this.mailFrom).matches()) {
                    throw new IllegalStateException("aero.account.reset-delivery=smtp needs MAIL_FROM (sender address).");
                }
                if (!this.publicBaseUrl.matches("^https?://[^/\\s]+(/.*)?$")) {
                    throw new IllegalStateException("aero.account.reset-delivery=smtp needs APP_BASE_URL, the public address "
                            + "of the site (e.g. https://booking.example.com), for the links in the e-mail.");
                }
                this.mailExecutor = Executors.newSingleThreadExecutor(r -> {
                    Thread t = new Thread(r, "reset-mail");
                    t.setDaemon(true);
                    return t;
                });
            }
            case "log" -> {
                if (Arrays.asList(env.getActiveProfiles()).contains("prod")) {
                    throw new IllegalStateException("aero.account.reset-delivery=log is not allowed in the prod profile.");
                }
                this.mailSender = null;
                this.mailExecutor = null;
            }
            case "none" -> {
                this.mailSender = null;
                this.mailExecutor = null;
            }
            default -> throw new IllegalStateException("aero.account.reset-delivery must be smtp, log or none.");
        }
        log.info("Password-reset delivery: {}", this.resetDelivery);
    }

    @PreDestroy
    void stopMailer() {
        if (mailExecutor != null) mailExecutor.shutdown();
    }

    @Transactional
    public void register(String username, String fullName, String email, String password, String confirm) {
        String u = username == null ? "" : username.trim();
        String n = fullName == null ? "" : fullName.trim();
        String e = email == null ? "" : email.trim().toLowerCase();
        if (!USERNAME.matcher(u).matches()) {
            throw new IllegalArgumentException("Username must be 3-30 characters: letters, digits, '.', '_' or '-'.");
        }
        if (n.length() < 2 || n.length() > 120) {
            throw new IllegalArgumentException("Enter your full name (2-120 characters).");
        }
        if (e.length() > 150 || !EMAIL.matcher(e).matches()) {
            throw new IllegalArgumentException("Enter a valid e-mail address.");
        }
        validatePassword(password, confirm);
        Integer clash = jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE LOWER(username) = LOWER(?) OR LOWER(email) = ?",
                Integer.class, u, e);
        if (clash != null && clash > 0) {
            throw new IllegalArgumentException("That username or e-mail address is already registered.");
        }
        jdbc.update("INSERT INTO users (username, password, full_name, email, role) VALUES (?, ?, ?, ?, 'USER')",
                u, encoder.encode(password), n, e);
        log.info("New user account registered: {}", u);
    }

    /**
     * Creates a reset token if the e-mail belongs to an account and returns
     * nothing either way. The link is built from {@code aero.public-base-url}
     * or, when that is not set (development), from {@code requestBaseUrl}.
     */
    @Transactional
    public void requestReset(String email, String requestBaseUrl) {
        String e = email == null ? "" : email.trim().toLowerCase();
        List<Map<String, Object>> users = jdbc.queryForList("SELECT username, full_name, email FROM users WHERE LOWER(email) = ?", e);
        if (users.isEmpty()) {
            return;   // same response as for a registered address
        }
        String username = (String) users.get(0).get("USERNAME");
        String fullName = (String) users.get(0).get("FULL_NAME");
        String address = (String) users.get(0).get("EMAIL");
        byte[] raw = new byte[32];
        random.nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        jdbc.update("UPDATE password_reset_tokens SET used_at = ? WHERE username = ? AND used_at IS NULL",
                Timestamp.valueOf(LocalDateTime.now()), username);
        jdbc.update("INSERT INTO password_reset_tokens (username, token_hash, expires_at) VALUES (?, ?, ?)",
                username, sha256(token), Timestamp.valueOf(LocalDateTime.now().plus(resetValidity)));
        String link = (publicBaseUrl.isEmpty() ? requestBaseUrl : publicBaseUrl) + "/reset-password?token=" + token;
        switch (resetDelivery) {
            case "smtp" -> {
                SimpleMailMessage message = resetMail(address, fullName, link);
                Runnable send = () -> mailExecutor.execute(() -> send(message, username));
                if (TransactionSynchronizationManager.isSynchronizationActive()) {
                    // only after the token is committed – and never inside the web request
                    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                        @Override public void afterCommit() { send.run(); }
                    });
                } else {
                    send.run();
                }
            }
            case "log" -> log.warn("PASSWORD RESET LINK (development delivery – configure e-mail for production) for user '{}': {}",
                    username, link);
            default -> log.info("Password reset requested for user '{}' – no e-mail delivery configured.", username);
        }
    }

    private SimpleMailMessage resetMail(String to, String fullName, String link) {
        long minutes = resetValidity.toMinutes();
        SimpleMailMessage m = new SimpleMailMessage();
        m.setFrom(mailFrom);
        m.setTo(to);
        m.setSubject("Reset your AERO / FlightBooking password");
        m.setText("Hello " + (fullName == null || fullName.isBlank() ? "" : fullName) + ",\n\n"
                + "We received a request to reset the password of your account.\n"
                + "Open this link to choose a new password (valid for " + minutes + " minutes, usable once):\n\n"
                + link + "\n\n"
                + "If you did not ask for this, ignore this e-mail – your password stays unchanged.\n");
        return m;
    }

    private void send(SimpleMailMessage message, String username) {
        try {
            mailSender.send(message);
            log.info("Password reset e-mail sent for user '{}'.", username);
        } catch (MailException ex) {
            // never log the link; the user can request a new one
            log.error("Password reset e-mail for user '{}' could not be sent: {}", username, ex.getMessage());
        }
    }

    /** Username the token belongs to, if the token is valid (unused and not expired). */
    public String validResetUser(String token) {
        if (token == null || token.isBlank() || token.length() > 100) {
            return null;
        }
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT username, expires_at, used_at FROM password_reset_tokens " +
                "WHERE token_hash = ?", sha256(token.trim()));
        if (rows.isEmpty()) return null;
        Map<String, Object> r = rows.get(0);
        if (r.get("USED_AT") != null) return null;
        if (((Timestamp) r.get("EXPIRES_AT")).toLocalDateTime().isBefore(LocalDateTime.now())) return null;
        return (String) r.get("USERNAME");
    }

    @Transactional
    public void resetPassword(String token, String password, String confirm) {
        String username = validResetUser(token);
        if (username == null) {
            throw new IllegalArgumentException("This password reset link is invalid or has expired. Request a new one.");
        }
        validatePassword(password, confirm);
        // single use: only the request that marks the token used may change the password
        int claimed = jdbc.update("UPDATE password_reset_tokens SET used_at = ? WHERE token_hash = ? AND used_at IS NULL",
                Timestamp.valueOf(LocalDateTime.now()), sha256(token.trim()));
        if (claimed != 1) {
            throw new IllegalArgumentException("This password reset link has already been used.");
        }
        jdbc.update("UPDATE users SET password = ? WHERE username = ?", encoder.encode(password), username);
        jdbc.update("UPDATE password_reset_tokens SET used_at = ? WHERE username = ? AND used_at IS NULL",
                Timestamp.valueOf(LocalDateTime.now()), username);
        log.info("Password reset completed for user {}", username);
    }

    private static void validatePassword(String password, String confirm) {
        if (password == null || password.length() < 8 || password.length() > 72
                || !password.matches(".*[A-Za-z].*") || !password.matches(".*[0-9].*")) {
            throw new IllegalArgumentException("Password must be 8-72 characters and contain at least one letter and one digit.");
        }
        if (!password.equals(confirm)) {
            throw new IllegalArgumentException("The two passwords do not match.");
        }
    }

    static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
