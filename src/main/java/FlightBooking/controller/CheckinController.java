package FlightBooking.controller;

import FlightBooking.model.Booking;
import FlightBooking.model.Passenger;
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
    // Checks in every passenger of the booking.
    // Allowed only for CONFIRMED bookings, from 48h until 1h before departure.
    @PostMapping("/{bookingId}")
    public ResponseEntity<Map<String, Object>> checkIn(@PathVariable Long bookingId) {
        return ResponseEntity.ok(response(bookingService.checkIn(bookingId), "Check-in successful."));
    }

    // POST /api/checkin/{bookingId}/passengers/{passengerId}
    // Checks in one passenger of a multi-passenger booking (same rules).
    @PostMapping("/{bookingId}/passengers/{passengerId}")
    public ResponseEntity<Map<String, Object>> checkInPassenger(@PathVariable Long bookingId,
                                                                @PathVariable Long passengerId) {
        Booking updated = bookingService.checkInPassenger(bookingId, passengerId);
        Passenger p = updated.getPassengers().stream()
                .filter(x -> x.getPassengerId().equals(passengerId)).findFirst().orElseThrow();
        Map<String, Object> body = response(updated,
                "Check-in successful for " + p.getPassengerName() + " (seat " + p.getSeatNumber() + ").");
        body.put("passenger", p);
        return ResponseEntity.ok(body);
    }

    private static Map<String, Object> response(Booking updated, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("message", message);
        body.put("bookingId", updated.getBookingId());
        body.put("pnr", updated.getPnr());
        body.put("passengerName", updated.getPassengerName());
        body.put("flightId", updated.getFlightId());
        body.put("seatNumber", updated.getSeatNumber());
        body.put("checkinStatus", updated.getCheckinStatus());
        body.put("checkinTime", updated.getCheckinTime());
        body.put("passengers", updated.getPassengers());
        return body;
    }
}
