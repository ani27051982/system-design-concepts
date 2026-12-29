import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Lease-based lock service with fencing tokens, plus a resource that rejects stale tokens.
 *
 * Production note: use a replicated store (ZooKeeper, etcd) with monotonic clocks and a
 * persisted token counter. This is a single in-memory process with an injectable clock.
 */
public class DistributedLocks {

    public static final class Lease {
        public final String name;
        public final String owner;
        public final long token;
        public final long expiresAt;
        Lease(String name, String owner, long token, long expiresAt) {
            this.name = name; this.owner = owner; this.token = token; this.expiresAt = expiresAt;
        }
    }

    public static class StaleTokenException extends RuntimeException {
        public StaleTokenException(String m) { super(m); }
    }

    public static class LockService {
        private final LongSupplier clock;
        private final long defaultTtl;
        private final Map<String, Lease> leases = new HashMap<>();
        private final Map<String, Long> nextToken = new HashMap<>();

        public LockService(LongSupplier clock, long defaultTtl) {
            this.clock = clock;
            this.defaultTtl = defaultTtl;
        }

        private Lease live(String name) {
            Lease l = leases.get(name);
            return (l != null && clock.getAsLong() < l.expiresAt) ? l : null;
        }

        /** Returns a new lease, or null while a live lease exists (your own included). */
        public synchronized Lease acquire(String name, String owner, long ttl) {
            if (live(name) != null) return null;
            if (ttl <= 0) throw new IllegalArgumentException("ttl must be positive");
            long token = nextToken.getOrDefault(name, 0L) + 1;
            nextToken.put(name, token);
            Lease l = new Lease(name, owner, token, clock.getAsLong() + ttl);
            leases.put(name, l);
            return l;
        }

        public synchronized Lease acquire(String name, String owner) {
            return acquire(name, owner, defaultTtl);
        }

        public synchronized Lease renew(Lease lease) {
            Lease cur = live(lease.name);
            if (cur == null || cur.token != lease.token) return null;
            Lease r = new Lease(cur.name, cur.owner, cur.token, clock.getAsLong() + defaultTtl);
            leases.put(cur.name, r);
            return r;
        }

        public synchronized boolean release(Lease lease) {
            Lease cur = leases.get(lease.name);
            if (cur == null || cur.token != lease.token) return false;
            leases.remove(lease.name);
            return true;
        }

        public synchronized String holder(String name) {
            Lease l = live(name);
            return l == null ? null : l.owner;
        }
    }

    public static class FencedResource {
        private long maxToken = 0;
        private String value;
        private final List<String> log = new ArrayList<>();

        public synchronized void write(long token, String v) {
            if (token < maxToken) {
                throw new StaleTokenException("token " + token + " < highest seen " + maxToken);
            }
            maxToken = token;
            value = v;
            log.add(token + ":" + v);
        }

        public synchronized String value() { return value; }
        public synchronized List<String> log() { return new ArrayList<>(log); }
    }

    /** Throws AssertionError unless a write with this token is rejected as stale. */
    static void expectFenced(FencedResource res, long token) {
        try {
            res.write(token, "A");
        } catch (StaleTokenException expected) {
            return;
        }
        throw new AssertionError("stale write accepted");
    }

    public static void main(String[] a) {
        long[] t = {0};
        LockService svc = new LockService(() -> t[0], 5);
        FencedResource res = new FencedResource();
        Lease x = svc.acquire("job", "A");
        t[0] = 6;
        Lease y = svc.acquire("job", "B");
        res.write(y.token, "B");
        expectFenced(res, x.token);
        System.out.println("DistributedLocks ok");
    }
}
