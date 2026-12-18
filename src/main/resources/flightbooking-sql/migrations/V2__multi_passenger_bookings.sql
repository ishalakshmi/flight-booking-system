-- ============================================================
-- FlightBooking migration V2 – multi-passenger bookings
-- ============================================================
-- For an EXISTING persistent FlightBooking database (the development
-- in-memory database does not need it: schema.sql/data.sql already contain
-- these changes). Run once, after a backup, before starting the new version.
--
-- Safe by design:
--   * only ADDS a column, a table and indexes – nothing is dropped or renamed;
--   * copies each existing booking's passenger/seat/check-in into `passengers`
--     without changing the booking row (single-seat clients keep working);
--   * can be re-run: every step is guarded (IF NOT EXISTS / NOT EXISTS / IS NULL).
-- Written for H2 2.x; for another database adapt the IDENTITY / IF NOT EXISTS syntax.
-- ============================================================

ALTER TABLE bookings ADD COLUMN IF NOT EXISTS total_fare DECIMAL(10, 2);

CREATE TABLE IF NOT EXISTS passengers (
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

CREATE INDEX IF NOT EXISTS idx_passengers_booking ON passengers (booking_id);
CREATE INDEX IF NOT EXISTS idx_passengers_flight ON passengers (flight_id);

INSERT INTO passengers (booking_id, flight_id, passenger_name, seat_number, checkin_status, checkin_time)
SELECT b.booking_id, b.flight_id, b.passenger_name, b.seat_number, b.checkin_status, b.checkin_time
FROM bookings b
WHERE NOT EXISTS (SELECT 1 FROM passengers p WHERE p.booking_id = b.booking_id);

UPDATE bookings b
SET total_fare = (SELECT f.price FROM flights f WHERE f.flight_id = b.flight_id)
WHERE b.total_fare IS NULL;

-- Verification (expect 0 rows): bookings without a passenger row
-- SELECT b.booking_id FROM bookings b WHERE NOT EXISTS (SELECT 1 FROM passengers p WHERE p.booking_id = b.booking_id);
