package FlightBooking.service;

import FlightBooking.exception.ResourceNotFoundException;
import FlightBooking.model.Booking;
import FlightBooking.model.Flight;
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
import java.util.List;
import java.util.regex.Pattern;

@Service
public class BookingService {

    // ── business constants ───────────────────────────────────────────────────
    public static final Duration CHECKIN_OPENS_BEFORE_DEPARTURE = Duration.ofHours(48);
    public static final Duration CHECKIN_CLOSES_BEFORE_DEPARTURE = Duration.ofHours(1);

    public static final String STATUS_CONFIRMED = "CONFIRMED";
    public static final String STATUS_CANCELLED = "CANCELLED";
    public static final String CHECKIN_NOT_CHECKED_IN = "NOT_CHECKED_IN";
    public static final String CHECKIN_CHECKED_IN = "CHECKED_IN";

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
    private final SecureRandom random = new SecureRandom();

    public BookingService(BookingRepository bookingRepository,
                          FlightRepository flightRepository,
                          OccupancyRepository occupancyRepository,
                          Clock clock) {
        this.bookingRepository = bookingRepository;
        this.flightRepository = flightRepository;
        this.occupancyRepository = occupancyRepository;
        this.clock = clock;
    }

    public List<Booking> getAllBookings() {
        return bookingRepository.findAll();
    }

