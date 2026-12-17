package com.aero;

import com.aero.service.BookingService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class BookingServiceTest {

    @Autowired
    private BookingService bookingService;

    @Test
    void checkInThreeHoursBeforeDeparture_isAllowed() {
        // Flight AERO101 (id=1) departs in 3 hours from seed data
        String pnr = bookingService.createBooking(1L, "ganesh", "ganesh@example.com",
                "Ganesh Kumar", 28, "1A", 1L, "None", "Window preference", "ECONOMY");
        String qr = bookingService.checkIn(pnr, LocalDateTime.now());
        assertNotNull(qr);
        assertTrue(qr.startsWith("AERO-BP-"));
    }

    @Test
    void checkInThirtyMinutesBeforeDeparture_isRejected() {
        // Flight AERO202 (id=2) departs in 30 minutes from seed data
        String pnr = bookingService.createBooking(2L, "ganesh", "ganesh@example.com",
                "Arun Kumar", 26, "2B", 2L, "None", "", "ECONOMY");
        assertThrows(IllegalStateException.class, () -> bookingService.checkIn(pnr, LocalDateTime.now()));
    }

    @Test
    void checkInSameBookingTwice_isRejected() {
        String pnr = bookingService.createBooking(1L, "ganesh", "ganesh@example.com",
                "Ganesh Kumar", 28, "3C", 1L, "None", "", "ECONOMY");
        bookingService.checkIn(pnr, LocalDateTime.now());
        assertThrows(IllegalStateException.class, () -> bookingService.checkIn(pnr, LocalDateTime.now()));
    }
}
