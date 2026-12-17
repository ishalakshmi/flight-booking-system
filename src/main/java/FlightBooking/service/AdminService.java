package FlightBooking.service;

import FlightBooking.repository.AdminRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 11 – admin dashboard data.
 *
 * NOTE: these endpoints are NOT protected – the application has no
 * authentication or authorisation yet. Responses omit email and phone.
 */
@Service
public class AdminService {

    public static final int RECENT_BOOKINGS = 10;
    public static final int DEFAULT_LIMIT = 50;
    public static final int MAX_LIMIT = 500;

    private final AdminRepository adminRepository;
    private final Clock clock;

    public AdminService(AdminRepository adminRepository, Clock clock) {
        this.adminRepository = adminRepository;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> getDashboard() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("generatedAt", LocalDateTime.now(clock));
        result.putAll(adminRepository.summaryCounts());
        result.put("flightWisePassengerCounts", adminRepository.flightStatistics());
        result.put("recentBookings", adminRepository.bookings(null, RECENT_BOOKINGS));
        return result;
    }

    public List<Map<String, Object>> getFlightStatistics() {
        return adminRepository.flightStatistics();
    }

    public List<Map<String, Object>> getBookings(String status, Integer limit) {
        String normalizedStatus = null;
        if (status != null && !status.isBlank()) {
            normalizedStatus = status.trim().toUpperCase();
            if (!BookingService.STATUS_CONFIRMED.equals(normalizedStatus)
                    && !BookingService.STATUS_CANCELLED.equals(normalizedStatus)) {
                throw new IllegalArgumentException("status must be CONFIRMED or CANCELLED.");
            }
        }
        int n = limit == null ? DEFAULT_LIMIT : limit;
        if (n < 1 || n > MAX_LIMIT) {
            throw new IllegalArgumentException("limit must be between 1 and " + MAX_LIMIT + ".");
        }
        return adminRepository.bookings(normalizedStatus, n);
    }
}
