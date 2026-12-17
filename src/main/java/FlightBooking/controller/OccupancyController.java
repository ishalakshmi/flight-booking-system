package FlightBooking.controller;

import FlightBooking.model.Occupancy;
import FlightBooking.service.OccupancyService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/occupancy")
public class OccupancyController {

    private final OccupancyService occupancyService;

    public OccupancyController(OccupancyService occupancyService) {
        this.occupancyService = occupancyService;
    }

    // GET /api/occupancy/check?flightId=1&seatNumber=12A
    @GetMapping("/check")
    public ResponseEntity<Map<String, Object>> checkSeat(
            @RequestParam Long flightId,
            @RequestParam String seatNumber) {
        boolean booked = occupancyService.isSeatBooked(flightId, seatNumber);
        return ResponseEntity.ok(Map.of(
                "flightId", flightId,
                "seatNumber", seatNumber,
                "booked", booked));
    }

    // GET /api/occupancy/{flightId}
    @GetMapping("/{flightId}")
    public ResponseEntity<List<Occupancy>> getOccupiedSeats(@PathVariable Long flightId) {
        return ResponseEntity.ok(occupancyService.getOccupiedSeats(flightId));
    }
}
