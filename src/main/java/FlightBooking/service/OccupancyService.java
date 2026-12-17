package FlightBooking.service;

import FlightBooking.model.Occupancy;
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
        return occupancyRepository.isSeatBooked(flightId, seatNumber);
    }

    public List<Occupancy> getOccupiedSeats(Long flightId) {
        return occupancyRepository.findByFlightId(flightId);
    }
}
