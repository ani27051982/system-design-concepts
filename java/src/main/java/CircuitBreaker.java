import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Circuit breaker: closed -> open -> half-open around a dependency.
 *
 * Production note: add thread safety, use rolling-window/error-rate trip rules,
 * ignore client (4xx) errors, export state metrics, one breaker per dependency.
 * Time is in milliseconds from an injectable clock.
 */
public class CircuitBreaker {

    public enum State { CLOSED, OPEN, HALF_OPEN }

    public static class CircuitOpenException extends RuntimeException {
        public CircuitOpenException() {
            super("circuit is open");
        }
    }

    private final int failureThreshold;
    private final long cooldownMs;
    private final int probeLimit;
    private final LongSupplier clock;
    private State state = State.CLOSED;
    private int failures;
    private long openedAt;
    private int probesInFlight;
    private int rejected;

    public CircuitBreaker(int failureThreshold, long cooldownMs, LongSupplier clock, int probeLimit) {
        if (failureThreshold <= 0 || probeLimit <= 0 || cooldownMs < 0) {
            throw new IllegalArgumentException("invalid breaker configuration");
        }
        this.failureThreshold = failureThreshold;
        this.cooldownMs = cooldownMs;
        this.clock = clock;
        this.probeLimit = probeLimit;
    }

    public CircuitBreaker(int failureThreshold, long cooldownMs, LongSupplier clock) {
        this(failureThreshold, cooldownMs, clock, 1);
    }

    public State state() {
        if (state == State.OPEN && clock.getAsLong() - openedAt >= cooldownMs) {
            state = State.HALF_OPEN;
            probesInFlight = 0;
        }
        return state;
    }

    public int rejected() {
        return rejected;
    }

    private void trip() {
        state = State.OPEN;
        openedAt = clock.getAsLong();
        failures = 0;
        probesInFlight = 0;
    }

    public <T> T call(Supplier<T> fn) {
        return call(fn, null);
    }

    public <T> T call(Supplier<T> fn, Supplier<T> fallback) {
        State s = state();
        if (s == State.OPEN || (s == State.HALF_OPEN && probesInFlight >= probeLimit)) {
            rejected++;
            if (fallback != null) {
                return fallback.get();
            }
            throw new CircuitOpenException();
        }
        boolean probe = s == State.HALF_OPEN;
        if (probe) {
            probesInFlight++;
        }
        T result;
        try {
            result = fn.get();
        } catch (RuntimeException e) {
            if (probe) {
                trip();
            } else {
                failures++;
                if (failures >= failureThreshold) {
                    trip();
                }
            }
            if (fallback != null) {
                return fallback.get();
            }
            throw e;
        } catch (Error e) {
            // no verdict on the dependency, but the probe slot must be given back
            // or the breaker would reject calls for ever
            if (probe) {
                probesInFlight = Math.max(0, probesInFlight - 1);
            }
            throw e;
        }
        if (probe) {
            state = State.CLOSED;
            probesInFlight = 0;
        }
        failures = 0;
        return result;
    }

    static void check(boolean ok) {
        if (!ok) {
            throw new AssertionError("self-check failed");
        }
    }

    private static String down() {
        throw new IllegalStateException("down");
    }

    public static void main(String[] a) {
        long[] now = {0};
        CircuitBreaker cb = new CircuitBreaker(2, 10_000, () -> now[0]);
        for (int i = 0; i < 2; i++) {
            check("fallback".equals(cb.call(CircuitBreaker::down, () -> "fallback"))); // counted as a failure
        }
        check(State.OPEN.equals(cb.state()));
        now[0] = 10_000;
        check("x".equals(cb.call(() -> "x")) & State.CLOSED.equals(cb.state()));
        System.out.println("CircuitBreaker ok");
    }
}
