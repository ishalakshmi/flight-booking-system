# AERO + FlightBooking – Unified Flight Management System

One Spring Boot application, one embedded Tomcat, **one port (8080)**, containing both original systems:

| Module | Package | What it provides | Served at |
|---|---|---|---|
| **AERO** | `com.aero` | Thymeleaf web app: flights, seat booking with meals & baggage, My Trips, check-in, HTML + **PDF boarding pass**, **QR code**, **QR gate verification**, live tracking, admin baggage management | `/`, `/flights/**`, `/my-trips`, `/boarding-pass/**`, `/track/**`, `/admin/**`, `/login` |
| **FlightBooking** | `FlightBooking` | REST API + HTML/JS frontend: flight search, database-driven seat map, **multi-seat booking with a meal per passenger**, price breakdown, **seat hold + UPI / Razorpay payment**, My Trips, PNR, cancellation, check-in, **per-passenger QR boarding pass (PNG/PDF)**, **camera QR scanner**, admin dashboard / management / manifest / database audit | API `/api/**`, pages `/flightbooking/**` |

Java 17 target · Spring Boot 3.2.5 · Spring MVC · Thymeleaf · Spring JDBC · H2 · Spring Security (BCrypt) · ZXing · OpenPDF.

## Run

```powershell
.\mvnw.cmd spring-boot:run
```

Open **http://localhost:8080** (AERO) – the **FlightBooking** link in the navigation, or
**http://localhost:8080/flightbooking/**, opens the FlightBooking pages on the same server.

```powershell
.\mvnw.cmd clean test                             # full test suite (159 tests)
.\mvnw.cmd clean package                          # target\aero-flight-booking-1.0.0.jar
java -jar target\aero-flight-booking-1.0.0.jar    # same app from the jar
```

Set `PORT` to use another port (default 8080).

### Development accounts (development profile only)

| User | Password | Role |
|---|---|---|
| `admin` | `admin123` | ADMIN – AERO admin, QR verification, FlightBooking dashboard & manifest, `/api/admin/**` |
| `ganesh` | `user123` | USER – AERO bookings / My Trips |

Passwords are stored as **BCrypt** hashes (`{bcrypt}$2a$…`); plain-text passwords are rejected. These demo
accounts are seeded only into a new, empty development database – see *Production* below.

H2 console (development only): `http://localhost:8080/h2-console`, JDBC URL `jdbc:h2:file:./data/aerodb`, user `sa`, empty password.

### Accounts

| Page | Purpose |
|---|---|
| `/register` | Passenger registration (username, e-mail, password 8–72 characters with a letter and a digit) |
| `/login` | Passenger sign-in (returns to the page that asked for it, e.g. the booking review) |
| `/admin-login` | Separate staff sign-in; a non-admin account is refused and signed out |
| `/forgot-password` → `/reset-password?token=…` | Single-use reset link, valid 30 minutes, stored only as a SHA-256 hash. The answer is identical for known and unknown accounts. **Delivery** (`ACCOUNT_RESET_DELIVERY`): `smtp` e-mails the link (see *Password-reset e-mail* below); `log` writes it to the application log (development default, refused in `prod`); `none` sends nothing (production default). |
| Sign out | Every page header (POST `/logout` with CSRF) |

### Password-reset e-mail (SMTP)

```powershell
$env:ACCOUNT_RESET_DELIVERY = "smtp"
$env:APP_BASE_URL  = "https://booking.example.com"   # public address used in the link (never the request's Host header)
$env:MAIL_HOST     = "smtp.gmail.com"                # your provider's SMTP server
$env:MAIL_PORT     = "587"                           # 587 + STARTTLS (default); for 465 also set MAIL_SSL=true, MAIL_STARTTLS=false
$env:MAIL_USERNAME = "<SMTP user>"
$env:MAIL_PASSWORD = "<SMTP password or app password>"
$env:MAIL_FROM     = "no-reply@example.com"          # sender address allowed by the provider
```

