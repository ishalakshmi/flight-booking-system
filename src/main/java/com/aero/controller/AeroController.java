package com.aero.controller;

import com.aero.model.BookingSummary;
import com.aero.model.Flight;
import com.aero.repository.FlightRepository;
import com.aero.service.BookingService;
import com.aero.service.QrCodeService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;

@Controller
public class AeroController {

    private final FlightRepository flightRepo;
    private final BookingService bookingService;
    private final QrCodeService qrService;
    private final JdbcTemplate jdbc;

    @Value("${aero.google-maps.api-key:}")
    private String googleMapsApiKey;

    public AeroController(FlightRepository flightRepo, BookingService bookingService,
                          QrCodeService qrService, JdbcTemplate jdbc) {
        this.flightRepo = flightRepo;
        this.bookingService = bookingService;
        this.qrService = qrService;
        this.jdbc = jdbc;
    }

    @GetMapping("/")
    public String home(Model model) {
        model.addAttribute("flights", flightRepo.findAll());
        model.addAttribute("meals", flightRepo.findAllMeals());
        return "index";
    }

    @GetMapping("/login")
    public String login() {
        return "login";
    }

    @GetMapping("/flights/search")
    public String searchFlights(
            @RequestParam(required = false) String origin,
            @RequestParam(required = false) String destination,
            @RequestParam(required = false) String departureDate,
            @RequestParam(required = false) String returnDate,
            @RequestParam(defaultValue = "ONE_WAY") String tripType,
            @RequestParam(defaultValue = "1") int travellers,
            @RequestParam(defaultValue = "ECONOMY") String cabinClass,
            Model model) {

        LocalDate parsedDepartureDate = null;
        if (departureDate != null && !departureDate.isBlank()) {
            try {
                parsedDepartureDate = LocalDate.parse(departureDate);
            } catch (DateTimeParseException e) {
                model.addAttribute("searchError", "Please select a valid departure date.");
            }
        }

        List<Flight> flights = flightRepo.search(origin, destination, parsedDepartureDate);
        model.addAttribute("flights", flights);
        model.addAttribute("origin", origin);
        model.addAttribute("destination", destination);
        model.addAttribute("departureDate", departureDate);
        model.addAttribute("returnDate", returnDate);
        model.addAttribute("tripType", tripType);
        model.addAttribute("travellers", travellers);
        model.addAttribute("cabinClass", cabinClass);
        model.addAttribute("searchPerformed", true);
        return "flights";
    }

    @GetMapping("/flights/{id}/book")
    public String bookForm(@PathVariable Long id, Model model) {
        Flight flight = flightRepo.findById(id).orElseThrow();
        model.addAttribute("flight", flight);
        model.addAttribute("occupiedSeats", flightRepo.findOccupiedSeats(id));
        model.addAttribute("meals", flightRepo.findAllMeals());
        return "book";
    }

    /**
     * One or several passengers under one PNR. Every per-passenger field is
     * sent once per passenger, in the same order (passengerName[i] sits in
     * seatNumber[i], ...). The original single-passenger form still binds as
     * lists of one element.
     */
    @PostMapping("/flights/{id}/book")
    public String submitBooking(@PathVariable Long id,
                                @RequestParam String contactEmail,
                                @RequestParam(defaultValue = "ECONOMY") String travelClass,
                                jakarta.servlet.http.HttpServletRequest request,
                                Authentication auth,
                                RedirectAttributes ra) {
        // Field names of the current booking form (passengerNames, ages, seatNumbers, ...)
        // and of the original single-passenger form (passengerName, age, seatNumber, ...).
        // Raw parameter arrays are used because binding to List<String> would split a
        // single value such as "Kumar, Ganesh" at the comma.
        List<String> passengerNames = values(request, "passengerNames", "passengerName");
        List<String> ages = values(request, "ages", "age");
        List<String> seatNumbers = values(request, "seatNumbers", "seatNumber");
        List<String> mealIds = values(request, "mealIdValues", "mealId");
        List<String> allergyInfos = values(request, "allergyInfos", "allergyInfo");
        List<String> specialInstructions = values(request, "specialInstructions", "specialInstructions");
        List<String> extraBaggageKgs = values(request, "extraBaggageKgs", "extraBaggageKg");
        try {
            int n = passengerNames.size();
            if (n == 0 || seatNumbers.size() != n || ages.size() != n) {
                throw new IllegalArgumentException("Passenger details and seat selections do not match.");
            }
            List<BookingService.PassengerRequest> passengers = new java.util.ArrayList<>();
            for (int i = 0; i < n; i++) {
                String meal = at(mealIds, i);
                Long mealId;
                try {
                    mealId = meal == null || meal.isBlank() ? null : Long.valueOf(meal.trim());
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("Invalid meal selection for passenger " + (i + 1) + ".");
                }
                passengers.add(new BookingService.PassengerRequest(
                        passengerNames.get(i), parseInt(ages.get(i), "Enter a valid age for passenger " + (i + 1) + "."),
                        seatNumbers.get(i), mealId, at(allergyInfos, i), at(specialInstructions, i),
                        parseInt(at(extraBaggageKgs, i), "Extra baggage must be a whole number for passenger " + (i + 1) + ".")));
            }
            String pnr = bookingService.createGroupBooking(id, auth == null ? null : auth.getName(),
                    contactEmail, passengers, travelClass);
            ra.addFlashAttribute("success",
                    "Group booking confirmed for " + n + " passenger(s). Your PNR is " + pnr);
            return "redirect:/my-trips";

        } catch (Exception e) {
            ra.addFlashAttribute("error",
                    e.getMessage() == null ? "Booking failed. Please try again." : e.getMessage());
            return "redirect:/flights/" + id + "/book";
        }
    }

