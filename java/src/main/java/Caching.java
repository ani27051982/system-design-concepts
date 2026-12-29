import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.LongSupplier;

/**
 * Caching: LRU cache with TTL, plus cache-aside, write-through, write-back.
 *
 * A bounded LRU cache (reads refresh recency, least recently used is evicted)
 * with optional TTL: an entry is valid while now &lt; storedAt + ttl, so it
 * expires exactly at the boundary. Null means "miss", so values must be non-null.
 *
 * Production note: use a shared cache (Redis/Memcached) for coherence across app
 * servers, add stampede protection, jittered TTLs and metrics, and make
 * write-back durable (a crash here loses unflushed writes).
 */
public class Caching {

    public static class LruCache<K, V> {
        private static final class Entry<V> {
            final V value;
            final long expires; // Long.MAX_VALUE means never
            Entry(V value, long expires) { this.value = value; this.expires = expires; }
        }

        private final int capacity;
        private final long ttl; // <= 0 means no TTL
        private final LongSupplier clock;
        private final BiConsumer<K, V> onEvict;
        private final LinkedHashMap<K, Entry<V>> data = new LinkedHashMap<>();

        public LruCache(int capacity, long ttl, LongSupplier clock, BiConsumer<K, V> onEvict) {
            if (capacity <= 0) {
                throw new IllegalArgumentException("capacity must be positive");
            }
            this.capacity = capacity;
            this.ttl = ttl;
            this.clock = clock;
            this.onEvict = onEvict;
        }

        public LruCache(int capacity) {
            this(capacity, 0, () -> 0L, null);
        }

        private void drop(K key) {
            Entry<V> e = data.remove(key);
            if (onEvict != null) {
                onEvict.accept(key, e.value);
            }
        }

        /** Returns the value or null on a miss (absent or expired). */
        public V get(K key) {
            Entry<V> e = data.get(key);
            if (e == null) {
                return null;
            }
            if (clock.getAsLong() >= e.expires) {
                drop(key);
                return null;
            }
            data.remove(key);
            data.put(key, e); // most recently used
            return e.value;
        }

        public void put(K key, V value) {
            if (value == null) {
                throw new IllegalArgumentException("null values are not cacheable");
            }
            long expires = ttl > 0 ? clock.getAsLong() + ttl : Long.MAX_VALUE;
            data.remove(key);
            data.put(key, new Entry<>(value, expires));
            while (data.size() > capacity) {
                Iterator<K> it = data.keySet().iterator();
                drop(it.next()); // least recently used
            }
        }

        /** The stored value (null if absent), even if expired, without touching its recency. */
        public V peek(K key) {
            Entry<V> e = data.get(key);
            return e == null ? null : e.value;
        }

        public List<K> keys() { return new ArrayList<>(data.keySet()); }

        public int size() { return data.size(); }
    }

    public static class CacheAside<K, V> {
        public final LruCache<K, V> cache;
        private final Function<K, V> source;
        public int sourceCalls = 0;

        public CacheAside(LruCache<K, V> cache, Function<K, V> source) {
            this.cache = cache;
            this.source = source;
        }

        public V get(K key) {
            V v = cache.get(key);
            if (v == null) {
                sourceCalls++;
                v = source.apply(key);
                cache.put(key, v);
            }
            return v;
        }
    }

    public static class WriteThrough<K, V> {
        public final LruCache<K, V> cache;
        private final Map<K, V> store;
        public int storeWrites = 0;

        public WriteThrough(LruCache<K, V> cache, Map<K, V> store) {
            this.cache = cache;
            this.store = store;
        }

        public void put(K key, V value) {
            store.put(key, value);
            storeWrites++;
            cache.put(key, value);
        }

        public V get(K key) {
            V v = cache.get(key);
            if (v == null) {
                v = store.get(key);
                if (v != null) {
                    cache.put(key, v);
                }
            }
            return v;
        }
    }

    public static class WriteBack<K, V> {
        public final LruCache<K, V> cache;
        private final Map<K, V> store;
        public final Set<K> dirty = new HashSet<>();
        public int storeWrites = 0;

        public WriteBack(int capacity, Map<K, V> store) {
            this.store = store;
            this.cache = new LruCache<>(capacity, 0, () -> 0L, this::evicted);
        }

        private void evicted(K key, V value) {
            if (dirty.remove(key)) {
                store.put(key, value);
                storeWrites++;
            }
        }

        public void put(K key, V value) {
            dirty.add(key);
            cache.put(key, value);
        }

        public V get(K key) {
            V v = cache.get(key);
            if (v == null) {
                v = store.get(key);
                if (v != null) {
                    cache.put(key, v);
                }
            }
            return v;
        }

        public int flush() {
            int n = 0;
            for (K key : new ArrayList<>(dirty)) {
                // peek, not get: a flush is not a use, so it must not change what is evicted next
                V v = cache.peek(key); // dirty keys are always resident (eviction cleans them)
                store.put(key, v);
                storeWrites++;
                n++;
            }
            dirty.clear();
            return n;
        }
    }

    public static void main(String[] a) {
        LruCache<String, Integer> c = new LruCache<>(2);
        c.put("a", 1);
        c.put("b", 2);
        c.get("a");
        c.put("c", 3);
        System.out.println("Caching ok: b=" + c.get("b") + ", a=" + c.get("a"));
    }
}
