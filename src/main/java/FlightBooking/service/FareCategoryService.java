package FlightBooking.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Locale;

/**
 * Special fares (table fare_categories, migration V5): Regular, Student,
 * Armed Forces, Senior Citizen. The discount percentage always comes from the
 * database, never from the client. One category applies to a whole booking,
 * so discounts cannot stack. Used by both the FlightBooking checkout and the
 * AERO booking form.
 */
@Service
public class FareCategoryService {

    public static final String REGULAR = "REGULAR";

    public record FareCategory(String code, String label, BigDecimal discountPercent, String eligibilityNote) {
        public boolean discounted() { return discountPercent.signum() > 0; }
    }

    private final JdbcTemplate jdbc;

    public FareCategoryService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<FareCategory> active() {
        return jdbc.query("SELECT code, label, discount_percent, eligibility_note FROM fare_categories " +
                        "WHERE active = TRUE ORDER BY sort_order, code",
                (rs, i) -> new FareCategory(rs.getString(1), rs.getString(2), rs.getBigDecimal(3), rs.getString(4)));
    }

    /**
     * The active category for {@code code}; null or blank means Regular.
     * Unknown or inactive codes are rejected (400), never silently replaced.
     */
    public FareCategory resolve(String code) {
        String c = code == null || code.isBlank() ? REGULAR : code.trim().toUpperCase(Locale.ROOT);
        List<FareCategory> found = jdbc.query("SELECT code, label, discount_percent, eligibility_note FROM fare_categories " +
                        "WHERE code = ? AND active = TRUE",
                (rs, i) -> new FareCategory(rs.getString(1), rs.getString(2), rs.getBigDecimal(3), rs.getString(4)), c);
        if (found.isEmpty()) {
            throw new IllegalArgumentException("Unknown fare category '" + code.trim()
                    + "'. Choose Regular, Student, Armed Forces or Senior Citizen.");
        }
        return found.get(0);
    }

    /** Discount on the base ticket fare only, rounded to paise. */
    public static BigDecimal discountOn(BigDecimal baseFare, FareCategory category) {
        return baseFare.multiply(category.discountPercent()).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
    }
}
