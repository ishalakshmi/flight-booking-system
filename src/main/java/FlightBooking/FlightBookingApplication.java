package FlightBooking;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * FlightBooking REST API (port 8081).
 *
 * This repository also contains the AERO application (com.aero.AeroApplication,
 * port 8080). Both share application.properties, so FlightBooking always runs
 * with the "flightbooking" profile, which gives it its own H2 database, SQL
 * scripts and port (see application-flightbooking.properties).
 */
@SpringBootApplication
public class FlightBookingApplication {

	public static final String PROFILE = "flightbooking";

	public static void main(String[] args) {
		SpringApplication app = new SpringApplication(FlightBookingApplication.class);
		app.setAdditionalProfiles(PROFILE);
		app.run(args);
	}

}
