import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ShardingTest {
    private List<String> keys;

    @BeforeEach
    void setUp() {
        keys = new ArrayList<>();
        for (int i = 0; i < 20000; i++) {
            keys.add("user:" + i);
        }
    }

    private static List<Integer> four() {
        return List.of(0, 1, 2, 3);
    }

    @Test
    void stableHashIsDeterministic() {
        assertEquals(Sharding.stableHash("abc"), Sharding.stableHash("abc"));
        assertNotEquals(Sharding.stableHash("abc"), Sharding.stableHash("abd"));
    }

    @Test
    void modNMovesAbout80PercentFrom4To5() {
        double f = Sharding.movedFraction(keys, new Sharding.ModNRouter(4), new Sharding.ModNRouter(5));
        assertTrue(f > 0.75 && f < 0.85, "fraction " + f);
    }

    @Test
    void bucketDirectoryMovesAbout20PercentFrom4To5() {
        Sharding.BucketDirectory before = new Sharding.BucketDirectory(four(), 1024);
        Sharding.BucketDirectory after = new Sharding.BucketDirectory(four(), 1024);
        after.addShard(4);
        double f = Sharding.movedFraction(keys, before, after);
        assertTrue(f > 0.16 && f < 0.24, "fraction " + f);
    }

    @Test
    void movedKeysGoOnlyToNewShard() {
        Sharding.BucketDirectory before = new Sharding.BucketDirectory(four(), 1024);
        Sharding.BucketDirectory after = new Sharding.BucketDirectory(four(), 1024);
        after.addShard(4);
        for (String k : keys) {
            if (before.shardFor(k) != after.shardFor(k)) {
                assertEquals(4, after.shardFor(k));
            }
        }
    }

    @Test
    void newShardGetsFairShareOfBuckets() {
        Sharding.BucketDirectory d = new Sharding.BucketDirectory(four(), 1024);
        List<Integer> moved = d.addShard(4);
        assertEquals(1024 / 5, moved.size());
        int total = 0;
        int min = Integer.MAX_VALUE;
        int max = 0;
        for (int s = 0; s < 5; s++) {
            int c = d.bucketsOf(s).size();
            total += c;
            min = Math.min(min, c);
            max = Math.max(max, c);
        }
        assertEquals(1024, total);
        assertTrue(max - min <= 2);
    }

    @Test
    void noKeyLostOnRebalance() {
        Sharding.ShardedStore store = new Sharding.ShardedStore(four(), 1024);
        for (int i = 0; i < 5000; i++) {
            store.put(keys.get(i), "v-" + keys.get(i));
        }
        int moved = store.addShard(4);
        assertTrue(moved > 0 && moved < 1500);
        assertEquals(5000, store.size());
        for (int i = 0; i < 5000; i++) {
            assertEquals("v-" + keys.get(i), store.get(keys.get(i)));
        }
        assertEquals(moved, store.data.get(4).size());
    }

    @Test
    void keysLiveOnTheShardTheDirectorySays() {
        Sharding.ShardedStore store = new Sharding.ShardedStore(List.of(0, 1, 2), 1024);
        for (int i = 0; i < 500; i++) {
            store.put(keys.get(i), "x");
        }
        store.addShard(3);
        for (int sid : store.data.keySet()) {
            for (String k : store.data.get(sid).keySet()) {
                assertEquals(sid, store.directory.shardFor(k));
            }
        }
    }

    @Test
    void missingKeyAndOverwrite() {
        Sharding.ShardedStore store = new Sharding.ShardedStore(List.of(0, 1), 1024);
        assertNull(store.get("nope"));
        store.put("a", "1");
        store.put("a", "2");
        assertEquals("2", store.get("a"));
        assertEquals(1, store.size());
    }

    @Test
    void modNSpreadsKeysEvenly() {
        Sharding.ModNRouter r = new Sharding.ModNRouter(4);
        int[] counts = new int[4];
        for (String k : keys) {
            counts[r.shardFor(k)]++;
        }
        for (int c : counts) {
            assertTrue(Math.abs(c - keys.size() / 4.0) < keys.size() * 0.03);
        }
    }

    @Test
    void errorPaths() {
        assertThrows(IllegalArgumentException.class, () -> new Sharding.ModNRouter(0));
        assertThrows(IllegalArgumentException.class, () -> new Sharding.BucketDirectory(List.of(), 1024));
        assertThrows(IllegalArgumentException.class, () -> new Sharding.BucketDirectory(List.of(0, 1, 2), 2));
        Sharding.BucketDirectory d = new Sharding.BucketDirectory(List.of(0, 1), 1024);
        assertThrows(IllegalArgumentException.class, () -> d.addShard(1));
    }

    @Test
    void mainPrintsOk() {
        java.io.PrintStream old = System.out;
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        System.setOut(new java.io.PrintStream(buf));
        try {
            Sharding.main(new String[0]);
        } finally {
            System.setOut(old);
        }
        assertTrue(buf.toString().contains("Sharding ok"));
    }

    @Test
    void checkThrowsOnlyWhenFalse() {
        Sharding.checkBetween(0.5, 0.0, 1.0, "fine");
        Sharding.checkBetween(0.0, 0.0, 1.0, "fine");
        Sharding.checkBetween(1.0, 0.0, 1.0, "fine");
        AssertionError err = assertThrows(AssertionError.class, () -> Sharding.checkBetween(-0.1, 0.0, 1.0, "boom"));
        assertEquals("boom", err.getMessage());
        assertThrows(AssertionError.class, () -> Sharding.checkBetween(1.1, 0.0, 1.0, "boom"));
    }

    @Test
    void classCanBeInstantiated() {
        assertNotNull(new Sharding());
    }

    @Test
    void unknownHashAlgorithmIsWrapped() {
        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> Sharding.digestHash("NOPE-256", "k"));
        assertNotNull(ex.getCause());
        assertEquals(Sharding.stableHash("k"), Sharding.digestHash("MD5", "k"));
        assertTrue(Sharding.stableHash("k") >= 0);
    }
}
