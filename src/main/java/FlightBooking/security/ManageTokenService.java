package FlightBooking.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.Optional;

/**
 * Short-lived "manage booking" tokens for passengers.
 *
 * A passenger proves they own a booking with PNR + last name
 * (POST /api/bookings/manage) and receives a token that authorises PNR lookup,
 * cancellation and check-in of THAT booking only, for a limited time. The
 * token is stateless: bookingId.PNR.expiry, signed with HMAC-SHA256.
 *
 * Secret: flightbooking.manage-token.secret (env MANAGE_TOKEN_SECRET, >= 32
 * characters). Without it a random secret is generated at start-up, so tokens
 * end with a restart (and are not shared between several instances).
 */
@Component
public class ManageTokenService {

    public static final String HEADER = "X-Manage-Token";
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64D = Base64.getUrlDecoder();

    public record Grant(long bookingId, String pnr) {}

    private final byte[] key;
    private final Duration ttl;
    private final Clock clock;

    public ManageTokenService(@Value("${flightbooking.manage-token.secret:}") String secret,
                              @Value("${flightbooking.manage-token.ttl-minutes:30}") long ttlMinutes,
                              Clock clock) {
        if (secret == null || secret.isBlank()) {
            this.key = new byte[32];
            new SecureRandom().nextBytes(this.key);
        } else if (secret.length() < 32) {
            throw new IllegalStateException("flightbooking.manage-token.secret must be at least 32 characters.");
        } else {
            this.key = secret.getBytes(StandardCharsets.UTF_8);
        }
        this.ttl = Duration.ofMinutes(ttlMinutes);
        this.clock = clock;
    }

    public long ttlSeconds() {
        return ttl.toSeconds();
    }

    public String issue(long bookingId, String pnr) {
        long expires = clock.instant().plus(ttl).getEpochSecond();
        String payload = bookingId + "." + pnr.toUpperCase() + "." + expires;
        return B64.encodeToString(payload.getBytes(StandardCharsets.UTF_8)) + "." + B64.encodeToString(sign(payload));
    }

    /** The booking the token grants access to, if the token is authentic and not expired. */
    public Optional<Grant> verify(String token) {
        if (token == null || token.isBlank() || token.length() > 512) {
            return Optional.empty();
        }
        try {
            int dot = token.indexOf('.');
            if (dot < 0) return Optional.empty();
            String payload = new String(B64D.decode(token.substring(0, dot)), StandardCharsets.UTF_8);
            byte[] sig = B64D.decode(token.substring(dot + 1));
            if (!MessageDigest.isEqual(sig, sign(payload))) return Optional.empty();
            String[] parts = payload.split("\\.");
            if (parts.length != 3) return Optional.empty();
            if (clock.instant().getEpochSecond() >= Long.parseLong(parts[2])) return Optional.empty();
            return Optional.of(new Grant(Long.parseLong(parts[0]), parts[1]));
        } catch (IllegalArgumentException e) {   // bad Base64 or numbers
            return Optional.empty();
        }
    }

    private byte[] sign(String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("HMAC unavailable", e);
        }
    }
}