Start-up fails if `smtp` is chosen without `MAIL_HOST`, `MAIL_FROM` or `APP_BASE_URL`. The mail is sent on a
background thread after the token is stored, so response time does not reveal whether an address is registered;
a delivery failure is logged without the link.

## Database (persistent)

Development uses a **file database** `./data/aerodb.mv.db` (git-ignored), so bookings, payments and accounts
survive restarts. `com.aero.config.DatabaseMigrator` runs at start-up:

* **Empty database:** creates the schema and loads the demo seed (`schema.sql`, `data.sql`,
  `flightbooking-sql/*.sql`) plus the optional git-ignored `local-data/legacy-bookings.sql` –
  *or*, if `AERO_DB_RESTORE_FROM=<file>` is set, restores an H2 `SCRIPT` backup instead.
* **Existing database:** nothing is dropped or re-seeded; only versioned migrations not yet recorded in
  `schema_version` are applied, all additive: `V3` payments, meals, seat holds, password-reset tokens, boarding
  tokens; `V4` PNR issued on payment; `V5` airports and special fares (below).
* Backup: in the H2 console run `SCRIPT TO 'local-data/db-backup-<date>.sql'`.
* `GET /api/admin/database/audit` (and *Admin → Manage → Database audit*) reports row counts, statuses and
  ten consistency checks (seat counts, duplicate active seats, seats held by cancelled/expired bookings,
  unreleased expired holds, …).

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
| 1 – API (`FlightBookingSecurityConfig`) | `/api/**` | **Signed-in user:** `/api/checkout/**`, `/api/payments/**` (own payments only), `/api/my/**`. **ADMIN:** `/api/admin/**`, direct staff booking `POST /api/bookings`, `GET /api/bookings`, `GET /api/bookings/{id}`, `POST /api/bookings/{id}/cancel`, `GET /api/flights/{id}/manifest`. **Booking owner (manage token) or ADMIN:** PNR lookup, boarding pass, cancel by PNR, check-in (the signed-in owner also qualifies). **Public:** flights, seat map, occupancy (no booking IDs), pricing, quote, `POST /api/bookings/manage`, signed payment webhooks. No credentials → **401**, wrong rights → **403** (JSON, no browser pop-up). Session cookie or HTTP Basic for staff. |
| 2 – pages (`com.aero.config.SecurityConfig`) | everything else | Public: `/`, `/flights/**`, `/track/**`, `/login`, public FlightBooking pages. ADMIN: `/admin/**`, `/flightbooking/admin.html`, `admin-manage.html`, `manifest.html`, `scanner.html`. Everything else needs sign-in; AERO check-in, cancel and the HTML/PDF boarding pass are limited to the **booking's owner or ADMIN** (someone else's PNR is answered like an unknown one). Form login, logout, CSRF on all forms. |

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
| GET | `/api/pricing` | public | Meal options and prices, tax %, booking fee, hold minutes, payment mode |
| POST | `/api/checkout/quote` | public | Server-side price for `{flightId, meals[]}` |
| POST | `/api/checkout` | signed in (rate-limited) | Hold the seats (`PENDING_PAYMENT`) and open a payment – see *Booking and payment* |
| GET | `/api/payments/{ref}` · POST `/utr`, `/cancel`, `/simulate` (test mode) | owner / ADMIN | Payment status and actions |
| POST | `/api/payments/razorpay/verify`, `/api/payments/webhook/razorpay` | owner / signed webhook | Razorpay signature verification |
| GET | `/api/my/bookings` | signed in | The user's own bookings (My Trips) |
| GET | `/api/bookings/pnr/{pnr}/boarding-pass.pdf`, `/passengers/{id}/qr.png` | owner / token / ADMIN | Boarding pass (after check-in) |
| POST | `/api/bookings` | ADMIN (rate-limited) | Direct staff booking without payment – one seat or several (see below) |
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
| POST/PUT | `/api/admin/flights`, `/api/admin/flights/{id}` | ADMIN | Add a flight, change price/times |
| GET | `/api/admin/flights/{id}/seats`, `/api/admin/passengers?q=` | ADMIN | Seat status (AVAILABLE/HELD/BOOKED) with PNR; passenger search |
| PUT | `/api/admin/meals/{code}` | ADMIN | Meal price |
| GET/POST | `/api/admin/payments`, `/api/admin/payments/{ref}/verify` | ADMIN | Payments; approve/reject a UPI transfer after checking the bank statement |
| POST | `/api/admin/boarding/scan`, `/scan-image`; GET `/lookup?pnr=` | ADMIN | Boarding-pass QR verification, manual PNR check |
| GET | `/api/admin/database/audit` | ADMIN | Database audit |

