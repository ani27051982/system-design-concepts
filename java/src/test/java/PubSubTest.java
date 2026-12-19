import static org.junit.jupiter.api.Assertions.*;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class PubSubTest {
    @Test
    void sameKeySamePartition() {
        PubSub.Topic t = new PubSub.Topic(8);
        Set<Integer> parts = new HashSet<>();
        for (int i = 0; i < 20; i++) parts.add(t.publish("user-42", "" + i).partition);
        assertEquals(1, parts.size());
    }

    @Test
    void partitionIsStableAndInRange() {
        PubSub.Topic a = new PubSub.Topic(5);
        PubSub.Topic b = new PubSub.Topic(5);
        for (String k : new String[] {"x", "y", "order-9"}) {
            assertEquals(a.partitionFor(k), b.partitionFor(k));
            assertTrue(a.partitionFor(k) >= 0 && a.partitionFor(k) < 5);
        }
    }

    @Test
    void orderPreservedWithinKey() {
        PubSub.Topic t = new PubSub.Topic(4);
        for (int i = 0; i < 10; i++) t.publish("k", "v" + i);
        List<PubSub.Message> log = t.log(t.partitionFor("k"));
        assertEquals(10, log.size());
        for (int i = 0; i < 10; i++) {
            assertEquals("v" + i, log.get(i).value);
            assertEquals(i, log.get(i).offset);
        }
    }

    @Test
    void keysSpreadOverPartitions() {
        PubSub.Topic t = new PubSub.Topic(4);
        Set<Integer> parts = new HashSet<>();
        for (int i = 0; i < 100; i++) parts.add(t.publish("key-" + i, "v").partition);
        assertEquals(4, parts.size());
    }

    @Test
    void groupsHaveIndependentOffsets() {
        PubSub.Topic t = new PubSub.Topic(1);
        for (int i = 0; i < 5; i++) t.publish("k", "" + i);
        List<PubSub.Message> first = t.consume("A", 0, 3);
        assertEquals(3, first.size());
        assertEquals("2", first.get(2).value);
        assertEquals(3, t.committed("A", 0));
        assertEquals(0, t.committed("B", 0));
        assertEquals(5, t.consume("B", 0, 10).size());
        assertEquals(2, t.consume("A", 0, 10).size());
    }

    @Test
    void pollWithoutCommitRedelivers() {
        PubSub.Topic t = new PubSub.Topic(1);
        t.publish("k", "x");
        assertEquals(1, t.poll("g", 0, 10).size());
        assertEquals(1, t.poll("g", 0, 10).size());
        t.commit("g", 0, 1);
        assertTrue(t.poll("g", 0, 10).isEmpty());
    }

    @Test
    void lagDropsAsGroupConsumes() {
        PubSub.Topic t = new PubSub.Topic(2);
        for (int i = 0; i < 6; i++) t.publish("k" + i, "v");
        assertEquals(6, t.lag("g"));
        t.consume("g", 0, 100);
        t.consume("g", 1, 100);
        assertEquals(0, t.lag("g"));
    }

    @Test
    void lateGroupReadsFullHistory() {
        PubSub.Topic t = new PubSub.Topic(1);
        t.publish("k", "old");
        t.consume("early", 0, 10);
        t.publish("k", "new");
        List<PubSub.Message> msgs = t.consume("late", 0, 10);
        assertEquals("old", msgs.get(0).value);
        assertEquals("new", msgs.get(1).value);
    }

    @Test
    void errorPaths() {
        assertThrows(IllegalArgumentException.class, () -> new PubSub.Topic(0));
        PubSub.Topic t = new PubSub.Topic(2);
        assertThrows(IndexOutOfBoundsException.class, () -> t.poll("g", 5, 1));
        assertThrows(IllegalArgumentException.class, () -> t.commit("g", 0, 3));
    }

    @Test
    void invalidPartitionAndOffsetBoundaries() {
        PubSub.Topic t = new PubSub.Topic(2);
        t.publish("k", "v");
        assertThrows(IndexOutOfBoundsException.class, () -> t.poll("g", -1, 1));
        assertThrows(IndexOutOfBoundsException.class, () -> t.poll("g", 2, 1));
        assertThrows(IndexOutOfBoundsException.class, () -> t.commit("g", -1, 0));
        assertThrows(IllegalArgumentException.class, () -> t.commit("g", t.partitionFor("k"), -1));
        t.commit("g", t.partitionFor("k"), 1);
        assertEquals(1, t.committed("g", t.partitionFor("k")));
    }

    @Test
    void consumeOnEmptyPartitionReturnsEmptyAndKeepsOffset() {
        PubSub.Topic t = new PubSub.Topic(3);
        assertEquals(3, t.numPartitions());
        assertTrue(t.consume("g", 1, 5).isEmpty());
        assertEquals(0, t.committed("g", 1));
        assertEquals(0, t.lag("g"));
    }

    @Test
    void classIsInstantiable() {
        assertNotNull(new PubSub());
    }

    @Test
    void mainPrintsOk() {
        java.io.PrintStream old = System.out;
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        try {
            System.setOut(new java.io.PrintStream(buf));
            PubSub.main(new String[0]);
        } finally {
            System.setOut(old);
        }
        assertTrue(buf.toString().contains("PubSub ok"));
    }

    @Test
    void unknownDigestAlgorithmIsWrapped() {
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> PubSub.Topic.digestHash("NOPE-1", "x"));
        assertNotNull(e.getCause());
        assertEquals(PubSub.Topic.stableHash("abc"), PubSub.Topic.digestHash("MD5", "abc"));
    }

    @Test
    void selfCheckPassesOnTrueAndThrowsOnFalse() {
        PubSub.check(true);
        assertThrows(IllegalStateException.class, () -> PubSub.check(false));
    }

    @Test
    void checkAllComparesPairs() {
        PubSub.checkAll(1, 1, "a", "a");
        assertThrows(IllegalStateException.class, () -> PubSub.checkAll(1, 1, "a", "b"));
    }
}
