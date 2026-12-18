package FlightBooking.model;

public class Occupancy {

    private Long occupancyId;
    private Long flightId;
    private String seatNumber;
    private Long bookingId;

    public Occupancy() {}

    public Occupancy(Long occupancyId, Long flightId, String seatNumber, Long bookingId) {
        this.occupancyId = occupancyId;
        this.flightId = flightId;
        this.seatNumber = seatNumber;
        this.bookingId = bookingId;
    }

    public Long getOccupancyId() { return occupancyId; }
    public void setOccupancyId(Long occupancyId) { this.occupancyId = occupancyId; }

    public Long getFlightId() { return flightId; }
    public void setFlightId(Long flightId) { this.flightId = flightId; }

    public String getSeatNumber() { return seatNumber; }
    public void setSeatNumber(String seatNumber) { this.seatNumber = seatNumber; }

    /** Not exposed by the public occupancy API (sequential IDs would help enumerate bookings). */
    @com.fasterxml.jackson.annotation.JsonIgnore
    public Long getBookingId() { return bookingId; }
    public void setBookingId(Long bookingId) { this.bookingId = bookingId; }
}
