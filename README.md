# AERO + FlightBooking – Unified Flight Management System

One Spring Boot application, one embedded Tomcat, **one port (8080)**, containing both original systems:

| Module | Package | What it provides | Served at |
|---|---|---|---|
| **AERO** | `com.aero` | Thymeleaf web app: flights, seat booking with meals & baggage, My Trips, check-in, HTML + **PDF boarding pass**, **QR code**, **QR gate verification**, live tracking, admin baggage management | `/`, `/flights/**`, `/my-trips`, `/boarding-pass/**`, `/track/**`, `/admin/**`, `/login` |
| **FlightBooking** | `FlightBooking` | REST API + HTML/JS frontend: flight search, seat map, **multi-seat booking**, PNR, cancellation, passenger check-in, admin dashboard, passenger manifest | API `/api/**`, pages `/flightbooking/**` |

Java 17 target · Spring Boot 3.2.5 · Spring MVC · Thymeleaf · Spring JDBC · H2 · Spring Security (BCrypt) · ZXing · OpenPDF.

## Run

```powershell
.\mvnw.cmd spring-boot:run
```

Open **http://localhost:8080** (AERO) – the **FlightBooking** link in the navigation, or
**http://localhost:8080/flightbooking/**, opens the FlightBooking pages on the same server.

```powershell
.\mvnw.cmd test                                   # full test suite (110 tests)
.\mvnw.cmd package                                # target\aero-flight-booking-1.0.0.jar
java -jar target\aero-flight-booking-1.0.0.jar    # same app from the jar
```

Set `PORT` to use another port (default 8080).

### Development accounts (development profile only)

| User | Password | Role |
|---|---|---|
| `admin` | `admin123` | ADMIN – AERO admin, QR verification, FlightBooking dashboard & manifest, `/api/admin/**` |
| `ganesh` | `user123` | USER – AERO bookings / My Trips |

Passwords are stored as **BCrypt** hashes (`{bcrypt}$2a$…`); plain-text passwords are rejected. These demo
accounts exist only in the in-memory development database – see *Production* below.

H2 console (development only): `http://localhost:8080/h2-console`, JDBC URL `jdbc:h2:mem:aerodb`, user `sa`, empty password.

## Architecture

* **Single context.** `com.aero.AeroApplication` is the only `@SpringBootApplication`; it scans `com.aero` and `FlightBooking`.
  AERO beans with clashing names are named explicitly (`aeroFlightRepository`, `aeroBookingService`).
  FlightBooking's JSON exception handler is scoped to the `FlightBooking` package so AERO keeps its HTML error pages.
* **One database, two table sets.** Both modules use the same H2 database. AERO's three tables that clashed with
  FlightBooking were renamed `aero_flights`, `aero_bookings`, `aero_occupancy`; all other tables keep their names.
  The two flight catalogues remain separate domains (AERO: airports/aircraft/meals/baggage; FlightBooking: city
  routes with cabin layouts).

  | Module | Tables | Scripts |
  |---|---|---|
  | AERO | `users`, `airports`, `aircraft`, `aero_flights`, `aero_bookings`, `booking_passengers`, `aero_occupancy`, `meals`, `passenger_meal_preferences`, `baggage_records`, `checkins`, `cancellations`, `safety_advisories`, `flight_tracking_records`, `notifications` | `schema.sql`, `data.sql` |
  | FlightBooking | `flights`, `bookings`, `passengers`, `occupancy` | `flightbooking-sql/schema.sql`, `flightbooking-sql/data.sql` |
* **Frontends.** AERO: `templates/` + `static/css/aero.css`. FlightBooking: `flightbooking-static/`, published under
  `/flightbooking/**` (`FlightBooking.config.FlightBookingWebConfig`). The pages call `/api/**` on the same origin –
  no CORS. An optional allowlist exists for static dev servers: `FLIGHTBOOKING_CORS_ORIGINS` (exact origins, never `*`).

## Security

Two ordered filter chains share the `users` table, the BCrypt encoder and the HTTP session – one sign-in at
`/login` works for AERO pages, FlightBooking admin pages and the admin API.

