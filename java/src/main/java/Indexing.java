import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Indexing: a sorted (B-tree-like) index versus a mini LSM tree.
 *
 * SortedIndex keeps one sorted array searched by binary search: O(log n) probes and range scans
 * are a contiguous slice. MiniLsm buffers writes in a memtable and flushes it as an immutable
 * sorted run; reads check the memtable then runs newest to oldest so the newest value wins and a
 * tombstone masks older data. compact() merges all runs into one (dropping shadowed values and
 * tombstones) so reads touch a single run again.
 *
 * Production note: add a write-ahead log, bloom filters and sparse indexes per run, background
 * leveled/tiered compaction and careful tombstone retention; real B-trees use fixed-size pages.
 */
public class Indexing {

    public static class Pair {
        public final String key;
        public final String value;

        Pair(String key, String value) {
            this.key = key;
            this.value = value;
        }
    }

    public static class SortedIndex {
        public final List<String> keys = new ArrayList<>();
        private final List<String> values = new ArrayList<>();
        public int probes = 0;

        /** Returns index of first key >= target; sets probes. */
        private int lowerBound(String target) {
            int lo = 0;
            int hi = keys.size();
            probes = 0;
            while (lo < hi) {
                int mid = (lo + hi) >>> 1;
                probes++;
                if (keys.get(mid).compareTo(target) < 0) {
                    lo = mid + 1;
                } else {
                    hi = mid;
                }
            }
            return lo;
        }

        private boolean found(int i, String key) {
            return i < keys.size() && keys.get(i).equals(key);
        }

        public void put(String key, String value) {
            int i = lowerBound(key);
            if (found(i, key)) {
                values.set(i, value);
            } else {
                keys.add(i, key);
                values.add(i, value);
            }
        }

        public String get(String key) {
            int i = lowerBound(key);
            return found(i, key) ? values.get(i) : null;
        }

        public boolean delete(String key) {
            int i = lowerBound(key);
            if (!found(i, key)) {
                return false;
            }
            keys.remove(i);
            values.remove(i);
            return true;
        }

        /** All pairs with lo <= key < hi, in key order. */
        public List<Pair> range(String lo, String hi) {
            List<Pair> out = new ArrayList<>();
            for (int i = lowerBound(lo); i < keys.size() && keys.get(i).compareTo(hi) < 0; i++) {
                out.add(new Pair(keys.get(i), values.get(i)));
            }
            return out;
        }
    }

    /** A null value in a run or memtable is a tombstone. */
    public static class MiniLsm {
        private final int limit;
        private TreeMap<String, String> memtable = new TreeMap<>();
        public final List<TreeMap<String, String>> runs = new ArrayList<>(); // newest first
        public int runsRead = 0;

        public MiniLsm(int memtableLimit) {
            if (memtableLimit < 1) {
                throw new IllegalArgumentException("memtableLimit must be >= 1");
            }
            this.limit = memtableLimit;
        }

        public void put(String key, String value) {
            memtable.put(key, value);
            maybeFlush();
        }

        public void delete(String key) {
            memtable.put(key, null);
            maybeFlush();
        }

        private void maybeFlush() {
            if (memtable.size() >= limit) {
                flush();
            }
        }

        public void flush() {
            if (!memtable.isEmpty()) {
                runs.add(0, memtable);
                memtable = new TreeMap<>();
            }
        }

        public String get(String key) {
            runsRead = 0;
            if (memtable.containsKey(key)) {
                return memtable.get(key);
            }
            for (TreeMap<String, String> run : runs) {
                runsRead++;
                if (run.containsKey(key)) {
                    return run.get(key);
                }
            }
            return null;
        }

        public List<Pair> range(String lo, String hi) {
            Map<String, String> merged = new TreeMap<>();
            for (int i = runs.size() - 1; i >= 0; i--) {
                merged.putAll(runs.get(i).subMap(lo, hi));
            }
            merged.putAll(memtable.subMap(lo, hi));
            List<Pair> out = new ArrayList<>();
            for (Map.Entry<String, String> e : merged.entrySet()) {
                if (e.getValue() != null) {
                    out.add(new Pair(e.getKey(), e.getValue()));
                }
            }
            return out;
        }

        /** Merges everything into one run; newest wins, tombstones are dropped. */
        public void compact() {
            flush();
            Map<String, String> merged = new HashMap<>();
            for (int i = runs.size() - 1; i >= 0; i--) {
                merged.putAll(runs.get(i));
            }
            TreeMap<String, String> live = new TreeMap<>();
            for (Map.Entry<String, String> e : merged.entrySet()) {
                if (e.getValue() != null) {
                    live.put(e.getKey(), e.getValue());
                }
            }
            runs.clear();
            if (!live.isEmpty()) {
                runs.add(live);
            }
        }
    }

    static void check(Object expected, Object actual, String message) {
        if (!java.util.Objects.equals(expected, actual)) {
            throw new AssertionError(message);
        }
    }

    public static void main(String[] a) {
        SortedIndex idx = new SortedIndex();
        for (String k : new String[] {"b", "a", "c"}) {
            idx.put(k, k.toUpperCase());
        }
        check(2, idx.range("a", "c").size(), "range");
        MiniLsm lsm = new MiniLsm(2);
        lsm.put("a", "1");
        lsm.put("b", "2");
        lsm.put("a", "3");
        lsm.delete("b");
        check("3", lsm.get("a"), "lsm");
        check(null, lsm.get("b"), "lsm");
        System.out.println("Indexing ok");
    }
}
