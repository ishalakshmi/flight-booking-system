package FlightBooking.repository;

import FlightBooking.model.Flight;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public class FlightRepository {

    private final JdbcTemplate jdbc;

    public FlightRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private final RowMapper<Flight> rowMapper = (rs, rowNum) -> {
        Flight f = new Flight();
        f.setFlightId(rs.getLong("flight_id"));
        f.setFlightNumber(rs.getString("flight_number"));
        f.setSource(rs.getString("source"));
        f.setDestination(rs.getString("destination"));
        f.setDepartureTime(rs.getTimestamp("departure_time").toLocalDateTime());
        f.setArrivalTime(rs.getTimestamp("arrival_time").toLocalDateTime());
        f.setTotalSeats(rs.getInt("total_seats"));
        f.setAvailableSeats(rs.getInt("available_seats"));
        f.setPrice(rs.getBigDecimal("price"));
        return f;
    };

    public List<Flight> findAll() {
        return jdbc.query("SELECT * FROM flights ORDER BY flight_id", rowMapper);
    }

    public Optional<Flight> findById(Long flightId) {
        try {
            Flight f = jdbc.queryForObject(
                    "SELECT * FROM flights WHERE flight_id = ?", rowMapper, flightId);
            return Optional.ofNullable(f);
        } catch (EmptyResultDataAccessException e) {
            return Optional.empty();
        }
    }

    /**
     * Search by source, destination and departure date (date portion only).
     * Any parameter that is null or blank is ignored.
     */
    public List<Flight> search(String source, String destination, String departureDate) {
        StringBuilder sql = new StringBuilder("SELECT * FROM flights WHERE 1=1");
        List<Object> params = new java.util.ArrayList<>();

        if (source != null && !source.isBlank()) {
            sql.append(" AND LOWER(source) = LOWER(?)");
            params.add(source.trim());
        }
        if (destination != null && !destination.isBlank()) {
            sql.append(" AND LOWER(destination) = LOWER(?)");
            params.add(destination.trim());
        }
        if (departureDate != null && !departureDate.isBlank()) {
            sql.append(" AND CAST(departure_time AS DATE) = CAST(? AS DATE)");
            params.add(departureDate.trim());
        }
        sql.append(" ORDER BY departure_time");
        return jdbc.query(sql.toString(), rowMapper, params.toArray());
    }

    public int updateAvailableSeats(Long flightId, int delta) {
        return jdbc.update(
                "UPDATE flights SET available_seats = available_seats + ? WHERE flight_id = ?",
                delta, flightId);
    }
}
