package FlightBooking.controller;

import FlightBooking.service.ManifestService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/flights")
public class ManifestController {

    private final ManifestService manifestService;

    public ManifestController(ManifestService manifestService) {
        this.manifestService = manifestService;
    }

    // GET /api/flights/{flightId}/manifest
    @GetMapping("/{flightId}/manifest")
    public ResponseEntity<Map<String, Object>> getManifest(@PathVariable Long flightId) {
        return ResponseEntity.ok(manifestService.getManifest(flightId));
    }
}
