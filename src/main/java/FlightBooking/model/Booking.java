package FlightBooking.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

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
    // Phase 4
    private String pnr;
    private LocalDateTime cancelledAt;
    private LocalDateTime checkinTime;
    // Multi-passenger bookings. passengerName / seatNumber above are the lead
    // passenger (first seat), kept for single-seat clients.
    private BigDecimal totalFare;
    private List<Passenger> passengers;
    private String manageToken;
    // Online checkout: owner account, seat-hold expiry and fare breakdown
    private String userAccount;
    private LocalDateTime holdExpiresAt;
    private BigDecimal baseFare;
    private BigDecimal mealTotal;
    private BigDecimal taxTotal;
    private BigDecimal feeTotal;
    // V5 special fares: category chosen by the customer (request); the discount
    // is computed and stored by the server (response only). baseFare is the
    // original fare before the discount. Null on bookings made before V5.
    private String fareCategory;
    private BigDecimal discountPercent;
    private BigDecimal discountAmount;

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

    public String getPnr() { return pnr; }
    public void setPnr(String pnr) { this.pnr = pnr; }

    public LocalDateTime getCancelledAt() { return cancelledAt; }
    public void setCancelledAt(LocalDateTime cancelledAt) { this.cancelledAt = cancelledAt; }

    public LocalDateTime getCheckinTime() { return checkinTime; }
    public void setCheckinTime(LocalDateTime checkinTime) { this.checkinTime = checkinTime; }

    public BigDecimal getTotalFare() { return totalFare; }
    public void setTotalFare(BigDecimal totalFare) { this.totalFare = totalFare; }

    /** Response only: manage token issued right after creating the booking. */
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public String getManageToken() { return manageToken; }
    public void setManageToken(String manageToken) { this.manageToken = manageToken; }

    /**
     * Request: optional list of travellers (each with passengerName and
     * seatNumber) for a multi-seat booking. Response: every passenger.
     */
    public List<Passenger> getPassengers() { return passengers; }
    public void setPassengers(List<Passenger> passengers) { this.passengers = passengers; }

    /** Number of passengers (seats) in the booking; 0 when not loaded. */
    public int getPassengerCount() { return passengers == null ? 0 : passengers.size(); }

    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    public String getUserAccount() { return userAccount; }
    public void setUserAccount(String userAccount) { this.userAccount = userAccount; }

    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    public LocalDateTime getHoldExpiresAt() { return holdExpiresAt; }
    public void setHoldExpiresAt(LocalDateTime holdExpiresAt) { this.holdExpiresAt = holdExpiresAt; }

    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    public BigDecimal getBaseFare() { return baseFare; }
    public void setBaseFare(BigDecimal baseFare) { this.baseFare = baseFare; }

    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    public BigDecimal getMealTotal() { return mealTotal; }
    public void setMealTotal(BigDecimal mealTotal) { this.mealTotal = mealTotal; }

    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    public BigDecimal getTaxTotal() { return taxTotal; }
    public void setTaxTotal(BigDecimal taxTotal) { this.taxTotal = taxTotal; }

    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    public BigDecimal getFeeTotal() { return feeTotal; }
    public void setFeeTotal(BigDecimal feeTotal) { this.feeTotal = feeTotal; }

    /** Request: REGULAR (default), STUDENT, ARMED_FORCES or SENIOR. Response: the category stored with the booking. */
    public String getFareCategory() { return fareCategory; }
    public void setFareCategory(String fareCategory) { this.fareCategory = fareCategory; }

    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    public BigDecimal getDiscountPercent() { return discountPercent; }
    public void setDiscountPercent(BigDecimal discountPercent) { this.discountPercent = discountPercent; }

    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    public BigDecimal getDiscountAmount() { return discountAmount; }
    public void setDiscountAmount(BigDecimal discountAmount) { this.discountAmount = discountAmount; }
}
