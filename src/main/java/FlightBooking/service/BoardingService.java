package FlightBooking.service;

import FlightBooking.exception.ResourceNotFoundException;
import FlightBooking.model.Booking;
import FlightBooking.model.Flight;
import FlightBooking.model.Passenger;
import com.aero.service.PublicUrlService;
import com.aero.service.QrCodeService;
import com.lowagie.text.Document;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.FontFactory;
import com.lowagie.text.Image;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.Rectangle;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * FlightBooking boarding passes: one QR code per checked-in passenger (the
 * passenger's random boarding token), a PDF with one page per passenger, and
 * gate verification of scanned codes (VALID once; repeat scans are refused).
 */
@Service
public class BoardingService {

    public enum Outcome { VERIFIED, INVALID, REJECTED, ALREADY_VERIFIED }

    public record Result(Outcome outcome, String message, Map<String, Object> details) {
        public boolean valid() { return outcome == Outcome.VERIFIED; }
    }

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd MMM yyyy");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");

    private final BookingService bookingService;
    private final FlightService flightService;
    private final QrCodeService qr;
    private final JdbcTemplate jdbc;
    private final PublicUrlService publicUrls;

    public BoardingService(BookingService bookingService, FlightService flightService, QrCodeService qr, JdbcTemplate jdbc,
                           PublicUrlService publicUrls) {
        this.bookingService = bookingService;
        this.flightService = flightService;
        this.qr = qr;
        this.jdbc = jdbc;
        this.publicUrls = publicUrls;
    }

    /**
     * QR content: the ticket verification URL (base URL + /bp/ + token), so a
     * normal phone camera opens the verification page. The gate scanner
     * accepts the URL as well as a bare token (older printed passes).
     */
    public String qrContent(Passenger p) {
        return publicUrls.ticketVerificationUrl(p.getBoardingToken());
    }

    /** PNG of one passenger's boarding QR code (only after check-in of a confirmed booking). */
    public byte[] qrPng(String pnr, long passengerId) {
        Booking b = bookingService.getBookingByPnr(pnr);
        Passenger p = b.getPassengers().stream().filter(x -> x.getPassengerId() == passengerId).findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("Passenger not found in booking " + b.getPnr() + "."));
        requireBoardable(b, p);
        return qr.generateQrPng(qrContent(p), 360);
    }

    /** PDF with one boarding pass (page) per checked-in passenger of the booking. */
    public byte[] pdf(String pnr) {
        return pdf(pnr, null);
    }

    /**
     * PDF boarding pass(es): {@code passengerId == null} – every checked-in
     * passenger of the booking, one page each; otherwise only that passenger's
     * individual boarding pass.
     */
    public byte[] pdf(String pnr, Long passengerId) {
        Booking b = bookingService.getBookingByPnr(pnr);
        if (passengerId != null && b.getPassengers().stream().noneMatch(x -> x.getPassengerId() == passengerId)) {
            throw new ResourceNotFoundException("Passenger not found in booking " + b.getPnr() + ".");
        }
        List<Passenger> passengers = b.getPassengers().stream()
                .filter(p -> p.getBoardingToken() != null)
                .filter(p -> passengerId == null || p.getPassengerId() == passengerId)
                .toList();
        if (!BookingService.STATUS_CONFIRMED.equals(b.getBookingStatus()) || passengers.isEmpty()) {
            throw new IllegalStateException(passengerId == null
                    ? "Boarding passes are available after check-in of a confirmed booking."
                    : "This passenger's boarding pass is available after check-in of a confirmed booking.");
        }
        Flight f = flightService.getFlightById(b.getFlightId());
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Document doc = new Document(PageSize.A5.rotate(), 28, 28, 24, 24);
        try {
            PdfWriter.getInstance(doc, out);
            doc.addTitle("Boarding pass " + b.getPnr());
            doc.open();
            List<Passenger> all = b.getPassengers();
            for (int i = 0; i < passengers.size(); i++) {
                if (i > 0) doc.newPage();
                Passenger p = passengers.get(i);
                page(doc, b, f, p, all.indexOf(p) + 1, all.size());
            }
        } catch (Exception e) {
            throw new IllegalStateException("Could not create the boarding pass PDF.", e);
        } finally {
            if (doc.isOpen()) doc.close();
        }
        return out.toByteArray();
    }

    private void page(Document doc, Booking b, Flight f, Passenger p, int index, int total) throws Exception {
        Color navy = new Color(0x0B, 0x1F, 0x3A);
        Font brand = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 16, Color.WHITE);
        Font label = FontFactory.getFont(FontFactory.HELVETICA, 7.5f, new Color(0x64, 0x74, 0x8B));
        Font value = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 11, navy);
        Font big = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 24, navy);

        PdfPTable head = new PdfPTable(new float[]{3, 2});
        head.setWidthPercentage(100);
        head.addCell(fill(new Phrase("FlightBooking  ·  BOARDING PASS", brand), navy, Element.ALIGN_LEFT));
        head.addCell(fill(new Phrase("PNR " + b.getPnr() + (total > 1 ? "   (" + index + "/" + total + ")" : ""), brand),
                navy, Element.ALIGN_RIGHT));
        doc.add(head);

        PdfPTable body = new PdfPTable(new float[]{5, 2});
        body.setWidthPercentage(100);
        body.setSpacingBefore(10);
        PdfPTable info = new PdfPTable(3);
        info.setWidthPercentage(100);
        info.addCell(field("FROM", f.getSource(), big, label));
        info.addCell(field("", "»", big, label));
        info.addCell(field("TO", f.getDestination(), big, label));
        info.addCell(field("PASSENGER", p.getPassengerName(), value, label));
        info.addCell(field("FLIGHT", f.getFlightNumber(), value, label));
        info.addCell(field("SEAT", p.getSeatNumber(), big, label));
        info.addCell(field("TRAVEL DATE", f.getDepartureTime().format(DATE), value, label));
        info.addCell(field("DEPARTURE", f.getDepartureTime().format(TIME), value, label));
        info.addCell(field("ARRIVAL", f.getArrivalTime().format(TIME), value, label));
        info.addCell(field("PNR", b.getPnr(), value, label));
        info.addCell(field("MEAL", mealName(p.getMealPreference()), value, label));
        info.addCell(field("CHECKED IN", p.getCheckinTime() == null ? "—"
                : p.getCheckinTime().format(DATE) + " " + p.getCheckinTime().format(TIME), value, label));
        info.addCell(field("BOARDING STATUS", boardingStatus(p), value, label));
        info.addCell(field("BOOKING", b.getBookingStatus(), value, label));
        info.addCell(field("TRAVELLER", index + " of " + total, value, label));
        PdfPCell left = new PdfPCell(info);
        left.setBorder(Rectangle.NO_BORDER);
        body.addCell(left);

        Image code = Image.getInstance(qr.generateQrPng(qrContent(p), 360));
        code.scaleToFit(130, 130);
        PdfPCell right = new PdfPCell();
        right.setBorder(Rectangle.LEFT);
        right.setBorderColor(new Color(0xD4, 0xA0, 0x17));
        right.setBorderWidth(1.5f);
        right.addElement(code);
        Paragraph scan = new Paragraph("Scan at the gate", label);
        scan.setAlignment(Element.ALIGN_CENTER);
        right.addElement(scan);
        body.addCell(right);
        doc.add(body);
        Paragraph note = new Paragraph("Present this boarding pass with a valid photo ID. Gate and boarding time are shown at the airport.", label);
        note.setSpacingBefore(8);
        doc.add(note);
    }

    /** Text for the boarding pass: checked in and waiting, or already boarded (gate scan). */
    static String boardingStatus(Passenger p) {
        if (p.getBoardedAt() != null) {
            return "BOARDED " + p.getBoardedAt().format(TIME);
        }
        return BookingService.CHECKIN_CHECKED_IN.equals(p.getCheckinStatus()) ? "NOT YET BOARDED" : "NOT CHECKED IN";
    }

    // ── gate verification ────────────────────────────────────────────────────

    @Transactional
    public Result verify(String token, String verifiedBy, LocalDateTime now) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT p.passenger_id, p.passenger_name, p.seat_number, p.checkin_status, p.boarded_at, p.boarded_by,
                       b.pnr, b.booking_status, f.flight_number, f.source, f.destination, f.departure_time
                FROM passengers p JOIN bookings b ON p.booking_id = b.booking_id
                JOIN flights f ON f.flight_id = b.flight_id
                WHERE p.boarding_token = ?""", token);
        if (rows.isEmpty()) {
            return new Result(Outcome.INVALID, "Unknown boarding pass: no passenger matches this QR code.", Map.of());
        }
        Map<String, Object> r = rows.get(0);
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("system", "FlightBooking");
        d.put("pnr", r.get("PNR"));
        d.put("passengers", r.get("PASSENGER_NAME"));
        d.put("seats", r.get("SEAT_NUMBER"));
        d.put("flight", r.get("FLIGHT_NUMBER"));
        d.put("route", r.get("SOURCE") + " → " + r.get("DESTINATION"));
        d.put("departure", ts(r.get("DEPARTURE_TIME")));
        d.put("bookingStatus", r.get("BOOKING_STATUS"));
        d.put("checkinStatus", r.get("CHECKIN_STATUS"));
        if (!BookingService.STATUS_CONFIRMED.equals(r.get("BOOKING_STATUS"))) {
            return new Result(Outcome.REJECTED, "Booking " + r.get("PNR") + " is " + r.get("BOOKING_STATUS")
                    + ". Boarding refused.", d);
        }
        if (!BookingService.CHECKIN_CHECKED_IN.equals(r.get("CHECKIN_STATUS"))) {
            return new Result(Outcome.REJECTED, "Passenger has not checked in. Boarding refused.", d);
        }
        LocalDateTime departure = ts(r.get("DEPARTURE_TIME"));
        if (departure != null && !now.isBefore(departure)) {
            return new Result(Outcome.REJECTED, "Flight " + r.get("FLIGHT_NUMBER") + " departed at " + departure
                    + ". This boarding pass is no longer valid.", d);
        }
        if (r.get("BOARDED_AT") != null) {
            d.put("verifiedAt", ts(r.get("BOARDED_AT")));
            d.put("verifiedBy", r.get("BOARDED_BY"));
            return new Result(Outcome.ALREADY_VERIFIED, "Already scanned at " + ts(r.get("BOARDED_AT")) + " by "
                    + r.get("BOARDED_BY") + ". Duplicate scan refused.", d);
        }
        int updated = jdbc.update("UPDATE passengers SET boarded_at = ?, boarded_by = ? " +
                "WHERE passenger_id = ? AND boarded_at IS NULL", Timestamp.valueOf(now), verifiedBy,
                ((Number) r.get("PASSENGER_ID")).longValue());
        if (updated != 1) {
            return new Result(Outcome.ALREADY_VERIFIED, "Scanned by another gate a moment ago. Duplicate scan refused.", d);
        }
        d.put("verifiedAt", now);
        d.put("verifiedBy", verifiedBy);
        return new Result(Outcome.VERIFIED, "Boarding pass valid. Passenger may board.", d);
    }

    private static void requireBoardable(Booking b, Passenger p) {
        if (!BookingService.STATUS_CONFIRMED.equals(b.getBookingStatus()) || p.getBoardingToken() == null) {
            throw new IllegalStateException("The boarding pass is available after check-in of a confirmed booking.");
        }
    }

    private String mealName(String code) {
        return switch (code == null ? "NONE" : code) {
            case "VEG" -> "Vegetarian";
            case "NON_VEG" -> "Non-vegetarian";
            default -> "None";
        };
    }

    private static PdfPCell fill(Phrase phrase, Color bg, int align) {
        PdfPCell c = new PdfPCell(phrase);
        c.setBackgroundColor(bg);
        c.setBorder(Rectangle.NO_BORDER);
        c.setPadding(8);
        c.setHorizontalAlignment(align);
        return c;
    }

    private static PdfPCell field(String name, String text, Font valueFont, Font labelFont) {
        PdfPCell c = new PdfPCell();
        c.setBorder(Rectangle.NO_BORDER);
        c.setPaddingBottom(6);
        if (!name.isEmpty()) c.addElement(new Paragraph(name, labelFont));
        c.addElement(new Paragraph(text == null ? "—" : text, valueFont));
        return c;
    }

    private static LocalDateTime ts(Object o) {
        return o instanceof Timestamp t ? t.toLocalDateTime() : null;
    }
}
