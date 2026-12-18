package FlightBooking.service;

import FlightBooking.exception.ResourceNotFoundException;
import FlightBooking.model.Booking;
import FlightBooking.model.Flight;
import FlightBooking.model.Passenger;
import FlightBooking.model.SeatLayout;
import FlightBooking.repository.BookingRepository;
import FlightBooking.repository.FlightRepository;
import FlightBooking.repository.OccupancyRepository;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

@Service
public class BookingService {

    // ── business constants ───────────────────────────────────────────────────
    public static final Duration CHECKIN_OPENS_BEFORE_DEPARTURE = Duration.ofHours(48);
    public static final Duration CHECKIN_CLOSES_BEFORE_DEPARTURE = Duration.ofHours(1);

    public static final String STATUS_CONFIRMED = "CONFIRMED";
    public static final String STATUS_CANCELLED = "CANCELLED";
    public static final String STATUS_PENDING_PAYMENT = "PENDING_PAYMENT";
    public static final String STATUS_EXPIRED = "EXPIRED";
    public static final String CHECKIN_NOT_CHECKED_IN = "NOT_CHECKED_IN";
    public static final String CHECKIN_CHECKED_IN = "CHECKED_IN";

    /** Upper limit of seats (passengers) in one booking. */
    public static final int MAX_PASSENGERS_PER_BOOKING = 9;

    // PNR: 6 characters, no 0/O/1/I to avoid misreading.
    private static final String PNR_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final int PNR_LENGTH = 6;
    private static final int PNR_MAX_ATTEMPTS = 20;

    // ── passenger validation ─────────────────────────────────────────────────
    private static final Pattern NAME_PATTERN = Pattern.compile("^[\\p{L}][\\p{L} .'-]{1,149}$");
    private static final Pattern EMAIL_PATTERN =
            Pattern.compile("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$");
    private static final Pattern PHONE_PATTERN = Pattern.compile("^\\+?[0-9]{7,15}$");

    private final BookingRepository bookingRepository;
    private final FlightRepository flightRepository;
    private final OccupancyRepository occupancyRepository;
    private final Clock clock;
    private final PricingService pricing;
    private final SecureRandom random = new SecureRandom();

    public BookingService(BookingRepository bookingRepository,
                          FlightRepository flightRepository,
                          OccupancyRepository occupancyRepository,
                          Clock clock,
                          PricingService pricing) {
        this.bookingRepository = bookingRepository;
        this.flightRepository = flightRepository;
        this.occupancyRepository = occupancyRepository;
        this.clock = clock;
        this.pricing = pricing;
    }

    public List<Booking> getAllBookings() {
        List<Booking> bookings = bookingRepository.findAll();
        Map<Long, List<Passenger>> passengers = bookingRepository.findAllPassengersGroupedByBooking();
        bookings.forEach(b -> b.setPassengers(passengers.getOrDefault(b.getBookingId(), List.of())));
        return bookings;
    }

    public Booking getBookingById(Long bookingId) {
        return withPassengers(bookingRepository.findById(bookingId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Booking not found with ID: " + bookingId)));
    }

    /** Feature 5 – look up a booking by its PNR (case-insensitive), with all passengers. */
    public Booking getBookingByPnr(String pnr) {
        String normalized = pnr == null ? "" : pnr.trim().toUpperCase();
        return withPassengers(bookingRepository.findByPnr(normalized)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "No booking found for PNR: " + normalized)));
    }

    /**
     * Passenger "manage booking" check: the PNR must exist and the last name
     * must match a traveller of the booking (case-insensitive). Unknown PNR and
     * wrong name give the SAME message so a caller cannot tell which was wrong.
     */
    public Booking verifyManageAccess(String pnr, String lastName) {
        String normalizedPnr = pnr == null ? "" : pnr.trim().toUpperCase();
        String last = lastName == null ? "" : lastName.trim().replaceAll("\\s+", " ").toLowerCase();
        if (normalizedPnr.isEmpty() || last.isEmpty()) {
            throw new IllegalArgumentException("PNR and last name are required.");
        }
        ResourceNotFoundException noMatch =
                new ResourceNotFoundException("No booking matches this PNR and last name.");
        Booking booking = bookingRepository.findByPnr(normalizedPnr).map(this::withPassengers).orElseThrow(() -> noMatch);
        boolean match = booking.getPassengers().stream()
                .map(p -> p.getPassengerName().trim().replaceAll("\\s+", " ").toLowerCase())
                .anyMatch(name -> name.equals(last) || name.endsWith(" " + last));
        if (!match) {
            throw noMatch;
        }
        return booking;
    }

