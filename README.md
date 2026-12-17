# AERO – Smart Flight Booking & Airline Management System

Built with **Java 17**, **Spring Boot 3.2.5**, **Spring MVC**, **Thymeleaf**, **Spring JDBC (JdbcTemplate)**, **H2 Database**, **Spring Security**, **ZXing QR Codes**, and **OpenPDF**.

## Quick Start (Windows / macOS / Linux)
1. Ensure **Java 17+** and **Maven 3.8+** are installed.
2. (Optional) Set environment variables for live maps/tracking (see `.env.example`):
   ```bash
   export GOOGLE_MAPS_API_KEY="your_key"
   export OPENSKY_ENABLED="false"
   ```
3. Run tests (including check-in window & duplicate check-in JUnit tests):
   ```bash
   mvn clean test
   ```
4. Start the application:
   ```bash
   mvn spring-boot:run
   ```
5. Open `http://localhost:8080` in your browser.

## Demo Accounts
- **Passenger:** `ganesh` / `user123`
- **Admin:** `admin` / `admin123`
- **H2 Console:** `http://localhost:8080/h2-console` (JDBC URL: `jdbc:h2:mem:aerodb`, User: `sa`, Password: empty)

## Core Business Rules Implemented
- Unique seat allocation per flight enforced via `occupancy` composite primary key `(flight_id, seat_number, segment)` and service validation.
- Booking closes at departure; cancellation closes after departure and releases seats.
- Check-in window strictly opens **48 hours** before departure and closes **1 hour** before departure; only `CONFIRMED` bookings can check in, and only once.
- Passenger-wise meal customization stored per passenger in `passenger_meal_preferences`.
- Individual flight tracking routes (`/track/AERO101`, `/track/AERO202`, etc.) clearly labeled `DEMO DATA` until live API credentials are configured.
