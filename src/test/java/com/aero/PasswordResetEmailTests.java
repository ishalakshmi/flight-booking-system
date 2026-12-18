package com.aero;

import com.aero.service.AccountService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;

/**
 * Forgot password with SMTP delivery: the reset e-mail really goes over SMTP
 * (to a minimal SMTP server inside the test), carries a link built from
 * APP_BASE_URL (not from the request's Host header), and the link works once.
 */
@SpringBootTest
class PasswordResetEmailTests {

    /** Minimal SMTP server: accepts every message and keeps it in memory. */
    static final class SmtpSink implements AutoCloseable {
        final ServerSocket server;
        final List<String> messages = new CopyOnWriteArrayList<>();
        final List<String> recipients = new CopyOnWriteArrayList<>();

        SmtpSink() throws IOException {
            server = new ServerSocket(0);
            Thread t = new Thread(this::serve, "smtp-sink");
            t.setDaemon(true);
            t.start();
        }

        int port() { return server.getLocalPort(); }

        private void serve() {
            while (!server.isClosed()) {
                try (Socket s = server.accept();
                     BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                     PrintWriter out = new PrintWriter(new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8), true)) {
                    out.print("220 smtp-sink ESMTP\r\n");
                    out.flush();
                    String line;
                    while ((line = in.readLine()) != null) {
                        String cmd = line.toUpperCase();
                        if (cmd.startsWith("EHLO")) {
                            out.print("250-smtp-sink\r\n250 8BITMIME\r\n");
                        } else if (cmd.startsWith("RCPT TO:")) {
                            recipients.add(line.substring(8).replaceAll("[<>\\s]", ""));
                            out.print("250 OK\r\n");
                        } else if (cmd.equals("DATA")) {
                            out.print("354 End data with <CR><LF>.<CR><LF>\r\n");
                            out.flush();
                            StringBuilder msg = new StringBuilder();
                            String d;
                            while ((d = in.readLine()) != null && !d.equals(".")) {
                                msg.append(d.startsWith("..") ? d.substring(1) : d).append('\n');
                            }
                            messages.add(msg.toString());
                            out.print("250 OK queued\r\n");
                        } else if (cmd.equals("QUIT")) {
                            out.print("221 Bye\r\n");
                            out.flush();
                            break;
                        } else {
                            out.print("250 OK\r\n");   // HELO, MAIL FROM, RSET, NOOP
                        }
                        out.flush();
                    }
                } catch (IOException e) {
                    // socket closed
                }
            }
        }

