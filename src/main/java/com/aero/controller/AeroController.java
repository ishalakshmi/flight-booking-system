package com.aero.controller;

import com.aero.model.BookingSummary;
import com.aero.model.Flight;
import com.aero.repository.FlightRepository;
import com.aero.service.BookingService;
import com.aero.service.FlightSearchService;
import FlightBooking.service.FareCategoryService;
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
    private final FlightSearchService flightSearch;
    private final FareCategoryService fareCategories;
    private final com.aero.service.PublicUrlService publicUrls;

    @Value("${aero.google-maps.api-key:}")
    private String googleMapsApiKey;

    public AeroController(FlightRepository flightRepo, BookingService bookingService,
                          QrCodeService qrService, JdbcTemplate jdbc,
                          FlightSearchService flightSearch, FareCategoryService fareCategories,
                          com.aero.service.PublicUrlService publicUrls) {
        this.flightRepo = flightRepo;
        this.bookingService = bookingService;
        this.qrService = qrService;
        this.jdbc = jdbc;
        this.flightSearch = flightSearch;
        this.fareCategories = fareCategories;
        this.publicUrls = publicUrls;
    }

    @GetMapping("/")
    public String home(Model model) {
        // Upcoming flights of both catalogues, straight from the database (departed ones excluded).
        List<FlightSearchService.Result> upcoming = flightSearch.search(null, null, null, 1, null, LocalDateTime.now());
        model.addAttribute("flights", upcoming.size() > 6 ? upcoming.subList(0, 6) : upcoming);
        model.addAttribute("meals", flightRepo.findAllMeals());
        model.addAttribute("airports", flightSearch.airports());
        model.addAttribute("fareCategories", fareCategories.active());
        return "index";
    }

    @GetMapping("/login")
    public String login() {
        return "login";
    }

    /**
     * Unified search: AERO and FlightBooking flights by airport code. FROM/TO
     * accept an airport code (the home-page lists send one), a city name or
     * "CODE – City". Validated here as well as in the browser.
     */
    @GetMapping("/flights/search")
    public String searchFlights(
            @RequestParam(required = false) String origin,
            @RequestParam(required = false) String destination,
            @RequestParam(required = false) String departureDate,
            @RequestParam(required = false) String returnDate,
            @RequestParam(defaultValue = "ONE_WAY") String tripType,
            @RequestParam(defaultValue = "1") String travellers,
            @RequestParam(defaultValue = "ECONOMY") String cabinClass,
            @RequestParam(required = false) String fareCategory,
            Model model) {

        List<String> errors = new java.util.ArrayList<>();
        boolean roundTrip = "ROUND_TRIP".equalsIgnoreCase(tripType);

        String originCode = blank(origin) ? null : flightSearch.resolveAirport(origin);
        String destinationCode = blank(destination) ? null : flightSearch.resolveAirport(destination);
        if (!blank(origin) && originCode == null) errors.add("Unknown departure airport: " + origin.trim() + ".");
        if (!blank(destination) && destinationCode == null) errors.add("Unknown arrival airport: " + destination.trim() + ".");
        if (originCode != null && originCode.equals(destinationCode)) {
            errors.add("Departure and arrival airports must be different.");
        }

        int pax = 1;
        try {
            pax = Integer.parseInt(travellers.trim());
        } catch (NumberFormatException e) {
            errors.add("Travellers must be a number between 1 and 9.");
        }
        if (pax < 1 || pax > 9) {
            errors.add("Travellers must be between 1 and 9.");
            pax = Math.max(1, Math.min(9, pax));
        }

        LocalDate today = LocalDate.now();
        LocalDate depart = parseDate(departureDate, "departure", errors);
        LocalDate ret = roundTrip ? parseDate(returnDate, "return", errors) : null;
        if (depart != null && depart.isBefore(today)) errors.add("The departure date cannot be in the past.");
        if (roundTrip && ret == null && !errors.stream().anyMatch(e -> e.contains("return"))) {
            errors.add("Choose a return date for a round trip.");
        }
        if (roundTrip && ret != null && depart != null && ret.isBefore(depart)) {
            errors.add("The return date cannot be before the departure date.");
        }

        String fare = null;
        if (!blank(fareCategory)) {
            try {
                fare = fareCategories.resolve(fareCategory).code();
            } catch (IllegalArgumentException e) {
                errors.add(e.getMessage());
            }
        }

        List<FlightSearchService.Result> outbound = List.of();
        List<FlightSearchService.Result> inbound = List.of();
        if (errors.isEmpty()) {
            LocalDateTime now = LocalDateTime.now();
            outbound = flightSearch.search(originCode, destinationCode, depart, pax, fare, now);
            if (roundTrip) {
                inbound = flightSearch.search(destinationCode, originCode, ret, pax, fare, now);
            }
        }

        model.addAttribute("flights", outbound);
        model.addAttribute("returnFlights", inbound);
        model.addAttribute("searchErrors", errors);
        model.addAttribute("origin", originCode != null ? originCode : origin);
        model.addAttribute("destination", destinationCode != null ? destinationCode : destination);
        model.addAttribute("departureDate", departureDate);
        model.addAttribute("returnDate", roundTrip ? returnDate : null);
        model.addAttribute("tripType", roundTrip ? "ROUND_TRIP" : "ONE_WAY");
        model.addAttribute("travellers", pax);
        model.addAttribute("cabinClass", cabinClass);
        model.addAttribute("fareCategory", fare == null ? FareCategoryService.REGULAR : fare);
        model.addAttribute("fareCategories", fareCategories.active());
        model.addAttribute("airports", flightSearch.airports());
        model.addAttribute("searchPerformed", true);
        return "flights";
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static LocalDate parseDate(String value, String which, List<String> errors) {
        if (blank(value)) return null;
        try {
            return LocalDate.parse(value.trim());
        } catch (DateTimeParseException e) {
            errors.add("Please select a valid " + which + " date.");
            return null;
        }
    }

    @GetMapping("/flights/{id}/book")
    public String bookForm(@PathVariable Long id, @RequestParam(required = false) String fare, Model model) {
        Flight flight = flightRepo.findById(id).orElseThrow();
        model.addAttribute("flight", flight);
        model.addAttribute("fareCategories", fareCategories.active());
        model.addAttribute("selectedFare", fare == null ? FareCategoryService.REGULAR : fare.trim().toUpperCase(java.util.Locale.ROOT));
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
                                @RequestParam(required = false) String fareCategory,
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
                    contactEmail, passengers, travelClass, fareCategory);
            ra.addFlashAttribute("success",
                    "Group booking confirmed for " + n + " passenger(s). Your PNR is " + pnr);
            return "redirect:/my-trips";

        } catch (RuntimeException e) {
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
        } catch (RuntimeException e) {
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
        } catch (RuntimeException e) {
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
        // checked in: the QR opens the ticket verification page; before check-in it is only a placeholder
        String qrContent = booking.qrToken() != null ? publicUrls.ticketVerificationUrl(booking.qrToken())
                : "PENDING-" + booking.pnr();
        model.addAttribute("booking", booking);
        model.addAttribute("qrBase64", qrService.generateQrBase64(qrContent, 240));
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
