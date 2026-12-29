import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CapstoneUrlShortenerTest {
    long now;

    @BeforeEach
    void setUp() { now = 1_700_000_100_000L; }

    CapstoneUrlShortener.UrlShortener make(int shards, int cache, int cap, double rate) {
        return new CapstoneUrlShortener.UrlShortener(() -> now, shards, cache, cap, rate);
    }

    @Test
    void base62RoundTripAndKnownValues() {
        long[] ns = {0, 1, 61, 62, 63, 3844, 1_000_000_000_000L, Long.MAX_VALUE};
        for (long n : ns) assertEquals(n, CapstoneUrlShortener.base62Decode(CapstoneUrlShortener.base62Encode(n)));
        assertEquals("z", CapstoneUrlShortener.base62Encode(61));
        assertEquals("10", CapstoneUrlShortener.base62Encode(62));
        assertThrows(IllegalArgumentException.class, () -> CapstoneUrlShortener.base62Encode(-1));
    }

    @Test
    void generatedCodesUniqueEvenInSameMillisecond() {
        CapstoneUrlShortener.UrlShortener s = make(4, 100, 1_000_000, 1e9);
        Set<String> codes = new HashSet<>();
        for (int i = 0; i < 3000; i++) codes.add(s.shorten("c", "https://example.com/" + i, null, false));
        assertEquals(3000, codes.size());
    }

    @Test
    void idsStrictlyIncreaseAndEmbedMachine() {
        CapstoneUrlShortener.IdGenerator g = new CapstoneUrlShortener.IdGenerator(7, () -> now);
        long a = g.nextId(), b = g.nextId();
        assertTrue(b > a);
        assertEquals(7, (a >> 12) & 0x3FF);
    }

    @Test
    void clockBackwardsRefused() {
        CapstoneUrlShortener.IdGenerator g = new CapstoneUrlShortener.IdGenerator(1, () -> now);
        g.nextId();
        now -= 1;
        assertThrows(IllegalStateException.class, () -> g.nextId());
    }

    @Test
    void redirect302DefaultAnd301Permanent() {
        CapstoneUrlShortener.UrlShortener s = make(4, 10, 5, 1.0);
        String t = s.shorten("c", "https://example.com/t", null, false);
        String p = s.shorten("c", "https://example.com/p", null, true);
        assertEquals(302, s.resolve(t, "x").status);
        CapstoneUrlShortener.Redirect r = s.resolve(p, "x");
        assertEquals(301, r.status);
        assertEquals("https://example.com/p", r.location);
    }

    @Test
    void unknownCodeIs404AndNotCachedOrCounted() {
        CapstoneUrlShortener.UrlShortener s = make(4, 10, 5, 1.0);
        assertNull(s.resolve("missing", "x"));
        assertFalse(s.cache.contains("missing"));
        assertTrue(s.drainAnalytics().isEmpty());
    }

    @Test
    void customAliasWorksAndCollisionRejected() {
        CapstoneUrlShortener.UrlShortener s = make(4, 10, 5, 1.0);
        assertEquals("promo", s.shorten("c", "https://example.com/1", "promo", false));
        assertThrows(CapstoneUrlShortener.AliasTaken.class, () -> s.shorten("c", "https://example.com/2", "promo", false));
        assertEquals("https://example.com/1", s.resolve("promo", "x").location);
    }

    @Test
    void invalidAliasAndUrlRejected() {
        CapstoneUrlShortener.UrlShortener s = make(4, 10, 5, 1.0);
        assertThrows(IllegalArgumentException.class, () -> s.shorten("c", "https://example.com", "a/b", false));
        assertThrows(IllegalArgumentException.class, () -> s.shorten("c", "https://example.com", "ab", false));
        assertThrows(IllegalArgumentException.class, () -> s.shorten("c", "ftp://example.com", null, false));
    }

    @Test
    void lruCacheEvictionOrderAndShardReads() {
        CapstoneUrlShortener.UrlShortener s = make(4, 2, 5, 1.0);
        String a = s.shorten("c", "https://example.com/a", null, false);
        String b = s.shorten("c", "https://example.com/b", null, false);
        String c = s.shorten("c", "https://example.com/c", null, false);
        s.resolve(a, "x");
        s.resolve(b, "x");
        assertEquals(2, s.store.reads);
        s.resolve(a, "x");
        assertEquals(2, s.store.reads);
        assertEquals(1, s.cache.hits);
        s.resolve(c, "x");
        assertTrue(s.cache.contains(a));
        assertTrue(s.cache.contains(c));
        assertFalse(s.cache.contains(b));
        s.resolve(b, "x");
        assertEquals(4, s.store.reads);
    }

    @Test
    void rateLimitPerClientAndRefill() {
        CapstoneUrlShortener.UrlShortener s = make(4, 10, 2, 1.0);
        s.shorten("a", "https://example.com/1", null, false);
        s.shorten("a", "https://example.com/2", null, false);
        assertThrows(CapstoneUrlShortener.RateLimited.class, () -> s.shorten("a", "https://example.com/3", null, false));
        s.shorten("b", "https://example.com/4", null, false);
        now += 1000;
        s.shorten("a", "https://example.com/5", null, false);
        assertThrows(CapstoneUrlShortener.RateLimited.class, () -> s.shorten("a", "https://example.com/6", null, false));
    }

    @Test
    void clickEventsQueuedThenAggregatedAsynchronously() {
        CapstoneUrlShortener.UrlShortener s = make(4, 10, 5, 1.0);
        String x = s.shorten("c", "https://example.com/x", null, false);
        String y = s.shorten("c", "https://example.com/y", null, false);
        s.resolve(x, "u");
        s.resolve(x, "u");
        s.resolve(y, "u");
        assertEquals(3, s.clickQueue.size());
        Map<String, Integer> counts = s.drainAnalytics();
        assertEquals(2, counts.get(x).intValue());
        assertEquals(1, counts.get(y).intValue());
        assertEquals(0, s.clickQueue.size());
    }

    @Test
    void codesSpreadAcrossShards() {
        CapstoneUrlShortener.UrlShortener s = make(4, 10, 1_000_000, 1e9);
        for (int i = 0; i < 400; i++) s.shorten("c", "https://example.com/" + i, null, false);
        int total = 0, min = Integer.MAX_VALUE;
        for (Map<String, CapstoneUrlShortener.Record> m : s.store.shards) { total += m.size(); min = Math.min(min, m.size()); }
        assertEquals(400, total);
        assertTrue(min > 50);
    }

    @Test
    void sequenceExhaustedWithinOneMillisecond() {
        CapstoneUrlShortener.IdGenerator g = new CapstoneUrlShortener.IdGenerator(1, () -> now);
        long prev = -1;
        for (int i = 0; i < 4096; i++) {
            long id = g.nextId();
            assertTrue(id > prev);
            prev = id;
        }
        assertThrows(IllegalStateException.class, () -> g.nextId());
        now += 1;
        assertTrue(g.nextId() > prev);
    }

    @Test
    void shardRouterWithNoShardsFails() {
        CapstoneUrlShortener.ShardRouter r = new CapstoneUrlShortener.ShardRouter(0);
        assertThrows(IllegalStateException.class, () -> r.get("x"));
    }

    @Test
    void httpAndHttpsAcceptedOtherSchemesRejected() {
        CapstoneUrlShortener.UrlShortener s = make(4, 10, 5, 1.0);
        String code = s.shorten("c", "http://example.com/plain", null, false);
        assertEquals("http://example.com/plain", s.resolve(code, "x").location);
        assertThrows(IllegalArgumentException.class, () -> s.shorten("c", "example.com", null, false));
    }

    @Test
    void aliasLengthBoundaries() {
        CapstoneUrlShortener.UrlShortener s = make(4, 10, 10, 1.0);
        String min = "abc", max = "a".repeat(20);
        assertEquals(min, s.shorten("c", "https://example.com/1", min, false));
        assertEquals(max, s.shorten("c", "https://example.com/2", max, false));
        assertThrows(IllegalArgumentException.class, () -> s.shorten("c", "https://example.com/3", "a".repeat(21), false));
        assertThrows(IllegalArgumentException.class, () -> s.shorten("c", "https://example.com/4", "ab", false));
    }

    @Test
    void generatedCodeCollisionWithAliasIsSkipped() {
        CapstoneUrlShortener.UrlShortener s = make(4, 10, 10, 1.0);
        CapstoneUrlShortener.IdGenerator probe = new CapstoneUrlShortener.IdGenerator(1, () -> now);
        String first = CapstoneUrlShortener.base62Encode(probe.nextId());
        String second = CapstoneUrlShortener.base62Encode(probe.nextId());
        s.shorten("c", "https://example.com/alias", first, false);
        String code = s.shorten("c", "https://example.com/gen", null, false);
        assertNotEquals(first, code);
        assertEquals(second, code);
        assertEquals("https://example.com/gen", s.resolve(code, "x").location);
        assertEquals("https://example.com/alias", s.resolve(first, "x").location);
    }

    @Test
    void lruCacheCountsMissesAndHitsAndRefreshesRecency() {
        CapstoneUrlShortener.LruCache c = new CapstoneUrlShortener.LruCache(2);
        CapstoneUrlShortener.Record ra = new CapstoneUrlShortener.Record("u1", 302);
        CapstoneUrlShortener.Record rb = new CapstoneUrlShortener.Record("u2", 301);
        CapstoneUrlShortener.Record rc = new CapstoneUrlShortener.Record("u3", 302);
        assertNull(c.get("a"));
        assertEquals(1, c.misses);
        c.put("a", ra);
        c.put("b", rb);
        assertSame(ra, c.get("a"));
        assertEquals(1, c.hits);
        c.put("c", rc);
        assertTrue(c.contains("a"));
        assertFalse(c.contains("b"));
        assertTrue(c.contains("c"));
    }

    @Test
    void mainPrintsOk() {
        java.io.PrintStream old = System.out;
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        System.setOut(new java.io.PrintStream(buf));
        try {
            CapstoneUrlShortener.main(new String[0]);
        } finally {
            System.setOut(old);
        }
        assertTrue(buf.toString().contains("CapstoneUrlShortener ok"));
    }

    @Test
    void selfCheckHelperThrowsOnlyOnFalse() {
        CapstoneUrlShortener.check(true);
        assertThrows(AssertionError.class, () -> CapstoneUrlShortener.check(false));
    }

    @Test
    void checkEqComparesByEquality() {
        CapstoneUrlShortener.checkEq("a", "a");
        CapstoneUrlShortener.checkEq(null, null);
        assertThrows(AssertionError.class, () -> CapstoneUrlShortener.checkEq("a", "b"));
        assertThrows(AssertionError.class, () -> CapstoneUrlShortener.checkEq(null, "b"));
    }

    @Test
    void exhaustedSequenceNeverHandsOutAnIdTwice() {
        CapstoneUrlShortener.IdGenerator g = new CapstoneUrlShortener.IdGenerator(1, () -> now);
        for (int i = 0; i < 4096; i++) g.nextId();
        for (int i = 0; i < 3; i++) assertThrows(IllegalStateException.class, g::nextId); // same millisecond
    }
}
