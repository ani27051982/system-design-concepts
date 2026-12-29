import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class CapPacelcTest {

    /** All size-k subsets of 0..n-1. */
    private static List<List<Integer>> combos(int n, int k) {
        List<List<Integer>> out = new ArrayList<>();
        build(n, k, 0, new ArrayList<>(), out);
        return out;
    }

    private static void build(int n, int k, int start, List<Integer> cur, List<List<Integer>> out) {
        if (cur.size() == k) {
            out.add(new ArrayList<>(cur));
            return;
        }
        for (int i = start; i < n; i++) {
            cur.add(i);
            build(n, k, i + 1, cur, out);
            cur.remove(cur.size() - 1);
        }
    }

    @Test
    void strictQuorumsAlwaysReadLatestForEveryWriteAndReadSet() {
        int checked = 0;
        for (int n = 1; n <= 5; n++) {
            for (int w = 1; w <= n; w++) {
                for (int r = 1; r <= n; r++) {
                    if (w + r <= n) {
                        continue;
                    }
                    for (List<Integer> wset : combos(n, w)) {
                        for (List<Integer> rset : combos(n, r)) {
                            CapPacelc.QuorumStore s = new CapPacelc.QuorumStore(n, w, r);
                            s.write("k", "old", combos(n, n).get(0).subList(n - w, n));
                            s.write("k", "new", wset);
                            assertEquals("new", s.read("k", rset, false));
                            checked++;
                        }
                    }
                }
            }
        }
        assertTrue(checked > 100);
    }

    @Test
    void w1r1CanReadStale() {
        CapPacelc.QuorumStore s = new CapPacelc.QuorumStore(3, 1, 1);
        s.write("k", "v1", List.of(0));
        assertEquals("v1", s.read("k", List.of(0), false));
        assertNull(s.read("k", List.of(2), false));
    }

    @Test
    void nonOverlappingQuorumsAreExactlyTheStaleCase() {
        CapPacelc.QuorumStore s = new CapPacelc.QuorumStore(4, 2, 2);
        s.write("k", "v1", List.of(0, 1));
        assertNull(s.read("k", List.of(2, 3), false));
        assertEquals("v1", s.read("k", List.of(1, 2), false));
    }

    @Test
    void divergentReplicasResolveByHighestVersion() {
        CapPacelc.QuorumStore s = new CapPacelc.QuorumStore(3, 1, 3);
        s.write("k", "a", List.of(0));
        s.write("k", "b", List.of(1));
        s.write("k", "c", List.of(2));
        assertEquals("c", s.read("k", null, false));
    }

    @Test
    void readRepairFixesStaleReplicas() {
        CapPacelc.QuorumStore s = new CapPacelc.QuorumStore(3, 1, 3);
        s.write("k", "v", List.of(0));
        assertNull(s.replicas.get(1).get("k"));
        s.read("k", null, true);
        assertEquals("v", s.replicas.get(1).get("k").value);
        assertEquals("v", s.replicas.get(2).get("k").value);
    }

    @Test
    void syncReplicasConvergesEveryone() {
        CapPacelc.QuorumStore s = new CapPacelc.QuorumStore(3, 1, 1);
        s.write("k", "v1", List.of(0));
        s.write("j", "w1", List.of(2));
        s.syncReplicas();
        for (int i = 0; i < 3; i++) {
            assertEquals("v1", s.read("k", List.of(i), false));
            assertEquals("w1", s.read("j", List.of(i), false));
        }
    }

    @Test
    void partitionBelowWriteQuorumRefuses() {
        CapPacelc.QuorumStore s = new CapPacelc.QuorumStore(3, 2, 2);
        s.partition(Set.of(1, 2));
        assertThrows(CapPacelc.QuorumException.class, () -> s.write("k", "v", null));
        assertTrue(s.replicas.get(0).isEmpty());
    }

    @Test
    void partitionBelowReadQuorumRefusesButMinorityLossIsFine() {
        CapPacelc.QuorumStore s = new CapPacelc.QuorumStore(3, 2, 2);
        s.write("k", "v", null);
        s.partition(Set.of(2));
        assertEquals("v", s.read("k", null, false));
        s.partition(Set.of(1, 2));
        assertThrows(CapPacelc.QuorumException.class, () -> s.read("k", null, false));
    }

    @Test
    void healRestoresService() {
        CapPacelc.QuorumStore s = new CapPacelc.QuorumStore(3, 2, 2);
        s.partition(Set.of(0, 1));
        assertThrows(CapPacelc.QuorumException.class, () -> s.write("k", "v", null));
        s.heal();
        s.write("k", "v", null);
        assertEquals("v", s.read("k", null, false));
    }

    @Test
    void explicitTargetOnPartitionedReplicaRefusedAndMissingKey() {
        CapPacelc.QuorumStore s = new CapPacelc.QuorumStore(3, 1, 1);
        s.partition(Set.of(0));
        assertThrows(CapPacelc.QuorumException.class, () -> s.write("k", "v", List.of(0)));
        assertNull(s.read("absent", null, false));
    }

    @Test
    void invalidConfiguration() {
        assertThrows(IllegalArgumentException.class, () -> new CapPacelc.QuorumStore(3, 4, 1));
        assertThrows(IllegalArgumentException.class, () -> new CapPacelc.QuorumStore(3, 1, 0));
        assertThrows(IllegalArgumentException.class, () -> new CapPacelc.QuorumStore(0, 1, 1));
    }

    @Test
    void mainPrintsOk() {
        java.io.PrintStream old = System.out;
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        System.setOut(new java.io.PrintStream(buf));
        try {
            CapPacelc.main(new String[0]);
        } finally {
            System.setOut(old);
        }
        assertTrue(buf.toString().contains("CapPacelc ok"));
    }

    @Test
    void checkThrowsOnlyWhenFalse() {
        CapPacelc.check("a", "a", "fine");
        CapPacelc.check(null, null, "fine");
        AssertionError err = assertThrows(AssertionError.class, () -> CapPacelc.check("a", "b", "boom"));
        assertEquals("boom", err.getMessage());
        assertThrows(AssertionError.class, () -> CapPacelc.check(null, "b", "boom"));
        assertThrows(AssertionError.class, () -> CapPacelc.check(1, null, "boom"));
    }

    @Test
    void classCanBeInstantiated() {
        assertNotNull(new CapPacelc());
    }

    @Test
    void invalidConfigurationEachBound() {
        assertThrows(IllegalArgumentException.class, () -> new CapPacelc.QuorumStore(3, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new CapPacelc.QuorumStore(3, 1, 4));
        CapPacelc.QuorumStore ok = new CapPacelc.QuorumStore(3, 3, 3);
        assertEquals(3, ok.n);
        assertEquals(3, ok.w);
        assertEquals(3, ok.r);
        assertEquals(3, ok.replicas.size());
    }

    @Test
    void readRepairOnMissingKeyChangesNothing() {
        CapPacelc.QuorumStore s = new CapPacelc.QuorumStore(3, 1, 3);
        assertNull(s.read("absent", null, true));
        for (int i = 0; i < 3; i++) {
            assertTrue(s.replicas.get(i).isEmpty());
        }
    }

    @Test
    void readRepairLeavesUpToDateReplicasAlone() {
        CapPacelc.QuorumStore s = new CapPacelc.QuorumStore(3, 3, 3);
        s.write("k", "v", null);
        CapPacelc.Versioned before = s.replicas.get(0).get("k");
        assertEquals("v", s.read("k", null, true));
        assertSame(before, s.replicas.get(0).get("k"));
    }

    @Test
    void syncReplicasWithPartitionSkipsUnreachable() {
        CapPacelc.QuorumStore s = new CapPacelc.QuorumStore(3, 1, 1);
        s.write("k", "v", List.of(0));
        s.partition(Set.of(2));
        s.syncReplicas();
        assertEquals("v", s.replicas.get(1).get("k").value);
        assertNull(s.replicas.get(2).get("k"));
    }

    @Test
    void oneReplicaNamedTwiceIsNotAQuorum() {
        CapPacelc.QuorumStore s = new CapPacelc.QuorumStore(3, 2, 2);
        assertThrows(CapPacelc.QuorumException.class, () -> s.write("k", "v", java.util.List.of(0, 0)));
        assertThrows(CapPacelc.QuorumException.class, () -> s.read("k", java.util.List.of(1, 1), false));
    }
}
