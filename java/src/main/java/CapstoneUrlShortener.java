import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.math.BigInteger;
import java.util.*;
import java.util.function.LongSupplier;

/**
 * Capstone URL shortener: base62 of Snowflake-like ids, sharded storage, LRU
 * cache, per-client rate limit, 301 vs 302 and queued click events.
 * Production note: replace each in-memory piece with the real service
 * (distributed ids, replicated shards, Redis, Kafka/SQS, abuse checks).
 */
public class CapstoneUrlShortener {
    private CapstoneUrlShortener() {}

    static final String ALPHABET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";
    static final long EPOCH_MS = 1_700_000_000_000L;

    public static class RateLimited extends RuntimeException {
        public RateLimited(String m) { super(m); }
    }

    public static class AliasTaken extends RuntimeException {
        public AliasTaken(String m) { super(m); }
    }

    public static String base62Encode(long n) {
        if (n < 0) throw new IllegalArgumentException("negative id");
        if (n == 0) return "0";
        StringBuilder sb = new StringBuilder();
        while (n > 0) { sb.append(ALPHABET.charAt((int) (n % 62))); n /= 62; }
        return sb.reverse().toString();
    }

    public static long base62Decode(String s) {
        long n = 0;
        for (char c : s.toCharArray()) n = n * 62 + ALPHABET.indexOf(c);
        return n;
    }

    public static class IdGenerator {
        private final long machine; private final LongSupplier clockMs;
        private long lastMs = -1, seq = 0;
        public IdGenerator(int machineId, LongSupplier clockMs) { this.machine = machineId & 0x3FF; this.clockMs = clockMs; }

        public long nextId() {
            long now = clockMs.getAsLong();
            if (now < lastMs) throw new IllegalStateException("clock moved backwards");
            if (now == lastMs) {
                // keep the state: wrapping to 0 would hand out old ids again
                if (seq == 0xFFF) throw new IllegalStateException("sequence exhausted for this millisecond");
                seq++;
            } else {
                seq = 0;
            }
            lastMs = now;
            return ((now - EPOCH_MS) << 22) | (machine << 12) | seq;
        }
    }

    public static class Record {
        public final String url; public final int status;
        Record(String url, int status) { this.url = url; this.status = status; }
    }

    public static class ShardRouter {
        public final List<Map<String, Record>> shards = new ArrayList<>();
        public int reads;
        public ShardRouter(int n) { for (int i = 0; i < n; i++) shards.add(new HashMap<>()); }

        private Map<String, Record> shard(String code) {
            try {
                byte[] d = MessageDigest.getInstance("MD5").digest(code.getBytes(StandardCharsets.UTF_8));
                return shards.get(new BigInteger(1, d).mod(BigInteger.valueOf(shards.size())).intValue());
            } catch (Exception e) { throw new IllegalStateException(e); }
        }

        public boolean putIfAbsent(String code, Record r) { return shard(code).putIfAbsent(code, r) == null; }

        public Record get(String code) { reads++; return shard(code).get(code); }
    }

    public static class LruCache {
        private final int capacity;
        private final LinkedHashMap<String, Record> map = new LinkedHashMap<>(16, 0.75f, true);
        public int hits, misses;
        public LruCache(int capacity) { this.capacity = capacity; }

        public Record get(String k) {
            Record r = map.get(k);
            if (r == null) misses++; else hits++;
            return r;
        }

        public void put(String k, Record r) {
            map.put(k, r);
            while (map.size() > capacity) {
                Iterator<String> it = map.keySet().iterator();
                it.next();
                it.remove();
            }
        }

        public boolean contains(String k) { return map.containsKey(k); }
    }

    static class TokenBucket {
        final double capacity, rate; final LongSupplier clockMs;
        double tokens; long last;
        TokenBucket(double capacity, double rate, LongSupplier clockMs) {
            this.capacity = capacity; this.rate = rate; this.clockMs = clockMs;
            tokens = capacity; last = clockMs.getAsLong();
        }

        boolean allow() {
            long now = Math.max(clockMs.getAsLong(), last); // a clock step back neither takes nor adds tokens
            tokens = Math.min(capacity, tokens + (now - last) / 1000.0 * rate);
            last = now;
            if (tokens >= 1) { tokens -= 1; return true; }
            return false;
        }
    }

    public static class Redirect {
        public final int status; public final String location;
        Redirect(int status, String location) { this.status = status; this.location = location; }
    }

    public static class ClickEvent {
        public final String code, client; public final long ts;
        ClickEvent(String code, String client, long ts) { this.code = code; this.client = client; this.ts = ts; }
    }

    public static class UrlShortener {
        private final LongSupplier clockMs;
        private final IdGenerator ids;
        public final ShardRouter store;
        public final LruCache cache;
        private final double rateCapacity, ratePerSec;
        private final Map<String, TokenBucket> buckets = new HashMap<>();
        public final Deque<ClickEvent> clickQueue = new ArrayDeque<>();

        public UrlShortener(LongSupplier clockMs, int shards, int cacheSize, int rateCapacity, double ratePerSec) {
            this.clockMs = clockMs;
            this.ids = new IdGenerator(1, clockMs);
            this.store = new ShardRouter(shards);
            this.cache = new LruCache(cacheSize);
            this.rateCapacity = rateCapacity; this.ratePerSec = ratePerSec;
        }

        /** alias may be null; permanent selects 301 instead of 302. */
        public String shorten(String client, String url, String alias, boolean permanent) {
            if (!(url.startsWith("http://") || url.startsWith("https://")))
                throw new IllegalArgumentException("url must be http(s)");
            TokenBucket b = buckets.computeIfAbsent(client, k -> new TokenBucket(rateCapacity, ratePerSec, clockMs));
            if (!b.allow()) throw new RateLimited(client);
            Record rec = new Record(url, permanent ? 301 : 302);
            if (alias != null) {
                boolean valid = alias.length() >= 3 && alias.length() <= 20;
                for (char c : alias.toCharArray()) if (ALPHABET.indexOf(c) < 0) valid = false;
                if (!valid) throw new IllegalArgumentException("alias must be 3-20 base62 characters");
                if (!store.putIfAbsent(alias, rec)) throw new AliasTaken(alias);
                return alias;
            }
            while (true) {
                String code = base62Encode(ids.nextId());
                if (store.putIfAbsent(code, rec)) return code;
            }
        }

        /** Returns null for unknown codes (404). */
        public Redirect resolve(String code, String client) {
            Record r = cache.get(code);
            if (r == null) {
                r = store.get(code);
                if (r == null) return null;
                cache.put(code, r);
            }
            clickQueue.add(new ClickEvent(code, client, clockMs.getAsLong()));
            return new Redirect(r.status, r.url);
        }

        public Map<String, Integer> drainAnalytics() {
            Map<String, Integer> counts = new HashMap<>();
            while (!clickQueue.isEmpty()) counts.merge(clickQueue.poll().code, 1, Integer::sum);
            return counts;
        }
    }

    static void check(boolean ok) {
        if (!ok) throw new AssertionError("self-check failed");
    }

    static void checkEq(Object expected, Object actual) {
        check(Objects.equals(expected, actual));
    }

    public static void main(String[] a) {
        UrlShortener s = new UrlShortener(() -> 1_700_000_100_000L, 4, 100, 5, 1.0);
        String code = s.shorten("c1", "https://example.com/a/very/long/path", null, false);
        Redirect r = s.resolve(code, "anon");
        checkEq(302, r.status);
        checkEq(null, s.resolve("nope", "anon"));
        System.out.println("CapstoneUrlShortener ok");
    }
}
