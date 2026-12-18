package com.aero.controller;

import com.aero.service.AccountService;
import FlightBooking.security.RateLimiter;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.time.Duration;
import java.util.Map;

/** Account pages: registration, admin sign-in page, forgot / reset password, CSRF token for static pages. */
@Controller
public class AccountController {

    private final AccountService accounts;
    private final RateLimiter rateLimiter;

    public AccountController(AccountService accounts, RateLimiter rateLimiter) {
        this.accounts = accounts;
        this.rateLimiter = rateLimiter;
    }

    @GetMapping("/register")
    public String registerForm() {
        return "register";
    }

    @PostMapping("/register")
    public String register(@RequestParam String username, @RequestParam String fullName, @RequestParam String email,
                           @RequestParam String password, @RequestParam String confirmPassword,
                           HttpServletRequest request, Model model, RedirectAttributes ra) {
        if (!rateLimiter.tryAcquire("register", request.getRemoteAddr(), 10, Duration.ofHours(1))) {
            model.addAttribute("error", "Too many registrations from this address. Please try again later.");
            return "register";
        }
        try {
            accounts.register(username, fullName, email, password, confirmPassword);
            ra.addFlashAttribute("success", "Account created. Please sign in.");
            return "redirect:/login?registered";
        } catch (IllegalArgumentException e) {
            model.addAttribute("error", e.getMessage());
            model.addAttribute("username", username);
            model.addAttribute("fullName", fullName);
            model.addAttribute("email", email);
            return "register";
        }
    }

    @GetMapping("/admin-login")
    public String adminLogin() {
        return "admin-login";
    }

    @GetMapping("/forgot-password")
    public String forgotForm() {
        return "forgot-password";
    }

    @PostMapping("/forgot-password")
    public String forgot(@RequestParam String email, HttpServletRequest request, Model model) {
        if (rateLimiter.tryAcquire("forgot", request.getRemoteAddr(), 5, Duration.ofMinutes(15))) {
            String base = ServletUriComponentsBuilder.fromCurrentContextPath().build().toUriString();
            accounts.requestReset(email, base);
        }
        // identical answer whether or not the address is registered (or rate-limited)
        model.addAttribute("sent", true);
        return "forgot-password";
    }

    @GetMapping("/reset-password")
    public String resetForm(@RequestParam(required = false) String token, Model model) {
        model.addAttribute("token", token);
        model.addAttribute("valid", accounts.validResetUser(token) != null);
        return "reset-password";
    }

    @PostMapping("/reset-password")
    public String reset(@RequestParam String token, @RequestParam String password, @RequestParam String confirmPassword,
                        Model model, RedirectAttributes ra) {
        try {
            accounts.resetPassword(token, password, confirmPassword);
            ra.addFlashAttribute("success", "Your password was changed. Please sign in with the new password.");
            return "redirect:/login?reset";
        } catch (IllegalArgumentException e) {
            model.addAttribute("token", token);
            model.addAttribute("valid", accounts.validResetUser(token) != null);
            model.addAttribute("error", e.getMessage());
            return "reset-password";
        }
    }

    /** CSRF token for the static FlightBooking pages (sign-out form). */
    @GetMapping("/session/csrf")
    @ResponseBody
    public Map<String, String> csrf(CsrfToken token) {
        return Map.of("parameterName", token.getParameterName(), "headerName", token.getHeaderName(),
                "token", token.getToken());
    }
}