    /** Values of the first parameter name that is present. */
    private static List<String> values(jakarta.servlet.http.HttpServletRequest request, String name, String legacyName) {
        String[] v = request.getParameterValues(name);
        if (v == null) v = request.getParameterValues(legacyName);
        return v == null ? List.of() : List.of(v);
    }

    private static String at(List<String> values, int i) {
        return values == null || i >= values.size() ? null : values.get(i);
    }

    private static int parseInt(String value, String errorMessage) {
        if (value == null || value.isBlank()) return 0;
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(errorMessage);
        }
    }

    @GetMapping("/my-trips")
    public String myTrips(Authentication auth, Model model) {
        model.addAttribute("bookings", bookingService.findBookingsByUser(auth.getName()));
        model.addAttribute("advisories", flightRepo.findAllSafetyAdvisories());
        return "my-trips";
    }

    // Booking actions are limited to the signed-in owner of the booking or an
    // ADMIN. Someone else's PNR is answered exactly like an unknown PNR.
    private static final String NOT_FOUND = "Booking not found.";

    @PostMapping("/bookings/{pnr}/checkin")
    public String checkIn(@PathVariable String pnr, Authentication auth, RedirectAttributes ra) {
        try {
            if (!bookingService.canAccess(pnr, auth)) throw new IllegalArgumentException(NOT_FOUND);
            bookingService.checkIn(pnr, LocalDateTime.now());
            ra.addFlashAttribute("success",
                    "Check-in complete! Boarding pass and baggage tag updated.");
        } catch (Exception e) {
            ra.addFlashAttribute("error", e.getMessage());
        }
        return "redirect:/my-trips";
    }

    @PostMapping("/bookings/{pnr}/cancel")
    public String cancel(@PathVariable String pnr,
                         @RequestParam(defaultValue = "Passenger request") String reason,
                         Authentication auth,
                         RedirectAttributes ra) {
        try {
            if (!bookingService.canAccess(pnr, auth)) throw new IllegalArgumentException(NOT_FOUND);
            bookingService.cancelBooking(pnr, reason);
            ra.addFlashAttribute("success", "Booking " + pnr + " cancelled and seat released.");
        } catch (Exception e) {
            ra.addFlashAttribute("error", e.getMessage());
        }
        return "redirect:/my-trips";
    }

    @GetMapping("/boarding-pass/{pnr}")
    public String boardingPass(@PathVariable String pnr, Authentication auth, Model model) {
        if (!bookingService.canAccess(pnr, auth)) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.NOT_FOUND, NOT_FOUND);
        }
        BookingSummary booking = bookingService.findByPnr(pnr).orElseThrow(() ->
                new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.NOT_FOUND, NOT_FOUND));
        String qrContent = booking.qrToken() != null ? booking.qrToken() : "PENDING-" + booking.pnr();
        model.addAttribute("booking", booking);
        model.addAttribute("qrBase64", qrService.generateQrBase64(qrContent, 200));
        return "boarding-pass";
    }

    @GetMapping("/track/{flightNumber}")
    public String trackFlight(@PathVariable String flightNumber, Model model) {
        var record = flightRepo.findTrackingByFlightNumber(flightNumber).orElse(null);
        model.addAttribute("tracking", record);
        model.addAttribute("flights", flightRepo.findAll());
        model.addAttribute("mapsConfigured",
                googleMapsApiKey != null && !googleMapsApiKey.isBlank());
        model.addAttribute("googleMapsApiKey", googleMapsApiKey);
        return "track";
    }

    @GetMapping("/admin")
    public String adminDashboard(Model model) {
        model.addAttribute("totalFlights", jdbc.queryForObject("SELECT COUNT(*) FROM aero_flights", Integer.class));
        model.addAttribute("totalBookings", jdbc.queryForObject("SELECT COUNT(*) FROM aero_bookings", Integer.class));
        model.addAttribute("occupiedSeats", jdbc.queryForObject("SELECT COUNT(*) FROM aero_occupancy", Integer.class));
        model.addAttribute("flights", flightRepo.findAll());
        model.addAttribute("baggageRecords", bookingService.findAllBaggageRecords());
        return "admin";
    }

    @PostMapping("/admin/baggage/{id}/status")
    public String updateBaggageStatus(@PathVariable Long id,
                                      @RequestParam String status,
                                      RedirectAttributes ra) {
        bookingService.updateBaggageStatus(id, status);
        ra.addFlashAttribute("success", "Baggage status updated to " + status + ".");
        return "redirect:/admin";
    }
}
