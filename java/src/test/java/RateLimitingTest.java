import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RateLimitingTest {
    long now;

    @BeforeEach
    void setUp() {
        now = 0;
    }

    @Test
    void bucketBurstThenReject() {
        RateLimiting.TokenBucket b = new RateLimiting.TokenBucket(5, 1, () -> now);
        for (int i = 0; i < 5; i++) {
            assertTrue(b.allow());
        }
        assertFalse(b.allow());
    }

    @Test
    void bucketRefillsOverTime() {
        RateLimiting.TokenBucket b = new RateLimiting.TokenBucket(5, 2, () -> now);
        for (int i = 0; i < 5; i++) {
            b.allow();
        }
        now = 1000;
        assertTrue(b.allow());
        assertTrue(b.allow());
        assertFalse(b.allow());
    }

    @Test
    void bucketPartialRefillNotEnough() {
        RateLimiting.TokenBucket b = new RateLimiting.TokenBucket(1, 1, () -> now);
        assertTrue(b.allow());
        now = 500;
        assertFalse(b.allow());
        now = 1000;
        assertTrue(b.allow());
    }

    @Test
    void bucketNeverExceedsCapacityAfterIdle() {
        RateLimiting.TokenBucket b = new RateLimiting.TokenBucket(3, 10, () -> now);
        b.allow();
        now = 1_000_000;
        assertEquals(3.0, b.tokens(), 1e-9);
        assertTrue(b.allow());
        assertTrue(b.allow());
        assertTrue(b.allow());
        assertFalse(b.allow());
    }

    @Test
    void bucketCostAndInvalidArgs() {
        RateLimiting.TokenBucket b = new RateLimiting.TokenBucket(10, 1, () -> now);
        assertTrue(b.allow(7));
        assertFalse(b.allow(4));
        assertThrows(IllegalArgumentException.class, () -> b.allow(0));
        assertThrows(IllegalArgumentException.class, () -> new RateLimiting.TokenBucket(0, 1, () -> now));
    }

    @Test
    void bucketBackwardsClockMintsNothing() {
        now = 10_000;
        RateLimiting.TokenBucket b = new RateLimiting.TokenBucket(2, 1, () -> now);
        b.allow();
        b.allow();
        now = 5000;
        assertFalse(b.allow());
    }

    @Test
    void windowLimitsAndSlides() {
        RateLimiting.SlidingWindowLog w = new RateLimiting.SlidingWindowLog(3, 10_000, () -> now);
        assertTrue(w.allow());
        now = 1000;
        assertTrue(w.allow());
        now = 2000;
        assertTrue(w.allow());
        now = 3000;
        assertFalse(w.allow());
        now = 10_500;
        assertTrue(w.allow());
        assertFalse(w.allow());
    }

    @Test
    void windowEdgeExactlyAtBoundary() {
        RateLimiting.SlidingWindowLog w = new RateLimiting.SlidingWindowLog(1, 10_000, () -> now);
        assertTrue(w.allow());
        now = 9_999;
        assertFalse(w.allow());
        now = 10_000;
        assertTrue(w.allow());
    }

    @Test
    void windowHasNoBoundaryBurst() {
        RateLimiting.SlidingWindowLog w = new RateLimiting.SlidingWindowLog(2, 10_000, () -> now);
        now = 9_000;
        assertTrue(w.allow());
        assertTrue(w.allow());
        now = 11_000;
        assertFalse(w.allow());
    }

    @Test
    void windowRetryAfter() {
        RateLimiting.SlidingWindowLog w = new RateLimiting.SlidingWindowLog(1, 10_000, () -> now);
        assertEquals(0L, w.retryAfterMs());
        w.allow();
        now = 4000;
        assertEquals(6000L, w.retryAfterMs());
    }

    @Test
    void perClientIsolation() {
        RateLimiting.PerClientLimiter lim =
                new RateLimiting.PerClientLimiter(() -> new RateLimiting.TokenBucket(2, 1, () -> now));
        assertTrue(lim.allow("a"));
        assertTrue(lim.allow("a"));
        assertFalse(lim.allow("a"));
        assertTrue(lim.allow("b"));
        assertTrue(lim.allow("b"));
        assertEquals(2, lim.clients());
    }

    @Test
    void perClientWithWindow() {
        RateLimiting.PerClientLimiter lim =
                new RateLimiting.PerClientLimiter(() -> new RateLimiting.SlidingWindowLog(1, 5000, () -> now));
        assertTrue(lim.allow("x"));
        assertFalse(lim.allow("x"));
        assertTrue(lim.allow("y"));
        now = 5000;
        assertTrue(lim.allow("x"));
    }

    @Test
    void mainPrintsOk() {
        java.io.PrintStream orig = System.out;
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        System.setOut(new java.io.PrintStream(buf));
        try {
            RateLimiting.main(new String[0]);
        } finally {
            System.setOut(orig);
        }
        assertTrue(buf.toString().contains("RateLimiting ok"));
    }

    @Test
    void outerClassInstantiable() {
        assertNotNull(new RateLimiting());
    }

    @Test
    void bucketRejectsEachInvalidConfigSide() {
        assertThrows(IllegalArgumentException.class, () -> new RateLimiting.TokenBucket(1, 0, () -> now));
        assertThrows(IllegalArgumentException.class, () -> new RateLimiting.TokenBucket(1, -1, () -> now));
        assertThrows(IllegalArgumentException.class, () -> new RateLimiting.TokenBucket(-1, 1, () -> now));
    }

    @Test
    void bucketRejectsNegativeCost() {
        RateLimiting.TokenBucket b = new RateLimiting.TokenBucket(3, 1, () -> now);
        assertThrows(IllegalArgumentException.class, () -> b.allow(-1));
        assertEquals(3.0, b.tokens(), 1e-9);
    }

    @Test
    void windowRejectsEachInvalidConfigSide() {
        assertThrows(IllegalArgumentException.class, () -> new RateLimiting.SlidingWindowLog(0, 1000, () -> now));
        assertThrows(IllegalArgumentException.class, () -> new RateLimiting.SlidingWindowLog(-1, 1000, () -> now));
        assertThrows(IllegalArgumentException.class, () -> new RateLimiting.SlidingWindowLog(1, 0, () -> now));
        assertThrows(IllegalArgumentException.class, () -> new RateLimiting.SlidingWindowLog(1, -5, () -> now));
    }

    @Test
    void selfCheckHelper() {
        RateLimiting.check(true);
        assertThrows(AssertionError.class, () -> RateLimiting.check(false));
    }

    @Test
    void tokenBucketDoesNotRefillTheSameSecondTwice() {
        long[] t = {100_000};
        RateLimiting.TokenBucket b = new RateLimiting.TokenBucket(1, 1, () -> t[0]);
        int allowed = 0;
        for (int i = 0; i < 20; i++) { // two servers whose clocks differ by one second take turns
            t[0] = 100_000 + 1000L * (i % 2);
            if (b.allow()) allowed++;
        }
        assertEquals(2, allowed);
    }
}
