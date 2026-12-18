package FlightBooking.payment;

import com.aero.AeroApplication;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jayway.jsonpath.JsonPath;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Razorpay mode end to end through the real HTTP endpoints and the real
 * {@link RazorpayClient} (JDK HTTP client, Basic auth, JSON), against a local
 * fake of the Razorpay Orders / Payments API. Signatures are real HMAC-SHA256
 * with the configured key secret and webhook secret – exactly what Razorpay
 * sends. Only the keys are fake ("rzp_test_…"); no request leaves this machine.
 */
@SpringBootTest(classes = AeroApplication.class)
class RazorpayIntegrationTests {

    private static final String KEY_ID = "rzp_test_IntegrationKey";
    private static final String KEY_SECRET = "integration-key-secret";
    private static final String WEBHOOK_SECRET = "integration-webhook-secret";
    private static final AtomicInteger SEQ = new AtomicInteger(1);

    /** Local stand-in for api.razorpay.com. */
    static final class FakeRazorpay {
        final HttpServer server;
        final ObjectMapper json = new ObjectMapper();
        final Map<String, Long> orders = new ConcurrentHashMap<>();                 // order id -> amount (paise)
        final Map<String, Map<String, Object>> payments = new ConcurrentHashMap<>(); // payment id -> entity
        final List<String> calls = new CopyOnWriteArrayList<>();
        final AtomicInteger orderSeq = new AtomicInteger(1);
        final Map<String, JsonNode> qrCodes = new ConcurrentHashMap<>();             // QR code id -> create request
        final java.util.Set<String> closedQr = ConcurrentHashMap.newKeySet();
        final AtomicInteger qrSeq = new AtomicInteger(1);
        volatile boolean qrDisabled;                                                 // QR Codes feature not enabled on the account

        FakeRazorpay() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/v1/", this::handle);
            server.start();
        }

        String base() { return "http://127.0.0.1:" + server.getAddress().getPort(); }

        private void handle(HttpExchange ex) throws IOException {
            String path = ex.getRequestURI().getPath();
            calls.add(ex.getRequestMethod() + " " + path);
            String expected = "Basic " + Base64.getEncoder().encodeToString((KEY_ID + ":" + KEY_SECRET).getBytes(StandardCharsets.UTF_8));
            if (!expected.equals(ex.getRequestHeaders().getFirst("Authorization"))) {
                reply(ex, 401, Map.of("error", Map.of("code", "BAD_REQUEST_ERROR", "description", "Authentication failed")));
                return;
            }
            if ("POST".equals(ex.getRequestMethod()) && path.equals("/v1/orders")) {
                JsonNode body = json.readTree(ex.getRequestBody());
                String id = "order_INT" + orderSeq.getAndIncrement();
                orders.put(id, body.path("amount").asLong());
                reply(ex, 200, Map.of("id", id, "entity", "order", "amount", body.path("amount").asLong(),
                        "currency", body.path("currency").asText(), "receipt", body.path("receipt").asText(), "status", "created"));
            } else if ("GET".equals(ex.getRequestMethod()) && path.equals("/v1/orders")) {
                reply(ex, 200, Map.of("entity", "collection", "count", 0, "items", List.of()));
            } else if ("POST".equals(ex.getRequestMethod()) && path.equals("/v1/payments/qr_codes")) {
                JsonNode body = json.readTree(ex.getRequestBody());
                if (qrDisabled) {
                    reply(ex, 400, Map.of("error", Map.of("code", "BAD_REQUEST_ERROR",
                            "description", "QR code feature is not enabled for this merchant")));
                    return;
                }
                String id = "qr_INT" + qrSeq.getAndIncrement();
                qrCodes.put(id, body);
                reply(ex, 200, Map.of("id", id, "entity", "qr_code", "type", "upi_qr", "status", "active",
                        "image_url", "https://rzp.io/i/" + id, "payment_amount", body.path("payment_amount").asLong(),
                        "usage", body.path("usage").asText(), "fixed_amount", body.path("fixed_amount").asBoolean()));
            } else if ("POST".equals(ex.getRequestMethod()) && path.matches("/v1/payments/qr_codes/[^/]+/close")) {
                String id = path.split("/")[4];
                closedQr.add(id);
                reply(ex, 200, Map.of("id", id, "entity", "qr_code", "status", "closed"));
            } else if ("GET".equals(ex.getRequestMethod()) && path.startsWith("/v1/payments/")) {
                Map<String, Object> p = payments.get(path.substring("/v1/payments/".length()));
                if (p == null) reply(ex, 400, Map.of("error", Map.of("description", "The id provided does not exist")));
                else reply(ex, 200, p);
            } else {
                reply(ex, 404, Map.of());
            }
        }

