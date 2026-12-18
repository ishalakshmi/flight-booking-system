package FlightBooking.controller;

import FlightBooking.exception.ResourceNotFoundException;
import FlightBooking.exception.TooManyRequestsException;
import FlightBooking.model.Booking;
import FlightBooking.model.Flight;
import FlightBooking.payment.PaymentRepository;
import FlightBooking.payment.PaymentService;
import FlightBooking.security.RateLimiter;
import FlightBooking.service.BookingService;
import FlightBooking.service.FlightService;
import FlightBooking.service.PricingService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Website checkout: price quote → seat hold (PENDING_PAYMENT) → payment →
 * booking confirmed only after server-side payment verification.
 */
@RestController
@RequestMapping("/api")
public class CheckoutController {

    private final BookingService bookingService;
    private final FlightService flightService;
    private final PricingService pricing;
    private final PaymentService paymentService;
    private final RateLimiter rateLimiter;
    private final int checkoutsPerMinute;

    public CheckoutController(BookingService bookingService, FlightService flightService, PricingService pricing,
                              PaymentService paymentService, RateLimiter rateLimiter,
                              @Value("${flightbooking.rate-limit.checkouts-per-minute:10}") int checkoutsPerMinute) {
        this.bookingService = bookingService;
        this.flightService = flightService;
        this.pricing = pricing;
        this.paymentService = paymentService;
        this.rateLimiter = rateLimiter;
        this.checkoutsPerMinute = checkoutsPerMinute;
    }

