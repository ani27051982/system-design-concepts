import static org.junit.jupiter.api.Assertions.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CachingTest {
    private long now;

    @BeforeEach
    void setUp() {
        now = 0;
    }

    @Test
    void evictsLeastRecentlyUsedFirst() {
        Caching.LruCache<String, Integer> c = new Caching.LruCache<>(2);
        c.put("a", 1);
        c.put("b", 2);
        c.put("c", 3);
        assertNull(c.get("a"));
        assertEquals(Integer.valueOf(2), c.get("b"));
        assertEquals(Integer.valueOf(3), c.get("c"));
    }

    @Test
    void readRefreshesRecency() {
        Caching.LruCache<String, Integer> c = new Caching.LruCache<>(2);
        c.put("a", 1);
        c.put("b", 2);
        assertEquals(Integer.valueOf(1), c.get("a"));
        c.put("c", 3);
        assertNull(c.get("b"));
        assertEquals(Integer.valueOf(1), c.get("a"));
    }

    @Test
    void putExistingKeyRefreshesAndUpdates() {
        Caching.LruCache<String, Integer> c = new Caching.LruCache<>(2);
        c.put("a", 1);
        c.put("b", 2);
        c.put("a", 10);
        c.put("c", 3);
        assertNull(c.get("b"));
        assertEquals(Integer.valueOf(10), c.get("a"));
        assertEquals(List.of("c", "a"), c.keys());
    }

    @Test
    void ttlBoundaryIsExact() {
        Caching.LruCache<String, String> c = new Caching.LruCache<>(5, 10, () -> now, null);
        c.put("k", "v");
        now = 9;
        assertEquals("v", c.get("k"));
        now = 10;
        assertNull(c.get("k"));
        assertEquals(0, c.size());
    }

    @Test
    void rewritingResetsTtl() {
        Caching.LruCache<String, Integer> c = new Caching.LruCache<>(5, 10, () -> now, null);
        c.put("k", 1);
        now = 8;
        c.put("k", 2);
        now = 15;
        assertEquals(Integer.valueOf(2), c.get("k"));
    }

    @Test
    void invalidCapacityAndNullValueRejected() {
        assertThrows(IllegalArgumentException.class, () -> new Caching.LruCache<String, String>(0));
        Caching.LruCache<String, String> c = new Caching.LruCache<>(1);
        assertThrows(IllegalArgumentException.class, () -> c.put("a", null));
    }

    @Test
    void cacheAsideHitsSourceOnce() {
        Caching.CacheAside<String, String> ca =
            new Caching.CacheAside<>(new Caching.LruCache<>(10), k -> k.toUpperCase());
        for (int i = 0; i < 5; i++) {
            assertEquals("A", ca.get("a"));
        }
        assertEquals(1, ca.sourceCalls);
    }

    @Test
    void cacheAsideRefetchesAfterTtl() {
        Caching.CacheAside<String, String> ca = new Caching.CacheAside<>(
            new Caching.LruCache<>(10, 5, () -> now, null), k -> k + k);
        ca.get("x");
        now = 5;
        ca.get("x");
        assertEquals(2, ca.sourceCalls);
    }

    @Test
    void writeThroughUpdatesStoreAndCache() {
        Map<String, Integer> store = new HashMap<>();
        Caching.WriteThrough<String, Integer> wt =
            new Caching.WriteThrough<>(new Caching.LruCache<>(2), store);
        wt.put("a", 1);
        assertEquals(Integer.valueOf(1), store.get("a"));
        wt.put("a", 2);
        assertEquals(Integer.valueOf(2), store.get("a"));
        assertEquals(Integer.valueOf(2), wt.get("a"));
        assertEquals(2, wt.storeWrites);
    }

    @Test
    void writeThroughReadMissLoadsFromStore() {
        Map<String, Integer> store = new HashMap<>();
        store.put("z", 26);
        Caching.WriteThrough<String, Integer> wt =
            new Caching.WriteThrough<>(new Caching.LruCache<>(2), store);
        assertEquals(Integer.valueOf(26), wt.get("z"));
        assertEquals(Integer.valueOf(26), wt.cache.get("z"));
    }

    @Test
    void writeBackDefersStoreUntilFlush() {
        Map<String, Integer> store = new HashMap<>();
        Caching.WriteBack<String, Integer> wb = new Caching.WriteBack<>(5, store);
        wb.put("a", 1);
        wb.put("a", 2);
        assertTrue(store.isEmpty());
        assertEquals(1, wb.flush());
        assertEquals(Integer.valueOf(2), store.get("a"));
        assertEquals(1, wb.storeWrites);
        assertEquals(0, wb.flush());
    }

    @Test
    void writeBackFlushesDirtyEntryOnEviction() {
        Map<String, Integer> store = new HashMap<>();
        Caching.WriteBack<String, Integer> wb = new Caching.WriteBack<>(2, store);
        wb.put("a", 1);
        wb.put("b", 2);
        wb.put("c", 3);
        assertEquals(Integer.valueOf(1), store.get("a"));
        assertFalse(wb.dirty.contains("a"));
    }

    @Test
    void mainPrintsOk() {
        java.io.PrintStream old = System.out;
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        System.setOut(new java.io.PrintStream(buf));
        try {
            Caching.main(new String[0]);
        } finally {
            System.setOut(old);
        }
        assertTrue(buf.toString().contains("Caching ok"));
        assertTrue(buf.toString().contains(": b=null, a=1"));
    }

    @Test
    void classIsInstantiable() {
        assertNotNull(new Caching());
    }

    @Test
    void getMissOnAbsentAndExpiredKeys() {
        Caching.LruCache<String, Integer> c = new Caching.LruCache<>(2, 5, () -> now, null);
        assertNull(c.get("none"));
        c.put("a", 1);
        now = 5;
        assertNull(c.get("a"));
        assertEquals(0L, c.size());
        assertEquals(List.of(), c.keys());
    }

    @Test
    void evictionCallbackReceivesEvictedAndExpiredEntries() {
        List<String> seen = new java.util.ArrayList<>();
        Caching.LruCache<String, Integer> c =
            new Caching.LruCache<>(1, 5, () -> now, (k, v) -> seen.add(k + "=" + v));
        c.put("a", 1);
        c.put("b", 2);
        assertEquals(List.of("a=1"), seen);
        now = 9;
        assertNull(c.get("b"));
        assertEquals(List.of("a=1", "b=2"), seen);
    }

    @Test
    void writeThroughReadMissOnStoreReturnsNullAndCachesNothing() {
        Map<String, Integer> store = new HashMap<>();
        Caching.WriteThrough<String, Integer> wt =
            new Caching.WriteThrough<>(new Caching.LruCache<>(2), store);
        assertNull(wt.get("x"));
        assertEquals(0L, wt.cache.size());
    }

    @Test
    void writeBackReadLoadsFromStoreAndCaches() {
        Map<String, Integer> store = new HashMap<>();
        store.put("s", 9);
        Caching.WriteBack<String, Integer> wb = new Caching.WriteBack<>(2, store);
        assertEquals(Integer.valueOf(9), wb.get("s"));
        assertEquals(List.of("s"), wb.cache.keys());
        assertEquals(Integer.valueOf(9), wb.get("s"));
        assertFalse(wb.dirty.contains("s"));
        assertNull(wb.get("missing"));
        assertEquals(0L, wb.storeWrites);
    }

    @Test
    void writeBackEvictingCleanEntryDoesNotWriteStore() {
        Map<String, Integer> store = new HashMap<>();
        store.put("s", 9);
        Caching.WriteBack<String, Integer> wb = new Caching.WriteBack<>(1, store);
        wb.get("s");
        wb.put("d", 1);
        assertEquals(0L, wb.storeWrites);
        assertEquals(Integer.valueOf(9), store.get("s"));
        assertTrue(wb.dirty.contains("d"));
    }

    @Test
    void flushDoesNotChangeWhatIsEvictedNext() {
        java.util.Map<String, Integer> store = new java.util.HashMap<>();
        Caching.WriteBack<String, Integer> wb = new Caching.WriteBack<>(2, store);
        wb.put("old", 1);
        wb.cache.put("new", 2); // clean, and used later than "old"
        assertEquals(1, wb.flush());
        assertEquals(java.util.List.of("old", "new"), wb.cache.keys());
        assertNull(wb.cache.peek("absent"));
    }
}
