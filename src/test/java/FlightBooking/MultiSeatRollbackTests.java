package FlightBooking;

import FlightBooking.model.Booking;
import FlightBooking.model.Passenger;
import FlightBooking.service.BookingService;
import com.aero.AeroApplication;
import org.h2.api.Trigger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * A failure in the MIDDLE of a multi-seat booking – after the booking row, the
 * first passenger and the first occupancy row were written – must roll back
 * everything. The failure is a real database error raised by an H2 trigger
 * when the second seat (B1) of the test flight is inserted into occupancy.
 */
@SpringBootTest(classes = AeroApplication.class)
class MultiSeatRollbackTests {

    private static final String FLIGHT = "RB001";

    @Autowired private BookingService bookingService;
    @Autowired private JdbcTemplate jdbc;

    /** Fails the insert of seat B1 on flight RB001; everything else passes. */
    public static class FailOnSecondSeat implements Trigger {
        private static volatile long failingFlightId = -1;

        @Override
        public void fire(Connection conn, Object[] oldRow, Object[] newRow) throws SQLException {
            // occupancy columns: occupancy_id, flight_id, seat_number, booking_id
            if (((Number) newRow[1]).longValue() == failingFlightId && "B1".equals(newRow[2])) {
                throw new SQLException("Simulated database failure on the second seat");
            }
        }
    }

    @AfterEach
    void dropTrigger() {
        jdbc.execute("DROP TRIGGER IF EXISTS trg_fail_second_seat");
        FailOnSecondSeat.failingFlightId = -1;
    }

    private Booking request(long flightId, String... seats) {
        Booking b = new Booking();
        b.setEmail("rollback@example.com");
        b.setPhone("9876509999");
        b.setFlightId(flightId);
        b.setPassengers(java.util.Arrays.stream(seats)
                .map(s -> new Passenger("Roll Passenger " + (char) ('A' + s.charAt(0) - 'A'), s)).toList());
        return b;
    }

    private int count(String sql, long flightId) {
        return jdbc.queryForObject(sql, Integer.class, flightId);
    }

    @Test
    void failureWhileStoringTheSecondSeatRollsBackTheWholeBooking() {
        LocalDateTime dep = LocalDateTime.now().plusDays(5).truncatedTo(ChronoUnit.SECONDS);
        jdbc.update("INSERT INTO flights (flight_number, source, destination, departure_time, arrival_time, " +
                        "total_seats, available_seats, price, seat_layout) VALUES (?,'RollA','RollB',?,?,60,60,1000,'ABC-DEF')",
                FLIGHT, Timestamp.valueOf(dep), Timestamp.valueOf(dep.plusHours(2)));
        long flightId = jdbc.queryForObject("SELECT flight_id FROM flights WHERE flight_number = ?", Long.class, FLIGHT);
        int bookingsBefore = jdbc.queryForObject("SELECT COUNT(*) FROM bookings", Integer.class);

        FailOnSecondSeat.failingFlightId = flightId;
        jdbc.execute("CREATE TRIGGER trg_fail_second_seat BEFORE INSERT ON occupancy FOR EACH ROW CALL \""
                + FailOnSecondSeat.class.getName() + "\"");

        assertThatThrownBy(() -> bookingService.createBooking(request(flightId, "A1", "B1", "C1")))
                .hasStackTraceContaining("Simulated database failure on the second seat");

        // nothing of the booking survived: booking, passengers, seats, seat count
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM bookings", Integer.class)).isEqualTo(bookingsBefore);
        assertThat(count("SELECT COUNT(*) FROM bookings WHERE flight_id = ?", flightId)).isZero();
        assertThat(count("SELECT COUNT(*) FROM passengers WHERE flight_id = ?", flightId)).isZero();
        assertThat(count("SELECT COUNT(*) FROM occupancy WHERE flight_id = ?", flightId)).isZero();
        assertThat(count("SELECT available_seats FROM flights WHERE flight_id = ?", flightId)).isEqualTo(60);

        // once the fault is gone, the same seats can be booked normally
        dropTrigger();
        assertThat(bookingService.createBooking(request(flightId, "A1", "B1")).getPassengerCount()).isEqualTo(2);
        assertThat(count("SELECT available_seats FROM flights WHERE flight_id = ?", flightId)).isEqualTo(58);
        assertThat(count("SELECT COUNT(*) FROM occupancy WHERE flight_id = ?", flightId)).isEqualTo(2);
    }

    @Test
    void triggerOnlyAffectsTheTestFlight() {
        // sanity check of the fault injection itself: other flights are unaffected
        FailOnSecondSeat.failingFlightId = Long.MAX_VALUE;
        jdbc.execute("CREATE TRIGGER trg_fail_second_seat BEFORE INSERT ON occupancy FOR EACH ROW CALL \""
                + FailOnSecondSeat.class.getName() + "\"");
        LocalDateTime dep = LocalDateTime.now().plusDays(5).truncatedTo(ChronoUnit.SECONDS);
        jdbc.update("INSERT INTO flights (flight_number, source, destination, departure_time, arrival_time, " +
                        "total_seats, available_seats, price, seat_layout) VALUES ('RB002','RollA','RollB',?,?,60,60,1000,'ABC-DEF')",
                Timestamp.valueOf(dep), Timestamp.valueOf(dep.plusHours(2)));
        long other = jdbc.queryForObject("SELECT flight_id FROM flights WHERE flight_number = 'RB002'", Long.class);
        assertThat(bookingService.createBooking(request(other, "A1", "B1")).getPassengerCount()).isEqualTo(2);
        assertThat(List.of(count("SELECT COUNT(*) FROM occupancy WHERE flight_id = ?", other))).containsExactly(2);
    }
}
