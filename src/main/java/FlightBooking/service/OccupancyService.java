package FlightBooking.service;

import FlightBooking.model.Occupancy;
import FlightBooking.model.SeatLayout;
import FlightBooking.repository.OccupancyRepository;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class OccupancyService {

    private final OccupancyRepository occupancyRepository;

    public OccupancyService(OccupancyRepository occupancyRepository) {
        this.occupancyRepository = occupancyRepository;
    }

    public boolean isSeatBooked(Long flightId, String seatNumber) {
        // Accept "12A"/"a12" as well as the canonical "A12" so aliases cannot hide a booking.
        String normalized = SeatLayout.normalizeSeatNumber(seatNumber);
        return occupancyRepository.isSeatBooked(flightId,
                normalized != null ? normalized : seatNumber);
    }

    public List<Occupancy> getOccupiedSeats(Long flightId) {
        return occupancyRepository.findByFlightId(flightId);
    }
}
