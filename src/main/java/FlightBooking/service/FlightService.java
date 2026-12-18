package FlightBooking.service;

import FlightBooking.exception.ResourceNotFoundException;
import FlightBooking.model.Flight;
import FlightBooking.repository.FlightRepository;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class FlightService {

    private final FlightRepository flightRepository;

    public FlightService(FlightRepository flightRepository) {
        this.flightRepository = flightRepository;
    }

    public List<Flight> getAllFlights() {
        return flightRepository.findAll();
    }

    public Flight getFlightById(Long flightId) {
        return flightRepository.findById(flightId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Flight not found with ID: " + flightId));
    }

    public List<Flight> searchFlights(String source, String destination, String departureDate) {
        return flightRepository.search(source, destination, departureDate);
    }

    /** IATA code for a city name or airport code; null when it matches no airport. */
    public String resolveAirportCode(String cityOrCode) {
        return flightRepository.resolveAirportCode(cityOrCode);
    }
}
