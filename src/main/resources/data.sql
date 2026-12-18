-- DEVELOPMENT demo accounts only (admin/admin123, ganesh/user123). Passwords are
-- stored as BCrypt hashes, never in plain text. The prod profile does not load
-- this file; production admins come from AERO_ADMIN_USERNAME / AERO_ADMIN_PASSWORD.
INSERT INTO users (username, password, full_name, email, role) VALUES
('admin', '{bcrypt}$2a$10$5Z25BebYdIB8weV5v1Gao.PnFqrErAx/.4IaOG0oOunHhnDTzicV6', 'AERO Operations Admin', 'admin@aero.internal', 'ADMIN'),
('ganesh', '{bcrypt}$2a$10$p5P7VV6ldrFHWC1dytU0R.dqW3gEQcTUybXVESB0UWWngR0wzJ3wO', 'Ganesh Kumar', 'ganesh@example.com', 'USER');

INSERT INTO airports (code, name, city, country, terminal, timezone, latitude, longitude) VALUES
('MAA', 'Chennai International Airport', 'Chennai', 'India', 'T1 / T2', 'Asia/Kolkata', 12.9941, 80.1709),
('DEL', 'Indira Gandhi International Airport', 'New Delhi', 'India', 'T3', 'Asia/Kolkata', 28.5562, 77.1000),
('BOM', 'Chhatrapati Shivaji Maharaj Intl', 'Mumbai', 'India', 'T2', 'Asia/Kolkata', 19.0896, 72.8656),
('BLR', 'Kempegowda International Airport', 'Bengaluru', 'India', 'T2', 'Asia/Kolkata', 13.1986, 77.7066),
('DXB', 'Dubai International Airport', 'Dubai', 'UAE', 'T3', 'Asia/Dubai', 25.2532, 55.3657),
('SIN', 'Singapore Changi Airport', 'Singapore', 'Singapore', 'T3', 'Asia/Singapore', 1.3644, 103.9915);

INSERT INTO aircraft (registration, manufacturer, model, capacity, engine_type, fuel_capacity_liters, fuel_efficiency_note) VALUES
('VT-AER1', 'Airbus', 'A320neo', 180, 'CFM LEAP-1A', 26730, 'Static specification — ~2.4 L/100 pax-km (est.)'),
('VT-AER2', 'Boeing', '737 MAX 8', 189, 'CFM LEAP-1B', 25816, 'Static specification — ~2.5 L/100 pax-km (est.)'),
('VT-AER3', 'Airbus', 'A350-900', 300, 'Rolls-Royce Trent XWB', 141000, 'Static specification — ~2.9 L/100 pax-km (est.)');

INSERT INTO aero_flights (flight_number, airline, aircraft_id, origin_code, destination_code, depart_at, arrive_at, gate, fare, capacity, status, cabin_baggage_kg, checked_baggage_kg, extra_baggage_rate_per_kg, baggage_allowance) VALUES
('AERO101', 'AERO Airways', 1, 'MAA', 'DEL', DATEADD('HOUR', 3, CURRENT_TIMESTAMP), DATEADD('HOUR', 6, CURRENT_TIMESTAMP), 'A04', 5400.00, 30, 'ON_TIME', 7, 25, 450.00, '7 kg Cabin + 25 kg Check-in'),
('AERO202', 'AERO Airways', 2, 'MAA', 'BLR', DATEADD('MINUTE', 30, CURRENT_TIMESTAMP), DATEADD('HOUR', 2, CURRENT_TIMESTAMP), 'B02', 2800.00, 30, 'BOARDING', 7, 15, 400.00, '7 kg Cabin + 15 kg Check-in'),
('AERO303', 'AERO Airways', 3, 'DEL', 'DXB', DATEADD('HOUR', 24, CURRENT_TIMESTAMP), DATEADD('HOUR', 28, CURRENT_TIMESTAMP), 'C11', 14500.00, 30, 'SCHEDULED', 7, 30, 600.00, '7 kg Cabin + 30 kg Check-in'),
('AERO404', 'AERO Airways', 1, 'BOM', 'SIN', DATEADD('HOUR', 48, CURRENT_TIMESTAMP), DATEADD('HOUR', 54, CURRENT_TIMESTAMP), 'D08', 18200.00, 30, 'SCHEDULED', 7, 30, 600.00, '7 kg Cabin + 30 kg Check-in');

