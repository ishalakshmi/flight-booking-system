package FlightBooking.service;

import FlightBooking.model.Booking;
import FlightBooking.model.Flight;
import FlightBooking.model.SeatLayout;
import FlightBooking.repository.BookingRepository;
import org.springframework.stereotype.Service;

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
        Comparator<Booking> bySeat = Comparator
                .comparingInt((Booking b) -> {
                    int idx = layout.seatIndex(b.getSeatNumber(), total);
                    return idx < 0 ? Integer.MAX_VALUE : idx;
                })
                .thenComparing(b -> b.getSeatNumber(), Comparator.nullsLast(Comparator.<String>naturalOrder()));

        List<Map<String, Object>> passengers = bookingRepository.findConfirmedByFlightId(flightId)
                .stream()
                .sorted(bySeat)
                .map(b -> {
                    Map<String, Object> p = new LinkedHashMap<>();
                    p.put("seatNumber", b.getSeatNumber());
                    p.put("seatType", layout.seatIndex(b.getSeatNumber(), total) >= 0
                            ? layout.typeOf(b.getSeatNumber()) : null);
                    p.put("passengerName", b.getPassengerName());
                    p.put("pnr", b.getPnr());
                    p.put("bookingId", b.getBookingId());
                    p.put("checkinStatus", b.getCheckinStatus());
                    p.put("checkinTime", b.getCheckinTime());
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
