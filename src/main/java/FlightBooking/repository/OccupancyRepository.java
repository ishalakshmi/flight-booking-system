package FlightBooking.repository;

import FlightBooking.model.Occupancy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.SimpleJdbcInsert;
import org.springframework.stereotype.Repository;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Repository
public class OccupancyRepository {

    private final JdbcTemplate jdbc;
    private final SimpleJdbcInsert insert;

    public OccupancyRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        this.insert = new SimpleJdbcInsert(jdbc)
                .withSchemaName("PUBLIC")
                .withTableName("occupancy")
                .usingGeneratedKeyColumns("occupancy_id");
    }

    private final RowMapper<Occupancy> rowMapper = (rs, rowNum) -> {
        Occupancy o = new Occupancy();
        o.setOccupancyId(rs.getLong("occupancy_id"));
        o.setFlightId(rs.getLong("flight_id"));
        o.setSeatNumber(rs.getString("seat_number"));
        o.setBookingId(rs.getLong("booking_id"));
        return o;
    };

    public boolean isSeatBooked(Long flightId, String seatNumber) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM occupancy WHERE flight_id = ? AND seat_number = ?",
                Integer.class, flightId, seatNumber);
        return count != null && count > 0;
    }

    public List<Occupancy> findByFlightId(Long flightId) {
        return jdbc.query(
                "SELECT * FROM occupancy WHERE flight_id = ? ORDER BY seat_number",
                rowMapper, flightId);
    }

    public Long insert(Long flightId, String seatNumber, Long bookingId) {
        Map<String, Object> params = new HashMap<>();
        params.put("flight_id", flightId);
        params.put("seat_number", seatNumber);
        params.put("booking_id", bookingId);
        Number key = insert.executeAndReturnKey(params);
        return key.longValue();
    }

    // ── Phase 4 ───────────────────────────────────────────────────────────────

    /** Releases the seat held by a booking. Returns rows deleted. */
    public int deleteByBookingId(Long bookingId) {
        return jdbc.update("DELETE FROM occupancy WHERE booking_id = ?", bookingId);
    }
}
