package FlightBooking.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Cabin layout of a flight, parsed from the flights.seat_layout column.
 *
 * Format: groups of column letters separated by '-' (each '-' is an aisle),
 * e.g. "ABC-DEF" or "AB-CD". Seat numbers are column letter + row number
 * ("A1", "F30"), matching the existing seed data. Rows are filled front to
 * back until total_seats is reached, so capacity is not assumed.
 *
 * Seat type rules:
 *   - first seat of the first group and last seat of the last group: WINDOW
 *   - any other seat next to an aisle: AISLE
 *   - everything else: MIDDLE
 */
public final class SeatLayout {

    public static final String DEFAULT_LAYOUT = "ABC-DEF";

    private static final Pattern LAYOUT_PATTERN = Pattern.compile("^[A-Z]+(-[A-Z]+)*$");
    // Canonical form: letter then row ("A12"). Also accepts row then letter ("12A").
    private static final Pattern LETTER_FIRST = Pattern.compile("^([A-Z])0*([1-9][0-9]{0,2})$");
    private static final Pattern NUMBER_FIRST = Pattern.compile("^0*([1-9][0-9]{0,2})([A-Z])$");

    private final String layout;
    private final List<Character> columns;
    private final Map<Character, SeatType> seatTypes;

    private SeatLayout(String layout, List<Character> columns, Map<Character, SeatType> seatTypes) {
        this.layout = layout;
        this.columns = Collections.unmodifiableList(columns);
        this.seatTypes = Collections.unmodifiableMap(seatTypes);
    }

    public static SeatLayout parse(String rawLayout) {
        String layout = (rawLayout == null || rawLayout.isBlank())
                ? DEFAULT_LAYOUT : rawLayout.trim().toUpperCase();
        if (!LAYOUT_PATTERN.matcher(layout).matches()) {
            throw new IllegalStateException("Invalid seat layout configured: " + rawLayout);
        }
        String[] groups = layout.split("-");
        List<Character> columns = new ArrayList<>();
        Map<Character, SeatType> types = new LinkedHashMap<>();
        Set<Character> seen = new HashSet<>();

        for (int g = 0; g < groups.length; g++) {
            String group = groups[g];
            for (int i = 0; i < group.length(); i++) {
                char c = group.charAt(i);
                if (!seen.add(c)) {
                    throw new IllegalStateException("Duplicate column '" + c + "' in seat layout " + layout);
                }
                boolean window = (g == 0 && i == 0) || (g == groups.length - 1 && i == group.length() - 1);
                boolean aisle = (i == 0 && g > 0) || (i == group.length() - 1 && g < groups.length - 1);
                SeatType type = window ? SeatType.WINDOW : aisle ? SeatType.AISLE : SeatType.MIDDLE;
                columns.add(c);
                types.put(c, type);
            }
        }
        return new SeatLayout(layout, columns, types);
    }

    /**
     * Normalises user input to the canonical seat number ("a12", "12A", "A012" -> "A12").
     * Returns null when the input is not a syntactically valid seat number.
     */
    public static String normalizeSeatNumber(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim().toUpperCase();
        Matcher m = LETTER_FIRST.matcher(s);
        if (m.matches()) {
            return m.group(1) + Integer.parseInt(m.group(2));
        }
        m = NUMBER_FIRST.matcher(s);
        if (m.matches()) {
            return m.group(2) + Integer.parseInt(m.group(1));
        }
        return null;
    }

    public String getLayout() { return layout; }

    public List<Character> getColumns() { return columns; }

    public int seatsPerRow() { return columns.size(); }

    public int rowCount(int totalSeats) {
        return (totalSeats + seatsPerRow() - 1) / seatsPerRow();
    }

    /** True if the canonical seat number exists on an aircraft with this layout and capacity. */
    public boolean isValidSeat(String canonicalSeat, int totalSeats) {
        return seatIndex(canonicalSeat, totalSeats) >= 0;
    }

    /**
     * Zero-based position of the seat in front-to-back, left-to-right order,
     * or -1 if the seat does not exist on this aircraft. Used for sorting.
     */
    public int seatIndex(String canonicalSeat, int totalSeats) {
        if (canonicalSeat == null || canonicalSeat.length() < 2) {
            return -1;
        }
        int col = columns.indexOf(canonicalSeat.charAt(0));
        if (col < 0) {
            return -1;
        }
        int row;
        try {
            row = Integer.parseInt(canonicalSeat.substring(1));
        } catch (NumberFormatException e) {
            return -1;
        }
        if (row < 1) {
            return -1;
        }
        int index = (row - 1) * seatsPerRow() + col;
        return index < totalSeats ? index : -1;
    }

    public SeatType typeOf(String canonicalSeat) {
        return seatTypes.get(canonicalSeat.charAt(0));
    }

    /** All seats on the aircraft in boarding-card order (row 1 A..F, row 2 A..F, ...). */
    public List<String> allSeats(int totalSeats) {
        List<String> seats = new ArrayList<>(totalSeats);
        for (int row = 1; seats.size() < totalSeats; row++) {
            for (Character c : columns) {
                if (seats.size() == totalSeats) {
                    break;
                }
                seats.add(c + String.valueOf(row));
            }
        }
        return seats;
    }
}
