package FlightBooking.payment;

import FlightBooking.model.Booking;
import FlightBooking.model.Passenger;
import FlightBooking.repository.BookingRepository;
import FlightBooking.service.BookingService;
import com.aero.AeroApplication;
import com.aero.service.QrCodeService;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.context.WebApplicationContext;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Website checkout and payment: seat holds, server-side pricing, payment
 * outcomes (SIMULATED gateway in tests), idempotency, hold expiry, ownership,
 * concurrency, Razorpay signature verification, direct-UPI manual
 * verification and boarding passes / gate scanning.
 */
@SpringBootTest(classes = AeroApplication.class)
class CheckoutPaymentTests {

    private static final AtomicInteger SEQ = new AtomicInteger(1);

    @Autowired private WebApplicationContext context;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PaymentService payments;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private BookingRepository bookingRepository;
    @Autowired private BookingService bookingService;
    @Autowired private QrCodeService qr;
    @Autowired private PlatformTransactionManager txManager;
    private MockMvc mvc;

    @BeforeEach
    public void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    private long flight(long minutesFromNow) {
        String number = "P" + String.format("%04d", SEQ.getAndIncrement());
        LocalDateTime dep = LocalDateTime.now().plusMinutes(minutesFromNow).truncatedTo(ChronoUnit.SECONDS);
        jdbc.update("INSERT INTO flights (flight_number, source, destination, departure_time, arrival_time, total_seats, " +
                "available_seats, price, seat_layout) VALUES (?,'PayA','PayB',?,?,60,60,2000,'ABC-DEF')",
                number, Timestamp.valueOf(dep), Timestamp.valueOf(dep.plusHours(2)));
        return jdbc.queryForObject("SELECT flight_id FROM flights WHERE flight_number = ?", Long.class, number);
    }

    private String checkoutBody(long flightId, String... nameSeatMeal) {
        StringBuilder p = new StringBuilder();
        for (int i = 0; i < nameSeatMeal.length; i += 3) {
            if (p.length() > 0) p.append(',');
            p.append("{\"passengerName\":\"").append(nameSeatMeal[i]).append("\",\"seatNumber\":\"").append(nameSeatMeal[i + 1])
             .append("\",\"mealPreference\":\"").append(nameSeatMeal[i + 2]).append("\"}");
        }
        return "{\"email\":\"buyer@example.com\",\"phone\":\"9876543210\",\"flightId\":" + flightId + ",\"passengers\":[" + p + "]}";
    }

