import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Idempotency-key store: replay stored results, reject key reuse with a different
 * body, make in-flight duplicates wait for the first call, expire records.
 *
 * Production note: persist in a database/Redis with a unique key (insert-if-absent
 * is the lock), store status and headers, add a lease for in-flight records whose
 * worker crashed, scope keys per customer. Time is in milliseconds.
 */
public class Idempotency {

    public static class ConflictException extends RuntimeException {
        public ConflictException(String m) {
            super(m);
        }
    }

    private static class Record {
        final String bodyHash;
        volatile long created;
        final CountDownLatch done = new CountDownLatch(1);
        volatile String result;
        volatile Throwable error; // a RuntimeException or an Error

        Record(String bodyHash, long created) {
            this.bodyHash = bodyHash;
            this.created = created;
        }
    }

    private final LongSupplier clock;
    private final long ttlMs;
    private final Map<String, Record> records = new HashMap<>();

    public Idempotency(LongSupplier clock, long ttlMs) {
        if (ttlMs <= 0) {
            throw new IllegalArgumentException("ttl must be positive");
        }
        this.clock = clock;
        this.ttlMs = ttlMs;
    }

    public static String hashBody(String body) {
        return digestHex("SHA-256", body);
    }

    static String digestHex(String algorithm, String body) {
        try {
            byte[] d = MessageDigest.getInstance(algorithm).digest(body.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public String execute(String key, String body, Supplier<String> operation) {
        String bodyHash = hashBody(body);
        Record rec;
        boolean owner;
        synchronized (this) {
            rec = records.get(key);
            if (rec != null && rec.done.getCount() == 0
                    && clock.getAsLong() - rec.created >= ttlMs) {
                records.remove(key); // expired
                rec = null;
            }
            if (rec == null) {
                rec = new Record(bodyHash, clock.getAsLong());
                records.put(key, rec);
                owner = true;
            } else {
                if (!rec.bodyHash.equals(bodyHash)) {
                    throw new ConflictException("key '" + key + "' reused with a different body");
                }
                owner = false;
            }
        }
        if (!owner) {
            try {
                rec.done.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
            if (rec.error != null) {
                throw unchecked(rec.error);
            }
            return rec.result;
        }
        try {
            rec.result = operation.get();
        } catch (RuntimeException | Error e) { // an Error too, or the waiters would wait for ever
            rec.error = e;
            synchronized (this) {
                records.remove(key); // failures are not cached; the client may retry
            }
            rec.done.countDown();
            throw e;
        }
        rec.created = clock.getAsLong();
        rec.done.countDown();
        return rec.result;
    }

    private static RuntimeException unchecked(Throwable t) {
        if (t instanceof Error) {
            throw (Error) t;
        }
        return (RuntimeException) t;
    }

    public synchronized int size() {
        return records.size();
    }

    static void check(boolean ok) {
        if (!ok) {
            throw new AssertionError("self-check failed");
        }
    }

    public static void main(String[] a) {
        Idempotency s = new Idempotency(() -> 0L, 1000);
        int[] n = {0};
        Supplier<String> charge = () -> "charge-" + (++n[0]);
        String r1 = s.execute("k", "amount=5", charge);
        String r2 = s.execute("k", "amount=5", charge);
        check(r1.equals(r2) & Integer.valueOf(n[0]).equals(1));
        System.out.println("Idempotency ok");
    }
}
