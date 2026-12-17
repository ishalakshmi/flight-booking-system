package FlightBooking.controller;

import FlightBooking.model.Booking;
import FlightBooking.model.Flight;
import FlightBooking.service.BookingService;
import FlightBooking.service.FlightService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/bookings")
public class BookingController {

    private final BookingService bookingService;
    private final FlightService flightService;

    public BookingController(BookingService bookingService, FlightService flightService) {
        this.bookingService = bookingService;
        this.flightService = flightService;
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
    // Body: { "passengerName":"...", "email":"...", "phone":"...",
    //         "flightId":1, "seatNumber":"A14" }
    // Seat numbers are column letter + row ("A14"); "14A" is accepted and stored as "A14".
    // The response contains the generated PNR (booking reference).
    @PostMapping
    public ResponseEntity<Booking> createBooking(@RequestBody Booking request) {
        Booking created = bookingService.createBooking(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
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
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("message", "Booking cancelled successfully. Seat "
                + cancelled.getSeatNumber() + " has been released.");
        body.put("bookingId", cancelled.getBookingId());
        body.put("pnr", cancelled.getPnr());
        body.put("bookingStatus", cancelled.getBookingStatus());
        body.put("cancelledAt", cancelled.getCancelledAt());
        body.put("flightId", flight.getFlightId());
        body.put("flightNumber", flight.getFlightNumber());
        body.put("releasedSeat", cancelled.getSeatNumber());
        body.put("availableSeats", flight.getAvailableSeats());
        return body;
    }
}
