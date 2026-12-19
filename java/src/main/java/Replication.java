import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Replication: leader-follower with synchronous and asynchronous modes.
 *
 * The leader appends each write to a log and queues it for every follower. In sync mode the
 * queue is drained before write() returns, so followers never lag and failover loses nothing.
 * In async mode entries wait until deliver() runs: followers lag, follower reads can be stale
 * and failover loses the unreplicated tail. A Session gives read-your-writes by falling back to
 * the leader when a follower has not reached the session's last write.
 *
 * Production note: ship a durable log over the network with acks, retries and heartbeats,
 * elect the new leader by consensus, fence the old leader, consider semi-sync replication.
 */
public class Replication {

    public static class Entry {
        public final int seq;
        public final String key;
        public final String value;

        Entry(int seq, String key, String value) {
            this.seq = seq;
            this.key = key;
            this.value = value;
        }
    }

    public static class Node {
        public String name;
        public final Map<String, String> data = new HashMap<>();
        public int applied = 0;

        Node(String name) {
            this.name = name;
        }

        void apply(Entry e) {
            data.put(e.key, e.value);
            applied = e.seq;
        }
    }

    public static class Cluster {
        private final boolean sync;
        public Node leader = new Node("leader");
        public final Map<String, Node> followers = new LinkedHashMap<>();
        private final Map<String, List<Entry>> pending = new HashMap<>();
        private final List<Entry> log = new ArrayList<>();

        public Cluster(List<String> followerNames, String mode) {
            if (!mode.equals("sync") && !mode.equals("async")) {
                throw new IllegalArgumentException("mode must be 'sync' or 'async'");
            }
            this.sync = mode.equals("sync");
            for (String n : followerNames) {
                followers.put(n, new Node(n));
                pending.put(n, new ArrayList<>());
            }
        }

        public int write(String key, String value) {
            Entry e = new Entry(log.size() + 1, key, value);
            log.add(e);
            leader.apply(e);
            for (String n : followers.keySet()) {
                pending.get(n).add(e);
            }
            if (sync) {
                for (String n : new ArrayList<>(followers.keySet())) {
                    deliver(n, -1);
                }
            }
            return e.seq;
        }

        /** Ships up to count queued entries (all if count &lt; 0). Returns how many were shipped. */
        public int deliver(String name, int count) {
            List<Entry> queue = pending.get(name);
            int n = count < 0 ? queue.size() : Math.min(count, queue.size());
            for (int i = 0; i < n; i++) {
                followers.get(name).apply(queue.get(i));
            }
            queue.subList(0, n).clear();
            return n;
        }

        public void deliverAll() {
            for (String n : new ArrayList<>(followers.keySet())) {
                deliver(n, -1);
            }
        }

        public int lag(String name) {
            return leader.applied - followers.get(name).applied;
        }

        public String readFollower(String name, String key) {
            return followers.get(name).data.get(key);
        }

        public String readLeader(String key) {
            return leader.data.get(key);
        }

        /** Leader crashes; promotes the most caught-up follower. Returns exactly how many writes were lost. */
        public int failover() {
            if (followers.isEmpty()) {
                throw new IllegalStateException("no follower to promote");
            }
            Node best = null;
            for (Node f : followers.values()) {
                if (best == null || f.applied > best.applied) {
                    best = f;
                }
            }
            int lost = leader.applied - best.applied;
            followers.remove(best.name);
            pending.remove(best.name);
            best.name = "leader";
            leader = best;
            while (log.size() > best.applied) {
                log.remove(log.size() - 1);
            }
            for (List<Entry> q : pending.values()) {
                q.removeIf(e -> e.seq > leader.applied);
            }
            return lost;
        }
    }

    public static class Session {
        private final Cluster cluster;
        private int lastWrite = 0;

        public Session(Cluster cluster) {
            this.cluster = cluster;
        }

        public void write(String key, String value) {
            lastWrite = cluster.write(key, value);
        }

        public String read(String key, String follower) {
            Node node = cluster.followers.get(follower);
            if (node.applied >= lastWrite) {
                return node.data.get(key);
            }
            return cluster.readLeader(key);
        }
    }

    static void check(Object expected, Object actual, String message) {
        if (!java.util.Objects.equals(expected, actual)) {
            throw new AssertionError(message);
        }
    }

    public static void main(String[] a) {
        Cluster c = new Cluster(List.of("f1", "f2"), "async");
        c.write("x", "1");
        check(null, c.readFollower("f1", "x"), "expected stale follower");
        check(1, c.lag("f1"), "expected stale follower");
        c.deliverAll();
        check("1", c.readFollower("f1", "x"), "expected caught-up follower");
        System.out.println("Replication ok");
    }
}
