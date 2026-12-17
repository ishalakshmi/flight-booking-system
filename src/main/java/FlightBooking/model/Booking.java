package FlightBooking.model;

import java.time.LocalDateTime;

public class Booking {

    private Long bookingId;
    private String passengerName;
    private String email;
    private String phone;
    private Long flightId;
    private String seatNumber;
    private String bookingStatus;
    private LocalDateTime bookingTime;
    private String checkinStatus;

    public Booking() {}

    public Booking(Long bookingId, String passengerName, String email, String phone,
                   Long flightId, String seatNumber, String bookingStatus,
                   LocalDateTime bookingTime, String checkinStatus) {
        this.bookingId = bookingId;
        this.passengerName = passengerName;
        this.email = email;
        this.phone = phone;
        this.flightId = flightId;
        this.seatNumber = seatNumber;
        this.bookingStatus = bookingStatus;
        this.bookingTime = bookingTime;
        this.checkinStatus = checkinStatus;
    }

    public Long getBookingId() { return bookingId; }
    public void setBookingId(Long bookingId) { this.bookingId = bookingId; }

    public String getPassengerName() { return passengerName; }
    public void setPassengerName(String passengerName) { this.passengerName = passengerName; }

    public String getEmail() { return email; }
    public void setEmail(String email) { this.email = email; }

    public String getPhone() { return phone; }
    public void setPhone(String phone) { this.phone = phone; }

    public Long getFlightId() { return flightId; }
    public void setFlightId(Long flightId) { this.flightId = flightId; }

    public String getSeatNumber() { return seatNumber; }
    public void setSeatNumber(String seatNumber) { this.seatNumber = seatNumber; }

    public String getBookingStatus() { return bookingStatus; }
    public void setBookingStatus(String bookingStatus) { this.bookingStatus = bookingStatus; }

    public LocalDateTime getBookingTime() { return bookingTime; }
    public void setBookingTime(LocalDateTime bookingTime) { this.bookingTime = bookingTime; }

    public String getCheckinStatus() { return checkinStatus; }
    public void setCheckinStatus(String checkinStatus) { this.checkinStatus = checkinStatus; }
}
