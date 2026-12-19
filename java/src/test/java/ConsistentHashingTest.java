import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ConsistentHashingTest {
    private List<String> keys;

    @BeforeEach
    void setUp() {
        keys = new ArrayList<>();
        for (int i = 0; i < 10000; i++) {
            keys.add("key-" + i);
        }
    }

    private static ConsistentHashing.HashRing build(int vnodes, String... names) {
        ConsistentHashing.HashRing ring = new ConsistentHashing.HashRing(vnodes);
        for (String n : names) {
            ring.addNode(n);
        }
        return ring;
    }

    private Map<String, Integer> counts(ConsistentHashing.HashRing ring) {
        Map<String, Integer> c = new HashMap<>();
        for (String k : keys) {
            c.merge(ring.getNode(k), 1, Integer::sum);
        }
        return c;
    }

    @Test
    void stableHashMatchesMd5Reference() {
        assertEquals(0x5D41402ABC4B2A76L, ConsistentHashing.stableHash("hello"));
    }

    @Test
    void sameKeyMapsToSameNode() {
        ConsistentHashing.HashRing r1 = build(200, "a", "b", "c");
        ConsistentHashing.HashRing r2 = build(200, "a", "b", "c");
        for (String k : keys.subList(0, 100)) {
            assertEquals(r1.getNode(k), r2.getNode(k));
        }
    }

    @Test
    void addingNodeMovesUnder35PercentOnlyToNewNode() {
        ConsistentHashing.HashRing ring = build(200, "n1", "n2", "n3", "n4");
        Map<String, String> before = new HashMap<>();
        for (String k : keys) {
            before.put(k, ring.getNode(k));
        }
        ring.addNode("n5");
        int moved = 0;
        for (String k : keys) {
            String now = ring.getNode(k);
            if (!now.equals(before.get(k))) {
                moved++;
                assertEquals("n5", now);
            }
        }
        assertTrue(moved > 0);
        assertTrue(moved < keys.size() * 0.35);
    }

    @Test
    void moduloHashingMovesFarMoreKeys() {
        int moved = 0;
        for (String k : keys) {
            long h = ConsistentHashing.stableHash(k);
            if (Long.remainderUnsigned(h, 4) != Long.remainderUnsigned(h, 5)) {
                moved++;
            }
        }
        assertTrue(moved > keys.size() * 0.7);
    }

    @Test
    void removingNodeMovesOnlyItsKeys() {
        ConsistentHashing.HashRing ring = build(200, "n1", "n2", "n3", "n4", "n5");
        Map<String, String> before = new HashMap<>();
        for (String k : keys) {
            before.put(k, ring.getNode(k));
        }
        ring.removeNode("n3");
        for (String k : keys) {
            String now = ring.getNode(k);
            if (before.get(k).equals("n3")) {
                assertNotEquals("n3", now);
            } else {
                assertEquals(before.get(k), now);
            }
        }
    }

    @Test
    void virtualNodesKeepLoadWithin1Point5xOfMean() {
        ConsistentHashing.HashRing ring = build(200, "n0", "n1", "n2", "n3", "n4");
        Map<String, Integer> c = counts(ring);
        double mean = keys.size() / 5.0;
        assertEquals(5, c.size());
        for (int v : c.values()) {
            assertTrue(v <= 1.5 * mean);
            assertTrue(v >= mean / 1.5);
        }
    }

    @Test
    void moreVnodesBalanceBetterThanOne() {
        assertTrue(spread(build(200, "n0", "n1", "n2", "n3", "n4")) < spread(build(1, "n0", "n1", "n2", "n3", "n4")));
    }

    private int spread(ConsistentHashing.HashRing ring) {
        Map<String, Integer> c = counts(ring);
        int max = 0;
        int min = Integer.MAX_VALUE;
        for (String n : ring.nodes()) {
            int v = c.getOrDefault(n, 0);
            max = Math.max(max, v);
            min = Math.min(min, v);
        }
        return max - min;
    }

    @Test
    void emptyRingThrows() {
        ConsistentHashing.HashRing ring = new ConsistentHashing.HashRing(10);
        assertThrows(ConsistentHashing.EmptyRingException.class, () -> ring.getNode("k"));
        assertThrows(ConsistentHashing.EmptyRingException.class, () -> ring.getNodes("k", 2));
    }

    @Test
    void duplicateAddUnknownRemoveAndBadVnodesRejected() {
        ConsistentHashing.HashRing ring = build(10, "a");
        assertThrows(IllegalArgumentException.class, () -> ring.addNode("a"));
        assertThrows(IllegalArgumentException.class, () -> ring.removeNode("zzz"));
        assertThrows(IllegalArgumentException.class, () -> new ConsistentHashing.HashRing(0));
    }

    @Test
    void getNodesReturnsDistinctReplicasStartingWithOwner() {
        ConsistentHashing.HashRing ring = build(100, "a", "b", "c", "d");
        for (String k : keys.subList(0, 50)) {
            List<String> reps = ring.getNodes(k, 3);
            assertEquals(3, reps.size());
            assertEquals(3, new HashSet<>(reps).size());
            assertEquals(ring.getNode(k), reps.get(0));
        }
        assertEquals(4, ring.getNodes("k", 10).size());
    }

    @Test
    void removingLastNodeEmptiesRing() {
        ConsistentHashing.HashRing ring = build(10, "a");
        ring.removeNode("a");
        assertThrows(ConsistentHashing.EmptyRingException.class, () -> ring.getNode("k"));
    }

    @Test
    void mainPrintsOk() {
        java.io.PrintStream old = System.out;
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        System.setOut(new java.io.PrintStream(buf));
        try {
            ConsistentHashing.main(new String[0]);
        } finally {
            System.setOut(old);
        }
        assertTrue(buf.toString().contains("ConsistentHashing ok"));
        assertTrue(buf.toString().contains("user:1 -> "));
    }

    @Test
    void classIsInstantiable() {
        assertNotNull(new ConsistentHashing());
    }

    @Test
    void getNodesWithNonPositiveCountIsEmptyAndExactCountIsOwnerFirst() {
        ConsistentHashing.HashRing ring = build(20, "a", "b", "c");
        assertEquals(List.of(), ring.getNodes("k", 0));
        assertEquals(List.of(), ring.getNodes("k", -1));
        assertEquals(List.of(ring.getNode("k")), ring.getNodes("k", 1));
        assertEquals(3, new HashSet<>(ring.getNodes("k", 3)).size());
    }

    @Test
    void nodesListedInInsertionOrderAndRemovalDropsOnlyThatNode() {
        ConsistentHashing.HashRing ring = build(5, "b", "a", "c");
        assertEquals(List.of("b", "a", "c"), ring.nodes());
        ring.removeNode("a");
        assertEquals(List.of("b", "c"), ring.nodes());
        for (String k : keys.subList(0, 200)) {
            assertNotEquals("a", ring.getNode(k));
        }
    }

    @Test
    void getNodeWrapsAroundPastLastPosition() {
        ConsistentHashing.HashRing ring = build(1, "a");
        for (String k : keys.subList(0, 200)) {
            assertEquals("a", ring.getNode(k));
        }
    }

    @Test
    void unknownDigestAlgorithmIsWrapped() {
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> ConsistentHashing.digestLong("NOPE-1", "x"));
        assertNotNull(e.getCause());
        assertEquals(ConsistentHashing.stableHash("abc"), ConsistentHashing.digestLong("MD5", "abc"));
    }
}
