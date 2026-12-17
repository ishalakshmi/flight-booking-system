package FlightBooking.model;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public class Flight {

    private Long flightId;
    private String flightNumber;
    private String source;
    private String destination;
    private LocalDateTime departureTime;
    private LocalDateTime arrivalTime;
    private int totalSeats;
    private int availableSeats;
    private BigDecimal price;

    public Flight() {
    }

    // Getters and Setters
}
