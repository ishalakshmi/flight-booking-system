package com.aero.controller;

import FlightBooking.security.RateLimiter;
import FlightBooking.service.BoardingService;
import com.aero.service.BoardingVerificationService;
import com.aero.service.TicketVerificationService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;

import java.time.Duration;
import java.time.LocalDateTime;

/**
 * Ticket verification page opened by scanning a boarding-pass QR code with any
 * phone camera: GET /bp/{token} (public, read-only) shows VALID / INVALID and
 * the details printed on the pass. Signed-in administrators additionally get
 * "Confirm boarding" (POST /bp/{token}/board, ADMIN + CSRF), which runs the
 * same gate verification as the scanner and marks the passenger as boarded.
 */
@Controller
public class TicketVerificationController {

    private static final int LOOKUPS_PER_MINUTE = 30;

    private final TicketVerificationService tickets;
    private final BoardingService flightBookingBoarding;
    private final BoardingVerificationService aeroBoarding;
    private final RateLimiter rateLimiter;

    public TicketVerificationController(TicketVerificationService tickets, BoardingService flightBookingBoarding,
                                        BoardingVerificationService aeroBoarding, RateLimiter rateLimiter) {
        this.tickets = tickets;
        this.flightBookingBoarding = flightBookingBoarding;
        this.aeroBoarding = aeroBoarding;
        this.rateLimiter = rateLimiter;
    }

    @GetMapping("/bp/{token}")
    public String show(@PathVariable String token, Authentication auth, HttpServletRequest request,
                       HttpServletResponse response, Model model) {
        noStore(response);
        // tokens are long random values; the limit keeps anyone from trying them in bulk
        if (!rateLimiter.tryAcquire("ticket-verify", request.getRemoteAddr(), LOOKUPS_PER_MINUTE, Duration.ofMinutes(1))) {
            response.setStatus(429);
            model.addAttribute("ticket", new TicketVerificationService.Ticket(TicketVerificationService.Status.UNKNOWN,
                    "Too many verification requests. Please wait a minute and scan again.", null, java.util.Map.of()));
            model.addAttribute("staff", false);
            return "ticket-verify";
        }
        TicketVerificationService.Ticket ticket = tickets.inspect(token, LocalDateTime.now());
        if (ticket.status() == TicketVerificationService.Status.UNKNOWN) {
            response.setStatus(404);
        }
        model.addAttribute("ticket", ticket);
        model.addAttribute("token", ticket.status() == TicketVerificationService.Status.UNKNOWN ? null : token);
        model.addAttribute("staff", isAdmin(auth));
        return "ticket-verify";
    }

    @PostMapping("/bp/{token}/board")
    public String board(@PathVariable String token, Authentication auth, HttpServletResponse response, Model model) {
        noStore(response);
        String outcome;
        String message;
        if (token.startsWith("FBP-")) {
            BoardingService.Result r = flightBookingBoarding.verify(token, auth.getName(), LocalDateTime.now());
            outcome = r.outcome().name();
            message = r.message();
        } else if (token.startsWith("AERO-BP-")) {
            BoardingVerificationService.Result r = aeroBoarding.verify(token, auth.getName(), LocalDateTime.now());
            outcome = r.outcome().name();
            message = r.message();
        } else {
            outcome = "INVALID";
            message = "This QR code does not belong to a boarding pass of this airline.";
        }
        TicketVerificationService.Ticket ticket = tickets.inspect(token, LocalDateTime.now());
        model.addAttribute("ticket", ticket);
        model.addAttribute("token", ticket.status() == TicketVerificationService.Status.UNKNOWN ? null : token);
        model.addAttribute("staff", true);
        model.addAttribute("boardingOutcome", outcome);
        model.addAttribute("boardingMessage", message);
        return "ticket-verify";
    }

    private static boolean isAdmin(Authentication auth) {
        return auth != null && auth.isAuthenticated()
                && auth.getAuthorities().stream().anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
    }

    private static void noStore(HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("X-Robots-Tag", "noindex, nofollow");
        response.setHeader("Referrer-Policy", "no-referrer");
    }
}
