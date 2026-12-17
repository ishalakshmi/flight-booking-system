package FlightBooking.service;

import FlightBooking.model.Flight;
import FlightBooking.model.SeatLayout;
import FlightBooking.model.SeatType;
import FlightBooking.repository.OccupancyRepository;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Feature 9 – seat map. The layout comes from flights.seat_layout and
 * flights.total_seats; booked seats come from the occupancy table, which is
 * the same table booking and cancellation write to, so the map is always in
 * step with occupancy.
 */
@Service
public class SeatMapService {

    public static final String AVAILABLE = "AVAILABLE";
    public static final String BOOKED = "BOOKED";
    public static final String SELECTED = "SELECTED";

    private final FlightService flightService;
    private final OccupancyRepository occupancyRepository;

    public SeatMapService(FlightService flightService, OccupancyRepository occupancyRepository) {
        this.flightService = flightService;
        this.occupancyRepository = occupancyRepository;
    }

    /**
     * @param flightId     flight to map
     * @param selectedSeat optional seat the client has highlighted; shown as
     *                     SELECTED when it is free (a booked seat stays BOOKED)
     */
    public Map<String, Object> getSeatMap(Long flightId, String selectedSeat) {
        Flight flight = flightService.getFlightById(flightId);
        SeatLayout layout = SeatLayout.parse(flight.getSeatLayout());
        int total = flight.getTotalSeats();

        String selected = null;
        if (selectedSeat != null && !selectedSeat.isBlank()) {
            selected = SeatLayout.normalizeSeatNumber(selectedSeat);
            if (selected == null || !layout.isValidSeat(selected, total)) {
                throw new IllegalArgumentException(
                        "Selected seat '" + selectedSeat + "' does not exist on flight "
                        + flight.getFlightNumber() + ".");
            }
        }

        Set<String> booked = occupancyRepository.findByFlightId(flightId).stream()
                .map(o -> o.getSeatNumber())
                .collect(Collectors.toSet());

        List<Map<String, Object>> seats = new ArrayList<>(total);
        Map<SeatType, Integer> availableByType = new EnumMap<>(SeatType.class);
        for (SeatType t : SeatType.values()) {
            availableByType.put(t, 0);
        }
        int bookedCount = 0;

        for (String seatNo : layout.allSeats(total)) {
            SeatType type = layout.typeOf(seatNo);
            boolean isBooked = booked.contains(seatNo);
            String status = isBooked ? BOOKED : seatNo.equals(selected) ? SELECTED : AVAILABLE;
            if (isBooked) {
                bookedCount++;
            } else {
                availableByType.put(type, availableByType.get(type) + 1);
            }
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("seatNumber", seatNo);
            s.put("row", Integer.parseInt(seatNo.substring(1)));
            s.put("column", String.valueOf(seatNo.charAt(0)));
            s.put("seatType", type);
            s.put("status", status);
            s.put("available", !isBooked);
            seats.add(s);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("flightId", flight.getFlightId());
        result.put("flightNumber", flight.getFlightNumber());
        result.put("source", flight.getSource());
        result.put("destination", flight.getDestination());
        result.put("departureTime", flight.getDepartureTime());
        result.put("seatLayout", layout.getLayout());
        result.put("seatsPerRow", layout.seatsPerRow());
        result.put("rows", layout.rowCount(total));
        result.put("totalSeats", total);
        result.put("bookedSeats", bookedCount);
        result.put("availableSeats", total - bookedCount);
        result.put("availableByType", availableByType);
        if (selected != null) {
            result.put("selectedSeat", selected);
            result.put("selectedSeatAvailable", !booked.contains(selected));
        }
        result.put("seats", seats);
        return result;
    }
}