## Airports and flight search

Both flight catalogues share one airport list (`airports`). Migration `V5` added the real IATA airports used by
the FlightBooking flights – **CCU** Kolkata, **HYD** Hyderabad, **GOI** Goa (Dabolim), **PNQ** Pune, **JAI**
Jaipur – next to MAA, DEL, BOM, BLR, DXB, SIN (inserted only if missing; existing rows are never overwritten).
FlightBooking flights keep their city text and got `source_code` / `destination_code` through
`airport_city_aliases` (e.g. *Delhi* / *New Delhi* → DEL, *Bangalore* / *Bengaluru* → BLR). Flights added by
admins get their codes the same way; a city without an airport keeps NULL codes and stays searchable by name.

* Home page: FROM / TO lists built from the database (`MAA – Chennai`), the same airport cannot be both;
  one way / round trip (return date required and not before departure); travellers 1–9, cabin class and special
  fare are submitted. *Upcoming Flights* shows the next departures of both catalogues (departed flights hidden).
* `GET /flights/search` searches AERO and FlightBooking flights by airport code (a city name or `CODE – City` is
  accepted), validates the input on the server, hides departed flights and flights with fewer free seats than
  travellers, and lists return flights for round trips. *Book Now* opens the right workflow:
  `/flights/{id}/book` (AERO, instant confirmation) or `/flightbooking/flight.html?id=…` (online payment), with
  the selected fare.
* `GET /api/flights/search?source=…&destination=…` accepts a city name, another spelling or an airport code.
* Cabin class is recorded as a preference; there is no separate fare or seat inventory per cabin.

## Special fares

| Category | Discount |
|---|---|
| Regular | 0 % |
| Student | 10 % |
| Armed Forces | 10 % |
| Senior Citizen | 10 % |

* Percentages live in `fare_categories` (V5). The client only sends the category code; unknown codes are
  rejected (400). One category per booking – discounts never stack.
* The discount is a percentage of the **base ticket fare only**. Taxes are calculated on the original base fare
  and are not reduced; meals, extra baggage and fees are not discounted:
  `total = base fare − discount + meals + taxes + fee`.
* The booking stores `base_fare` (original), `fare_category`, `discount_percent`, `discount_amount` and
  `total_fare`; the payment is opened for the stored total. Client-sent prices, discounts or totals are ignored.
* Changing a percentage later never re-prices existing bookings. Bookings made before V5 keep their stored fares
  (their category columns are NULL).
* AERO bookings apply the same rule to the AERO fare (`aero_bookings.fare_category / discount_percent /
  discount_amount`).
* Eligibility (student / armed forces ID, age 60+) is not verified by the system; it has to be checked at the
  airport.

## Booking and payment

1. **Seats** – the seat map is read from the database (`AVAILABLE` / `BOOKED`; held seats are shown as booked).
2. **Passengers & meals** – one traveller per seat (1–9), meal per traveller: *No meal* ₹0, *Vegetarian* ₹250,
   *Non-vegetarian* ₹350 (editable by admins). The price panel updates live.
3. **Review** – the server computes the total: tickets − special-fare discount + meals + tax (`PRICING_TAX_PERCENT`, default 5 % of the
   ticket fare) + booking fee (`PRICING_BOOKING_FEE`, default 0). The browser total is never trusted.
4. **Confirm** (sign-in required; the selection survives the sign-in) – in **one transaction** with the flight row
   locked the seats are inserted as `PENDING_PAYMENT` with `hold_expires_at` (10 min), so nobody else can take
   them; a seat taken meanwhile rejects the whole request (409) and the seat map refreshes. A hold has **no PNR**
   yet – it is identified by its booking id and payment reference.
