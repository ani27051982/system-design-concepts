import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;

/**
 * CDN: edge cache with max-age, ETag revalidation, hashed names and collapsing.
 *
 * While an entry is fresh (now &lt; expires) the edge serves it without the origin.
 * Once stale it revalidates with If-None-Match and the origin replies 304 when the
 * ETag still matches. Content-hashed asset names allow year-long caching. Request
 * collapsing makes N concurrent misses for one URL share a single origin fetch.
 *
 * Production note: real CDNs add tiered caches, stale-while-revalidate,
 * stale-if-error, Vary, purge APIs and eviction; this edge grows without bound.
 */
public class Cdn {

    public static class NotFoundException extends RuntimeException {
        public NotFoundException(String path) { super(path); }
    }

    public static class OriginResponse {
        public final int status;
        public final String body; // null for 304
        public final String etag;
        public final long maxAge;
        OriginResponse(int status, String body, String etag, long maxAge) {
            this.status = status;
            this.body = body;
            this.etag = etag;
            this.maxAge = maxAge;
        }
    }

    public static class EdgeResult {
        public final String body;
        public final String status; // HIT, MISS, REVALIDATED, COLLAPSED
        EdgeResult(String body, String status) {
            this.body = body;
            this.status = status;
        }
    }

    static String sha1(String s) {
        return digestHex("SHA-1", s);
    }

    static String digestHex(String algorithm, String s) {
        try {
            byte[] d = MessageDigest.getInstance(algorithm).digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** app.js + content becomes app.&lt;8 hex of sha1&gt;.js. */
    public static String hashedName(String name, String body) {
        String digest = sha1(body).substring(0, 8);
        int dot = name.lastIndexOf('.');
        if (dot < 0) {
            return name + "." + digest;
        }
        return name.substring(0, dot) + "." + digest + name.substring(dot);
    }

    public static class Origin {
        private final Map<String, String> files = new HashMap<>();
        private final Map<String, Long> maxAges = new HashMap<>();
        public final AtomicInteger calls = new AtomicInteger();
        public final AtomicInteger notModified = new AtomicInteger();
        public volatile CountDownLatch gate; // tests: hold fetches open
        public final CountDownLatch entered = new CountDownLatch(1);

        public synchronized void publish(String path, String body, long maxAge) {
            files.put(path, body);
            maxAges.put(path, maxAge);
        }

        public String publishAsset(String name, String body) {
            String path = "/" + hashedName(name, body);
            publish(path, body, 365L * 24 * 3600);
            return path;
        }

        public OriginResponse fetch(String path, String ifNoneMatch) {
            calls.incrementAndGet();
            entered.countDown();
            CountDownLatch g = gate;
            if (g != null) {
                try {
                    g.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            String body;
            long maxAge;
            synchronized (this) {
                body = files.get(path);
                if (body == null) {
                    throw new NotFoundException(path);
                }
                maxAge = maxAges.get(path);
            }
            String etag = "\"" + sha1(body) + "\"";
            if (etag.equals(ifNoneMatch)) {
                notModified.incrementAndGet();
                return new OriginResponse(304, null, etag, maxAge);
            }
            return new OriginResponse(200, body, etag, maxAge);
        }
    }

    private static class Entry {
        String body;
        String etag;
        long expires;
        Entry(String body, String etag, long expires) {
            this.body = body;
            this.etag = etag;
            this.expires = expires;
        }
    }

    public static class Edge {
        private final Origin origin;
        private final LongSupplier clock;
        private final Map<String, Entry> cache = new HashMap<>();
        private final Map<String, CompletableFuture<EdgeResult>> inflight = new HashMap<>();
        public final AtomicInteger collapsed = new AtomicInteger();

        public Edge(Origin origin, LongSupplier clock) {
            this.origin = origin;
            this.clock = clock;
        }

        public EdgeResult get(String path) {
            Entry entry;
            CompletableFuture<EdgeResult> flight;
            boolean leader = false;
            synchronized (this) {
                entry = cache.get(path);
                if (entry != null && clock.getAsLong() < entry.expires) {
                    return new EdgeResult(entry.body, "HIT");
                }
                flight = inflight.get(path);
                if (flight == null) {
                    flight = new CompletableFuture<>();
                    inflight.put(path, flight);
                    leader = true;
                } else {
                    collapsed.incrementAndGet();
                }
            }
            if (!leader) {
                try {
                    EdgeResult r = flight.get(30, TimeUnit.SECONDS);
                    return new EdgeResult(r.body, "COLLAPSED");
                } catch (ExecutionException e) {
                    throw (RuntimeException) e.getCause(); // fill() only fails with unchecked errors
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }
            try {
                EdgeResult r = fill(path, entry);
                synchronized (this) {
                    inflight.remove(path);
                }
                flight.complete(r);
                return r;
            } catch (RuntimeException e) {
                synchronized (this) {
                    inflight.remove(path);
                }
                flight.completeExceptionally(e);
                throw e;
            }
        }

        private EdgeResult fill(String path, Entry stale) {
            OriginResponse resp = origin.fetch(path, stale == null ? null : stale.etag);
            long now = clock.getAsLong();
            synchronized (this) {
                if (resp.status == 304 /* a conditional fetch needs a stale entry */) {
                    stale.expires = now + resp.maxAge;
                    return new EdgeResult(stale.body, "REVALIDATED");
                }
                cache.put(path, new Entry(resp.body, resp.etag, now + resp.maxAge));
                return new EdgeResult(resp.body, "MISS");
            }
        }
    }

    public static void main(String[] a) {
        long[] t = {0};
        Origin o = new Origin();
        o.publish("/a", "hi", 10);
        Edge e = new Edge(o, () -> t[0]);
        String first = e.get("/a").status;
        String second = e.get("/a").status;
        System.out.println("Cdn ok: " + first + ", " + second);
    }
}
