-- ============================================================
-- V4 – the PNR is issued when the booking is CONFIRMED
-- ============================================================
-- Website bookings: the PNR is generated inside the transaction that applies
-- the server-verified payment. A seat hold (PENDING_PAYMENT) and a hold that
-- expired unpaid (EXPIRED) therefore have no PNR yet; they are identified by
-- their booking id and payment reference.
-- Staff bookings (POST /api/bookings) are confirmed immediately and get their
-- PNR at once, as before.
--
-- Additive and non-destructive: existing rows keep their PNRs unchanged
-- (including holds created before this version). The UNIQUE constraint
-- uq_booking_pnr stays; it allows several NULLs.

ALTER TABLE bookings ALTER COLUMN pnr SET NULL;

-- Every confirmed, checked-in or cancelled booking must carry a PNR.
ALTER TABLE bookings ADD CONSTRAINT chk_booking_pnr_issued
    CHECK (pnr IS NOT NULL OR booking_status IN ('PENDING_PAYMENT', 'EXPIRED'));
