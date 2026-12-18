-- ============================================================
-- V5 – shared airport list for both catalogues + special fares
-- ============================================================
-- Additive and non-destructive:
--  * new airports are inserted only when the code does not exist yet
--    (an existing row is never overwritten, no duplicates are possible:
--    airports.code is the primary key);
--  * FlightBooking flights keep their city text (source / destination) and
--    get the matching IATA code in new columns, so city searches still work;
--  * bookings get new fare-category columns. Existing rows are left NULL
--    ("booked before special fares existed"): their stored fares, totals
--    and payments are not touched.

-- ── 1. airports used by the FlightBooking flights ────────────
-- Real IATA codes, official airport names and published coordinates.
-- Terminal is left NULL (not known here; the column is optional).
INSERT INTO airports (code, name, city, country, terminal, timezone, latitude, longitude)
SELECT 'CCU', 'Netaji Subhas Chandra Bose International Airport', 'Kolkata', 'India', NULL, 'Asia/Kolkata', 22.6547, 88.4467
WHERE NOT EXISTS (SELECT 1 FROM airports WHERE code = 'CCU');
INSERT INTO airports (code, name, city, country, terminal, timezone, latitude, longitude)
SELECT 'HYD', 'Rajiv Gandhi International Airport', 'Hyderabad', 'India', NULL, 'Asia/Kolkata', 17.2403, 78.4294
WHERE NOT EXISTS (SELECT 1 FROM airports WHERE code = 'HYD');
INSERT INTO airports (code, name, city, country, terminal, timezone, latitude, longitude)
SELECT 'GOI', 'Goa International Airport (Dabolim)', 'Goa', 'India', NULL, 'Asia/Kolkata', 15.3808, 73.8314
WHERE NOT EXISTS (SELECT 1 FROM airports WHERE code = 'GOI');
INSERT INTO airports (code, name, city, country, terminal, timezone, latitude, longitude)
SELECT 'PNQ', 'Pune International Airport', 'Pune', 'India', NULL, 'Asia/Kolkata', 18.5821, 73.9197
WHERE NOT EXISTS (SELECT 1 FROM airports WHERE code = 'PNQ');
INSERT INTO airports (code, name, city, country, terminal, timezone, latitude, longitude)
SELECT 'JAI', 'Jaipur International Airport', 'Jaipur', 'India', NULL, 'Asia/Kolkata', 26.8242, 75.8122
WHERE NOT EXISTS (SELECT 1 FROM airports WHERE code = 'JAI');

-- ── 2. city names -> airport code ────────────────────────────
-- FlightBooking stores city text, sometimes spelt differently from the
-- airport's city ("Delhi" / "New Delhi", "Bangalore" / "Bengaluru").
CREATE TABLE IF NOT EXISTS airport_city_aliases (
    alias        VARCHAR(100) PRIMARY KEY,      -- stored lower-case
    airport_code VARCHAR(10)  NOT NULL,
    CONSTRAINT fk_alias_airport FOREIGN KEY (airport_code) REFERENCES airports (code)
);

-- Only for airports that exist: a database created without the demo seed
-- (production profile) has no MAA / DEL / BOM / BLR / DXB / SIN rows yet.
-- Existing aliases are kept as they are.
INSERT INTO airport_city_aliases (alias, airport_code)
SELECT v.alias, v.airport_code
FROM (VALUES
    ('chennai', 'MAA'), ('madras', 'MAA'),
    ('delhi', 'DEL'), ('new delhi', 'DEL'),
    ('mumbai', 'BOM'), ('bombay', 'BOM'),
    ('bangalore', 'BLR'), ('bengaluru', 'BLR'),
    ('kolkata', 'CCU'), ('calcutta', 'CCU'),
    ('hyderabad', 'HYD'),
    ('goa', 'GOI'),
    ('pune', 'PNQ'),
    ('jaipur', 'JAI'),
    ('dubai', 'DXB'),
    ('singapore', 'SIN')) AS v (alias, airport_code)
WHERE EXISTS (SELECT 1 FROM airports a WHERE a.code = v.airport_code)
  AND NOT EXISTS (SELECT 1 FROM airport_city_aliases x WHERE x.alias = v.alias);

