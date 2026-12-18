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

    @PostMapping("/flights/{id}/book")
    public String submitBooking(
            @PathVariable Long id,
            @RequestParam String contactEmail,
            @RequestParam(required = false) List<String> passengerNames,
            @RequestParam(required = false) List<Integer> ages,
            @RequestParam(required = false) List<String> seatNumbers,
            @RequestParam(required = false) List<String> mealIdValues,
            @RequestParam(required = false) List<Integer> extraBaggageKgs,
            @RequestParam(required = false) List<String> allergyInfos,
            @RequestParam(required = false) List<String> specialInstructions,
            @RequestParam(defaultValue = "ECONOMY") String travelClass,
            Authentication auth,
            RedirectAttributes ra) {

        try {
            String pnr = bookingService.createGroupBooking(
                    id,
                    auth == null ? null : auth.getName(),
                    contactEmail,
                    passengerNames,
                    ages,
                    seatNumbers,
                    mealIdValues,
                    extraBaggageKgs,
                    allergyInfos,
                    specialInstructions,
                    travelClass
            );

            ra.addFlashAttribute("success",
                    "Group booking confirmed for " + passengerNames.size()
                            + " passenger(s). Your PNR is " + pnr);
            return "redirect:/my-trips";

        } catch (Exception e) {
            ra.addFlashAttribute("error",
                    e.getMessage() == null ? "Booking failed. Please try again." : e.getMessage());
            return "redirect:/flights/" + id + "/book";
        }
    }

    @GetMapping("/my-trips")
    public String myTrips(Authentication auth, Model model) {
        model.addAttribute("bookings", bookingService.findBookingsByUser(auth.getName()));
        model.addAttribute("advisories", flightRepo.findAllSafetyAdvisories());
        return "my-trips";
    }

    @PostMapping("/bookings/{pnr}/checkin")
    public String checkIn(@PathVariable String pnr, RedirectAttributes ra) {
        try {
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
                        RedirectAttributes ra) {
        try {
            bookingService.cancelBooking(pnr, reason);
            ra.addFlashAttribute("success", "Booking " + pnr + " cancelled and seat released.");
        } catch (Exception e) {
            ra.addFlashAttribute("error", e.getMessage());
        }
        return "redirect:/my-trips";
    }

    @GetMapping("/boarding-pass/{pnr}")
    public String boardingPass(@PathVariable String pnr, Model model) {
        BookingSummary booking = bookingService.findByPnr(pnr).orElseThrow();
        String qrContent = booking.qrToken() != null
                ? booking.qrToken() : "PENDING-" + booking.pnr();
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
        model.addAttribute("totalFlights",
                jdbc.queryForObject("SELECT COUNT(*) FROM flights", Integer.class));
        model.addAttribute("totalBookings",
                jdbc.queryForObject("SELECT COUNT(*) FROM bookings", Integer.class));
        model.addAttribute("occupiedSeats",
                jdbc.queryForObject("SELECT COUNT(*) FROM occupancy", Integer.class));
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
