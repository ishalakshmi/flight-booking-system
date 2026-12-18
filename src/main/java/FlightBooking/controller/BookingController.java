package FlightBooking.controller;

import FlightBooking.model.Booking;
import FlightBooking.model.Flight;
import FlightBooking.model.Passenger;
import FlightBooking.exception.ResourceNotFoundException;
import FlightBooking.exception.TooManyRequestsException;
import FlightBooking.security.ManageTokenService;
import FlightBooking.security.RateLimiter;
import FlightBooking.service.BookingService;
import FlightBooking.service.FlightService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/bookings")
public class BookingController {

    private final BookingService bookingService;
    private final FlightService flightService;
    private final ManageTokenService tokens;
    private final RateLimiter rateLimiter;
    private final int bookingsPerMinute;
    private final int manageFailuresPer15Min;

    public BookingController(BookingService bookingService, FlightService flightService,
                             ManageTokenService tokens, RateLimiter rateLimiter,
                             @Value("${flightbooking.rate-limit.bookings-per-minute:20}") int bookingsPerMinute,
                             @Value("${flightbooking.rate-limit.manage-failures-per-15-min:10}") int manageFailuresPer15Min) {
        this.bookingService = bookingService;
        this.flightService = flightService;
        this.tokens = tokens;
        this.rateLimiter = rateLimiter;
        this.bookingsPerMinute = bookingsPerMinute;
        this.manageFailuresPer15Min = manageFailuresPer15Min;
    }

    // GET /api/bookings
    @GetMapping
    public ResponseEntity<List<Booking>> getAllBookings() {
        return ResponseEntity.ok(bookingService.getAllBookings());
    }

    // GET /api/bookings/{id}
    @GetMapping("/{id}")
    public ResponseEntity<Booking> getBookingById(@PathVariable Long id) {
        return ResponseEntity.ok(bookingService.getBookingById(id));
    }

    // POST /api/bookings
    // One seat:  { "passengerName":"...", "email":"...", "phone":"...",
    //              "flightId":1, "seatNumber":"A14" }
    // Several seats under one PNR (1-9 passengers, all-or-nothing):
    //            { "email":"...", "phone":"...", "flightId":1,
    //              "passengers":[ {"passengerName":"...","seatNumber":"A14"}, ... ] }
    // Seat numbers are column letter + row ("A14"); "14A" is accepted and stored as "A14".
    // The response contains the generated PNR, every passenger and the total fare.
    // The response also carries a manage token (header X-Manage-Token and
    // body field manageToken) so the person who booked can manage it at once.
    @PostMapping
    public ResponseEntity<Booking> createBooking(@RequestBody Booking request, HttpServletRequest http) {
        if (!rateLimiter.tryAcquire("booking", http.getRemoteAddr(), bookingsPerMinute, Duration.ofMinutes(1))) {
            throw new TooManyRequestsException("Too many bookings from this address. Please wait a minute and try again.");
        }
        Booking created = bookingService.createBooking(request);
        String token = tokens.issue(created.getBookingId(), created.getPnr());
        created.setManageToken(token);
        return ResponseEntity.status(HttpStatus.CREATED).header(ManageTokenService.HEADER, token).body(created);
    }

    // POST /api/bookings/manage   { "pnr":"KM4R7T", "lastName":"Kumar" }
    // Passenger verification: PNR + last name of a traveller. Returns the booking,
    // its flight and a short-lived manage token (send it as X-Manage-Token) that
    // authorises lookup, cancellation and check-in of this booking only.
    // Failed attempts are rate-limited per client address (429).
    @PostMapping("/manage")
    public ResponseEntity<Map<String, Object>> manage(@RequestBody Map<String, String> body, HttpServletRequest http) {
        String ip = http.getRemoteAddr();
        if (rateLimiter.count("manage-fail", ip, Duration.ofMinutes(15)) >= manageFailuresPer15Min) {
            throw new TooManyRequestsException("Too many unsuccessful attempts. Please try again in 15 minutes.");
        }
        Booking booking;
        try {
            booking = bookingService.verifyManageAccess(body.get("pnr"), body.get("lastName"));
        } catch (ResourceNotFoundException e) {
            rateLimiter.record("manage-fail", ip);
            throw e;
        }
        String token = tokens.issue(booking.getBookingId(), booking.getPnr());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("pnr", booking.getPnr());
        result.put("manageToken", token);
        result.put("expiresInSeconds", tokens.ttlSeconds());
        result.put("booking", booking);
        result.put("flight", flightService.getFlightById(booking.getFlightId()));
        return ResponseEntity.ok().header(ManageTokenService.HEADER, token).body(result);
    }

    // ── Phase 4 ───────────────────────────────────────────────────────────────

    // GET /api/bookings/pnr/{pnr} – booking with passenger and flight details
    @GetMapping("/pnr/{pnr}")
    public ResponseEntity<Map<String, Object>> getBookingByPnr(@PathVariable String pnr) {
        Booking booking = bookingService.getBookingByPnr(pnr);
        Flight flight = flightService.getFlightById(booking.getFlightId());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("pnr", booking.getPnr());
        body.put("booking", booking);
        body.put("flight", flight);
        return ResponseEntity.ok(body);
    }

    // POST /api/bookings/{bookingId}/cancel
    @PostMapping("/{bookingId}/cancel")
    public ResponseEntity<Map<String, Object>> cancelById(@PathVariable Long bookingId) {
        return ResponseEntity.ok(cancellationResponse(bookingService.cancelBooking(bookingId)));
    }

    // POST /api/bookings/pnr/{pnr}/cancel
    @PostMapping("/pnr/{pnr}/cancel")
    public ResponseEntity<Map<String, Object>> cancelByPnr(@PathVariable String pnr) {
        return ResponseEntity.ok(cancellationResponse(bookingService.cancelBookingByPnr(pnr)));
    }

    private Map<String, Object> cancellationResponse(Booking cancelled) {
        Flight flight = flightService.getFlightById(cancelled.getFlightId());
        List<String> seats = cancelled.getPassengers() == null || cancelled.getPassengers().isEmpty()
                ? List.of(cancelled.getSeatNumber())
                : cancelled.getPassengers().stream().map(Passenger::getSeatNumber).toList();
        String seatList = String.join(", ", seats);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("message", seats.size() == 1
                ? "Booking cancelled successfully. Seat " + seatList + " has been released."
                : "Booking cancelled successfully. Seats " + seatList + " have been released.");
        body.put("bookingId", cancelled.getBookingId());
        body.put("pnr", cancelled.getPnr());
        body.put("bookingStatus", cancelled.getBookingStatus());
        body.put("cancelledAt", cancelled.getCancelledAt());
        body.put("flightId", flight.getFlightId());
        body.put("flightNumber", flight.getFlightNumber());
        body.put("releasedSeat", seatList);      // one seat: "F2"; several: "A1, B1"
        body.put("releasedSeats", seats);
        body.put("availableSeats", flight.getAvailableSeats());
        return body;
    }
}
