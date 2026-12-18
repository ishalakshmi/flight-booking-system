package FlightBooking.security;

import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Small in-memory sliding-window rate limiter (per bucket and client key, e.g.
 * IP address). Sufficient for one instance; behind several instances use the
 * proxy / gateway's rate limiting instead.
 */
@Component
public class RateLimiter {

    private final Map<String, Deque<Long>> events = new ConcurrentHashMap<>();
    private final Clock clock;

    public RateLimiter(Clock clock) {
        this.clock = clock;
    }

    /** Records an event and returns false if the key already had {@code limit} events in the window. */
    public boolean tryAcquire(String bucket, String key, int limit, Duration window) {
        Deque<Long> q = events.computeIfAbsent(bucket + "|" + key, k -> new ArrayDeque<>());
        synchronized (q) {
            prune(q, window);
            if (q.size() >= limit) {
                return false;
            }
            q.addLast(clock.millis());
            return true;
        }
    }

    /** Number of recorded events in the window, without recording one. */
    public int count(String bucket, String key, Duration window) {
        Deque<Long> q = events.get(bucket + "|" + key);
        if (q == null) return 0;
        synchronized (q) {
            prune(q, window);
            return q.size();
        }
    }

    public void record(String bucket, String key) {
        Deque<Long> q = events.computeIfAbsent(bucket + "|" + key, k -> new ArrayDeque<>());
        synchronized (q) {
            q.addLast(clock.millis());
        }
    }

    private void prune(Deque<Long> q, Duration window) {
        long cutoff = clock.millis() - window.toMillis();
        while (!q.isEmpty() && q.peekFirst() < cutoff) {
            q.pollFirst();
        }
    }
}
