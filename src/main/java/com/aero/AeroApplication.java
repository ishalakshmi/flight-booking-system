package com.aero;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Unified entry point: AERO (com.aero) and FlightBooking (FlightBooking) run in
 * ONE Spring context, ONE embedded Tomcat, on port 8080.
 *
 * Both packages keep their own structure. FlightBooking is not below com.aero,
 * so it is added to component scanning explicitly. This is the only
 * {@code @SpringBootApplication} class in the project.
 */
@SpringBootApplication(scanBasePackages = {"com.aero", "FlightBooking"})
public class AeroApplication {
    public static void main(String[] args) {
        SpringApplication.run(AeroApplication.class, args);
    }
}
