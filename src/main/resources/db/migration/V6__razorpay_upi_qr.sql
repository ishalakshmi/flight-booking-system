-- ============================================================
-- V6 – Razorpay dynamic UPI QR codes
-- ============================================================
-- In RAZORPAY mode every payment attempt can also show a single-use,
-- fixed-amount UPI QR code created through the Razorpay QR Codes API
-- (scannable with Google Pay, PhonePe, Paytm, BHIM …). Razorpay reports the
-- payment with the signed webhook "qr_code.credited"; the QR code id links it
-- to the payment row. Additive: existing payments keep NULL.

ALTER TABLE payments ADD COLUMN IF NOT EXISTS provider_qr_id    VARCHAR(64);
ALTER TABLE payments ADD COLUMN IF NOT EXISTS provider_qr_image VARCHAR(500);
CREATE UNIQUE INDEX IF NOT EXISTS uq_payment_provider_qr ON payments (provider_qr_id);