        private void reply(HttpExchange ex, int code, Object body) throws IOException {
            byte[] b = json.writeValueAsBytes(body);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(code, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        }

        /** What Razorpay records when the customer pays in Checkout. */
        void customerPays(String paymentId, String orderId, String status) {
            payments.put(paymentId, Map.of("id", paymentId, "entity", "payment", "order_id", orderId,
                    "amount", orders.get(orderId), "currency", "INR", "status", status, "method", "upi"));
        }
    }

    static final FakeRazorpay RAZORPAY;
    static {
        try {
            RAZORPAY = new FakeRazorpay();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void razorpay(DynamicPropertyRegistry r) {
        r.add("flightbooking.payment.mode", () -> "RAZORPAY");
        r.add("flightbooking.payment.razorpay.key-id", () -> KEY_ID);
        r.add("flightbooking.payment.razorpay.key-secret", () -> KEY_SECRET);
        r.add("flightbooking.payment.razorpay.webhook-secret", () -> WEBHOOK_SECRET);
        r.add("flightbooking.payment.razorpay.api-base", RAZORPAY::base);
        r.add("aero.public-base-url", () -> "https://booking.example.test");
    }

    @AfterAll
    static void stop() {
        RAZORPAY.server.stop(0);
    }

    @Autowired private WebApplicationContext context;
    @Autowired private JdbcTemplate jdbc;
    private MockMvc mvc;

    @BeforeEach
    public void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    private long flight() {
        String number = "R" + String.format("%04d", SEQ.getAndIncrement());
        LocalDateTime dep = LocalDateTime.now().plusDays(5).truncatedTo(ChronoUnit.SECONDS);
        jdbc.update("INSERT INTO flights (flight_number, source, destination, departure_time, arrival_time, total_seats, " +
                "available_seats, price, seat_layout) VALUES (?,'RzA','RzB',?,?,60,60,2000,'ABC-DEF')",
                number, Timestamp.valueOf(dep), Timestamp.valueOf(dep.plusHours(2)));
        return jdbc.queryForObject("SELECT flight_id FROM flights WHERE flight_number = ?", Long.class, number);
    }

    private String checkout(String username, long flightId, String seat) throws Exception {
        return mvc.perform(post("/api/checkout").with(user(username).roles("USER")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + username + "@example.com\",\"phone\":\"9876543210\",\"flightId\":" + flightId
                                + ",\"passengers\":[{\"passengerName\":\"Razor Pay\",\"seatNumber\":\"" + seat + "\",\"mealPreference\":\"VEG\"}]}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
    }

    private String bookingStatus(long bookingId) {
        return jdbc.queryForObject("SELECT booking_status FROM bookings WHERE booking_id = ?", String.class, bookingId);
    }

    private String pnr(long bookingId) {
        return jdbc.queryForObject("SELECT pnr FROM bookings WHERE booking_id = ?", String.class, bookingId);
    }

    @Test
    void checkoutSignatureServerFetchAndWebhooksOverHttp() throws Exception {
        long f = flight();
        String body = checkout("rina", f, "A1");
        long id = ((Number) JsonPath.read(body, "$.bookingId")).longValue();
        String orderId = JsonPath.read(body, "$.razorpay.orderId");
        assertThat((String) JsonPath.read(body, "$.razorpay.keyId")).isEqualTo(KEY_ID);
        // the order was created on "Razorpay" for the server-side total in paise (2000 + 250 meal + 5 % tax = 2350)
        assertThat(RAZORPAY.orders.get(orderId)).isEqualTo(235000L);
        assertThat(((Number) JsonPath.read(body, "$.razorpay.amountPaise")).longValue()).isEqualTo(235000L);
        assertThat(body).doesNotContain(KEY_SECRET).doesNotContain(WEBHOOK_SECRET);

        // a browser claiming success with a forged signature changes nothing
        mvc.perform(post("/api/payments/razorpay/verify").with(user("rina").roles("USER")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"razorpay_order_id\":\"" + orderId + "\",\"razorpay_payment_id\":\"pay_INT1\",\"razorpay_signature\":\"forged\"}"))
                .andExpect(status().isBadRequest());
        assertThat(bookingStatus(id)).isEqualTo("PENDING_PAYMENT");

        // the customer really pays; Checkout hands the browser a genuine signature
        RAZORPAY.customerPays("pay_INT1", orderId, "captured");
        String sig = PaymentService.hmacHex(KEY_SECRET.getBytes(StandardCharsets.UTF_8), orderId + "|pay_INT1");
        int before = RAZORPAY.calls.size();
        mvc.perform(post("/api/payments/razorpay/verify").with(user("rina").roles("USER")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"razorpay_order_id\":\"" + orderId + "\",\"razorpay_payment_id\":\"pay_INT1\",\"razorpay_signature\":\"" + sig + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.bookingStatus").value("CONFIRMED"));
        assertThat(RAZORPAY.calls.subList(before, RAZORPAY.calls.size())).contains("GET /v1/payments/pay_INT1");
        assertThat(pnr(id)).matches("^[A-HJ-NP-Z2-9]{6}$");

        // the webhook for the same payment arrives afterwards: signature checked, processed once
        String hook = "{\"entity\":\"event\",\"event\":\"payment.captured\",\"payload\":{\"payment\":{\"entity\":{\"id\":\"pay_INT1\"," +
                "\"order_id\":\"" + orderId + "\",\"amount\":235000,\"currency\":\"INR\",\"status\":\"captured\"}}}}";
        mvc.perform(post("/api/payments/webhook/razorpay").contentType(MediaType.APPLICATION_JSON).content(hook)
                .header("X-Razorpay-Signature", "0".repeat(64))).andExpect(status().isBadRequest());
        mvc.perform(post("/api/payments/webhook/razorpay").contentType(MediaType.APPLICATION_JSON).content(hook)
                .header("X-Razorpay-Signature", PaymentService.hmacHex(WEBHOOK_SECRET.getBytes(StandardCharsets.UTF_8), hook)))
                .andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM payments WHERE booking_id = ? AND status = 'SUCCESS'", Integer.class, id))
                .isEqualTo(1);
    }

    @Test
    void webhookAloneConfirmsWhenTheBrowserNeverReturnsAndFailuresKeepTheHold() throws Exception {
        long f = flight();
        // customer 1 pays but closes the browser: only the webhook arrives
        String body = checkout("sam", f, "B2");
        long id = ((Number) JsonPath.read(body, "$.bookingId")).longValue();
        String orderId = JsonPath.read(body, "$.razorpay.orderId");
        String hook = "{\"event\":\"order.paid\",\"payload\":{\"payment\":{\"entity\":{\"id\":\"pay_INT2\",\"order_id\":\""
                + orderId + "\",\"amount\":235000,\"status\":\"captured\"}},\"order\":{\"entity\":{\"id\":\"" + orderId + "\"}}}}";
        mvc.perform(post("/api/payments/webhook/razorpay").contentType(MediaType.APPLICATION_JSON).content(hook)
                .header("X-Razorpay-Signature", PaymentService.hmacHex(WEBHOOK_SECRET.getBytes(StandardCharsets.UTF_8), hook)))
                .andExpect(status().isOk());
        assertThat(bookingStatus(id)).isEqualTo("CONFIRMED");
        assertThat(pnr(id)).isNotNull();

        // customer 2's payment fails: payment FAILED, seats still held for a retry, no PNR
        String body2 = checkout("tara", f, "C3");
        long id2 = ((Number) JsonPath.read(body2, "$.bookingId")).longValue();
        String order2 = JsonPath.read(body2, "$.razorpay.orderId");
        String failed = "{\"event\":\"payment.failed\",\"payload\":{\"payment\":{\"entity\":{\"id\":\"pay_INT3\",\"order_id\":\""
                + order2 + "\",\"amount\":235000,\"status\":\"failed\",\"error_description\":\"Payment was declined by the bank\"}}}}";
        mvc.perform(post("/api/payments/webhook/razorpay").contentType(MediaType.APPLICATION_JSON).content(failed)
                .header("X-Razorpay-Signature", PaymentService.hmacHex(WEBHOOK_SECRET.getBytes(StandardCharsets.UTF_8), failed)))
                .andExpect(status().isOk());
        assertThat(bookingStatus(id2)).isEqualTo("PENDING_PAYMENT");
        assertThat(pnr(id2)).isNull();
        assertThat(jdbc.queryForObject("SELECT failure_reason FROM payments WHERE provider_order_id = ?", String.class, order2))
                .isEqualTo("Payment was declined by the bank");

        // a webhook with a tampered amount is never trusted to confirm
        String body3 = checkout("uma", f, "D4");
        long id3 = ((Number) JsonPath.read(body3, "$.bookingId")).longValue();
        String order3 = JsonPath.read(body3, "$.razorpay.orderId");
        String cheap = "{\"event\":\"payment.captured\",\"payload\":{\"payment\":{\"entity\":{\"id\":\"pay_INT4\",\"order_id\":\""
                + order3 + "\",\"amount\":100,\"status\":\"captured\"}}}}";
        mvc.perform(post("/api/payments/webhook/razorpay").contentType(MediaType.APPLICATION_JSON).content(cheap)
                .header("X-Razorpay-Signature", PaymentService.hmacHex(WEBHOOK_SECRET.getBytes(StandardCharsets.UTF_8), cheap)))
                .andExpect(status().isOk());
        assertThat(bookingStatus(id3)).isEqualTo("PENDING_PAYMENT");
    }

    private static String qrCredited(String paymentId, String qrId, long amountPaise) {
        return "{\"entity\":\"event\",\"event\":\"qr_code.credited\",\"payload\":{\"payment\":{\"entity\":{\"id\":\"" + paymentId
                + "\",\"amount\":" + amountPaise + ",\"currency\":\"INR\",\"status\":\"captured\",\"method\":\"upi\"}},"
                + "\"qr_code\":{\"entity\":{\"id\":\"" + qrId + "\",\"entity\":\"qr_code\",\"status\":\"active\"}}}}";
    }

    private org.springframework.test.web.servlet.ResultActions webhook(String body, String signature) throws Exception {
        return mvc.perform(post("/api/payments/webhook/razorpay").contentType(MediaType.APPLICATION_JSON).content(body)
                .header("X-Razorpay-Signature", signature));
    }

    private static String signed(String body) {
        return PaymentService.hmacHex(WEBHOOK_SECRET.getBytes(StandardCharsets.UTF_8), body);
    }

    @Test
    void checkoutShowsASingleUseUpiQrForTheExactAmountAndOnlyTheSignedWebhookConfirmsIt() throws Exception {
        long f = flight();
        String body = checkout("qrpay", f, "E5");
        long id = ((Number) JsonPath.read(body, "$.bookingId")).longValue();
        String ref = JsonPath.read(body, "$.reference");
        String qrId = jdbc.queryForObject("SELECT provider_qr_id FROM payments WHERE reference = ?", String.class, ref);

        // the QR code was created on "Razorpay" for the server-side total, single use, fixed amount, closing with the hold
        JsonNode req = RAZORPAY.qrCodes.get(qrId);
        assertThat(req.path("type").asText()).isEqualTo("upi_qr");
        assertThat(req.path("usage").asText()).isEqualTo("single_use");
        assertThat(req.path("fixed_amount").asBoolean()).isTrue();
        assertThat(req.path("payment_amount").asLong()).isEqualTo(235000L);
        assertThat(req.path("notes").path("payment_reference").asText()).isEqualTo(ref);
        long holdEnds = jdbc.queryForObject("SELECT hold_expires_at FROM bookings WHERE booking_id = ?", Timestamp.class, id)
                .toLocalDateTime().atZone(java.time.ZoneId.systemDefault()).toEpochSecond();
        assertThat(req.path("close_by").asLong()).isBetween(holdEnds - 1, holdEnds + 1);
        assertThat((String) JsonPath.read(body, "$.upiQrImageUrl")).isEqualTo("https://rzp.io/i/" + qrId);
        mvc.perform(get("/api/payments/" + ref).with(user("qrpay").roles("USER")))
                .andExpect(jsonPath("$.upiQrImageUrl").value("https://rzp.io/i/" + qrId));

        // a forged webhook changes nothing
        String hook = qrCredited("pay_QR1", qrId, 235000);
        webhook(hook, "0".repeat(64)).andExpect(status().isBadRequest());
        assertThat(bookingStatus(id)).isEqualTo("PENDING_PAYMENT");
        assertThat(pnr(id)).isNull();

        // the signed qr_code.credited webhook confirms, issues the PNR and closes the QR code
        webhook(hook, signed(hook)).andExpect(status().isOk());
        assertThat(bookingStatus(id)).isEqualTo("CONFIRMED");
        assertThat(pnr(id)).matches("^[A-HJ-NP-Z2-9]{6}$");
        assertThat(jdbc.queryForMap("SELECT status, provider_payment_id, verified_by FROM payments WHERE reference = ?", ref))
                .containsEntry("STATUS", "SUCCESS").containsEntry("PROVIDER_PAYMENT_ID", "pay_QR1")
                .containsEntry("VERIFIED_BY", "razorpay-qr-webhook");
        assertThat(RAZORPAY.closedQr).contains(qrId);
        mvc.perform(get("/api/payments/" + ref).with(user("qrpay").roles("USER")))
                .andExpect(jsonPath("$.upiQrImageUrl").doesNotExist());

        // replay: nothing changes
        String pnr = pnr(id);
        webhook(hook, signed(hook)).andExpect(status().isOk());
        assertThat(pnr(id)).isEqualTo(pnr);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM payments WHERE booking_id = ?", Integer.class, id)).isEqualTo(1);

        // a second, different payment for the same attempt is never ignored: recorded for a refund (once)
        String second = qrCredited("pay_QR2", qrId, 235000);
        webhook(second, signed(second)).andExpect(status().isOk());
        webhook(second, signed(second)).andExpect(status().isOk());
        assertThat(jdbc.queryForList("SELECT status FROM payments WHERE booking_id = ? AND provider_payment_id = 'pay_QR2'", String.class, id))
                .containsExactly("REFUND_REQUIRED");
        assertThat(pnr(id)).isEqualTo(pnr);
    }

    @Test
    void qrWebhookWithAWrongAmountOrUnknownQrCodeNeverConfirms() throws Exception {
        long f = flight();
        String body = checkout("qrcheap", f, "F6");
        long id = ((Number) JsonPath.read(body, "$.bookingId")).longValue();
        String ref = JsonPath.read(body, "$.reference");
        String qrId = jdbc.queryForObject("SELECT provider_qr_id FROM payments WHERE reference = ?", String.class, ref);

        String unknown = qrCredited("pay_QR9", "qr_NOT_OURS", 235000);
        webhook(unknown, signed(unknown)).andExpect(status().isOk());
        assertThat(bookingStatus(id)).isEqualTo("PENDING_PAYMENT");

        String cheap = qrCredited("pay_QR3", qrId, 100);
        webhook(cheap, signed(cheap)).andExpect(status().isOk());
        assertThat(bookingStatus(id)).isEqualTo("PENDING_PAYMENT");
        assertThat(pnr(id)).isNull();
        assertThat(jdbc.queryForObject("SELECT status FROM payments WHERE reference = ?", String.class, ref)).isEqualTo("FAILED");
    }

    @Test
    void checkoutStillWorksWhenTheQrCodesFeatureIsNotEnabled() throws Exception {
        RAZORPAY.qrDisabled = true;
        try {
            String body = checkout("noqr", flight(), "A7");
            String ref = JsonPath.read(body, "$.reference");
            assertThat(body).doesNotContain("upiQrImageUrl");
            assertThat((String) JsonPath.read(body, "$.razorpay.orderId")).startsWith("order_INT");
            assertThat(jdbc.queryForObject("SELECT provider_qr_id FROM payments WHERE reference = ?", String.class, ref)).isNull();
        } finally {
            RAZORPAY.qrDisabled = false;
        }
    }

    @Test
    void adminReadinessShowsWebhookSetupWithoutSecretsAndChecksTheKeys() throws Exception {
        String cfg = mvc.perform(get("/api/admin/payments/config").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("RAZORPAY"))
                .andExpect(jsonPath("$.razorpay.keyMode").value("TEST"))
                .andExpect(jsonPath("$.razorpay.keySecretConfigured").value(true))
                .andExpect(jsonPath("$.razorpay.webhookSecretConfigured").value(true))
                .andExpect(jsonPath("$.razorpay.webhookUrl").value("https://booking.example.test/api/payments/webhook/razorpay"))
                .andExpect(jsonPath("$.razorpay.webhookEvents").value(contains("payment.captured", "payment.failed", "order.paid", "qr_code.credited")))
                .andExpect(jsonPath("$.missing").isEmpty())
                .andExpect(jsonPath("$.ready").value(true))
                .andReturn().getResponse().getContentAsString();
        assertThat(cfg).doesNotContain(KEY_SECRET).doesNotContain(WEBHOOK_SECRET);
        mvc.perform(get("/api/admin/payments/config").with(user("rina").roles("USER"))).andExpect(status().isForbidden());

        mvc.perform(post("/api/admin/payments/razorpay/check").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.ok").value(true)).andExpect(jsonPath("$.httpStatus").value(200));
        assertThat(RAZORPAY.calls).contains("GET /v1/orders");
    }

    @Test
    void wrongKeysAreReportedByTheCredentialCheck() {
        RazorpayClient wrong = new RazorpayClient(KEY_ID, "not-the-secret", RAZORPAY.base());
        assertThat(wrong.checkCredentials()).isEqualTo(401);
    }
}
