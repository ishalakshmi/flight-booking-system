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
    private String mealPreference;      // NONE / VEG / NON_VEG
    private java.math.BigDecimal mealPrice;
    private String boardingToken;       // QR content, never sent to clients
    private LocalDateTime boardedAt;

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

    public String getMealPreference() { return mealPreference; }
    public void setMealPreference(String mealPreference) { this.mealPreference = mealPreference; }

    @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY)
    public java.math.BigDecimal getMealPrice() { return mealPrice; }
    public void setMealPrice(java.math.BigDecimal mealPrice) { this.mealPrice = mealPrice; }

    /** The boarding QR content is a credential: only rendered server-side into QR images / PDFs. */
    @com.fasterxml.jackson.annotation.JsonIgnore
    public String getBoardingToken() { return boardingToken; }
    public void setBoardingToken(String boardingToken) { this.boardingToken = boardingToken; }

    /** True once a boarding pass (QR) has been issued, i.e. after check-in. */
    public boolean isBoardingPassIssued() { return boardingToken != null; }

    @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY)
    public LocalDateTime getBoardedAt() { return boardedAt; }
    public void setBoardedAt(LocalDateTime boardedAt) { this.boardedAt = boardedAt; }
}
