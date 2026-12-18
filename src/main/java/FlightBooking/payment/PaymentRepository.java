package FlightBooking.payment;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/** Payment attempts (table payments). Status changes are conditional, so concurrent callbacks cannot double-apply. */
@Repository
public class PaymentRepository {

    public record Payment(long paymentId, String reference, long bookingId, String provider, BigDecimal amount,
                          String currency, String status, String providerOrderId, String providerPaymentId,
                          String utr, String failureReason, String verifiedBy,
                          LocalDateTime createdAt, LocalDateTime updatedAt,
                          String providerQrId, String providerQrImage) {}

    private static final RowMapper<Payment> MAPPER = (rs, i) -> new Payment(
            rs.getLong("payment_id"), rs.getString("reference"), rs.getLong("booking_id"), rs.getString("provider"),
            rs.getBigDecimal("amount"), rs.getString("currency"), rs.getString("status"),
            rs.getString("provider_order_id"), rs.getString("provider_payment_id"), rs.getString("utr"),
            rs.getString("failure_reason"), rs.getString("verified_by"),
            rs.getTimestamp("created_at").toLocalDateTime(), rs.getTimestamp("updated_at").toLocalDateTime(),
            rs.getString("provider_qr_id"), rs.getString("provider_qr_image"));

    private final JdbcTemplate jdbc;

    public PaymentRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(String reference, long bookingId, String provider, BigDecimal amount, String providerOrderId) {
        jdbc.update("INSERT INTO payments (reference, booking_id, provider, amount, currency, status, provider_order_id) " +
                "VALUES (?, ?, ?, ?, 'INR', 'PENDING', ?)", reference, bookingId, provider, amount, providerOrderId);
    }

    /** Razorpay UPI QR code (V6) created for this payment attempt. */
    public int setProviderQr(String reference, String qrId, String imageUrl) {
        return jdbc.update("UPDATE payments SET provider_qr_id = ?, provider_qr_image = ? WHERE reference = ?",
                qrId, imageUrl, reference);
    }

    public Optional<Payment> findByProviderQrId(String qrId) {
        return jdbc.query("SELECT * FROM payments WHERE provider_qr_id = ?", MAPPER, qrId).stream().findFirst();
    }

    public Optional<Payment> findByProviderPaymentId(String providerPaymentId) {
        return jdbc.query("SELECT * FROM payments WHERE provider_payment_id = ?", MAPPER, providerPaymentId).stream().findFirst();
    }

    public Optional<Payment> findByReference(String reference) {
        return jdbc.query("SELECT * FROM payments WHERE reference = ?", MAPPER, reference).stream().findFirst();
    }

    /** Same, with a row lock until the surrounding transaction ends (serialises callbacks). */
    public Optional<Payment> lockByReference(String reference) {
        return jdbc.query("SELECT * FROM payments WHERE reference = ? FOR UPDATE", MAPPER, reference).stream().findFirst();
    }

    public Optional<Payment> findByProviderOrderId(String orderId) {
        return jdbc.query("SELECT * FROM payments WHERE provider_order_id = ?", MAPPER, orderId).stream().findFirst();
    }

    public List<Payment> findByBooking(long bookingId) {
        return jdbc.query("SELECT * FROM payments WHERE booking_id = ? ORDER BY payment_id", MAPPER, bookingId);
    }

    public List<Payment> findByStatus(String status, int limit) {
        return status == null
                ? jdbc.query("SELECT * FROM payments ORDER BY payment_id DESC LIMIT ?", MAPPER, limit)
                : jdbc.query("SELECT * FROM payments WHERE status = ? ORDER BY payment_id DESC LIMIT ?", MAPPER, status, limit);
    }

    public int markSuccess(String reference, String providerPaymentId, String verifiedBy) {
        return jdbc.update("UPDATE payments SET status = 'SUCCESS', provider_payment_id = COALESCE(?, provider_payment_id), " +
                        "verified_by = ?, failure_reason = NULL, updated_at = ? " +
                        "WHERE reference = ? AND status IN ('PENDING', 'AWAITING_VERIFICATION')",
                providerPaymentId, verifiedBy, now(), reference);
    }

    public int markStatus(String reference, String status, String reason, String verifiedBy) {
        return jdbc.update("UPDATE payments SET status = ?, failure_reason = ?, verified_by = COALESCE(?, verified_by), " +
                        "updated_at = ? WHERE reference = ? AND status IN ('PENDING', 'AWAITING_VERIFICATION')",
                status, reason, verifiedBy, now(), reference);
    }

    public int markRefundRequired(String reference, String providerPaymentId, String reason) {
        return jdbc.update("UPDATE payments SET status = 'REFUND_REQUIRED', provider_payment_id = COALESCE(?, provider_payment_id), " +
                "failure_reason = ?, updated_at = ? WHERE reference = ?", providerPaymentId, reason, now(), reference);
    }

    public int recordUtr(String reference, String utr) {
        return jdbc.update("UPDATE payments SET utr = ?, status = 'AWAITING_VERIFICATION', updated_at = ? " +
                "WHERE reference = ? AND status IN ('PENDING', 'AWAITING_VERIFICATION')", utr, now(), reference);
    }

    public void expireOpenPaymentsOf(long bookingId, String reason) {
        jdbc.update("UPDATE payments SET status = 'EXPIRED', failure_reason = ?, updated_at = ? " +
                "WHERE booking_id = ? AND status IN ('PENDING', 'AWAITING_VERIFICATION')", reason, now(), bookingId);
    }

    private static Timestamp now() {
        return Timestamp.valueOf(LocalDateTime.now());
    }
}
