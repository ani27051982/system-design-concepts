import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * CAP / PACELC: a quorum-replicated key-value store with N replicas, W write acks, R read acks.
 *
 * A write reaches W replicas; a read consults R replicas and returns the highest version seen.
 * With W + R > N every read set overlaps every write set, so reads see the latest write. With
 * W + R <= N a read can hit only replicas that missed the write and return stale data in
 * exchange for latency. If a partition leaves fewer than W (or R) replicas reachable the store
 * throws QuorumException (consistency over availability). Replicas catch up through
 * syncReplicas() (anti-entropy) or read repair.
 *
 * Production note: use vector clocks or hybrid logical clocks instead of one global counter,
 * write to all replicas and await W acks, handle timeouts and hinted handoff, and merge
 * concurrent versions with a real conflict policy.
 */
public class CapPacelc {

    public static class QuorumException extends RuntimeException {
        public QuorumException(String message) {
            super(message);
        }
    }

    public static class Versioned {
        public final int version;
        public final String value;

        Versioned(int version, String value) {
            this.version = version;
            this.value = value;
        }
    }

    private static final Versioned NONE = new Versioned(0, null);

    public static class QuorumStore {
        public final int n;
        public final int w;
        public final int r;
        public final List<Map<String, Versioned>> replicas = new ArrayList<>();
        private final Set<Integer> partitioned = new HashSet<>();
        private int version = 0;

        public QuorumStore(int n, int w, int r) {
            if (n < 1 || w < 1 || w > n || r < 1 || r > n) {
                throw new IllegalArgumentException("need 1 <= W,R <= N");
            }
            this.n = n;
            this.w = w;
            this.r = r;
            for (int i = 0; i < n; i++) {
                replicas.add(new HashMap<>());
            }
        }

        public void partition(Set<Integer> ids) {
            partitioned.clear();
            partitioned.addAll(ids);
        }

        public void heal() {
            partitioned.clear();
        }

        private List<Integer> reachable() {
            List<Integer> out = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                if (!partitioned.contains(i)) {
                    out.add(i);
                }
            }
            return out;
        }

        private List<Integer> choose(List<Integer> targets, int need, String what) {
            List<Integer> reach = reachable();
            List<Integer> chosen = targets != null ? targets : reach.subList(0, Math.min(need, reach.size()));
            if (new HashSet<>(chosen).size() < need || !reach.containsAll(chosen)) {
                throw new QuorumException("cannot reach " + need + " replicas for " + what);
            }
            return chosen;
        }

        /** Writes to W replicas (first W reachable, or targets). Returns the new version. */
        public int write(String key, String value, List<Integer> targets) {
            List<Integer> chosen = choose(targets, w, "write");
            version++;
            for (int i : chosen) {
                replicas.get(i).put(key, new Versioned(version, value));
            }
            return version;
        }

        /** Reads from R replicas (first R reachable, or targets); the highest version wins. */
        public String read(String key, List<Integer> targets, boolean repair) {
            List<Integer> chosen = choose(targets, r, "read");
            Versioned best = NONE;
            for (int i : chosen) {
                Versioned v = replicas.get(i).getOrDefault(key, NONE);
                if (v.version > best.version) {
                    best = v;
                }
            }
            if (repair && best.version > 0) {
                for (int i : chosen) {
                    if (replicas.get(i).getOrDefault(key, NONE).version < best.version) {
                        replicas.get(i).put(key, best);
                    }
                }
            }
            return best.value;
        }

        /** Anti-entropy among reachable replicas: everyone converges to the highest version. */
        public void syncReplicas() {
            List<Integer> ids = reachable();
            Set<String> keys = new HashSet<>();
            for (int i : ids) {
                keys.addAll(replicas.get(i).keySet());
            }
            for (String k : keys) {
                Versioned best = NONE;
                for (int i : ids) {
                    Versioned v = replicas.get(i).getOrDefault(k, NONE);
                    if (v.version > best.version) {
                        best = v;
                    }
                }
                for (int i : ids) {
                    replicas.get(i).put(k, best);
                }
            }
        }
    }

    static void check(Object expected, Object actual, String message) {
        if (!java.util.Objects.equals(expected, actual)) {
            throw new AssertionError(message);
        }
    }

    public static void main(String[] a) {
        QuorumStore s = new QuorumStore(3, 1, 1);
        s.write("k", "v1", List.of(0));
        check(null, s.read("k", List.of(2), false), "expected stale read");
        QuorumStore q = new QuorumStore(3, 2, 2);
        q.write("k", "v1", List.of(0, 1));
        check("v1", q.read("k", List.of(1, 2), false), "expected quorum read");
        System.out.println("CapPacelc ok");
    }
}
