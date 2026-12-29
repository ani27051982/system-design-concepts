import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RetriesBackoffTest {
    int calls;
    List<Double> slept;

    @BeforeEach
    void setUp() {
        calls = 0;
        slept = new ArrayList<>();
    }

    Supplier<String> flaky(int failTimes, RuntimeException ex) {
        return () -> {
            calls++;
            if (calls <= failTimes) {
                throw ex;
            }
            return "ok";
        };
    }

    RetriesBackoff.Retrier retrier(int max) {
        return new RetriesBackoff.Retrier(max, 1, 100, () -> 1.0, slept::add);
    }

    @Test
    void exactExponentialDelays() {
        double[] expected = {0.5, 1.0, 2.0, 4.0, 8.0};
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], RetriesBackoff.backoffDelay(i, 0.5, 1000, false, null), 1e-12);
        }
    }

    @Test
    void delayIsCapped() {
        double[] expected = {1, 2, 4, 8, 10, 10};
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], RetriesBackoff.backoffDelay(i, 1, 10, false, null), 1e-12);
        }
        assertEquals(10.0, RetriesBackoff.backoffDelay(10_000, 1, 10, false, null), 1e-12);
    }

    @Test
    void fullJitterBounds() {
        Random rng = new Random(42);
        for (int attempt = 0; attempt < 8; attempt++) {
            double ceiling = Math.min(30, Math.pow(2, attempt));
            for (int i = 0; i < 200; i++) {
                double d = RetriesBackoff.backoffDelay(attempt, 1, 30, true, rng::nextDouble);
                assertTrue(d >= 0 && d <= ceiling);
            }
        }
    }

    @Test
    void jitterScalesWithRandomSource() {
        assertEquals(0.0, RetriesBackoff.backoffDelay(3, 1, 100, true, () -> 0.0), 1e-12);
        assertEquals(4.0, RetriesBackoff.backoffDelay(3, 1, 100, true, () -> 0.5), 1e-12);
        assertThrows(IllegalArgumentException.class, () -> RetriesBackoff.backoffDelay(3, 1, 100, true, null));
    }

    @Test
    void invalidArguments() {
        assertThrows(IllegalArgumentException.class, () -> RetriesBackoff.backoffDelay(-1, 1, 10, false, null));
        assertThrows(IllegalArgumentException.class, () -> retrier(0));
    }

    @Test
    void retriesUntilSuccessWithExactSleeps() {
        String r = retrier(5).run(flaky(3, new RetriesBackoff.RetryableException("x")));
        assertEquals("ok", r);
        assertEquals(4, calls);
        assertEquals(List.of(1.0, 2.0, 4.0), slept);
    }

    @Test
    void givesUpAfterMaxAttempts() {
        RetriesBackoff.RetriesExhaustedException e = assertThrows(RetriesBackoff.RetriesExhaustedException.class,
                () -> retrier(3).run(flaky(100, new RetriesBackoff.RetryableException("x"))));
        assertEquals(3, e.attempts);
        assertEquals(3, calls);
        assertEquals(2, slept.size());
    }

    @Test
    void nonRetryableNotRetried() {
        assertThrows(RetriesBackoff.NonRetryableException.class,
                () -> retrier(5).run(flaky(5, new RetriesBackoff.NonRetryableException("bad"))));
        assertEquals(1, calls);
        assertTrue(slept.isEmpty());
    }

    @Test
    void successFirstTryNeverSleeps() {
        assertEquals("ok", retrier(5).run(flaky(0, null)));
        assertTrue(slept.isEmpty());
    }

    @Test
    void retryBudgetStopsRetryStorm() {
        RetriesBackoff.RetryBudget budget = new RetriesBackoff.RetryBudget(0.1, 2, 2);
        RetriesBackoff.Retrier r = new RetriesBackoff.Retrier(10, 1, 10, () -> 1.0, d -> { },
                t -> t instanceof RetriesBackoff.RetryableException, budget, true);
        assertThrows(RetriesBackoff.RetriesExhaustedException.class,
                () -> r.run(flaky(100, new RetriesBackoff.RetryableException("x"))));
        assertEquals(3, calls);
        calls = 0;
        assertThrows(RetriesBackoff.RetriesExhaustedException.class,
                () -> r.run(flaky(100, new RetriesBackoff.RetryableException("x"))));
        assertEquals(1, calls);
    }

    @Test
    void budgetRefillsOnSuccess() {
        RetriesBackoff.RetryBudget b = new RetriesBackoff.RetryBudget(0.5, 0, 5);
        assertFalse(b.trySpend());
        b.recordSuccess();
        b.recordSuccess();
        assertTrue(b.trySpend());
        assertFalse(b.trySpend());
        for (int i = 0; i < 100; i++) {
            b.recordSuccess();
        }
        assertEquals(5.0, b.tokens(), 1e-9);
    }

    @Test
    void mainPrintsOk() {
        java.io.PrintStream orig = System.out;
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        System.setOut(new java.io.PrintStream(buf));
        try {
            RetriesBackoff.main(new String[0]);
        } finally {
            System.setOut(orig);
        }
        assertTrue(buf.toString().contains("RetriesBackoff ok"));
    }

    @Test
    void selfCheckHelper() {
        RetriesBackoff.check(true);
        assertThrows(AssertionError.class, () -> RetriesBackoff.check(false));
    }

    @Test
    void backoffRejectsEachInvalidArgument() {
        assertThrows(IllegalArgumentException.class, () -> RetriesBackoff.backoffDelay(0, 0, 10, false, null));
        assertThrows(IllegalArgumentException.class, () -> RetriesBackoff.backoffDelay(0, 1, 0, false, null));
        assertThrows(IllegalArgumentException.class, () -> RetriesBackoff.backoffDelay(0, -1, 10, false, null));
        assertThrows(IllegalArgumentException.class, () -> RetriesBackoff.backoffDelay(0, 1, -10, false, null));
        assertEquals(1.0, RetriesBackoff.backoffDelay(0, 1, 10, false, null), 1e-12);
    }

    @Test
    void delaysRecordedInOrder() {
        RetriesBackoff.Retrier r = retrier(5);
        assertTrue(r.delays().isEmpty());
        r.run(flaky(2, new RetriesBackoff.RetryableException("x")));
        assertEquals(List.of(1.0, 2.0), r.delays());
        assertEquals(r.delays(), slept);
    }

    @Test
    void budgetCreditedOnSuccessAndStartsCapped() {
        RetriesBackoff.RetryBudget budget = new RetriesBackoff.RetryBudget(0.25, 10, 2);
        assertEquals(2.0, budget.tokens(), 1e-12);
        assertTrue(budget.trySpend());
        assertTrue(budget.trySpend());
        assertFalse(budget.trySpend());
        RetriesBackoff.Retrier r = new RetriesBackoff.Retrier(3, 1, 10, () -> 1.0, d -> { },
                t -> t instanceof RetriesBackoff.RetryableException, budget, true);
        assertEquals("ok", r.run(flaky(0, null)));
        assertEquals(0.25, budget.tokens(), 1e-12);
    }

    @Test
    void exhaustedExceptionCarriesCauseAndMessage() {
        RetriesBackoff.RetryableException cause = new RetriesBackoff.RetryableException("503");
        RetriesBackoff.RetriesExhaustedException e = assertThrows(RetriesBackoff.RetriesExhaustedException.class,
                () -> retrier(2).run(flaky(100, cause)));
        assertSame(cause, e.getCause());
        assertEquals("gave up after 2 attempts", e.getMessage());
        assertEquals("503", cause.getMessage());
    }

    @Test
    void singleAttemptNeverRetriesOrSleeps() {
        assertThrows(RetriesBackoff.RetriesExhaustedException.class,
                () -> retrier(1).run(flaky(100, new RetriesBackoff.RetryableException("x"))));
        assertEquals(1, calls);
        assertTrue(slept.isEmpty());
    }

    @Test
    void customPredicateAndNoJitterUsesPlainCeiling() {
        RetriesBackoff.Retrier r = new RetriesBackoff.Retrier(4, 2, 5, null, slept::add,
                t -> t instanceof IllegalStateException, null, false);
        assertEquals("ok", r.run(flaky(3, new IllegalStateException("x"))));
        assertEquals(List.of(2.0, 4.0, 5.0), slept);
    }

    @Test
    void outerClassInstantiable() {
        assertNotNull(new RetriesBackoff());
    }

    @Test
    void tenSuccessesAtTenPercentPayForExactlyOneRetry() {
        RetriesBackoff.RetryBudget budget = new RetriesBackoff.RetryBudget(0.1, 0, 10);
        for (int i = 0; i < 9; i++) budget.recordSuccess();
        assertFalse(budget.trySpend());
        budget.recordSuccess();
        assertTrue(budget.trySpend());
        assertFalse(budget.trySpend());
    }
}