    /**
     * Creates a booking atomically – for one seat or for several seats under
     * one PNR.
     *
     * Request shapes:
     *   single: { passengerName, email, phone, flightId, seatNumber }
     *   multi:  { email, phone, flightId, passengers: [ {passengerName, seatNumber}, ... ] }
     *
     * 1. Validates contact details, flight ID, every passenger and seat.
     * 2. Locks the flight row (serialises concurrent bookings on the flight).
     * 3. Rejects flights that have already departed.
     * 4. Rejects the booking if not enough seats are left.
     * 5. Checks every seat exists in the layout and is free – if ANY selected
     *    seat is unavailable the WHOLE booking is rejected.
     * 6. Inserts the booking (unique PNR), one passenger row and one occupancy
     *    row per seat, and decrements available_seats – in one transaction, so
     *    any failure rolls everything back.
     */
    @Transactional
    public Booking createBooking(Booking request) {
        return createBooking(request, null, null);
    }

    /**
     * @param userAccount signed-in owner of the booking (null for staff / API bookings)
     * @param holdFor     null: CONFIRMED immediately (staff booking, paid offline);
     *                    otherwise PENDING_PAYMENT – the seats are held for this long
     *                    and released automatically unless the payment is verified
     */
    @Transactional
    public Booking createBooking(Booking request, String userAccount, Duration holdFor) {
        if (request == null) {
            throw new IllegalArgumentException("Request body is required.");
        }
        List<Passenger> travellers = validateRequest(request);
        int seatsRequested = travellers.size();

        // ── 2. Flight existence (row locked until commit) ─────────────────────
        Flight flight = flightRepository.findByIdForUpdate(request.getFlightId())
                .orElseThrow(() -> new IllegalArgumentException(
                        "Flight not found with ID: " + request.getFlightId()));

        // ── 3. Departure check ────────────────────────────────────────────────
        LocalDateTime now = now();
        if (!now.isBefore(flight.getDepartureTime())) {
            throw new IllegalStateException(
                    "Flight " + flight.getFlightNumber() + " departed at "
                    + flight.getDepartureTime() + ". Bookings are closed.");
        }

        // ── 4. Seat availability ──────────────────────────────────────────────
        if (flight.getAvailableSeats() <= 0) {
            throw new IllegalStateException(
                    "No seats available on flight " + flight.getFlightNumber() + ".");
        }
        if (flight.getAvailableSeats() < seatsRequested) {
            throw new IllegalStateException(
                    "Only " + flight.getAvailableSeats() + " seat(s) available on flight "
                    + flight.getFlightNumber() + "; " + seatsRequested + " requested.");
        }

        // ── 5. Every seat belongs to the layout and is free ───────────────────
        SeatLayout layout = SeatLayout.parse(flight.getSeatLayout());
        for (Passenger p : travellers) {
            if (!layout.isValidSeat(p.getSeatNumber(), flight.getTotalSeats())) {
                throw new IllegalArgumentException(
                        "Seat " + p.getSeatNumber() + " does not exist on flight " + flight.getFlightNumber()
                        + " (layout " + layout.getLayout() + ", rows 1-"
                        + layout.rowCount(flight.getTotalSeats()) + ", "
                        + flight.getTotalSeats() + " seats).");
            }
        }
        List<String> taken = travellers.stream()
                .map(Passenger::getSeatNumber)
                .filter(seat -> occupancyRepository.isSeatBooked(flight.getFlightId(), seat))
                .toList();
        if (!taken.isEmpty()) {
            throw seatsTaken(taken, flight);
        }

        // ── 6. Price (server side: meals, fare-category discount, taxes) ──────
        // Only the category code comes from the client; the percentage, the
        // discount and the total are computed here.
        PricingService.Quote quote = pricing.quote(flight.getPrice(),
                travellers.stream().map(Passenger::getMealPreference).toList(), request.getFareCategory());
        for (Passenger p : travellers) {
            p.setMealPrice(pricing.mealPrice(p.getMealPreference()));
        }

        // ── 7. Persist booking, passengers, occupancy and seat count ──────────
        Passenger lead = travellers.get(0);
        Booking toSave = new Booking();
        toSave.setPassengerName(lead.getPassengerName());
        toSave.setEmail(request.getEmail().trim());
        toSave.setPhone(normalizePhone(request.getPhone()));
        toSave.setFlightId(flight.getFlightId());
        toSave.setSeatNumber(lead.getSeatNumber());
        toSave.setBookingStatus(holdFor == null ? STATUS_CONFIRMED : STATUS_PENDING_PAYMENT);
        toSave.setHoldExpiresAt(holdFor == null ? null : now.plus(holdFor));
        toSave.setUserAccount(userAccount);
        toSave.setBookingTime(now);
        toSave.setCheckinStatus(CHECKIN_NOT_CHECKED_IN);
        // The PNR is issued when the booking is confirmed: now for staff bookings,
        // after the verified payment for website holds (see confirmHeldBooking).
        toSave.setPnr(holdFor == null ? generateUniquePnr() : null);
        toSave.setBaseFare(quote.baseFare());
        toSave.setMealTotal(quote.mealTotal());
        toSave.setTaxTotal(quote.taxTotal());
        toSave.setFeeTotal(quote.feeTotal());
        toSave.setTotalFare(quote.total());
        toSave.setFareCategory(quote.fareCategory());
        toSave.setDiscountPercent(quote.discountPercent());
        toSave.setDiscountAmount(quote.discountAmount());

        Long newBookingId = bookingRepository.save(toSave);

        for (Passenger p : travellers) {
            bookingRepository.savePassenger(newBookingId, flight.getFlightId(), p);
            try {
                occupancyRepository.insert(flight.getFlightId(), p.getSeatNumber(), newBookingId);
            } catch (DuplicateKeyException e) {
                // uq_flight_seat backstop – the whole transaction is rolled back.
                throw seatsTaken(List.of(p.getSeatNumber()), flight);
            }
        }

        if (flightRepository.decrementAvailableSeats(flight.getFlightId(), seatsRequested) != 1) {
            throw new IllegalStateException(
                    "No seats available on flight " + flight.getFlightNumber() + ".");
        }

        return getBookingById(newBookingId);
    }

