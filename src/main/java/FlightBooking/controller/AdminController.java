package FlightBooking.controller;

import FlightBooking.service.AdminService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * Admin dashboard APIs.
 *
 * WARNING: no authentication or authorisation is implemented in this
 * application, so these endpoints are open to any caller. Protect them
 * (e.g. Spring Security with an ADMIN role) before any real deployment.
 */
@RestController
@RequestMapping("/api/admin")
public class AdminController {

    private final AdminService adminService;

    public AdminController(AdminService adminService) {
        this.adminService = adminService;
    }

    // GET /api/admin/dashboard
    @GetMapping("/dashboard")
    public ResponseEntity<Map<String, Object>> dashboard() {
        return ResponseEntity.ok(adminService.getDashboard());
    }

    // GET /api/admin/flights
    @GetMapping("/flights")
    public ResponseEntity<List<Map<String, Object>>> flights() {
        return ResponseEntity.ok(adminService.getFlightStatistics());
    }

    // GET /api/admin/bookings?status=CONFIRMED&limit=50
    @GetMapping("/bookings")
    public ResponseEntity<List<Map<String, Object>>> bookings(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Integer limit) {
        return ResponseEntity.ok(adminService.getBookings(status, limit));
    }
}
