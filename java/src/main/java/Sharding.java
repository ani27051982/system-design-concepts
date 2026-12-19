import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Sharding: hash-mod-N routing versus a bucket directory with rebalancing.
 *
 * ModNRouter remaps almost every key when N changes; BucketDirectory hashes keys into a
 * fixed number of buckets (1024) and maps bucket -> shard, so adding a shard moves only the
 * buckets it takes over (about 1/N' of keys). ShardedStore migrates just those keys.
 *
 * Production note: persist and version the directory, migrate buckets online with dual
 * reads/writes, use real per-shard clients, and replicate each shard for failure.
 */
public class Sharding {

    /** Process-independent hash (md5, first 8 bytes, made non-negative). */
    public static long stableHash(String key) {
        return digestHash("MD5", key);
    }

    static long digestHash(String algorithm, String key) {
        try {
            byte[] d = MessageDigest.getInstance(algorithm).digest(key.getBytes(StandardCharsets.UTF_8));
            long h = 0;
            for (int i = 0; i < 8; i++) {
                h = (h << 8) | (d[i] & 0xff);
            }
            return h & Long.MAX_VALUE;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public interface Router {
        int shardFor(String key);
    }

    public static class ModNRouter implements Router {
        private final int numShards;

        public ModNRouter(int numShards) {
            if (numShards < 1) {
                throw new IllegalArgumentException("need at least one shard");
            }
            this.numShards = numShards;
        }

        public int shardFor(String key) {
            return (int) (stableHash(key) % numShards);
        }
    }

    public static class BucketDirectory implements Router {
        private final int numBuckets;
        private final List<Integer> shards = new ArrayList<>();
        private final int[] directory;

        public BucketDirectory(List<Integer> shardIds, int numBuckets) {
            if (shardIds.isEmpty()) {
                throw new IllegalArgumentException("need at least one shard");
            }
            if (numBuckets < shardIds.size()) {
                throw new IllegalArgumentException("fewer buckets than shards");
            }
            this.numBuckets = numBuckets;
            this.shards.addAll(shardIds);
            this.directory = new int[numBuckets];
            for (int b = 0; b < numBuckets; b++) {
                directory[b] = shards.get(b % shards.size());
            }
        }

        public int bucketFor(String key) {
            return (int) (stableHash(key) % numBuckets);
        }

        public int shardFor(String key) {
            return directory[bucketFor(key)];
        }

        public List<Integer> bucketsOf(int shardId) {
            List<Integer> out = new ArrayList<>();
            for (int b = 0; b < numBuckets; b++) {
                if (directory[b] == shardId) {
                    out.add(b);
                }
            }
            return out;
        }

        /** Gives the new shard its fair share, taken from the fullest shards. Returns moved buckets. */
        public List<Integer> addShard(int shardId) {
            if (shards.contains(shardId)) {
                throw new IllegalArgumentException("shard already exists");
            }
            List<Integer> donors = new ArrayList<>(shards);
            shards.add(shardId);
            int target = numBuckets / shards.size();
            List<Integer> moved = new ArrayList<>();
            while (moved.size() < target) {
                int donor = donors.get(0);
                for (int s : donors) {
                    if (bucketsOf(s).size() > bucketsOf(donor).size()) {
                        donor = s;
                    }
                }
                List<Integer> owned = bucketsOf(donor);
                int bucket = owned.get(owned.size() - 1);
                directory[bucket] = shardId;
                moved.add(bucket);
            }
            return moved;
        }
    }

    public static class ShardedStore {
        public final BucketDirectory directory;
        public final Map<Integer, Map<String, String>> data = new HashMap<>();

        public ShardedStore(List<Integer> shardIds, int numBuckets) {
            directory = new BucketDirectory(shardIds, numBuckets);
            for (int s : shardIds) {
                data.put(s, new HashMap<>());
            }
        }

        public void put(String key, String value) {
            data.get(directory.shardFor(key)).put(key, value);
        }

        public String get(String key) {
            return data.get(directory.shardFor(key)).get(key);
        }

        public int size() {
            int n = 0;
            for (Map<String, String> m : data.values()) {
                n += m.size();
            }
            return n;
        }

        /** Adds a shard and migrates keys of moved buckets. Returns number of keys moved. */
        public int addShard(int shardId) {
            directory.addShard(shardId);
            data.put(shardId, new HashMap<>());
            int moved = 0;
            for (Map.Entry<Integer, Map<String, String>> e : data.entrySet()) {
                if (e.getKey() == shardId) {
                    continue;
                }
                List<String> leaving = new ArrayList<>();
                for (String k : e.getValue().keySet()) {
                    if (directory.shardFor(k) != e.getKey()) {
                        leaving.add(k);
                    }
                }
                for (String k : leaving) {
                    data.get(directory.shardFor(k)).put(k, e.getValue().remove(k));
                    moved++;
                }
            }
            return moved;
        }
    }

    public static double movedFraction(List<String> keys, Router before, Router after) {
        int changed = 0;
        for (String k : keys) {
            if (before.shardFor(k) != after.shardFor(k)) {
                changed++;
            }
        }
        return (double) changed / keys.size();
    }

    static void checkBetween(double value, double min, double max, String message) {
        if (value < min || value > max) {
            throw new AssertionError(message);
        }
    }

    public static void main(String[] a) {
        List<String> keys = new ArrayList<>();
        for (int i = 0; i < 10000; i++) {
            keys.add("user:" + i);
        }
        double mod = movedFraction(keys, new ModNRouter(4), new ModNRouter(5));
        BucketDirectory snap = new BucketDirectory(List.of(0, 1, 2, 3), 1024);
        BucketDirectory d = new BucketDirectory(List.of(0, 1, 2, 3), 1024);
        d.addShard(4);
        double bucket = movedFraction(keys, snap, d);
        checkBetween(mod, 0.7, 1.0, "unexpected movement");
        checkBetween(bucket, 0.0, 0.3, "unexpected movement");
        System.out.println("Sharding ok");
    }
}
