import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CdnTest {
    private long now;
    private Cdn.Origin origin;
    private Cdn.Edge edge;

    @BeforeEach
    void setUp() {
        now = 0;
        origin = new Cdn.Origin();
        origin.publish("/a", "v1", 10);
        edge = new Cdn.Edge(origin, () -> now);
    }

    @Test
    void missThenHitWithoutSecondOriginCall() {
        Cdn.EdgeResult first = edge.get("/a");
        assertEquals("MISS", first.status);
        assertEquals("v1", first.body);
        assertEquals("HIT", edge.get("/a").status);
        assertEquals(1, origin.calls.get());
    }

    @Test
    void freshUntilExactMaxAge() {
        edge.get("/a");
        now = 9;
        assertEquals("HIT", edge.get("/a").status);
        now = 10;
        assertEquals("REVALIDATED", edge.get("/a").status);
        assertEquals(2, origin.calls.get());
    }

    @Test
    void expiredEntryWithChangedContentIsRefetched() {
        edge.get("/a");
        origin.publish("/a", "v2", 10);
        now = 10;
        Cdn.EdgeResult r = edge.get("/a");
        assertEquals("MISS", r.status);
        assertEquals("v2", r.body);
        assertEquals("HIT", edge.get("/a").status);
    }

    @Test
    void etagRevalidationExtendsFreshness() {
        edge.get("/a");
        now = 10;
        assertEquals("REVALIDATED", edge.get("/a").status);
        assertEquals(1, origin.notModified.get());
        now = 19;
        assertEquals("HIT", edge.get("/a").status);
        assertEquals(2, origin.calls.get());
    }

    @Test
    void unknownPathThrowsAndIsNotCached() {
        assertThrows(Cdn.NotFoundException.class, () -> edge.get("/missing"));
        assertThrows(Cdn.NotFoundException.class, () -> edge.get("/missing"));
        assertEquals(2, origin.calls.get());
    }

    @Test
    void hashedNameChangesWithContent() {
        String n1 = Cdn.hashedName("app.js", "one");
        assertEquals(n1, Cdn.hashedName("app.js", "one"));
        assertNotEquals(n1, Cdn.hashedName("app.js", "two"));
        assertTrue(n1.startsWith("app.") && n1.endsWith(".js"));
        assertEquals("app.js".length() + 9, n1.length());
        assertTrue(Cdn.hashedName("LICENSE", "x").startsWith("LICENSE."));
    }

    @Test
    void hashedAssetDeployNeverServesStaleContent() {
        String old = origin.publishAsset("app.js", "old");
        assertEquals("old", edge.get(old).body);
        String fresh = origin.publishAsset("app.js", "new");
        assertNotEquals(old, fresh);
        assertEquals("new", edge.get(fresh).body);
        now = 1000;
        assertEquals("HIT", edge.get(old).status);
        assertEquals(2, origin.calls.get());
    }

    @Test
    void fortyConcurrentMissesCauseExactlyOneOriginCall() throws Exception {
        origin.gate = new CountDownLatch(1);
        List<Cdn.EdgeResult> results = Collections.synchronizedList(new ArrayList<>());
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            Thread t = new Thread(() -> results.add(edge.get("/a")));
            threads.add(t);
            t.start();
        }
        origin.entered.await();
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (edge.collapsed.get() < 39 && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
        origin.gate.countDown();
        for (Thread t : threads) {
            t.join(10_000);
        }
        assertEquals(1, origin.calls.get());
        assertEquals(40, results.size());
        int misses = 0;
        int collapsed = 0;
        for (Cdn.EdgeResult r : results) {
            assertEquals("v1", r.body);
            if (r.status.equals("MISS")) {
                misses++;
            } else if (r.status.equals("COLLAPSED")) {
                collapsed++;
            }
        }
        assertEquals(1, misses);
        assertEquals(39, collapsed);
    }

    @Test
    void collapsedWaitersShareOriginError() throws Exception {
        origin.gate = new CountDownLatch(1);
        List<Throwable> errors = Collections.synchronizedList(new ArrayList<>());
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            Thread t = new Thread(() -> {
                try {
                    edge.get("/nope");
                } catch (Cdn.NotFoundException e) {
                    errors.add(e);
                }
            });
            threads.add(t);
            t.start();
        }
        origin.entered.await();
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (edge.collapsed.get() < 4 && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
        origin.gate.countDown();
        for (Thread t : threads) {
            t.join(10_000);
        }
        assertEquals(1, origin.calls.get());
        assertEquals(5, errors.size());
    }

    @Test
    void mainPrintsOk() {
        java.io.PrintStream old = System.out;
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        System.setOut(new java.io.PrintStream(buf));
        try {
            Cdn.main(new String[0]);
        } finally {
            System.setOut(old);
        }
        assertTrue(buf.toString().contains("Cdn ok"));
        assertTrue(buf.toString().contains(": MISS, HIT"));
    }

    @Test
    void classIsInstantiable() {
        assertNotNull(new Cdn());
    }

    @Test
    void interruptedGateWaitKeepsInterruptFlagAndStillFetches() {
        origin.gate = new CountDownLatch(1);
        Thread.currentThread().interrupt();
        try {
            Cdn.OriginResponse r = origin.fetch("/a", null);
            assertTrue(Thread.currentThread().isInterrupted());
            assertEquals(200L, r.status);
            assertEquals("v1", r.body);
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void interruptedWaiterFailsWithIllegalState() throws Exception {
        origin.gate = new CountDownLatch(1);
        Thread leader = new Thread(() -> edge.get("/a"));
        leader.start();
        origin.entered.await();
        Thread.currentThread().interrupt();
        try {
            assertThrows(IllegalStateException.class, () -> edge.get("/a"));
        } finally {
            Thread.interrupted();
            origin.gate.countDown();
            leader.join(10_000);
        }
        assertEquals(1, edge.collapsed.get());
        assertEquals("HIT", edge.get("/a").status);
    }

    @Test
    void publishAssetServesUnderHashedPathWithLongMaxAge() {
        String path = origin.publishAsset("app.js", "body");
        assertEquals("/" + Cdn.hashedName("app.js", "body"), path);
        assertEquals("MISS", edge.get(path).status);
        now = 365L * 24 * 3600 - 1;
        assertEquals("HIT", edge.get(path).status);
        now = 365L * 24 * 3600;
        assertEquals("REVALIDATED", edge.get(path).status);
        assertEquals(1, origin.notModified.get());
    }

    @Test
    void originNotFoundExceptionCarriesPath() {
        Cdn.NotFoundException e = assertThrows(Cdn.NotFoundException.class, () -> origin.fetch("/zz", null));
        assertEquals("/zz", e.getMessage());
    }

    @Test
    void unknownDigestAlgorithmIsWrapped() {
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> Cdn.digestHex("NOPE-1", "x"));
        assertNotNull(e.getCause());
        assertEquals(Cdn.sha1("abc"), Cdn.digestHex("SHA-1", "abc"));
    }
}
