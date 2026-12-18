package com.aero;

import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Free AERO seats for tests. AERO cabins are rows 1-5 x seats A-F; all test
 * classes share one database, so seats are picked from what is still free,
 * starting at the back (5F) to stay clear of the seats BookingServiceTest uses
 * at the front (1A, 2B, 3C). Seats handed out are remembered per flight so two
 * calls never return the same seat, even before it is booked.
 */
final class TestSeats {

    private static final Set<String> HANDED_OUT = new HashSet<>();   // "flightId:seat"

    private TestSeats() {}

    static synchronized String[] free(JdbcTemplate jdbc, long flightId, int n) {
        Set<String> taken = new HashSet<>(jdbc.queryForList(
                "SELECT seat_number FROM aero_occupancy WHERE flight_id = ?", String.class, flightId));
        List<String> result = new ArrayList<>();
        for (int row = 5; row >= 1 && result.size() < n; row--) {
            for (char col = 'F'; col >= 'A' && result.size() < n; col--) {
                String seat = row + String.valueOf(col);
                if (!taken.contains(seat) && HANDED_OUT.add(flightId + ":" + seat)) {
                    result.add(seat);
                }
            }
        }
        if (result.size() < n) {
            throw new IllegalStateException("Not enough free test seats on flight " + flightId);
        }
        return result.toArray(String[]::new);
    }
}
