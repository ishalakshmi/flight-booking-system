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
