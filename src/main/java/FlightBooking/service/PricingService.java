package FlightBooking.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Fare calculation – always done on the server:
 * <pre>
 * base fare  = ticket price x passengers                (original fare)
 * discount   = fare-category % x base fare              (base fare only)
 * taxes      = tax % x base fare                        (on the original fare, not reduced by the discount)
 * total      = base fare - discount + meals + taxes + booking fee
 * </pre>
 * Meal prices come from the meal_options table, the discount percentage from
 * fare_categories; the tax rate and the fee are configuration
 * (flightbooking.pricing.*). Amounts are rounded to paise. The client never
 * supplies a price, a discount or a total.
 */
@Service
public class PricingService {

    public record MealOption(String code, String name, String description, BigDecimal price) {}

    public record Quote(int passengers, BigDecimal ticketPrice, BigDecimal baseFare, BigDecimal mealTotal,
                        BigDecimal taxPercent, BigDecimal taxTotal, BigDecimal feeTotal, BigDecimal total,
                        List<Map<String, Object>> lines,
                        String fareCategory, String fareCategoryLabel, BigDecimal discountPercent,
                        BigDecimal discountAmount) {}

    private final JdbcTemplate jdbc;
    private final FareCategoryService fareCategories;
    private final BigDecimal taxPercent;
    private final BigDecimal bookingFee;

    public PricingService(JdbcTemplate jdbc, FareCategoryService fareCategories,
                          @Value("${flightbooking.pricing.tax-percent:5}") BigDecimal taxPercent,
                          @Value("${flightbooking.pricing.booking-fee:0}") BigDecimal bookingFee) {
        if (taxPercent.signum() < 0 || bookingFee.signum() < 0) {
            throw new IllegalStateException("Tax percent and booking fee must not be negative.");
        }
        this.jdbc = jdbc;
        this.fareCategories = fareCategories;
        this.taxPercent = taxPercent;
        this.bookingFee = bookingFee;
    }

    public List<MealOption> mealOptions() {
        return jdbc.query("SELECT code, name, description, price FROM meal_options WHERE available = TRUE " +
                        "ORDER BY sort_order, code",
                (rs, i) -> new MealOption(rs.getString(1), rs.getString(2), rs.getString(3), rs.getBigDecimal(4)));
    }

    /** Active special-fare categories (Regular first). */
    public List<FareCategoryService.FareCategory> fareCategories() { return fareCategories.active(); }

    public BigDecimal taxPercent() { return taxPercent; }

    public BigDecimal bookingFee() { return bookingFee; }

    /** Price of an available meal; null/blank means no meal. Unknown or unavailable codes are rejected. */
    public BigDecimal mealPrice(String code) {
        String c = normalizeMeal(code);
        return jdbc.query("SELECT price FROM meal_options WHERE code = ? AND available = TRUE",
                rs -> rs.next() ? rs.getBigDecimal(1) : null, c);
    }

    public static String normalizeMeal(String code) {
        return code == null || code.isBlank() ? "NONE" : code.trim().toUpperCase();
    }

    /** Regular fare (no discount). */
    public Quote quote(BigDecimal ticketPrice, List<String> meals) {
        return quote(ticketPrice, meals, null);
    }

    /**
     * @param ticketPrice  price of one seat on the flight
     * @param meals        one meal code per passenger (null / blank = no meal)
     * @param fareCategory REGULAR, STUDENT, ARMED_FORCES or SENIOR (null / blank = REGULAR);
     *                     unknown codes are rejected
     */
    public Quote quote(BigDecimal ticketPrice, List<String> meals, String fareCategory) {
        FareCategoryService.FareCategory category = fareCategories.resolve(fareCategory);
        if (ticketPrice == null) {
            throw new IllegalStateException("The flight has no price.");
        }
        int n = meals.size();
        BigDecimal base = ticketPrice.multiply(BigDecimal.valueOf(n));
        BigDecimal mealTotal = BigDecimal.ZERO;
        List<Map<String, Object>> lines = new ArrayList<>();
        lines.add(line("Tickets (" + n + " × " + ticketPrice.setScale(2, RoundingMode.HALF_UP) + ")", base));
        BigDecimal discount = FareCategoryService.discountOn(base, category);
        if (discount.signum() > 0) {
            lines.add(line(category.label() + " discount ("
                    + category.discountPercent().stripTrailingZeros().toPlainString() + "% of base fare)", discount.negate()));
        }
        for (int i = 0; i < n; i++) {
            BigDecimal price = mealPrice(meals.get(i));
            if (price == null) {
                throw new IllegalArgumentException("Passenger " + (i + 1) + ": meal option '" + meals.get(i)
                        + "' is not available.");
            }
            mealTotal = mealTotal.add(price);
        }
        if (mealTotal.signum() > 0) {
            lines.add(line("Meals", mealTotal));
        }
        BigDecimal tax = base.multiply(taxPercent).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
        if (tax.signum() > 0) {
            lines.add(line("Taxes (" + taxPercent.stripTrailingZeros().toPlainString() + "% on tickets)", tax));
        }
        if (bookingFee.signum() > 0) {
            lines.add(line("Booking fee", bookingFee));
        }
        BigDecimal total = base.subtract(discount).add(mealTotal).add(tax).add(bookingFee).setScale(2, RoundingMode.HALF_UP);
        return new Quote(n, ticketPrice, base.setScale(2, RoundingMode.HALF_UP), mealTotal.setScale(2, RoundingMode.HALF_UP),
                taxPercent, tax, bookingFee.setScale(2, RoundingMode.HALF_UP), total, lines,
                category.code(), category.label(), category.discountPercent(), discount);
    }

    private static Map<String, Object> line(String label, BigDecimal amount) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("label", label);
        m.put("amount", amount.setScale(2, RoundingMode.HALF_UP));
        return m;
    }
}
