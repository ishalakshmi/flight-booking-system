package FlightBooking.controller;

import FlightBooking.service.BoardingService;
import FlightBooking.service.BookingService;
import com.aero.service.BoardingVerificationService;
import com.aero.service.QrCodeService;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Boarding passes (owner / manage token / ADMIN, see security config) and the
 * gate scanner API (ADMIN) for BOTH systems: FlightBooking codes start with
 * "FBP-", AERO codes with "AERO-BP-".
 */
@RestController
@RequestMapping("/api")
public class BoardingPassController {

    private final BoardingService boarding;
    private final BoardingVerificationService aeroVerification;
    private final BookingService bookingService;
    private final QrCodeService qr;

    public BoardingPassController(BoardingService boarding, BoardingVerificationService aeroVerification,
                              BookingService bookingService, QrCodeService qr) {
        this.boarding = boarding;
        this.aeroVerification = aeroVerification;
        this.bookingService = bookingService;
        this.qr = qr;
    }

    @GetMapping(value = "/bookings/pnr/{pnr}/boarding-pass.pdf")
    public ResponseEntity<byte[]> pdf(@PathVariable String pnr) {
        String safe = pnr.toUpperCase().replaceAll("[^A-Z0-9]", "");
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename("boarding-pass-" + safe + ".pdf").build().toString())
                .body(boarding.pdf(pnr));
    }

    // individual boarding pass of one passenger
    @GetMapping(value = "/bookings/pnr/{pnr}/passengers/{passengerId}/boarding-pass.pdf")
    public ResponseEntity<byte[]> passengerPdf(@PathVariable String pnr, @PathVariable long passengerId) {
        String safe = pnr.toUpperCase().replaceAll("[^A-Z0-9]", "");
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename("boarding-pass-" + safe + "-" + passengerId + ".pdf").build().toString())
                .body(boarding.pdf(pnr, passengerId));
    }

    @GetMapping(value = "/bookings/pnr/{pnr}/passengers/{passengerId}/qr.png", produces = MediaType.IMAGE_PNG_VALUE)
    public byte[] qr(@PathVariable String pnr, @PathVariable long passengerId) {
        return boarding.qrPng(pnr, passengerId);
    }

    // POST /api/admin/boarding/scan { "code": "https://<host>/bp/FBP-..." | "FBP-..." | "AERO-BP-..." }
    @PostMapping("/admin/boarding/scan")
    public Map<String, Object> scan(@RequestBody Map<String, String> body, Authentication auth) {
        return verify(body.get("code"), auth.getName());
    }

    // POST /api/admin/boarding/scan-image { "image": "data:image/png;base64,..." } – camera frame or upload,
    // decoded on the server (works in every browser, also without the BarcodeDetector API)
    @PostMapping("/admin/boarding/scan-image")
    public Map<String, Object> scanImage(@RequestBody Map<String, String> body, Authentication auth) {
        String data = body.getOrDefault("image", "");
        int comma = data.indexOf(',');
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(comma >= 0 ? data.substring(comma + 1) : data);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("The image is not valid Base64 data.");
        }
        if (bytes.length > 5_000_000) {
            throw new IllegalArgumentException("The image is too large (max 5 MB).");
        }
        return qr.decode(bytes).map(code -> verify(code, auth.getName()))
                .orElseGet(() -> Map.of("found", false, "message", "No QR code found in the image."));
    }

    // GET /api/admin/boarding/lookup?pnr=KM4R7T – manual verification by PNR
    @GetMapping("/admin/boarding/lookup")
    public Map<String, Object> lookup(@RequestParam String pnr) {
        var b = bookingService.getBookingByPnr(pnr);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("system", "FlightBooking");
        m.put("pnr", b.getPnr());
        m.put("bookingStatus", b.getBookingStatus());
        m.put("passengers", b.getPassengers().stream().map(p -> Map.of(
                "passengerName", p.getPassengerName(), "seatNumber", p.getSeatNumber(),
                "checkinStatus", p.getCheckinStatus(), "boarded", p.getBoardedAt() != null)).toList());
        return m;
    }

    private Map<String, Object> verify(String code, String admin) {
        // QR codes contain the verification URL (…/bp/{token}); older passes the bare token
        String c = com.aero.service.PublicUrlService.tokenFromScan(code);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("found", true);
        m.put("code", c.length() > 12 ? c.substring(0, 12) + "…" : c);   // never echo a full credential
        if (c.startsWith("FBP-")) {
            BoardingService.Result r = boarding.verify(c, admin, LocalDateTime.now());
            m.put("valid", r.valid());
            m.put("outcome", r.outcome());
            m.put("message", r.message());
            m.put("details", r.details());
        } else if (c.startsWith("AERO-BP-")) {
            BoardingVerificationService.Result r = aeroVerification.verify(c, admin, LocalDateTime.now());
            Map<String, Object> details = new LinkedHashMap<>(r.details());
            details.put("system", "AERO");
            m.put("valid", r.valid());
            m.put("outcome", r.outcome());
            m.put("message", r.message());
            m.put("details", details);
        } else {
            m.put("valid", false);
            m.put("outcome", "INVALID");
            m.put("message", c.isEmpty() ? "No QR code data was provided." : "This is not a boarding-pass QR code of this airline.");
            m.put("details", Map.of());
        }
        return m;
    }
}
