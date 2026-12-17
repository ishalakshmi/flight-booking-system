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

---

# FlightBooking REST API (second application in this repository)

This repository contains **two independent Spring Boot applications** that share one Maven build:

| Application | Main class | Port | H2 database | SQL scripts |
|---|---|---|---|---|
| AERO (web UI, default) | `com.aero.AeroApplication` | 8080 | `jdbc:h2:mem:aerodb` | `schema.sql`, `data.sql` |
| FlightBooking (REST API) | `FlightBooking.FlightBookingApplication` | 8081 | `jdbc:h2:mem:flightdb` | `flightbooking-sql/schema.sql`, `flightbooking-sql/data.sql` |

FlightBooking always runs with the `flightbooking` Spring profile (`application-flightbooking.properties`),
which overrides the AERO settings in `application.properties`. The two apps never share a database.

## Running

```powershell
.\mvnw.cmd clean test     # AERO tests + FlightBooking tests
.\mvnw.cmd package        # target\aero-flight-booking-1.0.0.jar (contains both apps)

# AERO (default) - http://localhost:8080
.\mvnw.cmd spring-boot:run

# FlightBooking - http://localhost:8081
.\mvnw.cmd spring-boot:run "-Dstart-class=FlightBooking.FlightBookingApplication"

# From the packaged jar
java -jar target\aero-flight-booking-1.0.0.jar
java -cp target\aero-flight-booking-1.0.0.jar "-Dloader.main=FlightBooking.FlightBookingApplication" org.springframework.boot.loader.launch.PropertiesLauncher
```

FlightBooking H2 console: `http://localhost:8081/h2-console` (JDBC URL `jdbc:h2:mem:flightdb`, user `sa`, empty password).

## API

| Method | URL | Description |
|---|---|---|
| GET | `/api/flights` | All flights |
| GET | `/api/flights/search?source=&destination=&departureDate=YYYY-MM-DD` | Search flights |
| GET | `/api/flights/{id}` | Flight details (404 if unknown) |
| GET | `/api/flights/{id}/seats[?selected=A5]` | Seat map: seat number, type (WINDOW/MIDDLE/AISLE), status (AVAILABLE/BOOKED/SELECTED) |
| GET | `/api/flights/{id}/manifest` | Confirmed passengers sorted by seat, with check-in status |
| GET | `/api/bookings` | All bookings |
| GET | `/api/bookings/{id}` | Booking by ID (404 if unknown) |
| POST | `/api/bookings` | Create booking, returns the generated PNR |
| GET | `/api/bookings/pnr/{pnr}` | Booking + flight details by PNR (404 if unknown) |
| POST | `/api/bookings/{id}/cancel` | Cancel by booking ID |
| POST | `/api/bookings/pnr/{pnr}/cancel` | Cancel by PNR |
| POST | `/api/checkin/{bookingId}` | Check in |
| GET | `/api/occupancy/{flightId}` | Occupied seats |
| GET | `/api/occupancy/check?flightId=&seatNumber=` | Is a seat taken |
| GET | `/api/admin/dashboard` | Totals, flight-wise counts, 10 most recent bookings |
| GET | `/api/admin/flights` | Flight-wise passenger statistics |
| GET | `/api/admin/bookings[?status=CONFIRMED\|CANCELLED&limit=50]` | Bookings, newest first |

Create booking body:

```json
{ "passengerName": "Asha Rao", "email": "asha@example.com", "phone": "9876543210", "flightId": 6, "seatNumber": "A5" }
```

## Business rules

* **Seat numbers** are column letter + row number (`A1`, `F30`). `14A` is accepted and stored as `A14`.
  Each flight's cabin is defined by `flights.seat_layout` (`ABC-DEF` = 6 abreast, `AB-CD` = 4 abreast) and `total_seats`.
* **Booking** is rejected for unknown flights, departed flights, full flights, seats outside the layout,
  seats already taken, and invalid name / email / phone. The flight row is locked during booking and the
  `uq_flight_seat` constraint guarantees a seat is never allocated twice.
* **Cancellation**: only CONFIRMED bookings, only before departure. The seat is released and
  `available_seats` is restored exactly once, in one transaction.
* **Check-in**: only CONFIRMED bookings, once, from 48 hours until 1 hour before departure
  (server time zone).
* Demo flights `AI606` (departs 24 h after start-up), `AI707` (departed 2 h before start-up) and `AI808`
  (departs 30 min after start-up) allow the time rules to be tried by hand.

## Security limitation – must be fixed before production

FlightBooking has **no authentication**: every `/api/**` endpoint, **including `/api/admin/**`**, is open to
any caller (`FlightBooking.config.FlightBookingSecurityConfig` permits all requests). This matches the tested
Phase 4 behaviour. **Secure `/api/admin/**` (e.g. Spring Security with an ADMIN role) before any production
deployment.** Admin responses omit email and phone, but `GET /api/bookings` and the PNR lookup return them.
AERO's login and roles (`com.aero.config.SecurityConfig`) apply only to the AERO application.
