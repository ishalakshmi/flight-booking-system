-- ============================================================
-- Flight Booking System – Sample Data
-- ============================================================
-- Execution order guaranteed by Spring Boot: schema.sql first, then data.sql.
-- IDs are GENERATED ALWAYS AS IDENTITY, so we never hard-code them.
-- bookings reference flights via subquery on flight_number (stable, UNIQUE).
-- occupancy references bookings via subquery on email + flight_number (stable).
-- ============================================================

-- ── 1. Flights ───────────────────────────────────────────────
INSERT INTO flights (flight_number, source, destination, departure_time, arrival_time, total_seats, available_seats, price) VALUES
    ('AI101', 'Mumbai',    'Delhi',     '2027-01-10 06:00:00', '2027-01-10 08:00:00', 180, 175, 4500.00),
    ('AI202', 'Delhi',     'Bangalore', '2027-01-10 09:30:00', '2027-01-10 12:00:00', 180, 179, 5200.00),
    ('AI303', 'Bangalore', 'Chennai',   '2027-01-10 13:00:00', '2027-01-10 14:15:00', 120, 119, 2800.00),
    ('AI404', 'Chennai',   'Kolkata',   '2027-01-10 15:00:00', '2027-01-10 17:30:00', 150, 149, 3900.00),
    ('AI505', 'Kolkata',   'Mumbai',    '2027-01-10 18:00:00', '2027-01-10 20:30:00', 160, 159, 4100.00);

-- ── 2. Bookings (flight_id resolved by flight_number subquery) ──
INSERT INTO bookings (passenger_name, email, phone, flight_id, seat_number, booking_status, booking_time, checkin_status) VALUES
    ('Aarav Sharma',   'aarav.sharma@email.com',   '9876543210', (SELECT flight_id FROM flights WHERE flight_number = 'AI101'), '12A', 'CONFIRMED',  '2026-12-01 10:00:00', 'NOT_CHECKED_IN'),
    ('Priya Mehta',    'priya.mehta@email.com',    '9876543211', (SELECT flight_id FROM flights WHERE flight_number = 'AI202'), '5B',  'CONFIRMED',  '2026-12-02 11:30:00', 'NOT_CHECKED_IN'),
    ('Rohan Verma',    'rohan.verma@email.com',    '9876543212', (SELECT flight_id FROM flights WHERE flight_number = 'AI303'), '8C',  'CONFIRMED',  '2026-12-03 09:15:00', 'NOT_CHECKED_IN'),
    ('Sneha Pillai',   'sneha.pillai@email.com',   '9876543213', (SELECT flight_id FROM flights WHERE flight_number = 'AI404'), '3D',  'CONFIRMED',  '2026-12-04 14:00:00', 'NOT_CHECKED_IN'),
    ('Karan Joshi',    'karan.joshi@email.com',    '9876543214', (SELECT flight_id FROM flights WHERE flight_number = 'AI505'), '7E',  'CONFIRMED',  '2026-12-05 08:45:00', 'NOT_CHECKED_IN');

-- ── 3. Occupancy (both FKs resolved by subquery – no assumed IDs) ─
INSERT INTO occupancy (flight_id, seat_number, booking_id) VALUES
    (
        (SELECT flight_id  FROM flights  WHERE flight_number = 'AI101'),
        '12A',
        (SELECT booking_id FROM bookings WHERE email = 'aarav.sharma@email.com'  AND flight_id = (SELECT flight_id FROM flights WHERE flight_number = 'AI101'))
    ),
    (
        (SELECT flight_id  FROM flights  WHERE flight_number = 'AI202'),
        '5B',
        (SELECT booking_id FROM bookings WHERE email = 'priya.mehta@email.com'   AND flight_id = (SELECT flight_id FROM flights WHERE flight_number = 'AI202'))
    ),
    (
        (SELECT flight_id  FROM flights  WHERE flight_number = 'AI303'),
        '8C',
        (SELECT booking_id FROM bookings WHERE email = 'rohan.verma@email.com'   AND flight_id = (SELECT flight_id FROM flights WHERE flight_number = 'AI303'))
    ),
    (
        (SELECT flight_id  FROM flights  WHERE flight_number = 'AI404'),
        '3D',
        (SELECT booking_id FROM bookings WHERE email = 'sneha.pillai@email.com'  AND flight_id = (SELECT flight_id FROM flights WHERE flight_number = 'AI404'))
    ),
    (
        (SELECT flight_id  FROM flights  WHERE flight_number = 'AI505'),
        '7E',
        (SELECT booking_id FROM bookings WHERE email = 'karan.joshi@email.com'   AND flight_id = (SELECT flight_id FROM flights WHERE flight_number = 'AI505'))
    );
