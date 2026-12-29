import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CircuitBreakerTest {
    long now;
    int calls;
    boolean fail;

    @BeforeEach
    void setUp() {
        now = 0;
        calls = 0;
        fail = true;
    }

    String dep() {
        calls++;
        if (fail) {
            throw new IllegalStateException("down");
        }
        return "ok";
    }

    void trip(CircuitBreaker b, int n) {
        for (int i = 0; i < n; i++) {
            assertThrows(IllegalStateException.class, () -> b.call(this::dep));
        }
    }

    @Test
    void startsClosedAndPassesCalls() {
        CircuitBreaker b = new CircuitBreaker(3, 10_000, () -> now);
        fail = false;
        assertEquals(CircuitBreaker.State.CLOSED, b.state());
        assertEquals("ok", b.call(this::dep));
    }

    @Test
    void opensAfterThresholdFailures() {
        CircuitBreaker b = new CircuitBreaker(3, 10_000, () -> now);
        trip(b, 2);
        assertEquals(CircuitBreaker.State.CLOSED, b.state());
        trip(b, 1);
        assertEquals(CircuitBreaker.State.OPEN, b.state());
    }

    @Test
    void successResetsConsecutiveFailures() {
        CircuitBreaker b = new CircuitBreaker(3, 10_000, () -> now);
        trip(b, 2);
        fail = false;
        b.call(this::dep);
        fail = true;
        trip(b, 2);
        assertEquals(CircuitBreaker.State.CLOSED, b.state());
    }

    @Test
    void openCircuitNeverCallsDependency() {
        CircuitBreaker b = new CircuitBreaker(2, 10_000, () -> now);
        trip(b, 2);
        assertEquals(2, calls);
        for (int i = 0; i < 5; i++) {
            assertThrows(CircuitBreaker.CircuitOpenException.class, () -> b.call(this::dep));
        }
        assertEquals(2, calls);
        assertEquals(5, b.rejected());
    }

    @Test
    void halfOpenAfterCooldownAndSuccessCloses() {
        CircuitBreaker b = new CircuitBreaker(2, 10_000, () -> now);
        trip(b, 2);
        now = 9_999;
        assertEquals(CircuitBreaker.State.OPEN, b.state());
        now = 10_000;
        assertEquals(CircuitBreaker.State.HALF_OPEN, b.state());
        fail = false;
        assertEquals("ok", b.call(this::dep));
        assertEquals(CircuitBreaker.State.CLOSED, b.state());
        assertEquals(3, calls);
    }

    @Test
    void failedProbeReopensAndRestartsCooldown() {
        CircuitBreaker b = new CircuitBreaker(2, 10_000, () -> now);
        trip(b, 2);
        now = 10_000;
        trip(b, 1);
        assertEquals(CircuitBreaker.State.OPEN, b.state());
        now = 19_000;
        assertEquals(CircuitBreaker.State.OPEN, b.state());
        now = 20_000;
        assertEquals(CircuitBreaker.State.HALF_OPEN, b.state());
    }

    @Test
    void halfOpenLimitsProbeCalls() {
        CircuitBreaker b = new CircuitBreaker(1, 5_000, () -> now, 1);
        trip(b, 1);
        now = 5_000;
        int[] inner = {0};
        String r = b.call(() -> {
            assertThrows(CircuitBreaker.CircuitOpenException.class, () -> b.call(this::dep));
            inner[0]++;
            return "ok";
        });
        assertEquals("ok", r);
        assertEquals(1, inner[0]);
        assertEquals(1, calls);
    }

    @Test
    void fallbackWhenOpenAndOnFailure() {
        CircuitBreaker b = new CircuitBreaker(2, 10_000, () -> now);
        assertEquals("cached", b.call(this::dep, () -> "cached"));
        assertEquals("cached", b.call(this::dep, () -> "cached"));
        assertEquals(CircuitBreaker.State.OPEN, b.state());
        int before = calls;
        assertEquals("cached", b.call(this::dep, () -> "cached"));
        assertEquals(before, calls);
    }

    @Test
    void invalidConfig() {
        assertThrows(IllegalArgumentException.class, () -> new CircuitBreaker(0, 1, () -> now));
        assertThrows(IllegalArgumentException.class, () -> new CircuitBreaker(1, -1, () -> now));
    }

    @Test
    void mainPrintsOk() {
        java.io.PrintStream orig = System.out;
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        System.setOut(new java.io.PrintStream(buf));
        try {
            CircuitBreaker.main(new String[0]);
        } finally {
            System.setOut(orig);
        }
        assertTrue(buf.toString().contains("CircuitBreaker ok"));
    }

    @Test
    void invalidConfigEachSide() {
        assertThrows(IllegalArgumentException.class, () -> new CircuitBreaker(1, 1, () -> now, 0));
        assertThrows(IllegalArgumentException.class, () -> new CircuitBreaker(-1, 1, () -> now, 1));
        assertThrows(IllegalArgumentException.class, () -> new CircuitBreaker(1, -1, () -> now, 1));
        CircuitBreaker zeroCooldown = new CircuitBreaker(1, 0, () -> now, 1);
        trip(zeroCooldown, 1);
        assertEquals(CircuitBreaker.State.HALF_OPEN, zeroCooldown.state());
    }

    @Test
    void openExceptionMessage() {
        CircuitBreaker b = new CircuitBreaker(1, 10_000, () -> now);
        trip(b, 1);
        CircuitBreaker.CircuitOpenException e =
                assertThrows(CircuitBreaker.CircuitOpenException.class, () -> b.call(this::dep));
        assertEquals("circuit is open", e.getMessage());
    }

    @Test
    void fallbackUsedWhenHalfOpenProbeSlotsExhausted() {
        CircuitBreaker b = new CircuitBreaker(1, 5_000, () -> now, 1);
        trip(b, 1);
        now = 5_000;
        String r = b.call(() -> {
            assertEquals("fb", b.call(this::dep, () -> "fb"));
            return "ok";
        });
        assertEquals("ok", r);
        assertEquals(1, b.rejected());
        assertEquals(1, calls);
    }

    @Test
    void multipleProbesAllowedUpToLimit() {
        CircuitBreaker b = new CircuitBreaker(1, 5_000, () -> now, 2);
        trip(b, 1);
        now = 5_000;
        String r = b.call(() -> b.call(() -> {
            assertThrows(CircuitBreaker.CircuitOpenException.class, () -> b.call(this::dep));
            return "inner";
        }));
        assertEquals("inner", r);
        assertEquals(CircuitBreaker.State.CLOSED, b.state());
    }

    @Test
    void failedProbeFallsBackAndReopens() {
        CircuitBreaker b = new CircuitBreaker(1, 5_000, () -> now);
        trip(b, 1);
        now = 5_000;
        assertEquals("fb", b.call(this::dep, () -> "fb"));
        assertEquals(CircuitBreaker.State.OPEN, b.state());
    }

    @Test
    void successInClosedStateWithFallbackIgnoresFallback() {
        CircuitBreaker b = new CircuitBreaker(2, 5_000, () -> now);
        fail = false;
        assertEquals("ok", b.call(this::dep, () -> "fb"));
        assertEquals(0, b.rejected());
    }

    @Test
    void selfCheckHelper() {
        CircuitBreaker.check(true);
        assertThrows(AssertionError.class, () -> CircuitBreaker.check(false));
    }

    @Test
    void errorGivesTheProbeSlotBack() {
        long[] now = {0};
        CircuitBreaker cb = new CircuitBreaker(1, 10, () -> now[0]);
        java.util.function.Supplier<String> error = () -> { throw new StackOverflowError(); };
        assertThrows(StackOverflowError.class, () -> cb.call(error)); // closed: nothing to give back
        assertThrows(IllegalStateException.class, () -> cb.call(() -> { throw new IllegalStateException("down"); }));
        now[0] = 10;
        assertThrows(StackOverflowError.class, () -> cb.call(error)); // this was the only probe
        assertEquals("up", cb.call(() -> "up"));
        assertEquals(CircuitBreaker.State.CLOSED, cb.state());
    }
}
