package com.aero.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

/**
 * Absolute links printed in boarding-pass QR codes. A phone camera opens
 * whatever URL the code contains, so it must be an address the phone can
 * reach: the public HTTPS address from APP_BASE_URL (aero.public-base-url).
 * Without it, the address the pass was requested from is used (e.g.
 * http://192.168.1.20:8080 when the site was opened from the LAN) – fine for
 * development, not for production.
 */
@Service
public class PublicUrlService {

    private static final Logger log = LoggerFactory.getLogger(PublicUrlService.class);

    /** Path of the public ticket verification page; the token follows. */
    public static final String VERIFY_PATH = "/bp/";

    private final String configured;

    public PublicUrlService(@Value("${aero.public-base-url:}") String publicBaseUrl) {
        String b = publicBaseUrl == null ? "" : publicBaseUrl.trim();
        while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
        if (!b.isEmpty() && !b.matches("^https?://[^/\\s?#]+(/[^\\s?#]*)?$")) {
            throw new IllegalStateException("APP_BASE_URL must be an absolute http(s) address such as https://booking.example.com");
        }
        this.configured = b;
        if (b.isEmpty()) {
            log.warn("APP_BASE_URL is not set: boarding-pass QR codes use the address each page was opened with. "
                    + "Set APP_BASE_URL=https://<public host> so phones can open them from anywhere.");
        } else if (!b.startsWith("https://")) {
            log.warn("APP_BASE_URL {} is not HTTPS: phone browsers allow camera scanning only on HTTPS pages.", b);
        }
    }

    public boolean isConfigured() {
        return !configured.isEmpty();
    }

    /** Configured base URL, else the current request's scheme://host:port, else http://localhost:8080. */
    public String baseUrl() {
        if (!configured.isEmpty()) return configured;
        if (RequestContextHolder.getRequestAttributes() != null) {
            return ServletUriComponentsBuilder.fromCurrentContextPath().build().toUriString();
        }
        return "http://localhost:8080";
    }

    /** What a boarding-pass QR code contains: the verification page of this token. */
    public String ticketVerificationUrl(String token) {
        return baseUrl() + VERIFY_PATH + token;
    }

    /**
     * Boarding token from scanned QR text: either the bare token (passes
     * printed before verification links existed) or a verification URL from
     * any host (only the token is trusted, it is checked in the database).
     */
    public static String tokenFromScan(String scanned) {
        if (scanned == null) return "";
        String s = scanned.trim();
        int i = s.indexOf(VERIFY_PATH);
        if (i >= 0 && (s.startsWith("http://") || s.startsWith("https://"))) {
            String t = s.substring(i + VERIFY_PATH.length());
            int end = t.length();
            for (char c : new char[]{'?', '#', '/'}) {
                int k = t.indexOf(c);
                if (k >= 0 && k < end) end = k;
            }
            return java.net.URLDecoder.decode(t.substring(0, end), java.nio.charset.StandardCharsets.UTF_8).trim();
        }
        return s;
    }
}
