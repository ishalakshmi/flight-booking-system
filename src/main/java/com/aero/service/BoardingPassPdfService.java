package com.aero.service;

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

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

/**
 * AERO PDF boarding pass (OpenPDF). One page per passenger of the booking,
 * each with passenger, flight, route, date, departure / boarding time, gate,
 * terminal, seat, class, bag tag, PNR and the boarding QR code (the check-in
 * token, verified at /admin/verify). Only checked-in bookings get a pass.
 */
@Service
public class BoardingPassPdfService {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd MMM yyyy");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");
    private static final Color NAVY = new Color(0x0B, 0x1F, 0x3A);
    private static final Color GOLD = new Color(0xD4, 0xA0, 0x17);
    private static final Color MUTED = new Color(0x64, 0x74, 0x8B);

    private final JdbcTemplate jdbc;
    private final QrCodeService qrCodeService;
    private final PublicUrlService publicUrls;

    public BoardingPassPdfService(JdbcTemplate jdbc, QrCodeService qrCodeService, PublicUrlService publicUrls) {
        this.jdbc = jdbc;
        this.qrCodeService = qrCodeService;
        this.publicUrls = publicUrls;
    }

    /**
     * @throws NoSuchElementException no booking has this PNR
     * @throws IllegalStateException  the booking is not checked in
     */
    public byte[] generate(String pnr) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT b.id, b.pnr, b.status, b.travel_class,
                       f.flight_number, f.airline, f.origin_code, ao.city AS origin_city,
                       f.destination_code, ad.city AS destination_city, ao.terminal,
                       f.depart_at, f.arrive_at, f.gate, c.boarding_time, c.qr_token
                FROM aero_bookings b
                JOIN aero_flights f ON b.flight_id = f.id
                JOIN airports ao ON f.origin_code = ao.code
                JOIN airports ad ON f.destination_code = ad.code
                LEFT JOIN checkins c ON c.booking_id = b.id
                WHERE UPPER(b.pnr) = UPPER(?)
                """, pnr == null ? "" : pnr.trim());
        if (rows.isEmpty()) {
            throw new NoSuchElementException("No booking found for PNR " + pnr + ".");
        }
        Map<String, Object> b = rows.get(0);
        if (!"CHECKED_IN".equals(b.get("STATUS")) || b.get("QR_TOKEN") == null) {
            throw new IllegalStateException("The PDF boarding pass is available after check-in. Booking "
                    + b.get("PNR") + " is " + b.get("STATUS") + ".");
        }
        List<Map<String, Object>> passengers = jdbc.queryForList("""
                SELECT bp.full_name, bp.seat_number,
                       (SELECT MIN(br.bag_tag) FROM baggage_records br WHERE br.booking_passenger_id = bp.id) AS bag_tag
                FROM booking_passengers bp WHERE bp.booking_id = ? ORDER BY bp.id
                """, ((Number) b.get("ID")).longValue());

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Document doc = new Document(PageSize.A5.rotate(), 28, 28, 24, 24);
        try {
            PdfWriter.getInstance(doc, out);
            doc.addTitle("AERO boarding pass " + b.get("PNR"));
            doc.addAuthor("AERO Airways");
            doc.open();
            // the verification URL, so a phone camera opens the ticket verification page
            byte[] qrPng = qrCodeService.generateQrPng(publicUrls.ticketVerificationUrl((String) b.get("QR_TOKEN")), 360);
            for (int i = 0; i < passengers.size(); i++) {
                if (i > 0) doc.newPage();
                writePass(doc, b, passengers.get(i), qrPng, i + 1, passengers.size());
            }
        } catch (Exception e) {
            throw new IllegalStateException("Could not create the boarding pass PDF.", e);
        } finally {
            if (doc.isOpen()) doc.close();
        }
        return out.toByteArray();
    }

    private void writePass(Document doc, Map<String, Object> b, Map<String, Object> p,
                           byte[] qrPng, int index, int total) throws Exception {
        Font brand = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 16, Color.WHITE);
        Font label = FontFactory.getFont(FontFactory.HELVETICA, 7.5f, MUTED);
        Font value = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 11, NAVY);
        Font big = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 26, NAVY);
        Font small = FontFactory.getFont(FontFactory.HELVETICA, 7.5f, MUTED);

        LocalDateTime depart = ts(b.get("DEPART_AT"));
        LocalDateTime boarding = ts(b.get("BOARDING_TIME"));

        PdfPTable header = new PdfPTable(new float[]{3, 2});
        header.setWidthPercentage(100);
        header.addCell(fill(new Phrase(b.get("AIRLINE") + "  ·  BOARDING PASS", brand), NAVY, Element.ALIGN_LEFT));
        header.addCell(fill(new Phrase("PNR " + b.get("PNR")
                + (total > 1 ? "   (" + index + "/" + total + ")" : ""), brand), NAVY, Element.ALIGN_RIGHT));
        doc.add(header);

        PdfPTable body = new PdfPTable(new float[]{5, 2});
        body.setWidthPercentage(100);
        body.setSpacingBefore(10);

        PdfPTable info = new PdfPTable(3);
        info.setWidthPercentage(100);
        info.addCell(field("FROM", b.get("ORIGIN_CODE") + "", big, label, b.get("ORIGIN_CITY") + ""));
        info.addCell(field("", "»", big, label, ""));   // WinAnsi glyph, renders in Helvetica
        info.addCell(field("TO", b.get("DESTINATION_CODE") + "", big, label, b.get("DESTINATION_CITY") + ""));
        info.addCell(field("PASSENGER", (String) p.get("FULL_NAME"), value, label, null));
        info.addCell(field("FLIGHT", (String) b.get("FLIGHT_NUMBER"), value, label, null));
        info.addCell(field("CLASS", ((String) b.get("TRAVEL_CLASS")).replace('_', ' '), value, label, null));
        info.addCell(field("DATE", depart.format(DATE), value, label, null));
        info.addCell(field("DEPARTURE", depart.format(TIME), value, label, null));
        info.addCell(field("BOARDING", boarding == null ? "—" : boarding.format(TIME), value, label, null));
        info.addCell(field("GATE", String.valueOf(b.get("GATE")), value, label, null));
        info.addCell(field("TERMINAL", b.get("TERMINAL") == null ? "—" : (String) b.get("TERMINAL"), value, label, null));
        info.addCell(field("SEAT", String.valueOf(p.get("SEAT_NUMBER")), big, label, null));
        info.addCell(field("BAG TAG", p.get("BAG_TAG") == null ? "—" : (String) p.get("BAG_TAG"), value, label, null));
        info.addCell(field("STATUS", "CHECKED IN", value, label, null));
        info.addCell(field("", "", value, label, null));

        PdfPCell left = new PdfPCell(info);
        left.setBorder(Rectangle.NO_BORDER);
        body.addCell(left);

        Image qr = Image.getInstance(qrPng);
        qr.scaleToFit(130, 130);
        PdfPCell right = new PdfPCell();
        right.setBorder(Rectangle.LEFT);
        right.setBorderColor(GOLD);
        right.setBorderWidth(1.5f);
        right.setHorizontalAlignment(Element.ALIGN_CENTER);
        right.setPaddingLeft(8);
        right.addElement(qr);
        Paragraph scan = new Paragraph("Scan at the gate for verification", small);
        scan.setAlignment(Element.ALIGN_CENTER);
        right.addElement(scan);
        Paragraph seat = new Paragraph("SEAT " + p.get("SEAT_NUMBER"), value);
        seat.setAlignment(Element.ALIGN_CENTER);
        right.addElement(seat);
        body.addCell(right);
        doc.add(body);

        Paragraph note = new Paragraph("Present this boarding pass with a valid photo ID. Times are local airport times."
                + " Generated " + LocalDateTime.now().format(DateTimeFormatter.ofPattern("dd MMM yyyy HH:mm")) + ".", small);
        note.setSpacingBefore(8);
        doc.add(note);
    }

    private static PdfPCell fill(Phrase phrase, Color bg, int align) {
        PdfPCell c = new PdfPCell(phrase);
        c.setBackgroundColor(bg);
        c.setBorder(Rectangle.NO_BORDER);
        c.setPadding(8);
        c.setHorizontalAlignment(align);
        return c;
    }

    private static PdfPCell field(String name, String text, Font valueFont, Font labelFont, String sub) {
        PdfPCell c = new PdfPCell();
        c.setBorder(Rectangle.NO_BORDER);
        c.setPaddingBottom(6);
        if (!name.isEmpty()) c.addElement(new Paragraph(name, labelFont));
        c.addElement(new Paragraph(text == null ? "—" : text, valueFont));
        if (sub != null && !sub.isEmpty()) c.addElement(new Paragraph(sub, labelFont));
        return c;
    }

    private static LocalDateTime ts(Object o) {
        return o instanceof Timestamp t ? t.toLocalDateTime() : null;
    }
}