    private String checkout(String username, long flightId, String... nameSeatMeal) throws Exception {
        return mvc.perform(post("/api/checkout").with(user(username).roles("USER")).contentType(MediaType.APPLICATION_JSON)
                        .content(checkoutBody(flightId, nameSeatMeal)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
    }

    private String bookingStatus(long bookingId) {
        return jdbc.queryForObject("SELECT booking_status FROM bookings WHERE booking_id = ?", String.class, bookingId);
    }

    private String pnrOf(long bookingId) {
        return jdbc.queryForObject("SELECT pnr FROM bookings WHERE booking_id = ?", String.class, bookingId);
    }

    private static long bookingId(String checkoutResponse) {
        return ((Number) JsonPath.read(checkoutResponse, "$.bookingId")).longValue();
    }

    private int occupied(long flightId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM occupancy WHERE flight_id = ?", Integer.class, flightId);
    }

    private int available(long flightId) {
        return jdbc.queryForObject("SELECT available_seats FROM flights WHERE flight_id = ?", Integer.class, flightId);
    }

    private void simulate(String user, String ref, String outcome) throws Exception {
        mvc.perform(post("/api/payments/" + ref + "/simulate").with(user(user).roles("USER"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"outcome\":\"" + outcome + "\"}"))
                .andExpect(status().isOk());
    }

    // ── checkout + pricing + hold ────────────────────────────────────────────

    @Test
    void checkoutHoldsSeatsWithServerPricedTotalAndNeedsAnAccount() throws Exception {
        long f = flight(5 * 24 * 60);
        mvc.perform(post("/api/checkout").contentType(MediaType.APPLICATION_JSON).content(checkoutBody(f, "Asha Rao", "A1", "VEG")))
                .andExpect(status().isUnauthorized());

        String body = checkout("alice", f, "Asha Rao", "A1", "VEG", "Ravi Rao", "B1", "NON_VEG", "Meera Rao", "C1", "NONE");
        long id = bookingId(body);
        // no PNR while the seats are only held: it is issued after the verified payment
        assertThat((Object) JsonPath.read(body, "$.pnr")).isNull();
        assertThat(pnrOf(id)).isNull();
        // 3 x 2000 tickets + 250 VEG + 350 NON_VEG + 5 % of 6000
        assertThat(new BigDecimal(JsonPath.read(body, "$.amount").toString())).isEqualByComparingTo("6900.00");
        assertThat((String) JsonPath.read(body, "$.status")).isEqualTo("PENDING");
        assertThat((String) JsonPath.read(body, "$.mode")).isEqualTo("SIMULATED");
        assertThat(bookingStatus(id)).isEqualTo("PENDING_PAYMENT");
        assertThat(occupied(f)).isEqualTo(3);
        assertThat(available(f)).isEqualTo(57);
        assertThat(jdbc.queryForList("SELECT meal_preference FROM passengers p JOIN bookings b ON b.booking_id = p.booking_id " +
                "WHERE b.booking_id = ? ORDER BY p.passenger_id", String.class, id)).containsExactly("VEG", "NON_VEG", "NONE");
        // held seats are shown as taken on the public seat map
        mvc.perform(get("/api/flights/" + f + "/seats"))
                .andExpect(jsonPath("$.seats[?(@.seatNumber=='B1')].status").value(org.hamcrest.Matchers.contains("BOOKED")))
                .andExpect(jsonPath("$.availableSeats").value(57));
        // and nobody else can take them
        mvc.perform(post("/api/checkout").with(user("bob").roles("USER")).contentType(MediaType.APPLICATION_JSON)
                        .content(checkoutBody(f, "Bob Lee", "B1", "NONE")))
                .andExpect(status().isConflict());
        // unknown meal codes are rejected
        mvc.perform(post("/api/checkout").with(user("bob").roles("USER")).contentType(MediaType.APPLICATION_JSON)
                        .content(checkoutBody(f, "Bob Lee", "D1", "LOBSTER")))
                .andExpect(status().isBadRequest());
    }

    // ── payment outcomes ─────────────────────────────────────────────────────

    @Test
    void bookingIsConfirmedOnlyAfterVerifiedPaymentAndCallbacksAreIdempotent() throws Exception {
        long f = flight(5 * 24 * 60);
        String body = checkout("carol", f, "Carol Dsouza", "A2", "NONE");
        long id = bookingId(body);
        String ref = JsonPath.read(body, "$.reference");

        simulate("carol", ref, "PENDING");
        assertThat(bookingStatus(id)).isEqualTo("PENDING_PAYMENT");
        simulate("carol", ref, "FAILED");
        assertThat(bookingStatus(id)).isEqualTo("PENDING_PAYMENT");                 // seats still held for a retry
        assertThat(pnrOf(id)).isNull();                                             // a failed payment issues no PNR
        assertThat(paymentRepository.findByReference(ref).orElseThrow().status()).isEqualTo("FAILED");

        // someone else cannot reopen the payment of this hold
        mvc.perform(post("/api/checkout/bookings/" + id + "/pay").with(user("dave").roles("USER"))).andExpect(status().isNotFound());
        String retry = mvc.perform(post("/api/checkout/bookings/" + id + "/pay").with(user("carol").roles("USER")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String ref2 = JsonPath.read(retry, "$.reference");
        assertThat(ref2).isNotEqualTo(ref);
        mvc.perform(post("/api/payments/" + ref2 + "/simulate").with(user("carol").roles("USER"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"outcome\":\"SUCCESS\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bookingStatus").value("CONFIRMED"))
                .andExpect(jsonPath("$.pnr").value(org.hamcrest.Matchers.matchesPattern("^[A-HJ-NP-Z2-9]{6}$")));
        String pnr = pnrOf(id);
        assertThat(pnr).matches("^[A-HJ-NP-Z2-9]{6}$");                            // PNR issued with the confirmation
        assertThat(bookingStatus(id)).isEqualTo("CONFIRMED");
        assertThat(paymentRepository.findByReference(ref2).orElseThrow().status()).isEqualTo("SUCCESS");
        // the passenger can retrieve the booking with the PNR and a traveller's last name
        mvc.perform(post("/api/bookings/manage").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pnr\":\"" + pnr.toLowerCase() + "\",\"lastName\":\"dsouza\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.pnr").value(pnr))
                .andExpect(jsonPath("$.booking.bookingStatus").value("CONFIRMED"));

        // a repeated success callback changes nothing
        simulate("carol", ref2, "SUCCESS");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM payments WHERE booking_id = ? AND status = 'SUCCESS'",
                Integer.class, id)).isEqualTo(1);
        assertThat(pnrOf(id)).isEqualTo(pnr);                                       // a duplicate callback keeps the PNR
        assertThat(occupied(f)).isEqualTo(1);
        // a confirmed booking cannot be paid again
        mvc.perform(post("/api/checkout/bookings/" + id + "/pay").with(user("carol").roles("USER"))).andExpect(status().isConflict());
        // the owner sees it under "My Trips"; others do not
        mvc.perform(get("/api/my/bookings").with(user("carol").roles("USER")))
                .andExpect(jsonPath("$[?(@.booking.pnr=='" + pnr + "')].booking.bookingStatus").value(org.hamcrest.Matchers.contains("CONFIRMED")));
        mvc.perform(get("/api/my/bookings").with(user("dave").roles("USER")))
                .andExpect(jsonPath("$[?(@.booking.pnr=='" + pnr + "')]").isEmpty());

        // cancelled bookings keep their PNR and show CANCELLED
        mvc.perform(post("/api/bookings/pnr/" + pnr + "/cancel").with(user("carol").roles("USER"))).andExpect(status().isOk());
        mvc.perform(get("/api/bookings/pnr/" + pnr).with(user("carol").roles("USER")))
                .andExpect(jsonPath("$.pnr").value(pnr)).andExpect(jsonPath("$.booking.bookingStatus").value("CANCELLED"));
        assertThat(occupied(f)).isZero();
    }

    @Test
    void anotherUserCannotSeeOrPaySomeoneElsesPayment() throws Exception {
        long f = flight(5 * 24 * 60);
        String body = checkout("erin", f, "Erin Paul", "A3", "NONE");
        String ref = JsonPath.read(body, "$.reference");
        mvc.perform(get("/api/payments/" + ref).with(user("mallory").roles("USER"))).andExpect(status().isNotFound());
        mvc.perform(post("/api/payments/" + ref + "/simulate").with(user("mallory").roles("USER"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"outcome\":\"SUCCESS\"}")).andExpect(status().isNotFound());
        assertThat(bookingStatus(bookingId(body))).isEqualTo("PENDING_PAYMENT");
        payments.applySuccess(ref, "pay_erin", PaymentService.toPaise(paymentRepository.findByReference(ref).orElseThrow().amount()), "test");
        String pnr = pnrOf(bookingId(body));
        // the owner can open the booking by PNR with the session alone (no manage token)
        mvc.perform(get("/api/bookings/pnr/" + pnr).with(user("erin").roles("USER"))).andExpect(status().isOk());
        mvc.perform(get("/api/bookings/pnr/" + pnr).with(user("mallory").roles("USER"))).andExpect(status().isForbidden());
    }

    // ── hold expiry ──────────────────────────────────────────────────────────

    @Test
    void expiredHoldsReleaseSeatsAndLatePaymentsAreFlaggedForRefund() throws Exception {
        long f = flight(5 * 24 * 60);
        String body = checkout("frank", f, "Frank Ho", "D4", "NONE", "Gina Ho", "E4", "VEG");
        long id = bookingId(body);
        String ref = JsonPath.read(body, "$.reference");
        jdbc.update("UPDATE bookings SET hold_expires_at = ? WHERE booking_id = ?", Timestamp.valueOf(LocalDateTime.now().minusSeconds(1)), id);

        payments.releaseExpiredHolds();
        assertThat(bookingStatus(id)).isEqualTo("EXPIRED");
        assertThat(pnrOf(id)).isNull();                                             // an unpaid hold never gets a PNR
        assertThat(occupied(f)).isZero();
        assertThat(available(f)).isEqualTo(60);
        assertThat(paymentRepository.findByReference(ref).orElseThrow().status()).isEqualTo("EXPIRED");

        // money that arrives later never resurrects the booking
        long paise = PaymentService.toPaise(paymentRepository.findByReference(ref).orElseThrow().amount());
        jdbc.update("UPDATE payments SET status = 'PENDING' WHERE reference = ?", ref);   // e.g. gateway was slow
        payments.applySuccess(ref, "late_pay_1", paise, "test");
        assertThat(bookingStatus(id)).isEqualTo("EXPIRED");
        assertThat(pnrOf(id)).isNull();
        assertThat(paymentRepository.findByReference(ref).orElseThrow().status()).isEqualTo("REFUND_REQUIRED");
        // the released seats can be booked again
        checkout("gina", f, "Gina Ho", "D4", "NONE");
    }

    @Test
    void customerCanAbandonCheckoutAndReleaseTheSeatsAtOnce() throws Exception {
        long f = flight(5 * 24 * 60);
        String body = checkout("hank", f, "Hank Moody", "F5", "NONE");
        mvc.perform(post("/api/payments/" + JsonPath.read(body, "$.reference") + "/cancel").with(user("hank").roles("USER")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.bookingStatus").value("EXPIRED"));
        assertThat(occupied(f)).isZero();
    }

    @Test
    void amountMismatchNeverConfirms() throws Exception {
        long f = flight(5 * 24 * 60);
        String body = checkout("ivan", f, "Ivan Roy", "A6", "NONE");
        String ref = JsonPath.read(body, "$.reference");
        payments.applySuccess(ref, "pay_short", 100, "test");          // 1 rupee instead of the total
        assertThat(bookingStatus(bookingId(body))).isEqualTo("PENDING_PAYMENT");
        assertThat(pnrOf(bookingId(body))).isNull();
        assertThat(paymentRepository.findByReference(ref).orElseThrow().failureReason()).contains("Amount mismatch");
    }

    // ── concurrency ──────────────────────────────────────────────────────────

    @Test
    void twoUsersRacingForTheSameSeatOnlyOneGetsIt() throws Exception {
        long f = flight(5 * 24 * 60);
        ExecutorService pool = Executors.newFixedThreadPool(6);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            final int n = i;
            results.add(pool.submit(() -> {
                start.await();
                Booking b = new Booking();
                b.setEmail("race" + n + "@example.com");
                b.setPhone("9876500" + (100 + n));
                b.setFlightId(f);
                b.setPassengers(List.of(new Passenger("Racer Person", "C9")));
                try {
                    bookingService.createBooking(b, "racer" + n, Duration.ofMinutes(10));
                    return true;
                } catch (RuntimeException e) {
                    return false;
                }
            }));
        }
        start.countDown();
        int ok = 0;
        for (Future<Boolean> r : results) if (r.get()) ok++;
        pool.shutdown();
        assertThat(ok).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM occupancy WHERE flight_id = ? AND seat_number = 'C9'",
                Integer.class, f)).isEqualTo(1);
        assertThat(available(f)).isEqualTo(59);
    }

    // ── Razorpay (gateway client stubbed; signatures are real HMACs) ─────────

    private PaymentService razorpayService(RazorpayClient stub) {
        PaymentService s = new PaymentService(paymentRepository, bookingRepository, bookingService, qr, txManager,
                new MockEnvironment(), PaymentService.Mode.RAZORPAY, 10, 30, "", "", "",
                "rzp_test_unit", "unit-key-secret", "unit-webhook-secret", "https://example.invalid", "");
        s.useRazorpayClient(stub);
        return s;
    }

    @Test
    void razorpayPaymentIsVerifiedBySignatureAndServerSideFetch() throws Exception {
        long f = flight(5 * 24 * 60);
        Booking held = holdFor("judy", f, "A7");
        long paise = PaymentService.toPaise(held.getTotalFare());
        Map<String, String> captured = new java.util.HashMap<>();
        RazorpayClient stub = new RazorpayClient("x", "y", "https://example.invalid") {
            @Override public Order createOrder(long amountPaise, String receipt, Map<String, String> notes) {
                return new Order("order_TEST1", amountPaise, "created");
            }
            @Override public PaymentInfo fetchPayment(String paymentId) {
                captured.put("fetched", paymentId);
                return new PaymentInfo(paymentId, "order_TEST1", paise, "INR", "captured", "upi");
            }
        };
        PaymentService rz = razorpayService(stub);
        Map<String, Object> started = rz.startPayment(held);
        assertThat(((Map<?, ?>) started.get("razorpay")).get("orderId")).isEqualTo("order_TEST1");
        var judy = new TestingAuthenticationToken("judy", null, "ROLE_USER");

        assertThatThrownBy(() -> rz.razorpayVerify("order_TEST1", "pay_X", "forged", judy)).isInstanceOf(SecurityException.class);
        assertThat(bookingStatus(held.getBookingId())).isEqualTo("PENDING_PAYMENT");

        String sig = PaymentService.hmacHex("unit-key-secret".getBytes(), "order_TEST1|pay_X");
        rz.razorpayVerify("order_TEST1", "pay_X", sig, judy);
        assertThat(captured.get("fetched")).isEqualTo("pay_X");               // server asked Razorpay itself
        assertThat(bookingStatus(held.getBookingId())).isEqualTo("CONFIRMED");

        // webhooks: a forged one is rejected, a genuine duplicate is harmless
        String hook = "{\"event\":\"payment.captured\",\"payload\":{\"payment\":{\"entity\":{\"id\":\"pay_X\"," +
                "\"order_id\":\"order_TEST1\",\"amount\":" + paise + ",\"status\":\"captured\"}}}}";
        assertThatThrownBy(() -> rz.razorpayWebhook(hook, "deadbeef")).isInstanceOf(SecurityException.class);
        rz.razorpayWebhook(hook, PaymentService.hmacHex("unit-webhook-secret".getBytes(), hook));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM payments WHERE provider_order_id = 'order_TEST1' AND status = 'SUCCESS'",
                Integer.class)).isEqualTo(1);
    }

    // ── direct UPI (merchant VPA below is a test value only) ─────────────────

    @Test
    void directUpiShowsAQrAndIsConfirmedOnlyByAnAdministrator() throws Exception {
        long f = flight(5 * 24 * 60);
        Booking held = holdFor("kate", f, "B7");
        PaymentService upi = new PaymentService(paymentRepository, bookingRepository, bookingService, qr, txManager,
                new MockEnvironment(), PaymentService.Mode.UPI_DIRECT, 10, 30, "testmerchant@testbank", "Test Merchant", "4511",
                "", "", "", "https://example.invalid", "");
        Map<String, Object> view = upi.startPayment(held);
        String link = (String) view.get("upiLink");
        assertThat(link).startsWith("upi://pay?pa=testmerchant%40testbank&pn=Test%20Merchant&mc=4511&am=" + held.getTotalFare().setScale(2))
                .contains("&cu=INR&tn=Flight%20booking%20" + view.get("reference")).contains("&tr=" + view.get("reference"));
        assertThat(qr.decode(Base64.getDecoder().decode((String) view.get("upiQrPng")))).contains(link);

        var kate = new TestingAuthenticationToken("kate", null, "ROLE_USER");
        String ref = (String) view.get("reference");
        assertThatThrownBy(() -> upi.submitUtr(ref, "12AB", kate)).isInstanceOf(IllegalArgumentException.class);
        upi.submitUtr(ref, "123456789012", kate);
        assertThat(paymentRepository.findByReference(ref).orElseThrow().status()).isEqualTo("AWAITING_VERIFICATION");
        assertThat(bookingStatus(held.getBookingId())).isEqualTo("PENDING_PAYMENT");        // the customer's claim confirms nothing

        upi.adminVerify(ref, true, null, new TestingAuthenticationToken("admin", null, "ROLE_ADMIN"));
        assertThat(bookingStatus(held.getBookingId())).isEqualTo("CONFIRMED");
        assertThat(pnrOf(held.getBookingId())).isNotNull();
        assertThat(paymentRepository.findByReference(ref).orElseThrow().verifiedBy()).isEqualTo("admin:admin");
    }

    @Test
    void simulatorIsRefusedInTheProductionProfileAndRealModesNeedCredentials() {
        Environment prod = new MockEnvironment().withProperty("x", "y");
        ((MockEnvironment) prod).setActiveProfiles("prod");
        assertThatThrownBy(() -> new PaymentService(paymentRepository, bookingRepository, bookingService, qr, txManager, prod,
                PaymentService.Mode.SIMULATED, 10, 30, "", "", "", "", "", "", "x", "")).hasMessageContaining("not allowed");
        assertThatThrownBy(() -> new PaymentService(paymentRepository, bookingRepository, bookingService, qr, txManager,
                new MockEnvironment(), PaymentService.Mode.UPI_DIRECT, 10, 30, "not-a-vpa", "X", "", "", "", "", "x", ""))
                .hasMessageContaining("upi.vpa");
        assertThatThrownBy(() -> new PaymentService(paymentRepository, bookingRepository, bookingService, qr, txManager,
                new MockEnvironment(), PaymentService.Mode.RAZORPAY, 10, 30, "", "", "", "rzp_test_x", "", "", "x", ""))
                .hasMessageContaining("key-secret");
        assertThatThrownBy(() -> new PaymentService(paymentRepository, bookingRepository, bookingService, qr, txManager,
                new MockEnvironment(), PaymentService.Mode.UPI_DIRECT, 10, 30, "shop@okbank", "Shop", "45", "", "", "", "x", ""))
                .hasMessageContaining("merchant-code");
    }

    private Booking holdFor(String user, long flightId, String seat) {
        Booking b = new Booking();
        b.setEmail(user + "@example.com");
        b.setPhone("9876500111");
        b.setFlightId(flightId);
        b.setPassengers(List.of(new Passenger("Test Person", seat)));
        return bookingService.createBooking(b, user, Duration.ofMinutes(10));
    }

    // ── boarding pass QR + gate scanner ──────────────────────────────────────

    @Test
    void boardingPassQrCanBeScannedOnceAndCancelledOrUnknownCodesAreRejected() throws Exception {
        long f = flight(24 * 60);                                               // check-in window open
        String body = checkout("liam", f, "Liam Kurian", "A8", "VEG", "Mia Kurian", "B8", "NONE");
        simulate("liam", JsonPath.read(body, "$.reference"), "SUCCESS");
        long bookingId = bookingId(body);
        String pnr = pnrOf(bookingId);

        mvc.perform(get("/api/bookings/pnr/" + pnr + "/boarding-pass.pdf").with(user("liam").roles("USER")))
                .andExpect(status().isConflict());                              // not checked in yet
        mvc.perform(post("/api/checkin/" + bookingId).with(user("liam").roles("USER"))).andExpect(status().isOk());

        List<Long> pids = jdbc.queryForList("SELECT passenger_id FROM passengers WHERE booking_id = ? ORDER BY passenger_id",
                Long.class, bookingId);
        byte[] png = mvc.perform(get("/api/bookings/pnr/" + pnr + "/passengers/" + pids.get(0) + "/qr.png")
                        .with(user("liam").roles("USER")))
                .andExpect(status().isOk()).andExpect(content().contentType(MediaType.IMAGE_PNG))
                .andReturn().getResponse().getContentAsByteArray();
        // the QR code holds the ticket verification URL (base URL of the request in tests) with the token
        String scanned = qr.decode(png).orElseThrow();
        String token = jdbc.queryForObject("SELECT boarding_token FROM passengers WHERE passenger_id = ?", String.class, pids.get(0));
        assertThat(token).startsWith("FBP-").hasSize(28);
        assertThat(scanned).isEqualTo("http://localhost/bp/" + token);
        // the token is never part of a JSON response
        mvc.perform(get("/api/bookings/pnr/" + pnr).with(user("liam").roles("USER")))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString(token))));

        byte[] pdf = mvc.perform(get("/api/bookings/pnr/" + pnr + "/boarding-pass.pdf").with(user("liam").roles("USER")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        String flightNo = jdbc.queryForObject("SELECT flight_number FROM flights WHERE flight_id = ?", String.class, f);
        try (com.lowagie.text.pdf.PdfReader reader = new com.lowagie.text.pdf.PdfReader(pdf)) {
            assertThat(reader.getNumberOfPages()).isEqualTo(2);                  // one boarding pass per passenger
            var text = new com.lowagie.text.pdf.parser.PdfTextExtractor(reader);
            assertThat(text.getTextFromPage(1)).contains("Liam Kurian", "A8", pnr, flightNo, "Vegetarian", "TRAVEL DATE",
                    "BOARDING STATUS", "NOT YET BOARDED", "1 of 2");
            assertThat(text.getTextFromPage(2)).contains("Mia Kurian", "B8", pnr, "2 of 2");
        }
        // individual boarding pass of the second passenger only
        byte[] single = mvc.perform(get("/api/bookings/pnr/" + pnr + "/passengers/" + pids.get(1) + "/boarding-pass.pdf")
                        .with(user("liam").roles("USER")))
                .andExpect(status().isOk()).andExpect(content().contentType(MediaType.APPLICATION_PDF))
                .andReturn().getResponse().getContentAsByteArray();
        try (com.lowagie.text.pdf.PdfReader reader = new com.lowagie.text.pdf.PdfReader(single)) {
            assertThat(reader.getNumberOfPages()).isEqualTo(1);
            assertThat(new com.lowagie.text.pdf.parser.PdfTextExtractor(reader).getTextFromPage(1))
                    .contains("Mia Kurian", "B8", pnr).doesNotContain("Liam Kurian");
        }
        // a passenger of another booking is not found, and strangers are refused
        mvc.perform(get("/api/bookings/pnr/" + pnr + "/passengers/999999/boarding-pass.pdf").with(user("liam").roles("USER")))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/bookings/pnr/" + pnr + "/passengers/" + pids.get(1) + "/boarding-pass.pdf")
                .with(user("mallory").roles("USER"))).andExpect(status().isForbidden());

        // scanner: camera frame (image) → VERIFIED; second scan → ALREADY_VERIFIED; non-admin refused
        String frame = "data:image/png;base64," + Base64.getEncoder().encodeToString(png);
        mvc.perform(post("/api/admin/boarding/scan-image").with(user("liam").roles("USER"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"image\":\"" + frame + "\"}")).andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/boarding/scan-image").with(user("admin").roles("ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"image\":\"" + frame + "\"}"))
                .andExpect(jsonPath("$.outcome").value("VERIFIED"))
                .andExpect(jsonPath("$.details.passengers").value("Liam Kurian"))
                .andExpect(jsonPath("$.details.seats").value("A8"));
        mvc.perform(post("/api/admin/boarding/scan").with(user("admin").roles("ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"" + token + "\"}"))
                .andExpect(jsonPath("$.outcome").value("ALREADY_VERIFIED"));
        // the boarding pass now shows the passenger as boarded
        byte[] after = mvc.perform(get("/api/bookings/pnr/" + pnr + "/passengers/" + pids.get(0) + "/boarding-pass.pdf")
                .with(user("liam").roles("USER"))).andReturn().getResponse().getContentAsByteArray();
        try (com.lowagie.text.pdf.PdfReader reader = new com.lowagie.text.pdf.PdfReader(after)) {
            assertThat(new com.lowagie.text.pdf.parser.PdfTextExtractor(reader).getTextFromPage(1)).contains("BOARDED");
        }
        mvc.perform(post("/api/admin/boarding/scan").with(user("admin").roles("ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"FBP-NOTAREALTOKEN0000000000\"}"))
                .andExpect(jsonPath("$.outcome").value("INVALID"));
        mvc.perform(post("/api/admin/boarding/scan").with(user("admin").roles("ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"https://example.com\"}"))
                .andExpect(jsonPath("$.valid").value(false));

        // cancelled booking: its (second) passenger's pass is rejected
        String token2 = jdbc.queryForObject("SELECT boarding_token FROM passengers WHERE passenger_id = ?", String.class, pids.get(1));
        mvc.perform(post("/api/bookings/" + bookingId + "/cancel").with(user("admin").roles("ADMIN"))).andExpect(status().isOk());
        mvc.perform(post("/api/admin/boarding/scan").with(user("admin").roles("ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"" + token2 + "\"}"))
                .andExpect(jsonPath("$.outcome").value("REJECTED"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("CANCELLED")));
    }
}
