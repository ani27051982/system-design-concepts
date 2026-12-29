import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Pub/Sub topic with partitions and consumer groups.
 * Keys are hashed to a partition so one key stays in one partition, in order;
 * each consumer group keeps its own offsets.
 *
 * Production note: use a durable replicated log (Kafka, Pulsar), persist
 * offsets, rebalance partitions among group members, add retention.
 */
public class PubSub {
    public static final class Message {
        public final int partition;
        public final long offset;
        public final String key;
        public final String value;

        Message(int partition, long offset, String key, String value) {
            this.partition = partition;
            this.offset = offset;
            this.key = key;
            this.value = value;
        }
    }

    public static final class Topic {
        private final List<List<Message>> logs = new ArrayList<>();
        private final Map<String, int[]> offsets = new HashMap<>();

        public Topic(int partitions) {
            if (partitions < 1) throw new IllegalArgumentException("partitions must be >= 1");
            for (int i = 0; i < partitions; i++) logs.add(new ArrayList<>());
        }

        public int numPartitions() { return logs.size(); }

        static long stableHash(String key) {
            return digestHash("MD5", key);
        }

        static long digestHash(String algorithm, String key) {
            try {
                byte[] d = MessageDigest.getInstance(algorithm).digest(key.getBytes(StandardCharsets.UTF_8));
                long h = 0;
                for (int i = 0; i < 8; i++) h = (h << 8) | (d[i] & 0xffL);
                return h;
            } catch (java.security.NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }

        public int partitionFor(String key) {
            return (int) Long.remainderUnsigned(stableHash(key), logs.size());
        }

        public Message publish(String key, String value) {
            int p = partitionFor(key);
            Message m = new Message(p, logs.get(p).size(), key, value);
            logs.get(p).add(m);
            return m;
        }

        public List<Message> log(int partition) { return new ArrayList<>(logs.get(partition)); }

        private int[] group(String g) {
            return offsets.computeIfAbsent(g, k -> new int[logs.size()]);
        }

        private void checkPartition(int partition) {
            if (partition < 0 || partition >= logs.size()) throw new IndexOutOfBoundsException("no such partition");
        }

        /** Read from the group's position without committing. */
        public List<Message> poll(String group, int partition, int max) {
            checkPartition(partition);
            List<Message> log = logs.get(partition);
            int start = group(group)[partition];
            return new ArrayList<>(log.subList(start, start + Math.min(log.size() - start, max)));
        }

        public void commit(String group, int partition, int nextOffset) {
            checkPartition(partition);
            if (nextOffset < 0 || nextOffset > logs.get(partition).size()) {
                throw new IllegalArgumentException("offset out of range");
            }
            group(group)[partition] = nextOffset;
        }

        /** Poll and commit in one step. */
        public List<Message> consume(String group, int partition, int max) {
            List<Message> msgs = poll(group, partition, max);
            if (!msgs.isEmpty()) commit(group, partition, (int) msgs.get(msgs.size() - 1).offset + 1);
            return msgs;
        }

        public int committed(String group, int partition) { return group(group)[partition]; }

        public int lag(String group) {
            int[] offs = group(group);
            int total = 0;
            for (int i = 0; i < logs.size(); i++) total += logs.get(i).size() - offs[i];
            return total;
        }
    }

    static void check(boolean ok) {
        if (!ok) {
            throw new IllegalStateException("self-check failed");
        }
    }

    static void checkAll(Object... pairs) {
        boolean ok = true;
        for (int i = 0; i < pairs.length; i += 2) {
            ok &= java.util.Objects.equals(pairs[i], pairs[i + 1]);
        }
        check(ok);
    }

    public static void main(String[] a) {
        Topic t = new Topic(3);
        for (int i = 0; i < 6; i++) t.publish("user-1", "e" + i);
        int p = t.partitionFor("user-1");
        checkAll(6, t.consume("a", p, 10).size(), 6, t.lag("b"));
        System.out.println("PubSub ok");
    }
}
