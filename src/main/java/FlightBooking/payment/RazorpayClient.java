package FlightBooking.payment;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;

/**
 * Minimal Razorpay REST client (Orders + Payments API, HTTP Basic with
 * key id / key secret). Uses the JDK HTTP client – no extra dependency.
 * Test-mode keys (rzp_test_…) use Razorpay's sandbox; live keys take real money.
 */
public class RazorpayClient {

    public record Order(String id, long amountPaise, String status) {}

    public record PaymentInfo(String id, String orderId, long amountPaise, String currency, String status, String method) {}

    private final String keyId;
    private final String keySecret;
    private final String baseUrl;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final ObjectMapper json = new ObjectMapper();

    public RazorpayClient(String keyId, String keySecret, String baseUrl) {
        this.keyId = keyId;
        this.keySecret = keySecret;
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }

    public Order createOrder(long amountPaise, String receipt, Map<String, String> notes) {
        try {
            String body = json.writeValueAsString(Map.of("amount", amountPaise, "currency", "INR",
                    "receipt", receipt, "payment_capture", 1, "notes", notes));
            JsonNode n = send(HttpRequest.newBuilder(URI.create(baseUrl + "/v1/orders"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body)));
            return new Order(n.path("id").asText(), n.path("amount").asLong(), n.path("status").asText());
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Could not create the Razorpay order.", e);
        }
    }

    public record QrCode(String id, String imageUrl, String status) {}

    /**
     * Dynamic UPI QR code (Razorpay QR Codes API): single use, fixed amount,
     * closed automatically at {@code closeByEpochSeconds}. Payments made by
     * scanning it are reported with the signed webhook "qr_code.credited".
     */
    public QrCode createUpiQr(long amountPaise, String name, String description, long closeByEpochSeconds,
                              Map<String, String> notes) {
        try {
            Map<String, Object> req = new java.util.LinkedHashMap<>();
            req.put("type", "upi_qr");
            req.put("name", name);
            req.put("usage", "single_use");
            req.put("fixed_amount", true);
            req.put("payment_amount", amountPaise);
            req.put("description", description);
            req.put("close_by", closeByEpochSeconds);
            req.put("notes", notes);
            JsonNode n = send(HttpRequest.newBuilder(URI.create(baseUrl + "/v1/payments/qr_codes"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(req))));
            if (n.path("payment_amount").asLong() != amountPaise) {
                throw new IllegalStateException("Razorpay returned a QR code for a different amount.");
            }
            return new QrCode(n.path("id").asText(), n.path("image_url").asText(), n.path("status").asText());
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Could not create the Razorpay UPI QR code.", e);
        }
    }

    /** Closes a QR code so it cannot be paid again. */
    public void closeQr(String qrId) {
        send(HttpRequest.newBuilder(URI.create(baseUrl + "/v1/payments/qr_codes/" + qrId + "/close"))
                .POST(HttpRequest.BodyPublishers.noBody()));
    }

    /** Server-side source of truth for a payment (never trust the browser). */
    public PaymentInfo fetchPayment(String paymentId) {
        JsonNode n = send(HttpRequest.newBuilder(URI.create(baseUrl + "/v1/payments/" + paymentId)).GET());
        return new PaymentInfo(n.path("id").asText(), n.path("order_id").asText(), n.path("amount").asLong(),
                n.path("currency").asText(), n.path("status").asText(), n.path("method").asText());
    }

    /**
     * Credential check for the admin readiness page: lists one order. Returns
     * the HTTP status (200 = keys accepted, 401 = wrong key id / secret).
     */
    public int checkCredentials() {
        try {
            String auth = Base64.getEncoder().encodeToString((keyId + ":" + keySecret).getBytes(StandardCharsets.UTF_8));
            return http.send(HttpRequest.newBuilder(URI.create(baseUrl + "/v1/orders?count=1"))
                    .header("Authorization", "Basic " + auth).timeout(Duration.ofSeconds(20)).GET().build(),
                    HttpResponse.BodyHandlers.discarding()).statusCode();
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Razorpay API is not reachable.", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Razorpay call interrupted.", e);
        }
    }

    private JsonNode send(HttpRequest.Builder request) {
        try {
            String auth = Base64.getEncoder().encodeToString((keyId + ":" + keySecret).getBytes(StandardCharsets.UTF_8));
            HttpResponse<String> r = http.send(request.header("Authorization", "Basic " + auth)
                    .timeout(Duration.ofSeconds(20)).build(), HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() / 100 != 2) {
                throw new IllegalStateException("Razorpay API returned HTTP " + r.statusCode() + ".");
            }
            return json.readTree(r.body());
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Razorpay API is not reachable.", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Razorpay call interrupted.", e);
        }
    }
}
