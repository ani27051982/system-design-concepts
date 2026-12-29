import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Rate limiting: token bucket and sliding-window-log limiters with per-client limits.
 *
 * Production note: keep state in a shared store (e.g. Redis + Lua for atomicity),
 * synchronize or use CAS for threads, evict idle clients, and send Retry-After headers.
 * Time is in milliseconds from an injectable clock.
 */
public class RateLimiting {

    public interface Limiter {
        boolean allow();
    }

    public static class TokenBucket implements Limiter {
        private final double capacity;
        private final double refillPerSecond;
        private final LongSupplier clock;
        private double tokens;
        private long last;

        public TokenBucket(double capacity, double refillPerSecond, LongSupplier clock) {
            if (capacity <= 0 || refillPerSecond <= 0) {
                throw new IllegalArgumentException("capacity and refill must be positive");
            }
            this.capacity = capacity;
            this.refillPerSecond = refillPerSecond;
            this.clock = clock;
            this.tokens = capacity;
            this.last = clock.getAsLong();
        }

        private void refill() {
            // A clock that steps back must not refill the same second twice, so last never goes back.
            long now = Math.max(clock.getAsLong(), last);
            tokens = Math.min(capacity, tokens + (now - last) / 1000.0 * refillPerSecond);
            last = now;
        }

        public boolean allow(double cost) {
            if (cost <= 0) {
                throw new IllegalArgumentException("cost must be positive");
            }
            refill();
            if (tokens >= cost) {
                tokens -= cost;
                return true;
            }
            return false;
        }

        @Override
        public boolean allow() {
            return allow(1.0);
        }

        public double tokens() {
            refill();
            return tokens;
        }
    }

    public static class SlidingWindowLog implements Limiter {
        private final int limit;
        private final long windowMs;
        private final LongSupplier clock;
        private final Deque<Long> log = new ArrayDeque<>();

        public SlidingWindowLog(int limit, long windowMs, LongSupplier clock) {
            if (limit <= 0 || windowMs <= 0) {
                throw new IllegalArgumentException("limit and window must be positive");
            }
            this.limit = limit;
            this.windowMs = windowMs;
            this.clock = clock;
        }

        private void expire(long now) {
            // An entry at t is live in [t, t + window); at exactly t + window it has expired.
            while (!log.isEmpty() && log.peekFirst() <= now - windowMs) {
                log.pollFirst();
            }
        }

        @Override
        public boolean allow() {
            long now = clock.getAsLong();
            expire(now);
            if (log.size() < limit) {
                log.addLast(now);
                return true;
            }
            return false;
        }

        /** Milliseconds until a slot frees up (0 if a request would pass now). */
        public long retryAfterMs() {
            long now = clock.getAsLong();
            expire(now);
            if (log.size() < limit) {
                return 0;
            }
            return log.peekFirst() + windowMs - now;
        }
    }

    public static class PerClientLimiter {
        private final Supplier<Limiter> factory;
        private final Map<String, Limiter> limiters = new HashMap<>();

        public PerClientLimiter(Supplier<Limiter> factory) {
            this.factory = factory;
        }

        public boolean allow(String clientId) {
            return limiters.computeIfAbsent(clientId, k -> factory.get()).allow();
        }

        public int clients() {
            return limiters.size();
        }
    }

    static void check(boolean ok) {
        if (!ok) {
            throw new AssertionError("self-check failed");
        }
    }

    public static void main(String[] a) {
        long[] t = {0};
        TokenBucket b = new TokenBucket(3, 1, () -> t[0]);
        for (int i = 0; i < 3; i++) {
            check(b.allow());
        }
        check(Boolean.FALSE.equals(b.allow()));
        t[0] = 2000;
        check(b.allow());
        System.out.println("RateLimiting ok");
    }
}
