import java.util.ArrayList;
import java.util.List;
import java.util.function.DoubleConsumer;
import java.util.function.DoubleSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Retries with exponential backoff, cap, full jitter and a retry budget.
 *
 * Production note: use real timers, honour Retry-After and an overall deadline,
 * only retry idempotent operations, and share the budget per downstream.
 */
public class RetriesBackoff {

    public static class RetryableException extends RuntimeException {
        public RetryableException(String m) {
            super(m);
        }
    }

    public static class NonRetryableException extends RuntimeException {
        public NonRetryableException(String m) {
            super(m);
        }
    }

    public static class RetriesExhaustedException extends RuntimeException {
        public final int attempts;

        public RetriesExhaustedException(int attempts, Throwable last) {
            super("gave up after " + attempts + " attempts", last);
            this.attempts = attempts;
        }
    }

    public static double backoffDelay(int attempt, double base, double cap, boolean jitter, DoubleSupplier rand) {
        if (attempt < 0 || base <= 0 || cap <= 0) {
            throw new IllegalArgumentException("attempt must be >= 0 and base/cap positive");
        }
        double ceiling = Math.min(cap, base * Math.pow(2, Math.min(attempt, 62)));
        if (!jitter) {
            return ceiling;
        }
        if (rand == null) {
            throw new IllegalArgumentException("jitter requires a random source");
        }
        return rand.getAsDouble() * ceiling;
    }

    public static class RetryBudget {
        private final double ratio;
        private final double maximum;
        private double tokens;

        public RetryBudget(double ratio, double initial, double maximum) {
            this.ratio = ratio;
            this.maximum = maximum;
            this.tokens = Math.min(initial, maximum);
        }

        public void recordSuccess() {
            tokens = Math.min(maximum, tokens + ratio);
        }

        public boolean trySpend() {
            // ten successes at ratio 0.1 add up to 0.9999999999999999, not to 1.0
            if (tokens >= 1.0 - 1e-9) {
                tokens = Math.max(0.0, tokens - 1.0);
                return true;
            }
            return false;
        }

        public double tokens() {
            return tokens;
        }
    }

    public static class Retrier {
        private final int maxAttempts;
        private final double base;
        private final double cap;
        private final DoubleSupplier rand;
        private final DoubleConsumer sleep;
        private final Predicate<Throwable> retryable;
        private final RetryBudget budget;
        private final boolean jitter;
        private final List<Double> delays = new ArrayList<>();

        public Retrier(int maxAttempts, double base, double cap, DoubleSupplier rand, DoubleConsumer sleep,
                       Predicate<Throwable> retryable, RetryBudget budget, boolean jitter) {
            if (maxAttempts < 1) {
                throw new IllegalArgumentException("maxAttempts must be >= 1");
            }
            this.maxAttempts = maxAttempts;
            this.base = base;
            this.cap = cap;
            this.rand = rand;
            this.sleep = sleep;
            this.retryable = retryable;
            this.budget = budget;
            this.jitter = jitter;
        }

        public Retrier(int maxAttempts, double base, double cap, DoubleSupplier rand, DoubleConsumer sleep) {
            this(maxAttempts, base, cap, rand, sleep, t -> t instanceof RetryableException, null, true);
        }

        public List<Double> delays() {
            return delays;
        }

        public <T> T run(Supplier<T> fn) {
            int attempt = 0;
            while (true) {
                T result;
                try {
                    result = fn.get();
                } catch (RuntimeException e) {
                    if (!retryable.test(e)) {
                        throw e;
                    }
                    attempt++;
                    if (attempt >= maxAttempts) {
                        throw new RetriesExhaustedException(attempt, e);
                    }
                    if (budget != null && !budget.trySpend()) {
                        throw new RetriesExhaustedException(attempt, e);
                    }
                    double d = backoffDelay(attempt - 1, base, cap, jitter, rand);
                    delays.add(d);
                    sleep.accept(d);
                    continue;
                }
                if (budget != null) {
                    budget.recordSuccess();
                }
                return result;
            }
        }
    }

    static void check(boolean ok) {
        if (!ok) {
            throw new AssertionError("self-check failed");
        }
    }

    public static void main(String[] a) {
        int[] n = {0};
        List<Double> slept = new ArrayList<>();
        Retrier r = new Retrier(5, 1, 10, null, slept::add, t -> t instanceof RetryableException, null, false);
        String out = r.run(() -> {
            if (++n[0] < 3) throw new RetryableException("503");
            return "done";
        });
        check("done".equals(out) & slept.equals(List.of(1.0, 2.0)));
        System.out.println("RetriesBackoff ok");
    }
}
