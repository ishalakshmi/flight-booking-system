package FlightBooking;

import com.aero.AeroApplication;
import com.aero.service.FlightSearchService;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ResourceLoader;
import org.springframework.core.io.support.EncodedResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.ModelAndView;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Migration V5: shared airport list (CCU, HYD, GOI, PNQ, JAI added, FlightBooking
 * flights mapped to airport codes, unified home search) and special fares
 * (Regular 0 %, Student / Armed Forces / Senior Citizen 10 % of the base fare,
 * computed only on the server).
 */
@SpringBootTest(classes = AeroApplication.class)
class AirportAndFareCategoryTests {

    private static final AtomicInteger SEQ = new AtomicInteger(1);

    @Autowired private WebApplicationContext context;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private DataSource dataSource;
    @Autowired private ResourceLoader resources;
    private MockMvc mvc;

    @BeforeEach
    public void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    /** A FlightBooking flight (price 2000) between two mapped airports. */
    private long fbFlight(String source, String sourceCode, String destination, String destinationCode,
                          LocalDateTime departure, int seats) {
        String number = "V" + String.format("%04d", SEQ.getAndIncrement());
        jdbc.update("INSERT INTO flights (flight_number, source, destination, departure_time, arrival_time, total_seats, " +
                        "available_seats, price, seat_layout, source_code, destination_code) VALUES (?,?,?,?,?,?,?,2000,'ABC-DEF',?,?)",
                number, source, destination, Timestamp.valueOf(departure), Timestamp.valueOf(departure.plusHours(2)),
                seats, seats, sourceCode, destinationCode);
        return jdbc.queryForObject("SELECT flight_id FROM flights WHERE flight_number = ?", Long.class, number);
    }

    private long fbFlight() {
        return fbFlight("Pune", "PNQ", "Jaipur", "JAI",
                LocalDateTime.now().plusDays(20).truncatedTo(ChronoUnit.SECONDS), 60);
    }

    private String body(long flightId, String extra) {
        return "{\"email\":\"fare@example.com\",\"phone\":\"9876543210\",\"flightId\":" + flightId + extra +
                ",\"passengers\":[{\"passengerName\":\"Kavya Iyer\",\"seatNumber\":\"A1\",\"mealPreference\":\"NONE\"}," +
                "{\"passengerName\":\"Arjun Iyer\",\"seatNumber\":\"B1\",\"mealPreference\":\"VEG\"}]}";
    }

    private static BigDecimal dec(String json, String path) {
        return new BigDecimal(JsonPath.read(json, path).toString());
    }

    /** Search results the page was rendered with (fails clearly when no view was rendered). */
    @SuppressWarnings("unchecked")
    private static List<FlightSearchService.Result> results(MvcResult r, String attribute) {
        ModelAndView mv = Objects.requireNonNull(r.getModelAndView(), "no model: the search page was not rendered");
        return (List<FlightSearchService.Result>) mv.getModel().get(attribute);
    }