5. **Payment** – the booking becomes `CONFIRMED` **only** through a server-side verified payment
   (`PaymentService.applySuccess`: row lock, idempotent, amount check). **The unique PNR is generated in that same
   transaction** and shown on the confirmation page (database constraint `chk_booking_pnr_issued`: every confirmed,
   checked-in or cancelled booking has a PNR; `uq_booking_pnr` keeps PNRs unique). Staff bookings
   (`POST /api/bookings`) are confirmed – and get their PNR – immediately. A failed payment can be retried while the
   hold lasts; an expired hold is released automatically (`EXPIRED`, seats freed). A success that arrives after
   the hold expired is recorded as `REFUND_REQUIRED`, never silently confirmed.

| `PAYMENT_MODE` | Behaviour | Needs |
|---|---|---|
| `SIMULATED` (development default) | Test gateway with a TEST MODE banner that lists the missing live credentials; outcomes are signed server-side events. No real money moves and no real UPI QR is shown. Refused in the `prod` profile. | – |
| `UPI_DIRECT` | Dynamic UPI QR + `upi://pay` deep link (GPay / PhonePe / Paytm / any UPI app) with the exact amount and the payment reference as note and transaction reference. The passenger submits the 12-digit UTR; an **admin must verify it against the bank statement** (*Admin → Manage → Payments*) before the booking is confirmed – plain UPI has no callback. Hold extended to 30 min while awaiting verification. | `PAYMENT_UPI_VPA` (merchant UPI ID), `PAYMENT_UPI_PAYEE_NAME`, optional `PAYMENT_UPI_MCC` (merchant category code, 4511 = airlines) |
| `RAZORPAY` | Razorpay Checkout (UPI, cards…). Order created server-side; success requires a valid `razorpay_signature` **and** a server fetch of the payment (captured, same order, same amount); the signed `payment.captured` / `order.paid` / `payment.failed` webhook (`/api/payments/webhook/razorpay`) is processed idempotently, so a customer who closes the browser after paying is still confirmed. The payment page also shows a **dynamic Razorpay UPI QR code** (Razorpay QR Codes API: `upi_qr`, single use, fixed to the server-calculated amount, closed when the seat hold ends) that any UPI app can scan; it is confirmed **only** by the signed `qr_code.credited` webhook (amount checked in paise), never by the browser. A second payment for an already paid attempt is recorded as `REFUND_REQUIRED`. If the QR Codes feature is not enabled on the account, only Checkout is offered. | `RAZORPAY_KEY_ID`, `RAZORPAY_KEY_SECRET`, `RAZORPAY_WEBHOOK_SECRET`, `APP_BASE_URL` (public HTTPS); in the Razorpay dashboard → Webhooks: URL `<APP_BASE_URL>/api/payments/webhook/razorpay`, events `payment.captured`, `payment.failed`, `order.paid`, `qr_code.credited`, same secret; the **QR Codes** feature enabled on the Razorpay account (`RAZORPAY_UPI_QR=false` turns the QR off) |
| `DISABLED` (production default) | Checkout refused | – |

No merchant UPI ID or gateway key is included in this repository. **Admin → Manage → Payment setup**
(`GET /api/admin/payments/config`) shows what is configured and what is missing (secrets only as set / missing)
and, in Razorpay mode, a *Test Razorpay API keys* button (`POST /api/admin/payments/razorpay/check`).

## Boarding pass and QR scanner (FlightBooking)

* **Every boarding-pass QR code (FlightBooking and AERO, HTML and PDF) holds a ticket verification URL**
  `<APP_BASE_URL>/bp/{token}`. Any phone camera opens it: a public, read-only page shows **VALID** or **INVALID**
  (already used, cancelled, flight departed, not checked in, unknown) with passenger name, PNR, flight, from/to,
  date, seat and boarding status – no e-mail, phone or other booking data. The page is `no-store`, `noindex` and
  rate-limited (30 lookups per minute per address). Signed-in admins see a **Confirm boarding** button
  (POST with CSRF); everyone else can only look.
