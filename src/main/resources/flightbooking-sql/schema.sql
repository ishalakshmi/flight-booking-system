-- ============================================================
-- Flight Booking System – Schema
-- ============================================================

-- Drop in reverse dependency order so restarts don't fail
-- (development only: the in-memory database is rebuilt on every start; the
-- prod profile never runs this script – see migrations/ for persistent DBs)
DROP TABLE IF EXISTS passengers;
DROP TABLE IF EXISTS occupancy;
DROP TABLE IF EXISTS bookings;
DROP TABLE IF EXISTS flights;

-- ── flights ──────────────────────────────────────────────────
CREATE TABLE flights (
    flight_id       BIGINT          GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    flight_number   VARCHAR(10)     NOT NULL UNIQUE,
    source          VARCHAR(100)    NOT NULL,
    destination     VARCHAR(100)    NOT NULL,
    departure_time  TIMESTAMP       NOT NULL,
    arrival_time    TIMESTAMP       NOT NULL,
    total_seats     INT             NOT NULL CHECK (total_seats > 0),
    available_seats INT             NOT NULL CHECK (available_seats >= 0),
    price           DECIMAL(10, 2)  NOT NULL CHECK (price >= 0),
    -- Phase 4: cabin layout used to build the seat map.
    -- Letter groups separated by '-' (each '-' is an aisle), e.g.
    --   'ABC-DEF' = 6 abreast narrow-body, 'AB-CD' = 4 abreast regional.
    -- Seat numbers are <column letter><row number>, e.g. A1, F30.
    seat_layout     VARCHAR(20)     NOT NULL DEFAULT 'ABC-DEF',
    CONSTRAINT chk_available_le_total CHECK (available_seats <= total_seats)
);

-- ── bookings ─────────────────────────────────────────────────
CREATE TABLE bookings (
    booking_id      BIGINT          GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    passenger_name  VARCHAR(150)    NOT NULL,
    email           VARCHAR(255)    NOT NULL,
    phone           VARCHAR(20)     NOT NULL,
    flight_id       BIGINT          NOT NULL,
    seat_number     VARCHAR(10)     NOT NULL,
    booking_status  VARCHAR(20)     NOT NULL DEFAULT 'CONFIRMED',
    booking_time    TIMESTAMP       NOT NULL DEFAULT CURRENT_TIMESTAMP,
    checkin_status  VARCHAR(20)     NOT NULL DEFAULT 'NOT_CHECKED_IN',
    -- Phase 4 columns
    pnr             VARCHAR(10),                 -- booking reference; set NOT NULL in data.sql after seeding
    cancelled_at    TIMESTAMP,                   -- set when booking_status becomes CANCELLED
    checkin_time    TIMESTAMP,                   -- set when checkin_status becomes CHECKED_IN
    -- Multi-passenger bookings: price x passengers at booking time.
    -- passenger_name / seat_number above hold the LEAD passenger (first seat)
    -- so single-seat clients keep working; every passenger is in `passengers`.
    total_fare      DECIMAL(10, 2),
    CONSTRAINT fk_booking_flight FOREIGN KEY (flight_id) REFERENCES flights (flight_id),
    CONSTRAINT uq_booking_pnr UNIQUE (pnr),
    CONSTRAINT chk_booking_status CHECK (booking_status IN ('CONFIRMED', 'CANCELLED')),
    CONSTRAINT chk_checkin_status CHECK (checkin_status IN ('NOT_CHECKED_IN', 'CHECKED_IN'))
);

CREATE INDEX idx_bookings_flight ON bookings (flight_id);

-- ── occupancy ────────────────────────────────────────────────
-- Prevents two bookings from claiming the same seat on the same flight
CREATE TABLE occupancy (
    occupancy_id    BIGINT  GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    flight_id       BIGINT  NOT NULL,
    seat_number     VARCHAR(10) NOT NULL,
    booking_id      BIGINT  NOT NULL,
    CONSTRAINT fk_occupancy_flight   FOREIGN KEY (flight_id)  REFERENCES flights  (flight_id),
    CONSTRAINT fk_occupancy_booking  FOREIGN KEY (booking_id) REFERENCES bookings (booking_id),
    -- A seat on a given flight can only appear once
    CONSTRAINT uq_flight_seat UNIQUE (flight_id, seat_number)
);

-- ── passengers ───────────────────────────────────────────────
-- One row per traveller. A booking (one PNR) has 1..9 passengers, each with
-- their own seat and check-in status. occupancy still holds one row per seat.
CREATE TABLE passengers (
    passenger_id    BIGINT          GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    booking_id      BIGINT          NOT NULL,
    flight_id       BIGINT          NOT NULL,
    passenger_name  VARCHAR(150)    NOT NULL,
    seat_number     VARCHAR(10)     NOT NULL,
    checkin_status  VARCHAR(20)     NOT NULL DEFAULT 'NOT_CHECKED_IN',
    checkin_time    TIMESTAMP,
    CONSTRAINT fk_passenger_booking FOREIGN KEY (booking_id) REFERENCES bookings (booking_id),
    CONSTRAINT fk_passenger_flight  FOREIGN KEY (flight_id)  REFERENCES flights  (flight_id),
    CONSTRAINT uq_passenger_booking_seat UNIQUE (booking_id, seat_number),
    CONSTRAINT chk_passenger_checkin CHECK (checkin_status IN ('NOT_CHECKED_IN', 'CHECKED_IN'))
);

CREATE INDEX idx_passengers_booking ON passengers (booking_id);
CREATE INDEX idx_passengers_flight ON passengers (flight_id);
