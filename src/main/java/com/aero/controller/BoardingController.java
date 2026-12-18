package com.aero.controller;

import com.aero.service.BoardingPassPdfService;
import com.aero.service.BoardingVerificationService;
import com.aero.service.QrCodeService;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.NoSuchElementException;

/**
 * AERO boarding-pass features:
 * <ul>
 *   <li>GET /boarding-pass/{pnr}/pdf – PDF boarding pass, for the booking's owner or an ADMIN</li>
 *   <li>GET/POST /admin/verify – gate verification by QR image upload, camera
 *       scan or pasted token (ADMIN only, CSRF-protected form)</li>
 * </ul>
 */
@Controller
public class BoardingController {

    private final BoardingPassPdfService pdfService;
    private final BoardingVerificationService verificationService;
    private final QrCodeService qrCodeService;
    private final com.aero.service.BookingService bookingService;

    public BoardingController(BoardingPassPdfService pdfService,
                              BoardingVerificationService verificationService,
                              QrCodeService qrCodeService,
                              com.aero.service.BookingService bookingService) {
        this.pdfService = pdfService;
        this.verificationService = verificationService;
        this.qrCodeService = qrCodeService;
        this.bookingService = bookingService;
    }

    @GetMapping("/boarding-pass/{pnr}/pdf")
    public ResponseEntity<byte[]> boardingPassPdf(@PathVariable String pnr, Authentication auth) {
        if (!bookingService.canAccess(pnr, auth)) {
            return text(HttpStatus.NOT_FOUND, "No booking found for PNR " + pnr + ".");   // same as unknown PNR
        }
        try {
            byte[] pdf = pdfService.generate(pnr);
            String safePnr = pnr.toUpperCase().replaceAll("[^A-Z0-9]", "");
            return ResponseEntity.ok()
                    .contentType(MediaType.APPLICATION_PDF)
                    .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                            .filename("AERO-boarding-pass-" + safePnr + ".pdf").build().toString())
                    .body(pdf);
        } catch (NoSuchElementException e) {
            return text(HttpStatus.NOT_FOUND, e.getMessage());
        } catch (IllegalStateException e) {
            return text(HttpStatus.CONFLICT, e.getMessage());
        }
    }

    @GetMapping("/admin/verify")
    public String verifyPage(Model model) {
        model.addAttribute("recent", verificationService.recentVerifications(10));
        return "verify";
    }

    @PostMapping("/admin/verify")
    public String verify(@RequestParam(required = false) String token,
                         @RequestParam(required = false) MultipartFile qrImage,
                         Authentication auth, Model model) throws IOException {
        String data = token;
        if (qrImage != null && !qrImage.isEmpty()) {
            data = qrCodeService.decode(qrImage.getBytes()).orElse(null);
            if (data == null) {
                model.addAttribute("result", new BoardingVerificationService.Result(
                        BoardingVerificationService.Outcome.INVALID,
                        "No readable QR code was found in the uploaded image.", java.util.Map.of()));
                model.addAttribute("recent", verificationService.recentVerifications(10));
                return "verify";
            }
        }
        data = com.aero.service.PublicUrlService.tokenFromScan(data);   // verification URL or bare token
        model.addAttribute("scanned", data);
        model.addAttribute("result", verificationService.verify(data, auth.getName(), LocalDateTime.now()));
        model.addAttribute("recent", verificationService.recentVerifications(10));
        return "verify";
    }

    private static ResponseEntity<byte[]> text(HttpStatus status, String message) {
        return ResponseEntity.status(status).contentType(MediaType.TEXT_PLAIN)
                .body(message.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
}