* Set `APP_BASE_URL` to the public **HTTPS** address of the app (e.g. `https://booking.example.com`). Without it
  the QR uses the address the page was opened with (e.g. `http://localhost:8080`), which a phone cannot open.
* The gate scanners accept both the URL and the bare token (older passes).

* After check-in each passenger gets a unique boarding token `FBP-` + 24 random characters; **My Trips / Manage
  booking** show a QR per passenger, a PDF with every passenger (one page each) and an **individual PDF per
  passenger** (`/api/bookings/pnr/{pnr}/passengers/{id}/boarding-pass.pdf`). Each pass shows passenger name, PNR,
  flight number, from/to, travel date, departure/arrival, seat, meal, check-in time, **boarding status**
  (`NOT YET BOARDED` / `BOARDED hh:mm` after the gate scan) and the QR code.
* **Admin → QR scanner** (`/flightbooking/scanner.html`): live camera scan (`getUserMedia`; decoded by the browser's
  BarcodeDetector or, where missing, frames are decoded on the server with ZXing), image upload, typed code, or
  manual PNR check. Browsers allow the camera only on `localhost` or HTTPS; opened over `http://<LAN-IP>` the page
  explains this and offers the alternatives (phone camera app, photo upload, typed code, PNR). Results: **VALID** (`VERIFIED`, recorded with time and admin), `ALREADY_VERIFIED` on a
  repeated scan, **INVALID** for unknown codes, `REJECTED` for cancelled / not checked-in / departed. AERO codes
  (`AERO-BP-…`) are accepted by the same scanner. The camera needs `localhost` or HTTPS.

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

When a new, empty development database is created, `DatabaseMigrator` also loads `./local-data/legacy-bookings.sql`
(if present) after the seed data (`aero.db.local-import`). The
`local-data/` folder is git-ignored because it can hold real personal data (it is used to carry the bookings of
the former separate FlightBooking app into the unified app). Tests never load it
(`src/test/resources/config/application.properties`).

## AERO boarding pass, QR code and gate verification

* After check-in: **My Trips → Boarding Pass** (HTML with QR) and **PDF** (`/boarding-pass/{pnr}/pdf`, one page per passenger).
* The QR code holds the ticket verification URL `<APP_BASE_URL>/bp/AERO-BP-{PNR}-{8 chars}` (see above).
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

In `prod` the migrator creates an empty database with the schema only (no demo data or accounts) and applies
pending migrations; existing data is never dropped (`DB_AUTO_MIGRATE=false` to manage the schema yourself).
Payments are `DISABLED` until `PAYMENT_MODE` and its credentials are set; password-reset links are not delivered
until e-mail is configured. Take a backup before upgrading.

**Not yet production-ready** – see *Known limitations*.

## Known limitations

* Only H2 is configured and tested. Another database needs a driver dependency and script adaptation.
* Real payments need merchant credentials (see *Booking and payment*). Exercised here: `SIMULATED`, `UPI_DIRECT`
  with a test VPA, and `RAZORPAY` against a local fake of the Razorpay API (real HTTP client, real HMAC signatures,
  real webhook endpoint) – not against Razorpay's servers.
* SMTP delivery was tested against a local SMTP server; a real provider (TLS, authentication) still has to be tried
  with your account.
* The AERO booking `AEROR3SBLX` created before ownership checks has no owner (`user_id` NULL); only admins can manage it.
* HTTPS must be provided (reverse proxy or `SSL_ENABLED` with a real certificate); it is not tested here.
* Rate limits and the default manage-token secret are per instance (in memory). With several instances set
  `MANAGE_TOKEN_SECRET` and rate-limit at the proxy/gateway.
* AERO PNRs created before this version keep the old 6-hex format.
* Special-fare eligibility is not verified online (no ID upload); airport staff must check it.
* Tests run on JDK 25 locally; Mockito inline mocking is not available there with Spring Boot 3.2.5, so fault
  injection uses an H2 trigger instead.
