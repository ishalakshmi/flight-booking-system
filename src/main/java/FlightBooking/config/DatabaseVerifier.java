package FlightBooking.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * Runs once after Spring Boot finishes starting up.
 * Verifies all three tables exist and logs their contents.
 */
@Component
public class DatabaseVerifier implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DatabaseVerifier.class);

    private final JdbcTemplate jdbc;

    public DatabaseVerifier(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void run(ApplicationArguments args) {
        log.info("========================================================");
        log.info("  DATABASE VERIFICATION – Phase 2 & 3");
        log.info("========================================================");

        verifyTable("flights");
        verifyTable("bookings");
        verifyTable("occupancy");

        printFlights();
        printBookings();
        printOccupancy();

        log.info("========================================================");
        log.info("  DATABASE VERIFICATION COMPLETE");
        log.info("========================================================");
    }

    // ── table existence + row count ──────────────────────────────────────────

    private void verifyTable(String table) {
        try {
            Integer exists = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_NAME = ?",
                    Integer.class, table.toUpperCase());
            if (exists == null || exists == 0) {
                log.error("  [FAIL] Table '{}' does NOT exist.", table);
                return;
            }
            Integer rows = jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
            if (rows != null && rows > 0) {
                log.info("  [OK]   Table '{}' exists – {} row(s).", table, rows);
            } else {
                log.warn("  [WARN] Table '{}' exists but is EMPTY.", table);
            }
        } catch (Exception e) {
            log.error("  [ERROR] Verifying table '{}': {}", table, e.getMessage());
        }
    }

    // ── row-level output ─────────────────────────────────────────────────────

    private void printFlights() {
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT flight_id, flight_number, source, destination, available_seats, price " +
                    "FROM flights ORDER BY flight_id");
            log.info("  ── flights ───────────────────────────────────────────");
            for (Map<String, Object> r : rows) {
                log.info("  ID={} | {} | {}→{} | seats={} | price={}",
                        r.get("FLIGHT_ID"), r.get("FLIGHT_NUMBER"),
                        r.get("SOURCE"), r.get("DESTINATION"),
                        r.get("AVAILABLE_SEATS"), r.get("PRICE"));
            }
        } catch (Exception e) {
            log.error("  [ERROR] Querying flights: {}", e.getMessage());
        }
    }

    private void printBookings() {
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT booking_id, pnr, passenger_name, email, flight_id, seat_number, booking_status " +
                    "FROM bookings ORDER BY booking_id");
            log.info("  ── bookings ──────────────────────────────────────────");
            for (Map<String, Object> r : rows) {
                log.info("  ID={} | PNR={} | {} | {} | flight_id={} | seat={} | status={}",
                        r.get("BOOKING_ID"), r.get("PNR"), r.get("PASSENGER_NAME"), r.get("EMAIL"),
                        r.get("FLIGHT_ID"), r.get("SEAT_NUMBER"), r.get("BOOKING_STATUS"));
            }
        } catch (Exception e) {
            log.error("  [ERROR] Querying bookings: {}", e.getMessage());
        }
    }

    private void printOccupancy() {
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT o.occupancy_id, f.flight_number, o.seat_number, o.booking_id " +
                    "FROM occupancy o JOIN flights f ON o.flight_id = f.flight_id " +
                    "ORDER BY o.occupancy_id");
            log.info("  ── occupancy ─────────────────────────────────────────");
            for (Map<String, Object> r : rows) {
                log.info("  ID={} | flight={} | seat={} | booking_id={}",
                        r.get("OCCUPANCY_ID"), r.get("FLIGHT_NUMBER"),
                        r.get("SEAT_NUMBER"), r.get("BOOKING_ID"));
            }
        } catch (Exception e) {
            log.error("  [ERROR] Querying occupancy: {}", e.getMessage());
        }
    }
}
