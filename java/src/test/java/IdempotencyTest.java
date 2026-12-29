import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class IdempotencyTest {
    long now;
    AtomicInteger counter;

    @BeforeEach
    void setUp() {
        now = 0;
        counter = new AtomicInteger();
    }

    String op() {
        return "result-" + counter.incrementAndGet();
    }

    @Test
    void firstCallExecutes() {
        Idempotency s = new Idempotency(() -> now, 1000);
        assertEquals("result-1", s.execute("k1", "body", this::op));
        assertEquals(1, counter.get());
    }

    @Test
    void replayReturnsStoredResult() {
        Idempotency s = new Idempotency(() -> now, 1000);
        String first = s.execute("k1", "body", this::op);
        for (int i = 0; i < 5; i++) {
            assertEquals(first, s.execute("k1", "body", this::op));
        }
        assertEquals(1, counter.get());
    }

    @Test
    void differentKeysRunSeparately() {
        Idempotency s = new Idempotency(() -> now, 1000);
        assertEquals("result-1", s.execute("a", "b", this::op));
        assertEquals("result-2", s.execute("b", "b", this::op));
    }

    @Test
    void sameKeyDifferentBodyIsConflict() {
        Idempotency s = new Idempotency(() -> now, 1000);
        s.execute("k1", "amount=5", this::op);
        assertThrows(Idempotency.ConflictException.class, () -> s.execute("k1", "amount=500", this::op));
        assertEquals(1, counter.get());
    }

    @Test
    void expiryAllowsReexecution() {
        Idempotency s = new Idempotency(() -> now, 100);
        s.execute("k", "b", this::op);
        now = 99;
        assertEquals("result-1", s.execute("k", "b", this::op));
        now = 100;
        assertEquals("result-2", s.execute("k", "b", this::op));
        assertEquals(2, counter.get());
    }

    @Test
    void expiredKeyAcceptsNewBody() {
        Idempotency s = new Idempotency(() -> now, 10);
        s.execute("k", "one", this::op);
        now = 10;
        assertEquals("result-2", s.execute("k", "two", this::op));
    }

    @Test
    void failedOperationNotCached() {
        Idempotency s = new Idempotency(() -> now, 1000);
        assertThrows(IllegalStateException.class, () -> s.execute("k", "b", () -> {
            counter.incrementAndGet();
            throw new IllegalStateException("boom");
        }));
        assertEquals(0, s.size());
        assertEquals("fine", s.execute("k", "b", () -> {
            counter.incrementAndGet();
            return "fine";
        }));
        assertEquals(2, counter.get());
    }

    @Test
    void thirtyConcurrentDuplicatesExecuteOnce() throws Exception {
        Idempotency s = new Idempotency(() -> now, 1000);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        List<String> results = Collections.synchronizedList(new ArrayList<>());
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            Thread t = new Thread(() -> results.add(s.execute("pay-1", "amount=10", () -> {
                calls.incrementAndGet();
                started.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return "paid";
            })));
            threads.add(t);
            t.start();
        }
        assertTrue(started.await(5, TimeUnit.SECONDS));
        release.countDown();
        for (Thread t : threads) {
            t.join(10_000);
        }
        assertEquals(1, calls.get());
        assertEquals(30, results.size());
        for (String r : results) {
            assertEquals("paid", r);
        }
    }

    @Test
    void inFlightDuplicateWithDifferentBodyConflicts() {
        Idempotency s = new Idempotency(() -> now, 1000);
        List<Exception> errors = new ArrayList<>();
        String r = s.execute("k", "mine", () -> {
            try {
                s.execute("k", "other", () -> "x");
            } catch (Idempotency.ConflictException e) {
                errors.add(e);
            }
            return "done";
        });
        assertEquals("done", r);
        assertEquals(1, errors.size());
    }

    @Test
    void invalidTtl() {
        assertThrows(IllegalArgumentException.class, () -> new Idempotency(() -> now, 0));
    }

    @Test
    void mainPrintsOk() {
        java.io.PrintStream orig = System.out;
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        System.setOut(new java.io.PrintStream(buf));
        try {
            Idempotency.main(new String[0]);
        } finally {
            System.setOut(orig);
        }
        assertTrue(buf.toString().contains("Idempotency ok"));
    }

    @Test
    void selfCheckHelper() {
        Idempotency.check(true);
        assertThrows(AssertionError.class, () -> Idempotency.check(false));
    }

    @Test
    void hashBodyIsHexSha256() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                Idempotency.hashBody("abc"));
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                Idempotency.hashBody(""));
    }

    @Test
    void unknownDigestAlgorithmIsIllegalState() {
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> Idempotency.digestHex("NO-SUCH-ALGORITHM", "x"));
        assertTrue(e.getCause() instanceof java.security.NoSuchAlgorithmException);
        assertEquals(Idempotency.hashBody("x"), Idempotency.digestHex("SHA-256", "x"));
    }

    @Test
    void sizeCountsStoredRecords() {
        Idempotency s = new Idempotency(() -> now, 1000);
        assertEquals(0, s.size());
        s.execute("a", "b", this::op);
        s.execute("c", "b", this::op);
        s.execute("a", "b", this::op);
        assertEquals(2, s.size());
    }

    @Test
    void conflictMessageNamesKey() {
        Idempotency s = new Idempotency(() -> now, 1000);
        s.execute("k9", "one", this::op);
        Idempotency.ConflictException e = assertThrows(Idempotency.ConflictException.class,
                () -> s.execute("k9", "two", this::op));
        assertEquals("key 'k9' reused with a different body", e.getMessage());
    }

    @Test
    void failedOperationDoesNotRefreshExpiredNeighbour() {
        Idempotency s = new Idempotency(() -> now, 100);
        s.execute("ok", "b", this::op);
        assertThrows(IllegalStateException.class, () -> s.execute("bad", "b", () -> {
            throw new IllegalStateException("boom");
        }));
        assertEquals(1, s.size());
    }

    static void awaitWaiting(Thread t) {
        while (t.getState() != Thread.State.WAITING) {
            Thread.yield();
        }
    }

    @Test
    void waiterSharesOwnersFailure() throws Exception {
        Idempotency s = new Idempotency(() -> now, 1000);
        CountDownLatch inOp = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        IllegalStateException boom = new IllegalStateException("boom");
        List<Throwable> errors = Collections.synchronizedList(new ArrayList<>());
        Thread owner = new Thread(() -> {
            try {
                s.execute("k", "b", () -> {
                    inOp.countDown();
                    try {
                        release.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    throw boom;
                });
            } catch (RuntimeException e) {
                errors.add(e);
            }
        });
        Thread waiter = new Thread(() -> {
            try {
                s.execute("k", "b", () -> "never");
            } catch (RuntimeException e) {
                errors.add(e);
            }
        });
        owner.start();
        assertTrue(inOp.await(5, TimeUnit.SECONDS));
        waiter.start();
        awaitWaiting(waiter);
        release.countDown();
        owner.join(10_000);
        waiter.join(10_000);
        assertEquals(2, errors.size());
        assertSame(boom, errors.get(0));
        assertSame(boom, errors.get(1));
        assertEquals(0, s.size());
    }

    @Test
    void interruptedWaiterFailsAndKeepsInterruptFlag() throws Exception {
        Idempotency s = new Idempotency(() -> now, 1000);
        CountDownLatch inOp = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        List<Throwable> errors = Collections.synchronizedList(new ArrayList<>());
        boolean[] flag = {false};
        Thread owner = new Thread(() -> s.execute("k", "b", () -> {
            inOp.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return "done";
        }));
        Thread waiter = new Thread(() -> {
            try {
                s.execute("k", "b", () -> "never");
            } catch (IllegalStateException e) {
                errors.add(e);
                flag[0] = Thread.currentThread().isInterrupted();
            }
        });
        owner.start();
        assertTrue(inOp.await(5, TimeUnit.SECONDS));
        waiter.start();
        awaitWaiting(waiter);
        waiter.interrupt();
        waiter.join(10_000);
        release.countDown();
        owner.join(10_000);
        assertEquals(1, errors.size());
        assertTrue(errors.get(0).getCause() instanceof InterruptedException);
        assertTrue(flag[0]);
        assertEquals("done", s.execute("k", "b", this::op));
        assertEquals(0, counter.get());
    }

    @Test
    void errorInTheOperationReachesTheWaitersInsteadOfBlockingThem() throws Exception {
        Idempotency store = new Idempotency(() -> 0L, 1000);
        java.util.concurrent.CountDownLatch started = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch fail = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            java.util.concurrent.Future<String> owner = pool.submit(() -> store.execute("k", "b", () -> {
                started.countDown();
                try { fail.await(); } catch (InterruptedException e) { throw new IllegalStateException(e); }
                throw new OutOfMemoryError("simulated");
            }));
            started.await();
            Thread[] waiting = new Thread[1];
            java.util.concurrent.Future<String> waiter = pool.submit(() -> {
                waiting[0] = Thread.currentThread();
                return store.execute("k", "b", () -> "never runs");
            });
            while (waiting[0] == null || waiting[0].getState() != Thread.State.WAITING) Thread.sleep(1);
            fail.countDown();
            for (java.util.concurrent.Future<String> f : java.util.List.of(owner, waiter)) {
                java.util.concurrent.ExecutionException e = assertThrows(java.util.concurrent.ExecutionException.class,
                    () -> f.get(5, java.util.concurrent.TimeUnit.SECONDS));
                assertTrue(e.getCause() instanceof OutOfMemoryError);
            }
            assertEquals(0, store.size());
        } finally {
            pool.shutdownNow();
        }
    }
}
