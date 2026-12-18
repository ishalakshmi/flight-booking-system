package FlightBooking.service;

import FlightBooking.model.Flight;
import FlightBooking.model.SeatLayout;
import FlightBooking.repository.BookingRepository;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 10 – passenger manifest: confirmed passengers only, sorted by seat
 * (row, then column in cabin order). Email and phone are not included.
 */
@Service
public class ManifestService {

    private final FlightService flightService;
    private final BookingRepository bookingRepository;

    public ManifestService(FlightService flightService, BookingRepository bookingRepository) {
        this.flightService = flightService;
        this.bookingRepository = bookingRepository;
    }

    public Map<String, Object> getManifest(Long flightId) {
        Flight flight = flightService.getFlightById(flightId);
        SeatLayout layout = SeatLayout.parse(flight.getSeatLayout());
        int total = flight.getTotalSeats();

        // Seats outside the layout (should not happen) sort last, by text.
        Comparator<Map<String, Object>> bySeat = Comparator
                .comparingInt((Map<String, Object> r) -> {
                    int idx = layout.seatIndex((String) r.get("SEAT_NUMBER"), total);
                    return idx < 0 ? Integer.MAX_VALUE : idx;
                })
                .thenComparing(r -> (String) r.get("SEAT_NUMBER"),
                        Comparator.nullsLast(Comparator.<String>naturalOrder()));

        // One row per passenger (a multi-seat booking contributes several rows).
        List<Map<String, Object>> passengers = bookingRepository.findConfirmedPassengerRowsByFlightId(flightId)
                .stream()
                .sorted(bySeat)
                .map(r -> {
                    String seat = (String) r.get("SEAT_NUMBER");
                    Map<String, Object> p = new LinkedHashMap<>();
                    p.put("seatNumber", seat);
                    p.put("seatType", layout.seatIndex(seat, total) >= 0 ? layout.typeOf(seat) : null);
                    p.put("passengerName", r.get("PASSENGER_NAME"));
                    p.put("pnr", r.get("PNR"));
                    p.put("bookingId", ((Number) r.get("BOOKING_ID")).longValue());
                    p.put("passengerId", ((Number) r.get("PASSENGER_ID")).longValue());
                    p.put("passengersInBooking", ((Number) r.get("PASSENGERS_IN_BOOKING")).intValue());
                    p.put("checkinStatus", r.get("CHECKIN_STATUS"));
                    Object checkin = r.get("CHECKIN_TIME");
                    p.put("checkinTime", checkin instanceof Timestamp ts ? ts.toLocalDateTime() : null);
                    return p;
                })
                .toList();

        long checkedIn = passengers.stream()
                .filter(p -> BookingService.CHECKIN_CHECKED_IN.equals(p.get("checkinStatus")))
                .count();

        Map<String, Object> flightInfo = new LinkedHashMap<>();
        flightInfo.put("flightId", flight.getFlightId());
        flightInfo.put("flightNumber", flight.getFlightNumber());
        flightInfo.put("source", flight.getSource());
        flightInfo.put("destination", flight.getDestination());
        flightInfo.put("departureTime", flight.getDepartureTime());
        flightInfo.put("arrivalTime", flight.getArrivalTime());
        flightInfo.put("totalSeats", total);
        flightInfo.put("availableSeats", flight.getAvailableSeats());

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("flight", flightInfo);
        result.put("totalPassengers", passengers.size());
        result.put("checkedIn", checkedIn);
        result.put("notCheckedIn", passengers.size() - checkedIn);
        if (passengers.isEmpty()) {
            result.put("message", "No confirmed passengers on this flight.");
        }
        result.put("passengers", passengers);
        return result;
    }
}