    // ── Feature 6 – cancellation ─────────────────────────────────────────────

    @Transactional
    public Booking cancelBooking(Long bookingId) {
        return cancel(getBookingById(bookingId));
    }

    @Transactional
    public Booking cancelBookingByPnr(String pnr) {
        return cancel(getBookingByPnr(pnr));
    }

    /**
     * Cancels a CONFIRMED booking before departure, releases ALL its seats and
     * restores that many available seats. The conditional status update
     * guarantees the seats are restored exactly once even under concurrency.
     */
    private Booking cancel(Booking booking) {
        if (STATUS_CANCELLED.equalsIgnoreCase(booking.getBookingStatus())) {
            throw new IllegalStateException(
                    "Booking " + booking.getPnr() + " is already cancelled.");
        }
        if (!STATUS_CONFIRMED.equalsIgnoreCase(booking.getBookingStatus())) {
            throw new IllegalStateException(
                    "Only CONFIRMED bookings can be cancelled. Current status: "
                    + booking.getBookingStatus());
        }

        // Lock the flight first (same order as createBooking) to avoid deadlocks.
        Flight flight = flightRepository.findByIdForUpdate(booking.getFlightId())
                .orElseThrow(() -> new IllegalStateException(
                        "Flight not found for booking " + booking.getPnr()));

        LocalDateTime now = now();
        if (!now.isBefore(flight.getDepartureTime())) {
            throw new IllegalStateException(
                    "Booking " + booking.getPnr() + " cannot be cancelled: flight "
                    + flight.getFlightNumber() + " departed at " + flight.getDepartureTime() + ".");
        }

        if (bookingRepository.markCancelled(booking.getBookingId(), now) != 1) {
            // Another request cancelled it between our read and this update.
            throw new IllegalStateException(
                    "Booking " + booking.getPnr() + " is already cancelled.");
        }
        int released = occupancyRepository.deleteByBookingId(booking.getBookingId());
        if (released < 1 || flightRepository.incrementAvailableSeats(flight.getFlightId(), released) != 1) {
            throw new IllegalStateException(
                    "Seat count for flight " + flight.getFlightNumber()
                    + " is inconsistent; cancellation rolled back.");
        }

        return getBookingById(booking.getBookingId());
    }