    private String quote(long flightId, String category) throws Exception {
        return mvc.perform(post("/api/checkout/quote").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"flightId\":" + flightId + ",\"meals\":[\"NONE\",\"NONE\"]"
                                + (category == null ? "" : ",\"fareCategory\":\"" + category + "\"") + "}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    // ── PART 1: airports ─────────────────────────────────────────────────────

    @Test
    void newAirportsExistWithRealCodesAndCitiesAndNoDuplicates() {
        Map<String, String> expected = Map.of("CCU", "Kolkata", "HYD", "Hyderabad", "GOI", "Goa",
                "PNQ", "Pune", "JAI", "Jaipur", "MAA", "Chennai", "DEL", "New Delhi", "BOM", "Mumbai", "BLR", "Bengaluru");
        expected.forEach((code, city) -> assertThat(
                jdbc.queryForObject("SELECT city FROM airports WHERE code = ?", String.class, code)).as(code).isEqualTo(city));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM airports", Integer.class))
                .isEqualTo(jdbc.queryForObject("SELECT COUNT(DISTINCT UPPER(code)) FROM airports", Integer.class));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM airports GROUP BY LOWER(city) ORDER BY COUNT(*) DESC LIMIT 1",
                Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT MAX(version) FROM schema_version", Integer.class)).isGreaterThanOrEqualTo(5);
    }

    @Test
    void migrationIsIdempotentAndNeverDuplicatesOrOverwritesAirports() throws Exception {
        jdbc.update("UPDATE airports SET terminal = 'T-test' WHERE code = 'HYD'");
        int airports = jdbc.queryForObject("SELECT COUNT(*) FROM airports", Integer.class);
        int categories = jdbc.queryForObject("SELECT COUNT(*) FROM fare_categories", Integer.class);
        try (Connection c = dataSource.getConnection()) {
            ScriptUtils.executeSqlScript(c, new EncodedResource(
                    resources.getResource("classpath:db/migration/V5__airports_and_fare_categories.sql"), StandardCharsets.UTF_8));
        } finally {
            assertThat(jdbc.queryForObject("SELECT terminal FROM airports WHERE code = 'HYD'", String.class)).isEqualTo("T-test");
            jdbc.update("UPDATE airports SET terminal = NULL WHERE code = 'HYD'");
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM airports", Integer.class)).isEqualTo(airports);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fare_categories", Integer.class)).isEqualTo(categories);
    }

    @Test
    void everySeededFlightBookingFlightIsMappedToItsAirports() {
        Map<String, String[]> routes = Map.of(
                "AI101", new String[]{"BOM", "DEL"}, "AI202", new String[]{"DEL", "BLR"},
                "AI303", new String[]{"BLR", "MAA"}, "AI404", new String[]{"MAA", "CCU"},
                "AI505", new String[]{"CCU", "BOM"}, "AI606", new String[]{"HYD", "GOI"},
                "AI707", new String[]{"PNQ", "JAI"}, "AI808", new String[]{"GOI", "HYD"});
        routes.forEach((number, codes) -> {
            Map<String, Object> f = jdbc.queryForMap("SELECT source, destination, source_code, destination_code FROM flights " +
                    "WHERE flight_number = ?", number);
            assertThat(f.get("SOURCE_CODE")).as(number + " source").isEqualTo(codes[0]);
            assertThat(f.get("DESTINATION_CODE")).as(number + " destination").isEqualTo(codes[1]);
        });
        // the city text is kept unchanged
        assertThat(jdbc.queryForObject("SELECT source FROM flights WHERE flight_number = 'AI202'", String.class)).isEqualTo("Delhi");
    }

    @Test
    void flightBookingSearchStillWorksByCityAndNowAlsoByCodeOrOtherSpelling() throws Exception {
        String[][] byCity = {{"Mumbai", "Delhi", "AI101"}, {"Delhi", "Bangalore", "AI202"}, {"Bangalore", "Chennai", "AI303"},
                {"Chennai", "Kolkata", "AI404"}, {"Kolkata", "Mumbai", "AI505"}, {"Hyderabad", "Goa", "AI606"},
                {"Pune", "Jaipur", "AI707"}, {"Goa", "Hyderabad", "AI808"}};
        for (String[] r : byCity) {
            mvc.perform(get("/api/flights/search").param("source", r[0]).param("destination", r[1]))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[?(@.flightNumber=='" + r[2] + "')]").isNotEmpty());
        }
        mvc.perform(get("/api/flights/search").param("source", "DEL").param("destination", "BLR"))
                .andExpect(jsonPath("$[?(@.flightNumber=='AI202')].sourceCode").value(org.hamcrest.Matchers.contains("DEL")));
        mvc.perform(get("/api/flights/search").param("source", "New Delhi").param("destination", "Bengaluru"))
                .andExpect(jsonPath("$[?(@.flightNumber=='AI202')]").isNotEmpty());
        mvc.perform(get("/api/flights/search").param("source", "Atlantis"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void adminCreatedFlightsGetAirportCodesAndUnknownCitiesStaySearchable() throws Exception {
        LocalDateTime dep = LocalDateTime.now().plusDays(12).withNano(0);
        String created = mvc.perform(post("/api/admin/flights").with(user("admin").roles("ADMIN")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"flightNumber\":\"ZV" + SEQ.getAndIncrement() + "\",\"source\":\"Calcutta\",\"destination\":\"Jaipur\"," +
                                "\"departureTime\":\"" + dep + "\",\"arrivalTime\":\"" + dep.plusHours(2) + "\",\"totalSeats\":\"12\"," +
                                "\"price\":\"3000\",\"seatLayout\":\"AB-CD\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        assertThat((String) JsonPath.read(created, "$.sourceCode")).isEqualTo("CCU");
        assertThat((String) JsonPath.read(created, "$.destinationCode")).isEqualTo("JAI");

        mvc.perform(post("/api/admin/flights").with(user("admin").roles("ADMIN")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"flightNumber\":\"ZV" + SEQ.getAndIncrement() + "\",\"source\":\"Kolkata\",\"destination\":\"Calcutta\"," +
                                "\"departureTime\":\"" + dep + "\",\"arrivalTime\":\"" + dep.plusHours(2) + "\",\"totalSeats\":\"12\"," +
                                "\"price\":\"3000\",\"seatLayout\":\"AB-CD\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void unifiedHomeSearchReturnsBothCataloguesWithTheirOwnBookingLinks() throws Exception {
        // FlightBooking flight HYD -> GOI (AI606 departs about 24 h after the test database was created)
        MvcResult fb = mvc.perform(get("/flights/search").param("origin", "HYD").param("destination", "GOI")
                        .param("travellers", "2").param("fareCategory", "STUDENT"))
                .andExpect(status().isOk()).andExpect(model().attribute("searchErrors", List.of())).andReturn();
        List<FlightSearchService.Result> results = results(fb, "flights");
        long ai606 = jdbc.queryForObject("SELECT flight_id FROM flights WHERE flight_number = 'AI606'", Long.class);
        assertThat(results).anySatisfy(r -> {
            assertThat(r.flightNumber()).isEqualTo("AI606");
            assertThat(r.catalogue()).isEqualTo("FLIGHTBOOKING");
            assertThat(r.bookUrl()).isEqualTo("/flightbooking/flight.html?id=" + ai606 + "&fare=STUDENT");
        });
        assertThat(results).allSatisfy(r -> {
            assertThat(r.originCode()).isEqualTo("HYD");
            assertThat(r.destinationCode()).isEqualTo("GOI");
        });

        // AERO flight DEL -> DXB, typed as a city name
        MvcResult aero = mvc.perform(get("/flights/search").param("origin", "Delhi").param("destination", "DXB"))
                .andExpect(status().isOk()).andReturn();
        List<FlightSearchService.Result> aeroResults = results(aero, "flights");
        long aero303 = jdbc.queryForObject("SELECT id FROM aero_flights WHERE flight_number = 'AERO303'", Long.class);
        assertThat(aeroResults).anySatisfy(r -> {
            assertThat(r.catalogue()).isEqualTo("AERO");
            assertThat(r.bookUrl()).isEqualTo("/flights/" + aero303 + "/book");
        });

        // departed flights (AI707) are never offered
        MvcResult pune = mvc.perform(get("/flights/search").param("origin", "PNQ").param("destination", "JAI")).andReturn();
        assertThat(results(pune, "flights"))
                .noneMatch(r -> r.flightNumber().equals("AI707"));
    }

    @Test
    void unifiedSearchValidatesRouteTravellersAndRoundTrips() throws Exception {
        mvc.perform(get("/flights/search").param("origin", "MAA").param("destination", "Chennai"))
                .andExpect(model().attribute("searchErrors", List.of("Departure and arrival airports must be different.")));
        mvc.perform(get("/flights/search").param("origin", "XXX").param("destination", "DEL"))
                .andExpect(model().attribute("searchErrors", org.hamcrest.Matchers.hasItem(org.hamcrest.Matchers.containsString("Unknown departure airport"))));
        mvc.perform(get("/flights/search").param("origin", "MAA").param("destination", "DEL").param("fareCategory", "VIP"))
                .andExpect(model().attribute("searchErrors", org.hamcrest.Matchers.hasItem(org.hamcrest.Matchers.containsString("Unknown fare category"))));
        mvc.perform(get("/flights/search").param("tripType", "ROUND_TRIP").param("origin", "MAA").param("destination", "DEL")
                        .param("departureDate", "2099-01-10"))
                .andExpect(model().attribute("searchErrors", List.of("Choose a return date for a round trip.")));
        mvc.perform(get("/flights/search").param("tripType", "ROUND_TRIP").param("origin", "MAA").param("destination", "DEL")
                        .param("departureDate", "2099-01-10").param("returnDate", "2099-01-09"))
                .andExpect(model().attribute("searchErrors", List.of("The return date cannot be before the departure date.")));

        // round trip: outbound and return flights, filtered by free seats
        LocalDateTime out = LocalDateTime.of(2098, 3, 1, 9, 0);
        long go = fbFlight("Kolkata", "CCU", "Goa", "GOI", out, 60);
        long back = fbFlight("Goa", "GOI", "Kolkata", "CCU", out.plusDays(4), 60);
        long tiny = fbFlight("Kolkata", "CCU", "Goa", "GOI", out.plusHours(3), 1);
        MvcResult r = mvc.perform(get("/flights/search").param("tripType", "ROUND_TRIP").param("origin", "CCU").param("destination", "GOI")
                        .param("departureDate", "2098-03-01").param("returnDate", "2098-03-05").param("travellers", "2"))
                .andExpect(model().attribute("searchErrors", List.of())).andReturn();
        List<FlightSearchService.Result> outbound = results(r, "flights");
        List<FlightSearchService.Result> inbound = results(r, "returnFlights");
        assertThat(outbound).extracting(FlightSearchService.Result::id).containsExactly(go);
        assertThat(outbound).extracting(FlightSearchService.Result::id).doesNotContain(tiny);
        assertThat(inbound).extracting(FlightSearchService.Result::id).containsExactly(back);
    }

    @Test
    void homePageListsAirportsFromTheDatabaseAndRealFareCategories() throws Exception {
        String html = mvc.perform(get("/")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(html).contains("MAA – Chennai", "CCU – Kolkata", "HYD – Hyderabad", "GOI – Goa", "PNQ – Pune", "JAI – Jaipur");
        assertThat(html).doesNotContain("value=\"COK\"");   // no invented airports
        assertThat(html).contains("name=\"fareCategory\"", "value=\"STUDENT\"", "value=\"ARMED_FORCES\"", "value=\"SENIOR\"");
        // departed FlightBooking flight AI707 is not offered among the upcoming flights
        long ai707 = jdbc.queryForObject("SELECT flight_id FROM flights WHERE flight_number = 'AI707'", Long.class);
        assertThat(html).doesNotContain("flight.html?id=" + ai707 + "\"");
    }

    // ── PART 2: special fares ────────────────────────────────────────────────

    @Test
    void eachCategoryDiscountsOnlyTheBaseFare() throws Exception {
        long f = fbFlight();
        String regular = quote(f, null);
        assertThat(dec(regular, "$.baseFare")).isEqualByComparingTo("4000.00");
        assertThat(dec(regular, "$.discountAmount")).isEqualByComparingTo("0");
        assertThat(dec(regular, "$.taxTotal")).isEqualByComparingTo("200.00");
        assertThat(dec(regular, "$.total")).isEqualByComparingTo("4200.00");
        assertThat((String) JsonPath.read(regular, "$.fareCategory")).isEqualTo("REGULAR");

        for (String c : List.of("STUDENT", "ARMED_FORCES", "SENIOR", "student")) {
            String q = quote(f, c);
            assertThat(dec(q, "$.discountPercent")).as(c).isEqualByComparingTo("10");
            assertThat(dec(q, "$.baseFare")).as(c).isEqualByComparingTo("4000.00");       // original fare kept
            assertThat(dec(q, "$.discountAmount")).as(c).isEqualByComparingTo("400.00");  // 10 % of the base fare
            assertThat(dec(q, "$.taxTotal")).as(c).isEqualByComparingTo("200.00");        // taxes not discounted
            assertThat(dec(q, "$.total")).as(c).isEqualByComparingTo("3800.00");
        }
        // meals are not discounted either
        String withMeals = mvc.perform(post("/api/checkout/quote").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"flightId\":" + f + ",\"meals\":[\"VEG\",\"NONE\"],\"fareCategory\":\"SENIOR\"}"))
                .andReturn().getResponse().getContentAsString();
        assertThat(dec(withMeals, "$.mealTotal")).isEqualByComparingTo("250.00");
        assertThat(dec(withMeals, "$.total")).isEqualByComparingTo("4050.00");
    }

    @Test
    void unknownCategoriesAreRejected() throws Exception {
        long f = fbFlight();
        mvc.perform(post("/api/checkout/quote").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"flightId\":" + f + ",\"meals\":[\"NONE\"],\"fareCategory\":\"STAFF\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/checkout/quote").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"flightId\":" + f + ",\"meals\":[\"NONE\"],\"fareCategory\":10}"))
                .andExpect(status().isBadRequest());
        int before = jdbc.queryForObject("SELECT COUNT(*) FROM bookings", Integer.class);
        mvc.perform(post("/api/checkout").with(user("fare_user").roles("USER")).contentType(MediaType.APPLICATION_JSON)
                        .content(body(f, ",\"fareCategory\":\"STUDENT,SENIOR\"")))
                .andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM bookings", Integer.class)).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT available_seats FROM flights WHERE flight_id = ?", Integer.class, f)).isEqualTo(60);
    }

    @Test
    void clientSentDiscountsAndTotalsAreIgnoredAndPaymentUsesTheServerAmount() throws Exception {
        long f = fbFlight();
        // tampered request: 90 % discount, tiny total – only the category code is used
        String resp = mvc.perform(post("/api/checkout").with(user("fare_user").roles("USER")).contentType(MediaType.APPLICATION_JSON)
                        .content(body(f, ",\"fareCategory\":\"STUDENT\",\"discountPercent\":90,\"discountAmount\":3999," +
                                "\"totalFare\":1,\"baseFare\":1,\"taxTotal\":0")))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        long bookingId = ((Number) JsonPath.read(resp, "$.bookingId")).longValue();
        // 4000 base - 400 (10 %) + 250 VEG + 200 tax (5 % of 4000)
        assertThat(dec(resp, "$.amount")).isEqualByComparingTo("4050.00");

        Map<String, Object> b = jdbc.queryForMap("SELECT fare_category, discount_percent, discount_amount, base_fare, tax_total, " +
                "meal_total, total_fare, booking_status, pnr FROM bookings WHERE booking_id = ?", bookingId);
        assertThat(b.get("FARE_CATEGORY")).isEqualTo("STUDENT");
        assertThat((BigDecimal) b.get("DISCOUNT_PERCENT")).isEqualByComparingTo("10");
        assertThat((BigDecimal) b.get("DISCOUNT_AMOUNT")).isEqualByComparingTo("400.00");
        assertThat((BigDecimal) b.get("BASE_FARE")).isEqualByComparingTo("4000.00");
        assertThat((BigDecimal) b.get("TAX_TOTAL")).isEqualByComparingTo("200.00");
        assertThat((BigDecimal) b.get("TOTAL_FARE")).isEqualByComparingTo("4050.00");
        assertThat(b.get("BOOKING_STATUS")).isEqualTo("PENDING_PAYMENT");
        assertThat(b.get("PNR")).isNull();

        String ref = JsonPath.read(resp, "$.reference");
        assertThat(jdbc.queryForObject("SELECT amount FROM payments WHERE reference = ?", BigDecimal.class, ref))
                .isEqualByComparingTo("4050.00");
        mvc.perform(post("/api/payments/" + ref + "/simulate").with(user("fare_user").roles("USER"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"outcome\":\"SUCCESS\"}"))
                .andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT booking_status FROM bookings WHERE booking_id = ?", String.class, bookingId))
                .isEqualTo("CONFIRMED");
        assertThat(jdbc.queryForObject("SELECT pnr FROM bookings WHERE booking_id = ?", String.class, bookingId)).isNotNull();
        // breakdown is returned by the booking API (read-only fields)
        mvc.perform(get("/api/payments/" + ref).with(user("fare_user").roles("USER")))
                .andExpect(status().isOk());
    }

    @Test
    void laterCategoryChangesAndOldBookingsAreNeverRepriced() throws Exception {
        // bookings made before V5 keep their stored fare and have no category
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM bookings WHERE pnr IN ('KM4R7T','PS8D2W','RR3B6N','SD5C9Q','VK2F8H') " +
                "AND fare_category IS NULL AND discount_amount IS NULL", Integer.class)).isEqualTo(5);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM bookings WHERE pnr IN ('KM4R7T','PS8D2W','RR3B6N','SD5C9Q','VK2F8H') " +
                "AND total_fare = base_fare + meal_total + tax_total + fee_total", Integer.class)).isEqualTo(5);

        long f = fbFlight();
        String resp = mvc.perform(post("/api/checkout").with(user("fare_user").roles("USER")).contentType(MediaType.APPLICATION_JSON)
                        .content(body(f, ",\"fareCategory\":\"ARMED_FORCES\"")))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        long bookingId = ((Number) JsonPath.read(resp, "$.bookingId")).longValue();
        jdbc.update("UPDATE fare_categories SET discount_percent = 25 WHERE code = 'ARMED_FORCES'");
        try {
            assertThat(jdbc.queryForObject("SELECT total_fare FROM bookings WHERE booking_id = ?", BigDecimal.class, bookingId))
                    .isEqualByComparingTo("4050.00");
            // re-opening the payment still asks for the stored amount
            String again = mvc.perform(post("/api/checkout/bookings/" + bookingId + "/pay").with(user("fare_user").roles("USER")))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            assertThat(dec(again, "$.amount")).isEqualByComparingTo("4050.00");
        } finally {
            jdbc.update("UPDATE fare_categories SET discount_percent = 10 WHERE code = 'ARMED_FORCES'");
        }
    }

    @Test
    void aeroBookingsApplyTheSameCategoryToTheBaseFareOnly() throws Exception {
        long aircraft = jdbc.queryForObject("SELECT MIN(id) FROM aircraft", Long.class);
        String number = "AV" + SEQ.getAndIncrement();
        LocalDateTime dep = LocalDateTime.now().plusDays(15).withNano(0);
        jdbc.update("INSERT INTO aero_flights (flight_number, airline, aircraft_id, origin_code, destination_code, depart_at, " +
                        "arrive_at, fare, capacity, extra_baggage_rate_per_kg) VALUES (?, 'AERO Airlines', ?, 'MAA', 'HYD', ?, ?, 5000, 30, 450)",
                number, aircraft, Timestamp.valueOf(dep), Timestamp.valueOf(dep.plusHours(1)));
        long flightId = jdbc.queryForObject("SELECT id FROM aero_flights WHERE flight_number = ?", Long.class, number);

        mvc.perform(get("/flights/" + flightId + "/book").param("fare", "SENIOR").with(user("ganesh").roles("USER")))
                .andExpect(status().isOk()).andExpect(model().attribute("selectedFare", "SENIOR"));

        mvc.perform(post("/flights/" + flightId + "/book").with(csrf()).with(user("ganesh").roles("USER"))
                        .param("contactEmail", "ganesh@example.com").param("travelClass", "ECONOMY").param("fareCategory", "SENIOR")
                        .param("passengerNames", "Senior One", "Senior Two").param("ages", "66", "64")
                        .param("seatNumbers", "1A", "1B").param("mealIdValues", "", "").param("extraBaggageKgs", "2", "0"))
                .andExpect(redirectedUrl("/my-trips"));
        Map<String, Object> b = jdbc.queryForMap("SELECT total_amount, fare_category, discount_percent, discount_amount " +
                "FROM aero_bookings WHERE flight_id = ?", flightId);
        // 2 x 5000 base - 10 % (1000) + 2 kg x 450 extra baggage (not discounted)
        assertThat((BigDecimal) b.get("TOTAL_AMOUNT")).isEqualByComparingTo("9900.00");
        assertThat(b.get("FARE_CATEGORY")).isEqualTo("SENIOR");
        assertThat((BigDecimal) b.get("DISCOUNT_AMOUNT")).isEqualByComparingTo("1000.00");

        // an unknown category books nothing
        MvcResult bad = mvc.perform(post("/flights/" + flightId + "/book").with(csrf()).with(user("ganesh").roles("USER"))
                        .param("contactEmail", "ganesh@example.com").param("fareCategory", "FREE")
                        .param("passengerName", "Someone Else").param("age", "30").param("seatNumber", "2A"))
                .andReturn();
        assertThat((String) bad.getFlashMap().get("error")).contains("Unknown fare category");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM aero_bookings WHERE flight_id = ?", Integer.class, flightId)).isEqualTo(1);
    }
}
