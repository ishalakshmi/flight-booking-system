package FlightBooking.model;

import java.time.LocalDateTime;

/**
 * One traveller in a booking. A booking (one PNR) holds 1..9 passengers, each
 * with their own seat and check-in status.
 *
 * Request JSON (inside "passengers"): { "passengerName": "...", "seatNumber": "A12" }
 */
public class Passenger {

    private Long passengerId;
    private Long bookingId;
    private Long flightId;
    private String passengerName;
    private String seatNumber;
    private SeatType seatType;          // response only
    private String checkinStatus;
    private LocalDateTime checkinTime;

    public Passenger() {}

    public Passenger(String passengerName, String seatNumber) {
        this.passengerName = passengerName;
        this.seatNumber = seatNumber;
    }

    public Long getPassengerId() { return passengerId; }
    public void setPassengerId(Long passengerId) { this.passengerId = passengerId; }

    public Long getBookingId() { return bookingId; }
    public void setBookingId(Long bookingId) { this.bookingId = bookingId; }

    public Long getFlightId() { return flightId; }
    public void setFlightId(Long flightId) { this.flightId = flightId; }

    public String getPassengerName() { return passengerName; }
    public void setPassengerName(String passengerName) { this.passengerName = passengerName; }

    public String getSeatNumber() { return seatNumber; }
    public void setSeatNumber(String seatNumber) { this.seatNumber = seatNumber; }

    public SeatType getSeatType() { return seatType; }
    public void setSeatType(SeatType seatType) { this.seatType = seatType; }

    public String getCheckinStatus() { return checkinStatus; }
    public void setCheckinStatus(String checkinStatus) { this.checkinStatus = checkinStatus; }

    public LocalDateTime getCheckinTime() { return checkinTime; }
    public void setCheckinTime(LocalDateTime checkinTime) { this.checkinTime = checkinTime; }
}