    // ── Feature 7 – check-in with time window ────────────────────────────────

    /**
     * Booking-level check-in: checks in every passenger of the booking who is
     * not yet checked in (one passenger for single-seat bookings).
     * Rules: booking must be CONFIRMED, not already checked in, and the current
     * time must be within [departure − 48h, departure − 1h).
     */
    @Transactional
    public Booking checkIn(Long bookingId) {
        Booking booking = getBookingById(bookingId);
        if (CHECKIN_CHECKED_IN.equalsIgnoreCase(booking.getCheckinStatus())) {
            requireConfirmed(booking);
            throw new IllegalStateException(
                    "Passenger has already checked in for booking ID: " + bookingId);
        }
        LocalDateTime now = requireCheckinOpen(booking);

        bookingRepository.markAllPassengersCheckedIn(bookingId, now);
        booking.getPassengers().forEach(p -> bookingRepository.issueBoardingToken(p.getPassengerId(), newBoardingToken()));
        if (bookingRepository.markCheckedIn(bookingId, now) != 1) {
            throw new IllegalStateException(
                    "Passenger has already checked in for booking ID: " + bookingId);
        }
        return getBookingById(bookingId);
    }

    /**
     * Passenger-level check-in for multi-passenger bookings. Same rules as
     * {@link #checkIn(Long)}; once every passenger is checked in the booking
     * itself becomes CHECKED_IN.
     */
    @Transactional
    public Booking checkInPassenger(Long bookingId, Long passengerId) {
        Booking booking = getBookingById(bookingId);
        Passenger passenger = booking.getPassengers().stream()
                .filter(p -> p.getPassengerId().equals(passengerId))
                .findFirst()
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Passenger " + passengerId + " is not part of booking ID: " + bookingId));
        if (CHECKIN_CHECKED_IN.equalsIgnoreCase(passenger.getCheckinStatus())) {
            requireConfirmed(booking);
            throw new IllegalStateException(
                    "Passenger " + passenger.getPassengerName() + " has already checked in.");
        }
        LocalDateTime now = requireCheckinOpen(booking);

        if (bookingRepository.markPassengerCheckedIn(passengerId, now) == 1) {
            bookingRepository.issueBoardingToken(passengerId, newBoardingToken());
        } else {
            throw new IllegalStateException(
                    "Passenger " + passenger.getPassengerName() + " has already checked in.");
        }
        if (bookingRepository.countPassengersNotCheckedIn(bookingId) == 0) {
            bookingRepository.markCheckedIn(bookingId, now);
        }
        return getBookingById(bookingId);
    }

    // ── Online checkout: seat holds ──────────────────────────────────────────

    /**
     * Turns a seat hold into a confirmed booking (called only after a payment
     * was verified). Returns false when the booking is no longer on hold
     * (already confirmed, expired or cancelled) – the caller decides.
     */
    @Transactional
    public boolean confirmHeldBooking(Long bookingId) {
        // the unique constraint uq_booking_pnr is the final guard against a collision
        return bookingRepository.markConfirmedFromPending(bookingId, generateUniquePnr()) == 1;
    }

    /**
     * Releases a seat hold (payment window passed, payment failed for good, or
     * the passenger abandoned checkout): EXPIRED, seats freed, seat count restored.
     * Returns false if the booking was not on hold any more.
     */
    @Transactional
    public boolean releaseHold(Long bookingId) {
        Booking booking = getBookingById(bookingId);
        if (!STATUS_PENDING_PAYMENT.equals(booking.getBookingStatus())) {
            return false;
        }
        Flight flight = flightRepository.findByIdForUpdate(booking.getFlightId())
                .orElseThrow(() -> new IllegalStateException("Flight not found for booking " + booking.getBookingId()));
        if (bookingRepository.markExpiredFromPending(bookingId) != 1) {
            return false;   // confirmed or released by a concurrent request
        }
        int released = occupancyRepository.deleteByBookingId(bookingId);
        if (released > 0 && flightRepository.incrementAvailableSeats(flight.getFlightId(), released) != 1) {
            throw new IllegalStateException("Seat count for flight " + flight.getFlightNumber()
                    + " is inconsistent; hold release rolled back.");
        }
        return true;
    }