| Chain | Paths | Rules |
|---|---|---|
| 1 – API (`FlightBookingSecurityConfig`) | `/api/**` | **ADMIN:** `/api/admin/**`, `GET /api/bookings`, `GET /api/bookings/{id}`, `POST /api/bookings/{id}/cancel`, `GET /api/flights/{id}/manifest`. **Booking owner (manage token) or ADMIN:** PNR lookup, cancel by PNR, check-in. **Public:** flights, seat map, occupancy (no booking IDs), create booking, `POST /api/bookings/manage`. No credentials → **401**, wrong rights → **403** (JSON, no browser pop-up). Session cookie or HTTP Basic for staff. |
| 2 – pages (`com.aero.config.SecurityConfig`) | everything else | Public: `/`, `/flights/**`, `/track/**`, `/login`, public FlightBooking pages. ADMIN: `/admin/**`, `/flightbooking/admin.html`, `/flightbooking/manifest.html`. Everything else needs sign-in; AERO check-in, cancel and the HTML/PDF boarding pass are limited to the **booking's owner or ADMIN** (someone else's PNR is answered like an unknown one). Form login, logout, CSRF on all forms. |

### Passenger self-service (FlightBooking)

1. **Manage booking:** `POST /api/bookings/manage {"pnr":"KM4R7T","lastName":"Kumar"}` – the last name of any
   traveller in the booking. Unknown PNR and wrong name give the same 404, so PNRs cannot be confirmed by guessing.
2. The response (and the response to creating a booking) carries a **manage token**, valid 30 minutes, signed
   with HMAC-SHA256 and bound to that one booking. Send it as `X-Manage-Token` for PNR lookup, cancellation and
   check-in. The web pages keep it in `sessionStorage` (this tab only), so a passenger who just booked can
   manage the booking without re-entering anything.
3. **Rate limits per client address:** 10 failed PNR/last-name checks per 15 minutes, 20 bookings per minute (429).
4. Secret: `MANAGE_TOKEN_SECRET` (≥ 32 chars). Without it a random secret is generated per start (tokens end
   with a restart). AERO PNRs are `AERO` + 6 characters from a 32-symbol alphabet (~1.07 billion combinations).

Admin bootstrap: set `AERO_ADMIN_USERNAME` and `AERO_ADMIN_PASSWORD` (≥ 12 characters) and that ADMIN account is
created/updated with a BCrypt hash at start-up. Nothing is logged.

## FlightBooking API

| Method | URL | Access | Description |
|---|---|---|---|
| GET | `/api/flights` | public | All flights |
| GET | `/api/flights/search?source=&destination=&departureDate=YYYY-MM-DD` | public | Search |
| GET | `/api/flights/{id}` | public | Flight details |
| GET | `/api/flights/{id}/seats[?selected=A5]` | public | Seat map (WINDOW/MIDDLE/AISLE, AVAILABLE/BOOKED/SELECTED) |
| POST | `/api/bookings` | public (rate-limited) | Create a booking – one seat or several (see below); returns a manage token |
| POST | `/api/bookings/manage` | public (rate-limited) | PNR + last name → booking, flight, manage token |
| GET | `/api/bookings/pnr/{pnr}` | token for this PNR / ADMIN | Booking, every passenger, flight |
| POST | `/api/bookings/pnr/{pnr}/cancel` | token for this PNR / ADMIN | Cancel the whole booking, release every seat |
| POST | `/api/checkin/{bookingId}` | token for this booking / ADMIN | Check in every passenger of the booking |
| POST | `/api/checkin/{bookingId}/passengers/{passengerId}` | token for this booking / ADMIN | Check in one passenger |
| GET | `/api/occupancy/{flightId}`, `/api/occupancy/check?flightId=&seatNumber=` | public | Occupied seats (no booking IDs) |
| GET | `/api/flights/{id}/manifest` | ADMIN | Every confirmed passenger by seat, with PNR and check-in status |
| GET | `/api/bookings`, `/api/bookings/{id}` | ADMIN | Bookings with contact details |
| POST | `/api/bookings/{id}/cancel` | ADMIN | Cancel by booking ID |
| GET | `/api/admin/dashboard`, `/api/admin/flights`, `/api/admin/bookings[?status=&limit=]` | ADMIN | Dashboard data |

### Multiple seats in one booking

```json
{ "email": "asha@example.com", "phone": "9876543210", "flightId": 6,
  "passengers": [ { "passengerName": "Asha Rao",  "seatNumber": "A5" },
                  { "passengerName": "Ravi Rao",  "seatNumber": "B5" },
                  { "passengerName": "Meera Rao", "seatNumber": "C5" } ] }
```

* 1–9 passengers, one seat each, one PNR, `totalFare = price × passengers`.
* **All or nothing:** duplicate seats, an invalid passenger, too few seats left, or **any** already-occupied seat
  rejects the whole request. Inserts run in one transaction with the flight row locked; the `uq_flight_seat`
  constraint is the final guard, and any failure rolls everything back.
