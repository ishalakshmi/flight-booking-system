package FlightBooking.payment;

import FlightBooking.exception.ResourceNotFoundException;
import FlightBooking.model.Booking;
import FlightBooking.repository.BookingRepository;
import FlightBooking.service.BookingService;
import com.aero.service.QrCodeService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Payment for online bookings. A booking made on the website is created as
 * PENDING_PAYMENT (seats held for {@code hold-minutes}) and becomes CONFIRMED
 * <b>only</b> inside {@link #applySuccess}, which runs after a server-side
 * verification:
 * <ul>
 *   <li><b>RAZORPAY</b> – checkout signature HMAC(order|payment, key secret) plus
 *       a server-side fetch of the payment from Razorpay (status, order, amount),
 *       and the signed webhook (X-Razorpay-Signature, webhook secret). Each
 *       attempt also gets a single-use, fixed-amount Razorpay UPI QR code
 *       (scan with Google Pay / PhonePe / Paytm / BHIM); its payment is
 *       confirmed only by the signed "qr_code.credited" webhook.</li>
 *   <li><b>UPI_DIRECT</b> – dynamic UPI QR / upi:// intent to the configured
 *       merchant UPI ID. A plain UPI transfer gives the server no proof of
 *       payment, so an administrator confirms it against the bank statement
 *       (UTR). The customer's "I have paid" never confirms anything.</li>
 *   <li><b>SIMULATED</b> – development/test only (refused in the prod profile):
 *       a signed simulated gateway event goes through the same verification.</li>
 *   <li><b>DISABLED</b> – no online payment possible.</li>
 * </ul>
 * applySuccess is idempotent (row lock + conditional updates): repeated
 * callbacks never double-confirm, and a payment arriving after the hold expired
 * is flagged REFUND_REQUIRED instead of creating a booking.
 */
@Service
public class PaymentService {

    public enum Mode { DISABLED, SIMULATED, UPI_DIRECT, RAZORPAY }

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);
    private static final Pattern VPA = Pattern.compile("^[A-Za-z0-9.\\-_]{2,256}@[A-Za-z]{2,64}$");
    private static final Pattern UTR = Pattern.compile("^[0-9]{12}$");
    private static final String REF_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

    private final PaymentRepository payments;
    private final BookingRepository bookingRepository;
    private final BookingService bookingService;
    private final QrCodeService qr;
    private final TransactionTemplate tx;
    private final ObjectMapper json = new ObjectMapper();
    private final SecureRandom random = new SecureRandom();
    private final byte[] simulatorSecret = new byte[32];

    private final Mode mode;
    private final Duration hold;
    private final Duration utrHold;
    private final String upiVpa;
    private final String upiPayeeName;
    private final String upiMerchantCode;       // optional merchant category code (MCC), e.g. 4511 airlines
    private final String razorpayKeyId;
    private final String razorpayKeySecret;
    private final String razorpayWebhookSecret;
    private final String publicBaseUrl;
    private RazorpayClient razorpay;

    /** RAZORPAY: also offer a dynamic UPI QR code (needs the QR Codes feature on the Razorpay account). */
    @Value("${flightbooking.payment.razorpay.upi-qr:true}")
    private boolean razorpayUpiQr = true;

    /** Events to enable for the webhook in the Razorpay dashboard. */
    public static final List<String> RAZORPAY_WEBHOOK_EVENTS =
            List.of("payment.captured", "payment.failed", "order.paid", "qr_code.credited");
    static final String RAZORPAY_WEBHOOK_PATH = "/api/payments/webhook/razorpay";

    public PaymentService(PaymentRepository payments, BookingRepository bookingRepository,
                          BookingService bookingService, QrCodeService qr, PlatformTransactionManager txManager,
                          Environment env,
                          @Value("${flightbooking.payment.mode:DISABLED}") Mode mode,
                          @Value("${flightbooking.payment.hold-minutes:10}") long holdMinutes,
                          @Value("${flightbooking.payment.utr-hold-minutes:30}") long utrHoldMinutes,
                          @Value("${flightbooking.payment.upi.vpa:}") String upiVpa,
                          @Value("${flightbooking.payment.upi.payee-name:}") String upiPayeeName,
                          @Value("${flightbooking.payment.upi.merchant-code:}") String upiMerchantCode,
                          @Value("${flightbooking.payment.razorpay.key-id:}") String razorpayKeyId,
                          @Value("${flightbooking.payment.razorpay.key-secret:}") String razorpayKeySecret,
                          @Value("${flightbooking.payment.razorpay.webhook-secret:}") String razorpayWebhookSecret,
                          @Value("${flightbooking.payment.razorpay.api-base:https://api.razorpay.com}") String razorpayApiBase,
                          @Value("${aero.public-base-url:}") String publicBaseUrl) {
        this.payments = payments;
        this.bookingRepository = bookingRepository;
        this.bookingService = bookingService;
        this.qr = qr;
        this.tx = new TransactionTemplate(txManager);
        this.mode = mode;
        this.hold = Duration.ofMinutes(holdMinutes);
        this.utrHold = Duration.ofMinutes(utrHoldMinutes);
        this.upiVpa = upiVpa == null ? "" : upiVpa.trim();
        this.upiPayeeName = upiPayeeName == null ? "" : upiPayeeName.trim();
        this.upiMerchantCode = upiMerchantCode == null ? "" : upiMerchantCode.trim();
        this.razorpayKeyId = razorpayKeyId;
        this.razorpayKeySecret = razorpayKeySecret;
        this.razorpayWebhookSecret = razorpayWebhookSecret;
        String base = publicBaseUrl == null ? "" : publicBaseUrl.trim();
        this.publicBaseUrl = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        random.nextBytes(simulatorSecret);

        if (mode == Mode.SIMULATED && Arrays.asList(env.getActiveProfiles()).contains("prod")) {
            throw new IllegalStateException("flightbooking.payment.mode=SIMULATED is not allowed in the prod profile.");
        }
        if (mode == Mode.UPI_DIRECT && (!VPA.matcher(this.upiVpa).matches() || this.upiPayeeName.isBlank())) {
            throw new IllegalStateException("UPI_DIRECT needs flightbooking.payment.upi.vpa (merchant UPI ID, e.g. name@bank) "
                    + "and flightbooking.payment.upi.payee-name.");
        }
        if (!this.upiMerchantCode.isEmpty() && !this.upiMerchantCode.matches("^[0-9]{4}$")) {
            throw new IllegalStateException("flightbooking.payment.upi.merchant-code must be a 4-digit merchant category code (e.g. 4511).");
        }
        if (mode == Mode.RAZORPAY) {
            if (isBlank(razorpayKeyId) || isBlank(razorpayKeySecret) || isBlank(razorpayWebhookSecret)) {
                throw new IllegalStateException("RAZORPAY needs flightbooking.payment.razorpay.key-id, key-secret and webhook-secret.");
            }
            this.razorpay = new RazorpayClient(razorpayKeyId, razorpayKeySecret, razorpayApiBase);
            log.info("Razorpay {} keys configured; webhook URL to register: {}", razorpayKeyMode(),
                    this.publicBaseUrl.isEmpty() ? "<APP_BASE_URL>" + RAZORPAY_WEBHOOK_PATH : this.publicBaseUrl + RAZORPAY_WEBHOOK_PATH);
            if (!this.publicBaseUrl.startsWith("https://")) {
                log.warn("Razorpay webhooks need a public HTTPS address: set APP_BASE_URL (e.g. https://booking.example.com).");
            }
        }
        log.info("Online payment mode: {}{}", mode, mode == Mode.SIMULATED ? " (TEST ONLY – no real money)" : "");
    }

    /** For tests: replace the Razorpay HTTP client. */
    void useRazorpayClient(RazorpayClient client) {
        this.razorpay = client;
    }

    public Mode mode() { return mode; }

    private String razorpayKeyMode() {
        if (razorpayKeyId == null) return "none";
        if (razorpayKeyId.startsWith("rzp_live_")) return "LIVE";
        if (razorpayKeyId.startsWith("rzp_test_")) return "TEST";
        return "unrecognised";
    }

    /**
     * Payment readiness for the admin page: what is configured and what is
     * still missing. Secrets are never returned – only whether they are set.
     */
    public Map<String, Object> configuration() {
        Map<String, Object> c = new LinkedHashMap<>();
        List<String> missing = new java.util.ArrayList<>();
        List<String> notes = new java.util.ArrayList<>();
        c.put("mode", mode);
        c.put("publicBaseUrl", publicBaseUrl.isEmpty() ? null : publicBaseUrl);
        c.put("holdMinutes", hold.toMinutes());

        Map<String, Object> upi = new LinkedHashMap<>();
        upi.put("merchantVpa", upiVpa.isEmpty() ? null : upiVpa);        // shown to every customer anyway
        upi.put("payeeName", upiPayeeName.isEmpty() ? null : upiPayeeName);
        upi.put("merchantCategoryCode", upiMerchantCode.isEmpty() ? null : upiMerchantCode);
        upi.put("valid", VPA.matcher(upiVpa).matches() && !upiPayeeName.isBlank());
        c.put("upi", upi);

        Map<String, Object> rz = new LinkedHashMap<>();
        rz.put("keyMode", isBlank(razorpayKeyId) ? null : razorpayKeyMode());
        rz.put("keyIdConfigured", !isBlank(razorpayKeyId));
        rz.put("keySecretConfigured", !isBlank(razorpayKeySecret));
        rz.put("webhookSecretConfigured", !isBlank(razorpayWebhookSecret));
        rz.put("webhookUrl", publicBaseUrl.isEmpty() ? null : publicBaseUrl + RAZORPAY_WEBHOOK_PATH);
        rz.put("webhookEvents", RAZORPAY_WEBHOOK_EVENTS);
        rz.put("upiQrEnabled", razorpayUpiQr);
        c.put("razorpay", rz);

        switch (mode) {
            case DISABLED -> missing.add("PAYMENT_MODE (UPI_DIRECT or RAZORPAY) – online payment is switched off");
            case SIMULATED -> notes.add("SIMULATED is a test gateway: no real money moves. Not allowed in production.");
            case UPI_DIRECT -> notes.add("Direct UPI has no payment callback: an administrator must match every UTR "
                    + "against the bank statement before approving it.");
            case RAZORPAY -> {
                if (!publicBaseUrl.startsWith("https://")) {
                    missing.add("APP_BASE_URL with https:// – Razorpay delivers webhooks only to a public HTTPS address");
                }
                if ("TEST".equals(razorpayKeyMode())) {
                    notes.add("Razorpay TEST keys: payments use Razorpay's sandbox. Switch to rzp_live_ keys for real money.");
                }
                notes.add("In the Razorpay dashboard (Settings → Webhooks) add the webhook URL with the events "
                        + String.join(", ", RAZORPAY_WEBHOOK_EVENTS) + " and the same secret as RAZORPAY_WEBHOOK_SECRET.");
                if (razorpayUpiQr) {
                    notes.add("The UPI QR code on the payment page uses the Razorpay QR Codes API – it must be enabled for "
                            + "your Razorpay account. If it is not, the page offers Razorpay Checkout only "
                            + "(set RAZORPAY_UPI_QR=false to stop trying).");
                }
            }
        }
        if (!publicBaseUrl.startsWith("https://")) {
            notes.add("Boarding-pass QR codes link to <APP_BASE_URL>/bp/<token>. Without an https APP_BASE_URL they use the "
                    + "address the pass was opened with, which phones outside this network cannot reach, and phone "
                    + "browsers block the camera scanner on plain http.");
        }
        c.put("missing", missing);
        c.put("notes", notes);
        c.put("ready", missing.isEmpty() && mode != Mode.SIMULATED);
        return c;
    }

    /** Admin "test connection": checks the Razorpay key id / secret against the Razorpay API. */
    public Map<String, Object> checkRazorpayCredentials() {
        if (mode != Mode.RAZORPAY) {
            throw new IllegalStateException("Razorpay is not the configured payment provider.");
        }
        int code = razorpay.checkCredentials();
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("httpStatus", code);
        r.put("ok", code == 200);
        r.put("message", code == 200 ? "Razorpay accepted the API keys (" + razorpayKeyMode() + " mode)."
                : code == 401 ? "Razorpay rejected the key id / key secret." : "Razorpay answered HTTP " + code + ".");
        return r;
    }

    public Duration holdDuration() { return hold; }

    // ── start / view ─────────────────────────────────────────────────────────

    /** Opens (or re-uses) the payment attempt for a held booking. */
    public Map<String, Object> startPayment(Booking booking) {
        if (mode == Mode.DISABLED) {
            throw new IllegalStateException("Online payment is not configured on this server. Please contact the airline.");
        }
        if (!BookingService.STATUS_PENDING_PAYMENT.equals(booking.getBookingStatus())) {
            throw new IllegalStateException("This booking is " + booking.getBookingStatus() + " and cannot be paid.");
        }
        PaymentRepository.Payment open = payments.findByBooking(booking.getBookingId()).stream()
                .filter(p -> p.status().equals("PENDING") || p.status().equals("AWAITING_VERIFICATION"))
                .findFirst().orElse(null);
        if (open == null) {
            String ref = newReference();
            String orderId = null;
            if (mode == Mode.RAZORPAY) {
                orderId = razorpay.createOrder(toPaise(booking.getTotalFare()), ref, Map.of("booking_id", String.valueOf(booking.getBookingId()), "payment_reference", ref)).id();
            }
            payments.insert(ref, booking.getBookingId(), mode.name(), booking.getTotalFare(), orderId);
            if (mode == Mode.RAZORPAY && razorpayUpiQr) {
                createRazorpayQr(ref, booking);
            }
            open = payments.findByReference(ref).orElseThrow();
        }
        return view(open, booking);
    }

    public Map<String, Object> view(String reference, Authentication auth) {
        PaymentRepository.Payment p = payments.findByReference(reference)
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found."));
        Booking booking = bookingService.getBookingById(p.bookingId());
        requireOwnerOrAdmin(booking, auth);
        return view(p, booking);
    }

    private Map<String, Object> view(PaymentRepository.Payment p, Booking booking) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("reference", p.reference());
        v.put("mode", p.provider());
        v.put("status", p.status());
        v.put("amount", p.amount());
        v.put("currency", p.currency());
        v.put("failureReason", p.failureReason());
        v.put("utr", p.utr());
        v.put("pnr", booking.getPnr());          // null until the payment is verified
        v.put("bookingId", booking.getBookingId());
        v.put("bookingStatus", booking.getBookingStatus());
        v.put("holdExpiresAt", booking.getHoldExpiresAt());
        v.put("booking", booking);
        if (Mode.UPI_DIRECT.name().equals(p.provider())) {
            String link = upiLink(p);
            v.put("upiLink", link);
            v.put("upiQrPng", qr.generateQrBase64(link, 320));
            v.put("payee", Map.of("vpa", upiVpa, "name", upiPayeeName));
        }
        if (Mode.RAZORPAY.name().equals(p.provider())) {
            v.put("razorpay", Map.of("keyId", razorpayKeyId, "orderId", p.providerOrderId(),
                    "amountPaise", toPaise(p.amount()), "currency", p.currency()));
            if (p.providerQrImage() != null && "PENDING".equals(p.status())) {
                v.put("upiQrImageUrl", p.providerQrImage());
            }
        }
        if (mode == Mode.SIMULATED) {
            // the customer must see that this is not a live payment and why
            v.put("liveCredentialsMissing", List.of("RAZORPAY_KEY_ID", "RAZORPAY_KEY_SECRET", "RAZORPAY_WEBHOOK_SECRET"));
        }
        return v;
    }

    /**
     * Single-use Razorpay UPI QR code for the exact amount of this attempt,
     * closed automatically when the seat hold ends. Best effort: if Razorpay
     * refuses (feature not enabled, hold about to end), Checkout still works.
     */
    private void createRazorpayQr(String reference, Booking booking) {
        long closeBy = booking.getHoldExpiresAt() == null ? 0
                : booking.getHoldExpiresAt().atZone(java.time.ZoneId.systemDefault()).toEpochSecond();
        if (closeBy - java.time.Instant.now().getEpochSecond() < 180) {
            return;   // Razorpay needs close_by at least a few minutes ahead
        }
        try {
            RazorpayClient.QrCode code = razorpay.createUpiQr(toPaise(booking.getTotalFare()), "Flight booking",
                    "Flight booking " + reference, closeBy,
                    Map.of("booking_id", String.valueOf(booking.getBookingId()), "payment_reference", reference));
            payments.setProviderQr(reference, code.id(), code.imageUrl());
        } catch (RuntimeException e) {
            log.warn("Razorpay UPI QR code not created for {} ({}); Razorpay Checkout remains available.", reference, e.getMessage());
        }
    }

    /** Closes the QR code of a finished attempt so it cannot be paid a second time (best effort). */
    private void closeRazorpayQr(PaymentRepository.Payment p) {
        if (razorpay == null || p == null || p.providerQrId() == null) return;
        try {
            razorpay.closeQr(p.providerQrId());
        } catch (RuntimeException e) {
            log.warn("Could not close Razorpay QR code {} ({}); it closes itself when the hold ends.", p.providerQrId(), e.getMessage());
        }
    }

    /** upi://pay intent (NPCI UPI linking specification); also encoded in the QR code. */
    private String upiLink(PaymentRepository.Payment p) {
        return "upi://pay?pa=" + enc(upiVpa) + "&pn=" + enc(upiPayeeName)
                + (upiMerchantCode.isEmpty() ? "" : "&mc=" + upiMerchantCode) + "&am=" + p.amount().setScale(2).toPlainString()
                + "&cu=INR&tn=" + enc("Flight booking " + p.reference()) + "&tr=" + enc(p.reference());
    }

    // ── SIMULATED (tests / local development only) ──────────────────────────

    /**
     * Emulates a gateway: produces a signed event and feeds it through the same
     * verification as a real webhook. Only in SIMULATED mode.
     */
    public Map<String, Object> simulate(String reference, String outcome, Authentication auth) {
        if (mode != Mode.SIMULATED) {
            throw new IllegalStateException("The payment simulator is only available in SIMULATED (test) mode.");
        }
        PaymentRepository.Payment p = payments.findByReference(reference)
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found."));
        requireOwnerOrAdmin(bookingService.getBookingById(p.bookingId()), auth);
        String o = outcome == null ? "" : outcome.trim().toUpperCase();
        if (!List.of("SUCCESS", "FAILED", "PENDING").contains(o)) {
            throw new IllegalArgumentException("outcome must be SUCCESS, FAILED or PENDING.");
        }
        try {
            String body = json.writeValueAsString(Map.of("reference", reference, "outcome", o,
                    "providerPaymentId", "sim_" + newReference().toLowerCase(), "amountPaise", toPaise(p.amount())));
            handleSimulatorEvent(body, hmacHex(simulatorSecret, body));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
        return view(reference, auth);
    }

    void handleSimulatorEvent(String body, String signature) {
        if (!constantTimeEquals(hmacHex(simulatorSecret, body), signature)) {
            throw new SecurityException("Invalid simulator signature.");
        }
        try {
            JsonNode n = json.readTree(body);
            String ref = n.path("reference").asText();
            switch (n.path("outcome").asText()) {
                case "SUCCESS" -> applySuccess(ref, n.path("providerPaymentId").asText(), n.path("amountPaise").asLong(), "simulator");
                case "FAILED" -> payments.markStatus(ref, "FAILED", "Payment declined (simulated).", "simulator");
                default -> { /* PENDING: nothing changes yet */ }
            }
        } catch (java.io.IOException e) {
            throw new IllegalArgumentException("Malformed simulator event.");
        }
    }

    // ── UPI_DIRECT ───────────────────────────────────────────────────────────

    /** The customer reports the UPI transaction reference. Does NOT confirm the booking. */
    public Map<String, Object> submitUtr(String reference, String utr, Authentication auth) {
        if (mode != Mode.UPI_DIRECT) {
            throw new IllegalStateException("UTR submission is only used for direct UPI payments.");
        }
        String u = utr == null ? "" : utr.trim();
        if (!UTR.matcher(u).matches()) {
            throw new IllegalArgumentException("Enter the 12-digit UPI transaction reference (UTR) from your UPI app.");
        }
        PaymentRepository.Payment p = payments.findByReference(reference)
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found."));
        Booking booking = bookingService.getBookingById(p.bookingId());
        requireOwnerOrAdmin(booking, auth);
        if (payments.recordUtr(reference, u) != 1) {
            throw new IllegalStateException("This payment is already " + p.status() + ".");
        }
        // give the airline time to match the transfer before the seats are released
        bookingRepository.extendHold(booking.getBookingId(), LocalDateTime.now().plus(utrHold));
        return view(reference, auth);
    }

    /** Administrator decision after checking the merchant account / bank statement. */
    public Map<String, Object> adminVerify(String reference, boolean approve, String note, Authentication admin) {
        PaymentRepository.Payment p = payments.findByReference(reference)
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found."));
        if (approve) {
            applySuccess(reference, p.utr() == null ? null : "UTR-" + p.utr(), toPaise(p.amount()), "admin:" + admin.getName());
        } else if (payments.markStatus(reference, "FAILED", note == null || note.isBlank()
                ? "Payment not found in the merchant account." : note.trim(), "admin:" + admin.getName()) != 1) {
            throw new IllegalStateException("This payment is already " + p.status() + ".");
        }
        return view(reference, admin);
    }

    // ── RAZORPAY ─────────────────────────────────────────────────────────────

    /** Called by the browser after Razorpay Checkout; verified server-side before anything changes. */
    public Map<String, Object> razorpayVerify(String orderId, String paymentId, String signature, Authentication auth) {
        if (mode != Mode.RAZORPAY) {
            throw new IllegalStateException("Razorpay is not the configured payment provider.");
        }
        PaymentRepository.Payment p = payments.findByProviderOrderId(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found."));
        requireOwnerOrAdmin(bookingService.getBookingById(p.bookingId()), auth);
        if (!constantTimeEquals(hmacHex(razorpayKeySecret.getBytes(StandardCharsets.UTF_8), orderId + "|" + paymentId), signature)) {
            throw new SecurityException("Payment signature verification failed.");
        }
        RazorpayClient.PaymentInfo info = razorpay.fetchPayment(paymentId);
        if (!orderId.equals(info.orderId())) {
            throw new SecurityException("Payment does not belong to this order.");
        }
        if ("captured".equals(info.status())) {
            applySuccess(p.reference(), info.id(), info.amountPaise(), "razorpay");
            closeRazorpayQr(p);
        } else if ("failed".equals(info.status())) {
            payments.markStatus(p.reference(), "FAILED", "Payment failed at Razorpay.", "razorpay");
        }   // authorized / created: still pending – the webhook will finish it
        return view(p.reference(), auth);
    }

    /** Razorpay webhook (payment.captured, order.paid, payment.failed). Signature over the raw body. */
    public void razorpayWebhook(String rawBody, String signature) {
        if (mode != Mode.RAZORPAY) {
            throw new IllegalStateException("Razorpay is not the configured payment provider.");
        }
        if (signature == null || !constantTimeEquals(hmacHex(razorpayWebhookSecret.getBytes(StandardCharsets.UTF_8), rawBody), signature)) {
            throw new SecurityException("Invalid webhook signature.");
        }
        try {
            JsonNode n = json.readTree(rawBody);
            JsonNode payment = n.path("payload").path("payment").path("entity");
            if ("qr_code.credited".equals(n.path("event").asText())) {
                // payment made by scanning the dynamic UPI QR code (no Razorpay order involved)
                String qrId = n.path("payload").path("qr_code").path("entity").path("id").asText();
                PaymentRepository.Payment p = payments.findByProviderQrId(qrId).orElse(null);
                if (p == null) {
                    log.warn("Razorpay webhook for unknown QR code {}", qrId);
                    return;
                }
                if ("captured".equals(payment.path("status").asText())) {
                    applySuccess(p.reference(), payment.path("id").asText(), payment.path("amount").asLong(), "razorpay-qr-webhook");
                    closeRazorpayQr(p);
                }
                return;
            }
            String orderId = payment.path("order_id").asText(n.path("payload").path("order").path("entity").path("id").asText());
            PaymentRepository.Payment p = payments.findByProviderOrderId(orderId).orElse(null);
            if (p == null) {
                log.warn("Razorpay webhook for unknown order {}", orderId);
                return;
            }
            switch (n.path("event").asText()) {
                case "payment.captured", "order.paid" -> {
                    applySuccess(p.reference(), payment.path("id").asText(), payment.path("amount").asLong(), "razorpay-webhook");
                    closeRazorpayQr(p);
                }
                case "payment.failed" ->
                        payments.markStatus(p.reference(), "FAILED", payment.path("error_description").asText("Payment failed."), "razorpay-webhook");
                default -> { /* other events ignored */ }
            }
        } catch (java.io.IOException e) {
            throw new IllegalArgumentException("Malformed webhook body.");
        }
    }

    // ── the only place a booking becomes CONFIRMED through payment ───────────

    void applySuccess(String reference, String providerPaymentId, long amountPaise, String verifiedBy) {
        tx.executeWithoutResult(status -> {
            PaymentRepository.Payment p = payments.lockByReference(reference)
                    .orElseThrow(() -> new ResourceNotFoundException("Payment not found."));
            if (p.status().equals("SUCCESS") || p.status().equals("REFUND_REQUIRED")) {
                if (providerPaymentId != null && !providerPaymentId.isBlank()
                        && !providerPaymentId.equals(p.providerPaymentId())
                        && payments.findByProviderPaymentId(providerPaymentId).isEmpty()) {
                    // a SECOND, different payment for the same attempt (e.g. Checkout and the QR code
                    // both paid): never ignore money – record it for a refund
                    String extra = newReference();
                    payments.insert(extra, p.bookingId(), p.provider(), BigDecimal.valueOf(amountPaise, 2), null);
                    payments.markRefundRequired(extra, providerPaymentId,
                            "Duplicate payment for " + reference + " (already paid); refund required.");
                    log.warn("Duplicate payment {} for {} recorded as {} (REFUND_REQUIRED)", providerPaymentId, reference, extra);
                }
                return;   // duplicate callback: already processed
            }
            if (toPaise(p.amount()) != amountPaise) {
                payments.markStatus(reference, "FAILED", "Amount mismatch: expected " + toPaise(p.amount())
                        + " paise, received " + amountPaise + ".", verifiedBy);
                log.warn("Payment {} amount mismatch ({} vs {})", reference, toPaise(p.amount()), amountPaise);
                return;
            }
            boolean confirmed = bookingService.confirmHeldBooking(p.bookingId());
            if (!confirmed) {
                // money arrived but the hold had expired / booking was cancelled
                payments.markRefundRequired(reference, providerPaymentId,
                        "Payment received after the seat hold ended; refund or rebook required.");
                return;
            }
            try {
                payments.markSuccess(reference, providerPaymentId, verifiedBy);
            } catch (DuplicateKeyException e) {
                throw new IllegalStateException("This provider payment was already used for another booking.");
            }
        });
    }

    // ── seat-hold expiry ─────────────────────────────────────────────────────

    /** Abandon checkout: release the held seats now. */
    public void cancelHold(String reference, Authentication auth) {
        PaymentRepository.Payment p = payments.findByReference(reference)
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found."));
        requireOwnerOrAdmin(bookingService.getBookingById(p.bookingId()), auth);
        if (bookingService.releaseHold(p.bookingId())) {
            payments.expireOpenPaymentsOf(p.bookingId(), "Checkout cancelled by the customer.");
            closeRazorpayQr(p);
        }
    }

    @Scheduled(fixedDelayString = "${flightbooking.payment.expiry-check-ms:30000}", initialDelay = 10000)
    public void releaseExpiredHolds() {
        for (Long bookingId : bookingService.findExpiredHolds()) {
            try {
                if (bookingService.releaseHold(bookingId)) {
                    payments.expireOpenPaymentsOf(bookingId, "Payment window expired; seats released.");
                    log.info("Seat hold of booking {} expired and was released.", bookingId);
                }
            } catch (RuntimeException e) {
                log.warn("Could not release hold of booking {}: {}", bookingId, e.getMessage());
            }
        }
    }

    public List<PaymentRepository.Payment> list(String status, int limit) {
        return payments.findByStatus(status == null || status.isBlank() ? null : status.trim().toUpperCase(), limit);
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private void requireOwnerOrAdmin(Booking booking, Authentication auth) {
        boolean admin = auth != null && auth.getAuthorities().stream().anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
        boolean owner = auth != null && booking.getUserAccount() != null && booking.getUserAccount().equals(auth.getName());
        if (!admin && !owner) {
            throw new ResourceNotFoundException("Payment not found.");   // same as unknown: no information leak
        }
    }

    private String newReference() {
        StringBuilder sb = new StringBuilder("PAY");
        for (int i = 0; i < 14; i++) sb.append(REF_ALPHABET.charAt(random.nextInt(REF_ALPHABET.length())));
        return sb.toString();
    }

    static long toPaise(BigDecimal amount) {
        return amount.movePointRight(2).setScale(0, java.math.RoundingMode.HALF_UP).longValueExact();
    }

    static String hmacHex(byte[] key, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException | java.security.InvalidKeyException e) {
            throw new IllegalStateException("HMAC unavailable", e);
        }
    }

    private static boolean constantTimeEquals(String expected, String actual) {
        return actual != null && MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                actual.trim().toLowerCase().getBytes(StandardCharsets.UTF_8));
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
