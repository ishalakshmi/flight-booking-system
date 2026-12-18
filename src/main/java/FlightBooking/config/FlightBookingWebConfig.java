package FlightBooking.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Serves the FlightBooking web frontend inside the unified application.
 *
 * The pages live in classpath:/flightbooking-static/ and are published under
 * /flightbooking/** so they never collide with AERO's own routes (/, /admin,
 * /flights/**) or static files (classpath:/static/ -> /css/aero.css). The
 * pages use relative links and call /api/** on the same origin (port 8080).
 */
@Configuration
public class FlightBookingWebConfig implements WebMvcConfigurer {

    public static final String BASE_PATH = "/flightbooking";

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler(BASE_PATH + "/**")
                .addResourceLocations("classpath:/flightbooking-static/");
    }

    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        registry.addRedirectViewController(BASE_PATH, BASE_PATH + "/index.html");
        registry.addRedirectViewController(BASE_PATH + "/", BASE_PATH + "/index.html");
    }
}