* Cancelling releases every seat and restores `available_seats` by the number of seats, exactly once.
* Check-in per passenger or for the whole booking; the booking becomes `CHECKED_IN` when every passenger is.
* The original single-seat body `{ passengerName, email, phone, flightId, seatNumber }` still works (one passenger).

Business rules otherwise unchanged: seat numbers `A1`…`F30` (`14A` accepted), check-in from 48 h until 1 h before
departure, no booking/cancellation after departure. Demo flights `AI606` (+24 h), `AI707` (departed), `AI808` (+30 min).

## AERO booking for several passengers

On **Book Seat** select one seat per traveller (up to 9); a passenger card (name, age, meal, allergy info,
special instructions, extra baggage) appears for each seat. All passengers share one PNR and contact email;
each gets their own bag tag (`BG-{PNR}-01`, `-02`, …). If any seat is taken or any passenger is invalid, nothing
is booked. Check-in, cancellation, My Trips, the HTML/PDF boarding pass (one PDF page per passenger) and QR
verification cover every passenger of the booking.

## Local data import (not committed)

`application.properties` also loads `optional:file:./local-data/legacy-bookings.sql` after the seed data. The
`local-data/` folder is git-ignored because it can hold real personal data (it is used to carry the bookings of
the former separate FlightBooking app into the unified app). Tests never load it
(`src/test/resources/config/application.properties`).

## AERO boarding pass, QR code and gate verification

* After check-in: **My Trips → Boarding Pass** (HTML with QR) and **PDF** (`/boarding-pass/{pnr}/pdf`, one page per passenger).
* The QR code holds the check-in token (`AERO-BP-{PNR}-{8 chars}`).
* **Admin → Verify boarding pass** (`/admin/verify`): upload a photo/screenshot of the QR code, scan with the
  device camera (browsers with the BarcodeDetector API, e.g. Chrome on Android), or paste the code text.
  Valid → `VERIFIED` (recorded with time and admin); repeated scan → `ALREADY_VERIFIED`; unknown/foreign code →
  `INVALID`; cancelled booking or departed flight → `REJECTED`.

## Production

```powershell
$env:SPRING_PROFILES_ACTIVE = "prod"
$env:DB_URL = "jdbc:h2:file:C:/aero-data/aero;MODE=PostgreSQL"   # required – startup fails without it
$env:DB_USERNAME = "..."; $env:DB_PASSWORD = "..."
$env:AERO_ADMIN_USERNAME = "ops-admin"; $env:AERO_ADMIN_PASSWORD = "<at least 12 characters>"
$env:MANAGE_TOKEN_SECRET = "<at least 32 random characters>"
# HTTPS: either a TLS-terminating reverse proxy (recommended) or the app itself:
# $env:SSL_ENABLED = "true"; $env:SSL_KEYSTORE = "file:C:/certs/aero.p12"; $env:SSL_KEYSTORE_PASSWORD = "..."
java -jar target\aero-flight-booking-1.0.0.jar
```

The `prod` profile (`application-prod.properties`): database only from environment variables, **no SQL scripts
run** (`DB_INIT_MODE=never`), H2 console off, Thymeleaf cache on, no stack traces in errors, secure/HTTP-only/
SameSite session cookies, proxy headers honoured, startup table dump logging off.

> ⚠ The development scripts **drop and recreate all tables** and load demo data and demo accounts. Use
> `DB_INIT_MODE=always` only for a brand-new empty database (e.g. staging). For an existing FlightBooking
> database apply `flightbooking-sql/migrations/V2__multi_passenger_bookings.sql` (additive, re-runnable) after a backup.

**Not yet production-ready** – see *Known limitations*.

## Known limitations

* Only H2 is configured and tested. Another database needs a driver dependency and script adaptation; a
  migration tool (Flyway/Liquibase) is recommended before real production use.
* HTTPS must be provided (reverse proxy or `SSL_ENABLED` with a real certificate); it is not tested here.
* Rate limits and the default manage-token secret are per instance (in memory). With several instances set
  `MANAGE_TOKEN_SECRET` and rate-limit at the proxy/gateway.
* AERO PNRs created before this version keep the old 6-hex format.
* There is no `/register` page in AERO (the original permitted the path but had no page).
* Tests run on JDK 25 locally; Mockito inline mocking is not available there with Spring Boot 3.2.5, so fault
  injection uses an H2 trigger instead.