INSERT INTO meals (name, category, description, price, ingredients, available, image_url) VALUES
('South Indian Veg Thali', 'VEGETARIAN', 'Sambar rice, curd rice, poriyal & Mysore pak', 350.00, 'Rice, Lentils, Vegetables, Ghee', TRUE, '/images/veg-meal.svg'),
('Classic Chicken Biryani', 'NON-VEGETARIAN', 'Hyderabadi spiced chicken biryani with raita', 480.00, 'Basmati Rice, Chicken, Spices, Yogurt', TRUE, '/images/nonveg-meal.svg'),
('Jain Paneer Pulao', 'JAIN', 'No onion, no garlic mildly spiced paneer pulao', 390.00, 'Basmati Rice, Paneer, Cashews', TRUE, '/images/jain-meal.svg'),
('Mediterranean Vegan Bowl', 'VEGAN', 'Quinoa, roasted veggies, hummus & olives', 420.00, 'Quinoa, Chickpeas, Olive Oil, Greens', TRUE, '/images/vegan-meal.svg'),
('Continental Breakfast Box', 'BREAKFAST', 'Croissant, butter, jam, seasonal fruit & juice', 310.00, 'Wheat Flour, Butter, Fruit', TRUE, '/images/breakfast-meal.svg');

INSERT INTO flight_tracking_records (flight_id, latitude, longitude, altitude_ft, ground_speed_kts, heading_deg, vertical_speed_fpm, data_source) VALUES
(1, 18.4500, 79.1000, 34000, 455, 348, 0, 'DEMO'),
(2, 13.0900, 78.9000, 12000, 290, 276, 800, 'DEMO'),
(3, 27.1000, 68.4000, 36000, 480, 260, 0, 'DEMO'),
(4, 10.2000, 88.5000, 38000, 490, 115, 0, 'DEMO');

INSERT INTO safety_advisories (category, title, content, severity, source_label) VALUES
('EMERGENCY_CONTACT', 'Emergency Services (India)', 'For immediate police, fire, or medical emergencies in India, dial 112 (National Emergency Response Support System). For airport-specific help, contact the terminal help desk or CISF/airport security desk directly.', 'CRITICAL', 'India National Emergency Number (112) — verify local airport desk numbers at terminal'),
('SAFETY_INSTRUCTION', 'Cabin Safety & Seatbelts', 'Keep your seatbelt fastened whenever seated. Follow cabin crew instructions regarding exit rows, oxygen masks, and life vests during the pre-flight safety briefing.', 'INFO', 'General aviation guidance — verify with your operating airline'),
('BAGGAGE_SAFETY', 'Restricted & Lithium Battery Items', 'Power banks and spare lithium batteries must be carried in cabin baggage only, never in checked baggage. Do not pack flammable liquids or restricted sharp objects.', 'WARNING', 'General aviation security guidance — verify with BCAS/airline rules'),
('TRAVEL_ADVISORY', 'Check-In & Gate Timing', 'Arrive at the airport early for security checks and bag drop. Online check-in in AERO opens 48 hours and closes 1 hour before scheduled departure.', 'INFO', 'AERO Project Rule — verify official airline cutoffs before travel');

INSERT INTO notifications (user_id, title, message, type) VALUES
(2, 'Welcome to AERO', 'Your Smart Flight Booking & Check-in portal is ready. Search flights, customize meals & baggage, or review safety guidance.', 'INFO');
