package FlightBooking.controller;

import FlightBooking.model.Booking;
import FlightBooking.service.BookingService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/checkin")
public class CheckinController {

    private final BookingService bookingService;

    public CheckinController(BookingService bookingService) {
        this.bookingService = bookingService;
    }

    // POST /api/checkin/{bookingId}
    // Allowed only for CONFIRMED bookings, from 48h until 1h before departure.
    @PostMapping("/{bookingId}")
    public ResponseEntity<Map<String, Object>> checkIn(@PathVariable Long bookingId) {
        Booking updated = bookingService.checkIn(bookingId);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("message", "Check-in successful.");
        body.put("bookingId", updated.getBookingId());
        body.put("pnr", updated.getPnr());
        body.put("passengerName", updated.getPassengerName());
        body.put("flightId", updated.getFlightId());
        body.put("seatNumber", updated.getSeatNumber());
        body.put("checkinStatus", updated.getCheckinStatus());
        body.put("checkinTime", updated.getCheckinTime());
        return ResponseEntity.ok(body);
    }
}