        @Override public void close() throws IOException { server.close(); }
    }

    static final SmtpSink SMTP;
    static {
        try {
            SMTP = new SmtpSink();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void smtp(DynamicPropertyRegistry r) {
        r.add("aero.account.reset-delivery", () -> "smtp");
        r.add("aero.public-base-url", () -> "https://booking.example.test");
        r.add("aero.mail.from", () -> "no-reply@example.test");
        r.add("spring.mail.host", () -> "127.0.0.1");
        r.add("spring.mail.port", SMTP::port);
        r.add("spring.mail.properties.mail.smtp.auth", () -> "false");
        r.add("spring.mail.properties.mail.smtp.starttls.enable", () -> "false");
        r.add("spring.mail.properties.mail.smtp.starttls.required", () -> "false");
    }

    @AfterAll
    static void stop() throws IOException {
        SMTP.close();
    }

    @Autowired private WebApplicationContext context;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PasswordEncoder encoder;
    private MockMvc mvc;

    @BeforeEach
    public void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    private String awaitMailTo(String address, int before) throws InterruptedException {
        for (int i = 0; i < 100 && SMTP.messages.size() <= before; i++) Thread.sleep(50);
        assertThat(SMTP.messages).hasSizeGreaterThan(before);
        assertThat(SMTP.recipients.get(SMTP.recipients.size() - 1)).isEqualTo(address);
        return SMTP.messages.get(SMTP.messages.size() - 1);
    }

    @Test
    void resetLinkIsEmailedOverSmtpAndWorksOnce() throws Exception {
        mvc.perform(post("/register").with(csrf()).param("username", "mail_user").param("fullName", "Mail User")
                        .param("email", "mail.user@example.test").param("password", "Journey2027").param("confirmPassword", "Journey2027"))
                .andExpect(redirectedUrl("/login?registered"));

        int before = SMTP.messages.size();
        // a forged Host header must not end up in the e-mailed link
        mvc.perform(post("/forgot-password").with(csrf()).header("Host", "attacker.example").param("email", "Mail.User@example.test"))
                .andExpect(model().attribute("sent", true));
        String mail = awaitMailTo("mail.user@example.test", before);

        MimeMessage parsed = new MimeMessage(Session.getInstance(new Properties()),
                new ByteArrayInputStream(mail.getBytes(StandardCharsets.UTF_8)));
        assertThat(parsed.getSubject()).isEqualTo("Reset your AERO / FlightBooking password");
        assertThat(parsed.getFrom()[0].toString()).isEqualTo("no-reply@example.test");
        String text = parsed.getContent().toString();
        assertThat(text).contains("Hello Mail User", "valid for 30 minutes").doesNotContain("attacker.example");
        Matcher m = Pattern.compile("https://booking\\.example\\.test/reset-password\\?token=([A-Za-z0-9_-]+)").matcher(text);
        assertThat(m.find()).as("reset link in e-mail").isTrue();
        String token = m.group(1);

        // only the hash is stored
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM password_reset_tokens WHERE token_hash = ?", Integer.class, token))
                .isZero();

        mvc.perform(post("/reset-password").with(csrf()).param("token", token)
                        .param("password", "NewJourney2028").param("confirmPassword", "NewJourney2028"))
                .andExpect(redirectedUrl("/login?reset"));
        String hash = jdbc.queryForObject("SELECT password FROM users WHERE username = 'mail_user'", String.class);
        assertThat(encoder.matches("NewJourney2028", hash)).isTrue();

        // single use
        mvc.perform(post("/reset-password").with(csrf()).param("token", token)
                        .param("password", "Other2029x").param("confirmPassword", "Other2029x"))
                .andExpect(model().attributeExists("error"));
    }

    @Test
    void unknownAddressGetsTheSameAnswerAndNoEmail() throws Exception {
        int before = SMTP.messages.size();
        mvc.perform(post("/forgot-password").with(csrf()).param("email", "nobody@example.test"))
                .andExpect(model().attribute("sent", true));
        Thread.sleep(500);
        assertThat(SMTP.messages).hasSize(before);
    }

    @Test
    void smtpDeliveryRefusesIncompleteConfiguration() {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("mailSender", new JavaMailSenderImpl());
        var provider = beans.getBeanProvider(JavaMailSender.class);
        StandardEnvironment env = new StandardEnvironment();

        assertThatThrownBy(() -> new AccountService(jdbc, encoder, provider, env, 30, "smtp",
                "https://booking.example.test", "no-reply@example.test", ""))
                .hasMessageContaining("MAIL_HOST");
        assertThatThrownBy(() -> new AccountService(jdbc, encoder, provider, env, 30, "smtp",
                "https://booking.example.test", "", "smtp.example.test"))
                .hasMessageContaining("MAIL_FROM");
        assertThatThrownBy(() -> new AccountService(jdbc, encoder, provider, env, 30, "smtp",
                "", "no-reply@example.test", "smtp.example.test"))
                .hasMessageContaining("APP_BASE_URL");

        MockEnvironment prod = new MockEnvironment();
        prod.setActiveProfiles("prod");
        assertThatThrownBy(() -> new AccountService(jdbc, encoder, provider, prod, 30, "log", "", "", ""))
                .hasMessageContaining("not allowed in the prod profile");
    }
}