-- ── 3. FlightBooking flights: airport codes ──────────────────
ALTER TABLE flights ADD COLUMN IF NOT EXISTS source_code      VARCHAR(10);
ALTER TABLE flights ADD COLUMN IF NOT EXISTS destination_code VARCHAR(10);
ALTER TABLE flights ADD CONSTRAINT IF NOT EXISTS fk_flight_source_airport
    FOREIGN KEY (source_code) REFERENCES airports (code);
ALTER TABLE flights ADD CONSTRAINT IF NOT EXISTS fk_flight_destination_airport
    FOREIGN KEY (destination_code) REFERENCES airports (code);

UPDATE flights f SET source_code =
    (SELECT a.airport_code FROM airport_city_aliases a WHERE a.alias = LOWER(TRIM(f.source)))
WHERE f.source_code IS NULL;
UPDATE flights f SET destination_code =
    (SELECT a.airport_code FROM airport_city_aliases a WHERE a.alias = LOWER(TRIM(f.destination)))
WHERE f.destination_code IS NULL;

CREATE INDEX IF NOT EXISTS idx_flights_route_codes ON flights (source_code, destination_code);

-- ── 4. special fares ─────────────────────────────────────────
-- The discount is a percentage of the base ticket fare only (taxes, meals and
-- fees are not discounted). One category per booking; discounts never stack.
CREATE TABLE IF NOT EXISTS fare_categories (
    code             VARCHAR(20)  PRIMARY KEY,
    label            VARCHAR(60)  NOT NULL,
    discount_percent DECIMAL(5,2) NOT NULL,
    eligibility_note VARCHAR(200),
    sort_order       INT          NOT NULL DEFAULT 0,
    active           BOOLEAN      NOT NULL DEFAULT TRUE,
    CONSTRAINT chk_fare_discount CHECK (discount_percent >= 0 AND discount_percent < 100)
);

INSERT INTO fare_categories (code, label, discount_percent, eligibility_note, sort_order)
SELECT 'REGULAR', 'Regular', 0, NULL, 1
WHERE NOT EXISTS (SELECT 1 FROM fare_categories WHERE code = 'REGULAR');
INSERT INTO fare_categories (code, label, discount_percent, eligibility_note, sort_order)
SELECT 'STUDENT', 'Student', 10, 'Valid student ID required at check-in.', 2
WHERE NOT EXISTS (SELECT 1 FROM fare_categories WHERE code = 'STUDENT');
INSERT INTO fare_categories (code, label, discount_percent, eligibility_note, sort_order)
SELECT 'ARMED_FORCES', 'Armed Forces', 10, 'Valid armed forces ID required at check-in.', 3
WHERE NOT EXISTS (SELECT 1 FROM fare_categories WHERE code = 'ARMED_FORCES');
INSERT INTO fare_categories (code, label, discount_percent, eligibility_note, sort_order)
SELECT 'SENIOR', 'Senior Citizen', 10, 'Proof of age (60+) required at check-in.', 4
WHERE NOT EXISTS (SELECT 1 FROM fare_categories WHERE code = 'SENIOR');

-- ── 5. bookings: fare category snapshot ──────────────────────
-- base_fare (V3) stays the ORIGINAL ticket fare before any discount.
-- discount_percent / discount_amount are copied at booking time, so a later
-- change to fare_categories never alters an existing booking.
ALTER TABLE bookings ADD COLUMN IF NOT EXISTS fare_category    VARCHAR(20);
ALTER TABLE bookings ADD COLUMN IF NOT EXISTS discount_percent DECIMAL(5,2);
ALTER TABLE bookings ADD COLUMN IF NOT EXISTS discount_amount  DECIMAL(10,2);
ALTER TABLE bookings ADD CONSTRAINT IF NOT EXISTS fk_booking_fare_category
    FOREIGN KEY (fare_category) REFERENCES fare_categories (code);

-- AERO bookings (confirmed at once, no online payment): same fare-category
-- snapshot. total_amount stays the amount charged; existing rows stay NULL.
ALTER TABLE aero_bookings ADD COLUMN IF NOT EXISTS fare_category    VARCHAR(20);
ALTER TABLE aero_bookings ADD COLUMN IF NOT EXISTS discount_percent DECIMAL(5,2);
ALTER TABLE aero_bookings ADD COLUMN IF NOT EXISTS discount_amount  DECIMAL(10,2);
ALTER TABLE aero_bookings ADD CONSTRAINT IF NOT EXISTS fk_aero_booking_fare_category
    FOREIGN KEY (fare_category) REFERENCES fare_categories (code);
