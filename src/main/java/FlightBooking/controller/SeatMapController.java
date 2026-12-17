package FlightBooking.controller;

import FlightBooking.service.SeatMapService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/flights")
public class SeatMapController {

    private final SeatMapService seatMapService;

    public SeatMapController(SeatMapService seatMapService) {
        this.seatMapService = seatMapService;
    }

    // GET /api/flights/{flightId}/seats            – full seat map
    // GET /api/flights/{flightId}/seats?selected=A5 – same, with A5 marked SELECTED if free
    @GetMapping("/{flightId}/seats")
    public ResponseEntity<Map<String, Object>> getSeatMap(
            @PathVariable Long flightId,
            @RequestParam(required = false) String selected) {
        return ResponseEntity.ok(seatMapService.getSeatMap(flightId, selected));
    }
}
