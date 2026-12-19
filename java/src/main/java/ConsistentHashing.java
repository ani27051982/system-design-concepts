import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Consistent hashing: a hash ring with virtual nodes.
 *
 * Nodes and keys are hashed onto one circle; a key belongs to the first node
 * clockwise from its position. Adding or removing a node only moves the keys in
 * the arc it gains or loses (about 1/N), unlike hash % N. Each physical node is
 * placed many times (virtual nodes) so load averages out. The hash is MD5 based
 * (first 8 bytes, compared unsigned) so it is stable across runs and languages.
 *
 * Production note: use a faster non-cryptographic hash (xxHash/Murmur3), weight
 * vnode counts by capacity, replicate to the next distinct nodes, and stream data
 * in the background while both owners serve reads.
 */
public class ConsistentHashing {

    public static class EmptyRingException extends RuntimeException {
        public EmptyRingException(String m) { super(m); }
    }

    public static long stableHash(String value) {
        return digestLong("MD5", value);
    }

    static long digestLong(String algorithm, String value) {
        try {
            byte[] d = MessageDigest.getInstance(algorithm).digest(value.getBytes(StandardCharsets.UTF_8));
            long h = 0;
            for (int i = 0; i < 8; i++) {
                h = (h << 8) | (d[i] & 0xffL);
            }
            return h;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static class HashRing {
        private final int vnodes;
        private final TreeMap<Long, String> ring = new TreeMap<>(Long::compareUnsigned);
        private final Set<String> nodes = new LinkedHashSet<>();

        public HashRing(int vnodes) {
            if (vnodes <= 0) {
                throw new IllegalArgumentException("vnodes must be positive");
            }
            this.vnodes = vnodes;
        }

        public List<String> nodes() { return new ArrayList<>(nodes); }

        public void addNode(String node) {
            if (!nodes.add(node)) {
                throw new IllegalArgumentException("node already present: " + node);
            }
            for (int i = 0; i < vnodes; i++) {
                ring.put(stableHash(node + "#" + i), node);
            }
        }

        public void removeNode(String node) {
            if (!nodes.remove(node)) {
                throw new IllegalArgumentException("unknown node: " + node);
            }
            ring.values().removeIf(n -> n.equals(node));
        }

        private Map.Entry<Long, String> after(long position) {
            Map.Entry<Long, String> e = ring.higherEntry(position);
            return e != null ? e : ring.firstEntry();
        }

        public String getNode(String key) {
            if (ring.isEmpty()) {
                throw new EmptyRingException("ring has no nodes");
            }
            return after(stableHash(key)).getValue();
        }

        /** First {@code count} distinct nodes clockwise (e.g. a replica set). */
        public List<String> getNodes(String key, int count) {
            if (ring.isEmpty()) {
                throw new EmptyRingException("ring has no nodes");
            }
            int want = Math.min(count, nodes.size());
            List<String> found = new ArrayList<>();
            long pos = stableHash(key);
            // every node owns at least one vnode, so `want` distinct nodes are always reachable
            while (found.size() < want) {
                Map.Entry<Long, String> e = after(pos);
                pos = e.getKey();
                if (!found.contains(e.getValue())) {
                    found.add(e.getValue());
                }
            }
            return found;
        }
    }

    public static void main(String[] a) {
        HashRing ring = new HashRing(100);
        ring.addNode("a");
        ring.addNode("b");
        ring.addNode("c");
        System.out.println("ConsistentHashing ok: user:1 -> " + ring.getNode("user:1"));
    }
}
