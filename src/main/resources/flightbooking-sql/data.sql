-- ============================================================
-- Flight Booking System - Sample Data
-- ============================================================
-- All foreign key references use subqueries on UNIQUE columns
-- so this script works correctly on every application restart.
-- ============================================================

-- 1. Flights
INSERT INTO flights (flight_number, source, destination, departure_time, arrival_time, total_seats, available_seats, price) VALUES
    ('AI101', 'Mumbai',    'Delhi',     '2027-01-10 06:00:00', '2027-01-10 08:00:00', 180, 180, 4500.00),
    ('AI202', 'Delhi',     'Bangalore', '2027-01-10 09:30:00', '2027-01-10 12:00:00', 180, 180, 5200.00),
    ('AI303', 'Bangalore', 'Chennai',   '2027-01-10 13:00:00', '2027-01-10 14:15:00', 120, 120, 2800.00),
    ('AI404', 'Chennai',   'Kolkata',   '2027-01-10 15:00:00', '2027-01-10 17:30:00', 150, 150, 3900.00),
    ('AI505', 'Kolkata',   'Mumbai',    '2027-01-10 18:00:00', '2027-01-10 20:30:00', 160, 160, 4100.00);

-- 2. Bookings (flight_id resolved by flight_number subquery - never hardcoded)
INSERT INTO bookings (passenger_name, email, phone, flight_id, seat_number, booking_status, booking_time, checkin_status) VALUES
    ('Arun Kumar',   'arun@gmail.com',   '9876543210', (SELECT flight_id FROM flights WHERE flight_number = 'AI101'), 'A1', 'CONFIRMED', CURRENT_TIMESTAMP, 'NOT_CHECKED_IN'),
    ('Priya Sharma', 'priya@gmail.com',  '9876543211', (SELECT flight_id FROM flights WHERE flight_number = 'AI202'), 'A2', 'CONFIRMED', CURRENT_TIMESTAMP, 'NOT_CHECKED_IN'),
    ('Rahul Raj',    'rahul@gmail.com',  '9876543212', (SELECT flight_id FROM flights WHERE flight_number = 'AI303'), 'B1', 'CONFIRMED', CURRENT_TIMESTAMP, 'NOT_CHECKED_IN'),
    ('Sneha Devi',   'sneha@gmail.com',  '9876543213', (SELECT flight_id FROM flights WHERE flight_number = 'AI404'), 'B2', 'CONFIRMED', CURRENT_TIMESTAMP, 'NOT_CHECKED_IN'),
    ('Vijay Kumar',  'vijay@gmail.com',  '9876543214', (SELECT flight_id FROM flights WHERE flight_number = 'AI505'), 'C1', 'CONFIRMED', CURRENT_TIMESTAMP, 'NOT_CHECKED_IN');

-- 3. Occupancy (both FKs resolved via booking join - no hardcoded IDs)
INSERT INTO occupancy (flight_id, seat_number, booking_id)
SELECT b.flight_id, b.seat_number, b.booking_id
FROM bookings b
WHERE b.email IN ('arun@gmail.com', 'priya@gmail.com', 'rahul@gmail.com', 'sneha@gmail.com', 'vijay@gmail.com');

-- 4. Decrement available_seats for the 5 seeded bookings (use flight_number, not id)
UPDATE flights
SET available_seats = available_seats - 1
WHERE flight_number IN ('AI101', 'AI202', 'AI303', 'AI404', 'AI505');

-- ============================================================
-- Phase 4 additions (existing rows above are left untouched)
-- ============================================================

-- 5. Booking references (PNR) for the seeded bookings, then enforce NOT NULL.
--    New bookings get a generated 6-character PNR from BookingService.
UPDATE bookings SET pnr = 'KM4R7T' WHERE email = 'arun@gmail.com';
UPDATE bookings SET pnr = 'PS8D2W' WHERE email = 'priya@gmail.com';
UPDATE bookings SET pnr = 'RR3B6N' WHERE email = 'rahul@gmail.com';
UPDATE bookings SET pnr = 'SD5C9Q' WHERE email = 'sneha@gmail.com';
UPDATE bookings SET pnr = 'VK2F8H' WHERE email = 'vijay@gmail.com';
ALTER TABLE bookings ALTER COLUMN pnr SET NOT NULL;

-- 6. Cabin layouts. Flights default to 'ABC-DEF' (6 abreast); the 120-seat and
--    160-seat aircraft use a 4-abreast 'AB-CD' cabin (30 and 40 full rows).
UPDATE flights SET seat_layout = 'AB-CD' WHERE flight_number IN ('AI303', 'AI505');

-- 7. Demo flights scheduled relative to application start-up so time-based
--    rules (check-in window, departed flights) can be exercised manually.
--      AI606 departs in 24 h      -> check-in window open
--      AI707 departed 2 h ago     -> booking / cancellation / check-in rejected
--      AI808 departs in 30 min    -> inside the final hour, check-in closed
INSERT INTO flights (flight_number, source, destination, departure_time, arrival_time, total_seats, available_seats, price, seat_layout) VALUES
    ('AI606', 'Hyderabad', 'Goa',       DATEADD('HOUR', 24, LOCALTIMESTAMP(0)),   DATEADD('MINUTE', 1530, LOCALTIMESTAMP(0)), 180, 180, 3600.00, 'ABC-DEF'),
    ('AI707', 'Pune',      'Jaipur',    DATEADD('HOUR', -2, LOCALTIMESTAMP(0)),   DATEADD('MINUTE', -30, LOCALTIMESTAMP(0)),  120, 120, 4300.00, 'AB-CD'),
    ('AI808', 'Goa',       'Hyderabad', DATEADD('MINUTE', 30, LOCALTIMESTAMP(0)), DATEADD('MINUTE', 120, LOCALTIMESTAMP(0)),  180, 180, 3700.00, 'ABC-DEF');

-- ============================================================
-- Multi-passenger bookings (existing rows above are left untouched)
-- ============================================================

-- 8. Every existing booking becomes a one-passenger booking: copy its
--    passenger, seat and check-in state into `passengers` (non-destructive).
INSERT INTO passengers (booking_id, flight_id, passenger_name, seat_number, checkin_status, checkin_time)
SELECT b.booking_id, b.flight_id, b.passenger_name, b.seat_number, b.checkin_status, b.checkin_time
FROM bookings b
WHERE NOT EXISTS (SELECT 1 FROM passengers p WHERE p.booking_id = b.booking_id);

-- 9. Fare of existing bookings = flight price x 1 passenger.
UPDATE bookings b
SET total_fare = (SELECT f.price FROM flights f WHERE f.flight_id = b.flight_id)
WHERE b.total_fare IS NULL;