    public Booking getBookingById(Long bookingId) {
        return bookingRepository.findById(bookingId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Booking not found with ID: " + bookingId));
    }

    /** Feature 5 – look up a booking by its PNR (case-insensitive). */
    public Booking getBookingByPnr(String pnr) {
        String normalized = pnr == null ? "" : pnr.trim().toUpperCase();
        return bookingRepository.findByPnr(normalized)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "No booking found for PNR: " + normalized));
    }

    /**
     * Creates a booking atomically:
     * 1. Validates passenger details, flight ID and seat number format.
     * 2. Locks the flight row (serialises concurrent bookings on the flight).
     * 3. Rejects flights that have already departed.
     * 4. Rejects the booking if no seats are left.
     * 5. Checks the seat exists in the flight's layout and is not taken.
     * 6. Inserts the booking with a unique PNR, the occupancy row, and
     *    decrements available_seats – all in one transaction.
     */
    @Transactional
    public Booking createBooking(Booking request) {
        if (request == null) {
            throw new IllegalArgumentException("Request body is required.");
        }
        // ── 1. Input validation ───────────────────────────────────────────────
        String name = request.getPassengerName() == null ? null : request.getPassengerName().trim();
        if (name == null || name.isEmpty()) {
            throw new IllegalArgumentException("Passenger name is required.");
        }
        if (!NAME_PATTERN.matcher(name).matches()) {
            throw new IllegalArgumentException(
                    "Passenger name must be 2-150 characters and contain only letters, spaces, '.', ''' or '-'.");
        }
        String email = request.getEmail() == null ? null : request.getEmail().trim();
        if (email == null || email.length() > 255 || !EMAIL_PATTERN.matcher(email).matches()) {
            throw new IllegalArgumentException("A valid email address is required.");
        }
        if (request.getPhone() == null || request.getPhone().isBlank()) {
            throw new IllegalArgumentException("Phone number is required.");
        }
        String phone = request.getPhone().trim().replaceAll("[\\s()-]", "");
        if (!PHONE_PATTERN.matcher(phone).matches()) {
            throw new IllegalArgumentException(
                    "Phone number must contain 7-15 digits (optionally starting with '+').");
        }
        if (request.getFlightId() == null) {
            throw new IllegalArgumentException("Flight ID is required.");
        }
        if (request.getFlightId() <= 0) {
            throw new IllegalArgumentException("Flight ID must be a positive number.");
        }
        if (request.getSeatNumber() == null || request.getSeatNumber().isBlank()) {
            throw new IllegalArgumentException("Seat number is required.");
        }
        String seat = SeatLayout.normalizeSeatNumber(request.getSeatNumber());
        if (seat == null) {
            throw new IllegalArgumentException(
                    "Invalid seat number '" + request.getSeatNumber()
                    + "'. Use column letter and row number, e.g. A12.");
        }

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

        // ── 5. Seat belongs to the layout and is free ─────────────────────────
        SeatLayout layout = SeatLayout.parse(flight.getSeatLayout());
        if (!layout.isValidSeat(seat, flight.getTotalSeats())) {
            throw new IllegalArgumentException(
                    "Seat " + seat + " does not exist on flight " + flight.getFlightNumber()
                    + " (layout " + layout.getLayout() + ", rows 1-"
                    + layout.rowCount(flight.getTotalSeats()) + ", "
                    + flight.getTotalSeats() + " seats).");
        }
        if (occupancyRepository.isSeatBooked(flight.getFlightId(), seat)) {
            throw new IllegalStateException(
                    "Seat " + seat + " is already booked on flight " + flight.getFlightNumber() + ".");
        }

        // ── 6. Persist booking, occupancy and seat count ──────────────────────
        Booking toSave = new Booking();
        toSave.setPassengerName(name);
        toSave.setEmail(email);
        toSave.setPhone(phone);
        toSave.setFlightId(flight.getFlightId());
        toSave.setSeatNumber(seat);
        toSave.setBookingStatus(STATUS_CONFIRMED);
        toSave.setBookingTime(now);
        toSave.setCheckinStatus(CHECKIN_NOT_CHECKED_IN);
        toSave.setPnr(generateUniquePnr());

        Long newBookingId = bookingRepository.save(toSave);

        try {
            occupancyRepository.insert(flight.getFlightId(), seat, newBookingId);
        } catch (DuplicateKeyException e) {
            // uq_flight_seat backstop – the transaction is rolled back.
            throw new IllegalStateException(
                    "Seat " + seat + " is already booked on flight " + flight.getFlightNumber() + ".");
        }

        if (flightRepository.decrementAvailableSeatIfAny(flight.getFlightId()) != 1) {
            throw new IllegalStateException(
                    "No seats available on flight " + flight.getFlightNumber() + ".");
        }

        return bookingRepository.findById(newBookingId)
                .orElseThrow(() -> new IllegalStateException(
                        "Failed to retrieve newly created booking."));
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
     * Cancels a CONFIRMED booking before departure, releases its seat and
     * restores one available seat. The conditional status update guarantees
     * the seat is restored exactly once even under concurrent requests.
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
        occupancyRepository.deleteByBookingId(booking.getBookingId());
        if (flightRepository.incrementAvailableSeatIfBelowTotal(flight.getFlightId()) != 1) {
            throw new IllegalStateException(
                    "Seat count for flight " + flight.getFlightNumber()
                    + " is inconsistent; cancellation rolled back.");
        }

        return getBookingById(booking.getBookingId());
    }

    // ── Feature 7 – check-in with time window ────────────────────────────────

    /**
     * Performs check-in for a booking.
     * Rules: booking must be CONFIRMED, not already checked in, and the current
     * time must be within [departure − 48h, departure − 1h).
     */
    @Transactional
    public Booking checkIn(Long bookingId) {
        Booking booking = getBookingById(bookingId);

        if (STATUS_CANCELLED.equalsIgnoreCase(booking.getBookingStatus())) {
            throw new IllegalStateException(
                    "Booking " + booking.getPnr() + " is cancelled. Cancelled bookings cannot check in.");
        }
        if (!STATUS_CONFIRMED.equalsIgnoreCase(booking.getBookingStatus())) {
            throw new IllegalStateException(
                    "Check-in is not allowed for bookings with status: "
                    + booking.getBookingStatus());
        }
        if (CHECKIN_CHECKED_IN.equalsIgnoreCase(booking.getCheckinStatus())) {
            throw new IllegalStateException(
                    "Passenger has already checked in for booking ID: " + bookingId);
        }

        Flight flight = flightRepository.findById(booking.getFlightId())
                .orElseThrow(() -> new IllegalStateException(
                        "Flight not found for booking ID: " + bookingId));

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

        if (bookingRepository.markCheckedIn(bookingId, now) != 1) {
            throw new IllegalStateException(
                    "Passenger has already checked in for booking ID: " + bookingId);
        }

        return getBookingById(bookingId);
    }

    // ── helpers ──────────────────────────────────────────────────────────────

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