    // GET /api/me – who is signed in (for the website header); never fails
    @GetMapping("/me")
    public Map<String, Object> me(Authentication auth) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (auth == null || !auth.isAuthenticated() || auth instanceof AnonymousAuthenticationToken) {
            m.put("authenticated", false);
            m.put("username", null);
            m.put("admin", false);
            return m;
        }
        m.put("authenticated", true);
        m.put("username", auth.getName());
        m.put("admin", auth.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority).anyMatch("ROLE_ADMIN"::equals));
        return m;
    }

    // GET /api/pricing – meal options, tax rate, booking fee, payment mode
    @GetMapping("/pricing")
    public Map<String, Object> pricing() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("currency", "INR");
        m.put("meals", pricing.mealOptions());
        m.put("taxPercent", pricing.taxPercent());
        m.put("bookingFee", pricing.bookingFee());
        m.put("fareCategories", pricing.fareCategories());
        m.put("paymentMode", paymentService.mode());
        m.put("holdMinutes", paymentService.holdDuration().toMinutes());
        return m;
    }

    // POST /api/checkout/quote  { "flightId": 6, "meals": ["VEG", "NONE"], "fareCategory": "STUDENT" }
    // Only the category code is read; any client-sent price, discount or total is ignored.
    @PostMapping("/checkout/quote")
    public PricingService.Quote quote(@RequestBody Map<String, Object> body) {
        Object id = body.get("flightId");
        if (!(id instanceof Number n)) {
            throw new IllegalArgumentException("flightId is required.");
        }
        Object meals = body.get("meals");
        if (!(meals instanceof List<?> list) || list.isEmpty() || list.size() > BookingService.MAX_PASSENGERS_PER_BOOKING) {
            throw new IllegalArgumentException("meals must list one entry per passenger (1-"
                    + BookingService.MAX_PASSENGERS_PER_BOOKING + ").");
        }
        Flight flight = flightService.getFlightById(n.longValue());
        Object category = body.get("fareCategory");
        if (category != null && !(category instanceof String)) {
            throw new IllegalArgumentException("fareCategory must be a category code such as STUDENT.");
        }
        return pricing.quote(flight.getPrice(), list.stream().map(o -> o == null ? null : o.toString()).toList(),
                (String) category);
    }

    // POST /api/checkout  (signed-in users)
    // { email, phone, flightId, passengers: [ { passengerName, seatNumber, mealPreference }, ... ] }
    // Holds the seats as PENDING_PAYMENT and opens the payment. Nothing is confirmed here.
    @PostMapping("/checkout")
    public ResponseEntity<Map<String, Object>> checkout(@RequestBody Booking request, Authentication auth,
                                                        HttpServletRequest http) {
        if (!rateLimiter.tryAcquire("checkout", auth.getName() + "|" + http.getRemoteAddr(),
                checkoutsPerMinute, Duration.ofMinutes(1))) {
            throw new TooManyRequestsException("Too many checkout attempts. Please wait a minute and try again.");
        }
        if (paymentService.mode() == PaymentService.Mode.DISABLED) {
            throw new IllegalStateException("Online payment is not configured on this server. Please contact the airline.");
        }
        Booking held = bookingService.createBooking(request, auth.getName(), paymentService.holdDuration());
        Map<String, Object> payment = paymentService.startPayment(held);
        return ResponseEntity.status(HttpStatus.CREATED).body(payment);
    }

    // POST /api/checkout/bookings/{bookingId}/pay – reopen payment for one of my seat holds
    // (e.g. after a failed attempt). Holds have no PNR yet: it is issued after the verified payment.
    @PostMapping("/checkout/bookings/{bookingId}/pay")
    public Map<String, Object> pay(@PathVariable Long bookingId, Authentication auth) {
        Booking booking;
        try {
            booking = bookingService.getBookingById(bookingId);
        } catch (ResourceNotFoundException e) {
            booking = null;
        }
        if (booking == null || !auth.getName().equals(booking.getUserAccount())) {
            throw new ResourceNotFoundException("Booking not found.");   // same answer for someone else's booking
        }
        return paymentService.startPayment(booking);
    }

    @GetMapping("/payments/{reference}")
    public Map<String, Object> payment(@PathVariable String reference, Authentication auth) {
        return paymentService.view(reference, auth);
    }

    // POST /api/payments/{ref}/simulate { "outcome": "SUCCESS" | "FAILED" | "PENDING" } – SIMULATED mode only
    @PostMapping("/payments/{reference}/simulate")
    public Map<String, Object> simulate(@PathVariable String reference, @RequestBody Map<String, String> body,
                                        Authentication auth) {
        return paymentService.simulate(reference, body.get("outcome"), auth);
    }

    // POST /api/payments/{ref}/utr { "utr": "123456789012" } – direct UPI: report the transaction reference
    @PostMapping("/payments/{reference}/utr")
    public Map<String, Object> utr(@PathVariable String reference, @RequestBody Map<String, String> body,
                                   Authentication auth) {
        return paymentService.submitUtr(reference, body.get("utr"), auth);
    }

    // POST /api/payments/{ref}/cancel – abandon checkout, release the seats
    @PostMapping("/payments/{reference}/cancel")
    public Map<String, Object> cancel(@PathVariable String reference, Authentication auth) {
        paymentService.cancelHold(reference, auth);
        return paymentService.view(reference, auth);
    }

    // POST /api/payments/razorpay/verify  { razorpay_order_id, razorpay_payment_id, razorpay_signature }
    @PostMapping("/payments/razorpay/verify")
    public Map<String, Object> razorpayVerify(@RequestBody Map<String, String> body, Authentication auth) {
        return paymentService.razorpayVerify(body.get("razorpay_order_id"), body.get("razorpay_payment_id"),
                body.get("razorpay_signature"), auth);
    }

    // POST /api/payments/webhook/razorpay – called by Razorpay; authenticated by its HMAC signature
    @PostMapping(value = "/payments/webhook/razorpay", consumes = "application/json")
    public ResponseEntity<Void> razorpayWebhook(@RequestBody String rawBody,
                                                @RequestHeader(value = "X-Razorpay-Signature", required = false) String signature) {
        paymentService.razorpayWebhook(rawBody, signature);
        return ResponseEntity.ok().build();
    }

    // GET /api/my/bookings – the signed-in user's bookings (website "My Trips")
    @GetMapping("/my/bookings")
    public List<Map<String, Object>> myBookings(Authentication auth) {
        return bookingService.getBookingsOf(auth.getName()).stream().map(b -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("booking", b);
            m.put("flight", flightService.getFlightById(b.getFlightId()));
            return m;
        }).toList();
    }

    // ── admin ─────────────────────────────────────────────────────────────────

    @GetMapping("/admin/payments")
    public List<PaymentRepository.Payment> payments(@RequestParam(required = false) String status,
                                                    @RequestParam(defaultValue = "100") int limit) {
        return paymentService.list(status, Math.max(1, Math.min(limit, 500)));
    }

    // GET /api/admin/payments/config – payment readiness (no secrets)
    @GetMapping("/admin/payments/config")
    public Map<String, Object> paymentConfig() {
        return paymentService.configuration();
    }

    // POST /api/admin/payments/razorpay/check – test the Razorpay API keys
    @PostMapping("/admin/payments/razorpay/check")
    public Map<String, Object> razorpayCheck() {
        return paymentService.checkRazorpayCredentials();
    }

    // POST /api/admin/payments/{ref}/verify { "approve": true|false, "note": "..." }
    @PostMapping("/admin/payments/{reference}/verify")
    public Map<String, Object> adminVerify(@PathVariable String reference, @RequestBody Map<String, Object> body,
                                           Authentication auth) {
        return paymentService.adminVerify(reference, Boolean.TRUE.equals(body.get("approve")),
                (String) body.get("note"), auth);
    }
}