    public List<Long> findExpiredHolds() {
        return bookingRepository.findExpiredHolds(now());
    }

    public List<Booking> getBookingsOf(String username) {
        Map<Long, List<Passenger>> passengers = bookingRepository.findAllPassengersGroupedByBooking();
        List<Booking> bookings = bookingRepository.findByUserAccount(username);
        bookings.forEach(b -> b.setPassengers(passengers.getOrDefault(b.getBookingId(), List.of())));
        return bookings;
    }

    private Passenger withMeal(Passenger p, String meal, String prefix) {
        String code = PricingService.normalizeMeal(meal);
        if (pricing.mealPrice(code) == null) {
            throw new IllegalArgumentException(prefix + "Meal option '" + code + "' is not available.");
        }
        p.setMealPreference(code);
        return p;
    }

    private static final String TOKEN_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

    /** Unique, unguessable boarding-pass QR content (120 bits). */
    private String newBoardingToken() {
        StringBuilder sb = new StringBuilder("FBP-");
        for (int i = 0; i < 24; i++) sb.append(TOKEN_ALPHABET.charAt(random.nextInt(TOKEN_ALPHABET.length())));
        return sb.toString();
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    /**
     * Validates the request and returns the travellers with canonical seat
     * numbers. Single-seat requests keep their original validation order and
     * messages; multi-seat messages are prefixed with the passenger number.
     */
    private List<Passenger> validateRequest(Booking request) {
        List<Passenger> requested = request.getPassengers();

        if (requested == null) {   // single-seat request
            String name = validName(request.getPassengerName(), "");
            validateContact(request);
            String seat = validSeat(request.getSeatNumber(), "");
            return List.of(withMeal(new Passenger(name, seat), null, ""));
        }

        if (request.getPassengerName() != null || request.getSeatNumber() != null) {
            throw new IllegalArgumentException(
                    "Send either passengerName and seatNumber (one passenger) or a passengers list, not both.");
        }
        validateContact(request);
        if (requested.isEmpty()) {
            throw new IllegalArgumentException("At least one passenger is required.");
        }
        if (requested.size() > MAX_PASSENGERS_PER_BOOKING) {
            throw new IllegalArgumentException("A booking can contain at most "
                    + MAX_PASSENGERS_PER_BOOKING + " passengers; " + requested.size() + " were sent.");
        }
        List<Passenger> travellers = new ArrayList<>(requested.size());
        Set<String> seats = new LinkedHashSet<>();
        for (int i = 0; i < requested.size(); i++) {
            Passenger p = requested.get(i);
            String prefix = "Passenger " + (i + 1) + ": ";
            if (p == null) {
                throw new IllegalArgumentException(prefix + "details are required.");
            }
            String name = validName(p.getPassengerName(), prefix);
            String seat = validSeat(p.getSeatNumber(), prefix);
            if (!seats.add(seat)) {
                throw new IllegalArgumentException(
                        "Seat " + seat + " is selected more than once. Each passenger needs a different seat.");
            }
            travellers.add(withMeal(new Passenger(name, seat), p.getMealPreference(), prefix));
        }
        return travellers;
    }

    private static String validName(String raw, String prefix) {
        String name = raw == null ? null : raw.trim();
        if (name == null || name.isEmpty()) {
            throw new IllegalArgumentException(prefix + "Passenger name is required.");
        }
        if (!NAME_PATTERN.matcher(name).matches()) {
            throw new IllegalArgumentException(prefix
                    + "Passenger name must be 2-150 characters and contain only letters, spaces, '.', ''' or '-'.");
        }
        return name;
    }

    private static String validSeat(String raw, String prefix) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException(prefix + "Seat number is required.");
        }
        String seat = SeatLayout.normalizeSeatNumber(raw);
        if (seat == null) {
            throw new IllegalArgumentException(prefix
                    + "Invalid seat number '" + raw + "'. Use column letter and row number, e.g. A12.");
        }
        return seat;
    }

    private static void validateContact(Booking request) {
        String email = request.getEmail() == null ? null : request.getEmail().trim();
        if (email == null || email.length() > 255 || !EMAIL_PATTERN.matcher(email).matches()) {
            throw new IllegalArgumentException("A valid email address is required.");
        }
        if (request.getPhone() == null || request.getPhone().isBlank()) {
            throw new IllegalArgumentException("Phone number is required.");
        }
        if (!PHONE_PATTERN.matcher(normalizePhone(request.getPhone())).matches()) {
            throw new IllegalArgumentException(
                    "Phone number must contain 7-15 digits (optionally starting with '+').");
        }
        if (request.getFlightId() == null) {
            throw new IllegalArgumentException("Flight ID is required.");
        }
        if (request.getFlightId() <= 0) {
            throw new IllegalArgumentException("Flight ID must be a positive number.");
        }
    }

    private static String normalizePhone(String phone) {
        return phone.trim().replaceAll("[\\s()-]", "");
    }

    private static IllegalStateException seatsTaken(List<String> seats, Flight flight) {
        return new IllegalStateException(seats.size() == 1
                ? "Seat " + seats.get(0) + " is already booked on flight " + flight.getFlightNumber() + "."
                : "Seats " + String.join(", ", seats) + " are already booked on flight "
                  + flight.getFlightNumber() + ". No seats were booked.");
    }

    private static void requireConfirmed(Booking booking) {
        if (STATUS_CANCELLED.equalsIgnoreCase(booking.getBookingStatus())) {
            throw new IllegalStateException(
                    "Booking " + booking.getPnr() + " is cancelled. Cancelled bookings cannot check in.");
        }
        if (!STATUS_CONFIRMED.equalsIgnoreCase(booking.getBookingStatus())) {
            throw new IllegalStateException(
                    "Check-in is not allowed for bookings with status: "
                    + booking.getBookingStatus());
        }
    }

    /** Status and time-window rules for check-in; returns "now" when allowed. */
    private LocalDateTime requireCheckinOpen(Booking booking) {
        requireConfirmed(booking);
        Flight flight = flightRepository.findById(booking.getFlightId())
                .orElseThrow(() -> new IllegalStateException(
                        "Flight not found for booking ID: " + booking.getBookingId()));

        LocalDateTime now = now();
        LocalDateTime departure = flight.getDepartureTime();
        LocalDateTime opensAt = departure.minus(CHECKIN_OPENS_BEFORE_DEPARTURE);
        LocalDateTime closesAt = departure.minus(CHECKIN_CLOSES_BEFORE_DEPARTURE);

        if (now.isBefore(opensAt)) {
            throw new IllegalStateException(
                    "Check-in for flight " + flight.getFlightNumber() + " has not opened yet. "
                    + "It opens at " + opensAt + " (48 hours before departure at " + departure + ").");
        }
        if (!now.isBefore(departure)) {
            throw new IllegalStateException(
                    "Check-in is unavailable: flight " + flight.getFlightNumber()
                    + " departed at " + departure + ".");
        }
        if (!now.isBefore(closesAt)) {
            throw new IllegalStateException(
                    "Check-in for flight " + flight.getFlightNumber() + " closed at " + closesAt
                    + " (1 hour before departure at " + departure + ").");
        }
        return now;
    }

    private Booking withPassengers(Booking booking) {
        List<Passenger> passengers = bookingRepository.findPassengersByBookingId(booking.getBookingId());
        flightRepository.findById(booking.getFlightId()).ifPresent(flight -> {
            SeatLayout layout = SeatLayout.parse(flight.getSeatLayout());
            passengers.forEach(p -> {
                if (layout.isValidSeat(p.getSeatNumber(), flight.getTotalSeats())) {
                    p.setSeatType(layout.typeOf(p.getSeatNumber()));
                }
            });
        });
        booking.setPassengers(passengers);
        return booking;
    }

    private LocalDateTime now() {
        // Second precision keeps stored timestamps and comparisons stable.
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
    }

    private String generateUniquePnr() {
        for (int attempt = 0; attempt < PNR_MAX_ATTEMPTS; attempt++) {
            StringBuilder sb = new StringBuilder(PNR_LENGTH);
            for (int i = 0; i < PNR_LENGTH; i++) {
                sb.append(PNR_ALPHABET.charAt(random.nextInt(PNR_ALPHABET.length())));
            }
            String pnr = sb.toString();
            if (!bookingRepository.existsByPnr(pnr)) {
                return pnr; // the UNIQUE constraint on bookings.pnr is the final guard
            }
        }
        throw new IllegalStateException("Could not generate a unique booking reference. Please retry.");
    }
}
