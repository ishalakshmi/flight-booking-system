package FlightBooking.controller;

import FlightBooking.model.Booking;
import FlightBooking.service.BookingService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/checkin")
public class CheckinController {

    private final BookingService bookingService;

    public CheckinController(BookingService bookingService) {
        this.bookingService = bookingService;
    }

    // POST /api/checkin/{bookingId}
    @PostMapping("/{bookingId}")
    public ResponseEntity<Map<String, Object>> checkIn(@PathVariable Long bookingId) {
        Booking updated = bookingService.checkIn(bookingId);
        return ResponseEntity.ok(Map.of(
                "message", "Check-in successful.",
                "bookingId", updated.getBookingId(),
                "passengerName", updated.getPassengerName(),
                "flightId", updated.getFlightId(),
                "seatNumber", updated.getSeatNumber(),
                "checkinStatus", updated.getCheckinStatus()));
    }
}
