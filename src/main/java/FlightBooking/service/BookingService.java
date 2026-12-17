package FlightBooking.service;

import FlightBooking.model.Booking;
import FlightBooking.model.Flight;
import FlightBooking.repository.BookingRepository;
import FlightBooking.repository.FlightRepository;
import FlightBooking.repository.OccupancyRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Service
public class BookingService {

    private final BookingRepository bookingRepository;
    private final FlightRepository flightRepository;
    private final OccupancyRepository occupancyRepository;

    public BookingService(BookingRepository bookingRepository,
                          FlightRepository flightRepository,
                          OccupancyRepository occupancyRepository) {
        this.bookingRepository = bookingRepository;
        this.flightRepository = flightRepository;
        this.occupancyRepository = occupancyRepository;
    }

    public List<Booking> getAllBookings() {
        return bookingRepository.findAll();
    }

    public Booking getBookingById(Long bookingId) {
        return bookingRepository.findById(bookingId)
                .orElseThrow(() -> new IllegalArgumentException(
                        "Booking not found with ID: " + bookingId));
    }

    /**
     * Creates a booking atomically:
     * 1. Validates input fields.
     * 2. Confirms the flight exists and has seats available.
     * 3. Checks the requested seat is not already taken.
     * 4. Inserts the booking row.
     * 5. Inserts the occupancy row.
     * 6. Decrements available_seats on the flight.
     */
    @Transactional
    public Booking createBooking(Booking request) {
        // ── 1. Input validation ───────────────────────────────────────────────
        if (request.getPassengerName() == null || request.getPassengerName().isBlank()) {
            throw new IllegalArgumentException("Passenger name is required.");
        }
        if (request.getEmail() == null || !request.getEmail().contains("@")) {
            throw new IllegalArgumentException("A valid email address is required.");
        }
        if (request.getPhone() == null || request.getPhone().isBlank()) {
            throw new IllegalArgumentException("Phone number is required.");
        }
        if (request.getFlightId() == null) {
            throw new IllegalArgumentException("Flight ID is required.");
        }
        if (request.getSeatNumber() == null || request.getSeatNumber().isBlank()) {
            throw new IllegalArgumentException("Seat number is required.");
        }

        // ── 2. Flight existence and seat availability ─────────────────────────
        Flight flight = flightRepository.findById(request.getFlightId())
                .orElseThrow(() -> new IllegalArgumentException(
                        "Flight not found with ID: " + request.getFlightId()));

        if (flight.getAvailableSeats() <= 0) {
            throw new IllegalStateException(
                    "No seats available on flight " + flight.getFlightNumber() + ".");
        }

        // ── 3. Duplicate seat check ───────────────────────────────────────────
        if (occupancyRepository.isSeatBooked(request.getFlightId(), request.getSeatNumber())) {
            throw new IllegalStateException(
                    "Seat " + request.getSeatNumber()
                    + " is already booked on flight " + flight.getFlightNumber() + ".");
        }

        // ── 4. Persist booking ────────────────────────────────────────────────
        request.setBookingStatus("CONFIRMED");
        request.setBookingTime(LocalDateTime.now());
        request.setCheckinStatus("NOT_CHECKED_IN");

        Long newBookingId = bookingRepository.save(request);

        // ── 5. Record seat occupancy ──────────────────────────────────────────
        occupancyRepository.insert(request.getFlightId(), request.getSeatNumber(), newBookingId);

        // ── 6. Decrement available seats ──────────────────────────────────────
        flightRepository.updateAvailableSeats(request.getFlightId(), -1);

        return bookingRepository.findById(newBookingId)
                .orElseThrow(() -> new IllegalStateException(
                        "Failed to retrieve newly created booking."));
    }

    /**
     * Performs check-in for a booking.
     */
    @Transactional
    public Booking checkIn(Long bookingId) {
        Booking booking = bookingRepository.findById(bookingId)
                .orElseThrow(() -> new IllegalArgumentException(
                        "Booking not found with ID: " + bookingId));

        if (!"CONFIRMED".equalsIgnoreCase(booking.getBookingStatus())) {
            throw new IllegalStateException(
                    "Check-in is not allowed for bookings with status: "
                    + booking.getBookingStatus());
        }
        if ("CHECKED_IN".equalsIgnoreCase(booking.getCheckinStatus())) {
            throw new IllegalStateException(
                    "Passenger has already checked in for booking ID: " + bookingId);
        }

        bookingRepository.updateCheckinStatus(bookingId, "CHECKED_IN");

        return bookingRepository.findById(bookingId)
                .orElseThrow(() -> new IllegalStateException(
                        "Failed to retrieve booking after check-in."));
    }
}
