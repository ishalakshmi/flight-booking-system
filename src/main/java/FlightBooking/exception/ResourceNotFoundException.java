package FlightBooking.exception;

/**
 * Thrown when a resource addressed by the request path (flight, booking, PNR)
 * does not exist. Mapped to HTTP 404 by {@link GlobalExceptionHandler}.
 */
public class ResourceNotFoundException extends RuntimeException {

    public ResourceNotFoundException(String message) {
        super(message);
    }
}
