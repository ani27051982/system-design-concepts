import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class ReplicationTest {

    @Test
    void asyncFollowerReadIsStaleUntilDelivered() {
        Replication.Cluster c = new Replication.Cluster(List.of("f1", "f2"), "async");
        c.write("k", "v1");
        assertEquals("v1", c.readLeader("k"));
        assertNull(c.readFollower("f1", "k"));
        assertEquals(1, c.lag("f1"));
        c.deliver("f1", -1);
        assertEquals("v1", c.readFollower("f1", "k"));
        assertNull(c.readFollower("f2", "k"));
        assertEquals(0, c.lag("f1"));
        assertEquals(1, c.lag("f2"));
    }

    @Test
    void staleReadReturnsOldValue() {
        Replication.Cluster c = new Replication.Cluster(List.of("f1"), "async");
        c.write("k", "old");
        c.deliverAll();
        c.write("k", "new");
        assertEquals("old", c.readFollower("f1", "k"));
        assertEquals("new", c.readLeader("k"));
    }

    @Test
    void syncFollowersNeverLag() {
        Replication.Cluster c = new Replication.Cluster(List.of("f1", "f2"), "sync");
        for (int i = 0; i < 5; i++) {
            c.write("k" + i, String.valueOf(i));
        }
        assertEquals(0, c.lag("f1"));
        assertEquals(0, c.lag("f2"));
        assertEquals("4", c.readFollower("f2", "k4"));
    }

    @Test
    void partialDeliveryCountsLag() {
        Replication.Cluster c = new Replication.Cluster(List.of("f1"), "async");
        for (int i = 0; i < 5; i++) {
            c.write("k", String.valueOf(i));
        }
        assertEquals(2, c.deliver("f1", 2));
        assertEquals(3, c.lag("f1"));
        assertEquals("1", c.readFollower("f1", "k"));
    }

    @Test
    void sessionReadYourWritesFallsBackToLeader() {
        Replication.Cluster c = new Replication.Cluster(List.of("f1"), "async");
        Replication.Session s = new Replication.Session(c);
        s.write("profile", "new");
        assertNull(c.readFollower("f1", "profile"));
        assertEquals("new", s.read("profile", "f1"));
    }

    @Test
    void sessionUsesFollowerOnceCaughtUp() {
        Replication.Cluster c = new Replication.Cluster(List.of("f1"), "async");
        Replication.Session s = new Replication.Session(c);
        s.write("a", "1");
        c.deliverAll();
        c.write("a", "2");
        assertEquals("1", s.read("a", "f1"));
    }

    @Test
    void failoverReportsExactLostWritesAsync() {
        Replication.Cluster c = new Replication.Cluster(List.of("f1", "f2"), "async");
        for (int i = 0; i < 10; i++) {
            c.write("k" + i, String.valueOf(i));
        }
        c.deliver("f1", 7);
        c.deliver("f2", 4);
        assertEquals(3, c.failover());
        assertEquals(7, c.leader.applied);
        assertEquals("6", c.readLeader("k6"));
        assertNull(c.readLeader("k7"));
        assertFalse(c.followers.containsKey("f1"));
    }

    @Test
    void sequenceContinuesAfterFailover() {
        Replication.Cluster c = new Replication.Cluster(List.of("f1", "f2"), "async");
        for (int i = 0; i < 4; i++) {
            c.write("k", String.valueOf(i));
        }
        c.deliver("f1", 3);
        assertEquals(1, c.failover());
        assertEquals(4, c.write("k", "z"));
        c.deliverAll();
        assertEquals("z", c.readFollower("f2", "k"));
    }

    @Test
    void failoverLosesNothingInSyncMode() {
        Replication.Cluster c = new Replication.Cluster(List.of("f1", "f2"), "sync");
        for (int i = 0; i < 6; i++) {
            c.write("k" + i, String.valueOf(i));
        }
        assertEquals(0, c.failover());
        assertEquals("5", c.readLeader("k5"));
    }

    @Test
    void errorPaths() {
        assertThrows(IllegalArgumentException.class, () -> new Replication.Cluster(List.of("f1"), "bogus"));
        assertThrows(IllegalStateException.class, () -> new Replication.Cluster(List.of(), "sync").failover());
    }

    @Test
    void mainPrintsOk() {
        java.io.PrintStream old = System.out;
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        System.setOut(new java.io.PrintStream(buf));
        try {
            Replication.main(new String[0]);
        } finally {
            System.setOut(old);
        }
        assertTrue(buf.toString().contains("Replication ok"));
    }

    @Test
    void checkThrowsOnlyWhenFalse() {
        Replication.check("a", "a", "fine");
        Replication.check(null, null, "fine");
        AssertionError err = assertThrows(AssertionError.class, () -> Replication.check("a", "b", "boom"));
        assertEquals("boom", err.getMessage());
        assertThrows(AssertionError.class, () -> Replication.check(null, "b", "boom"));
        assertThrows(AssertionError.class, () -> Replication.check(1, null, "boom"));
    }

    @Test
    void classCanBeInstantiated() {
        assertNotNull(new Replication());
    }

    @Test
    void failoverPicksTheMostCaughtUpFollowerEvenWhenListedLater() {
        Replication.Cluster c = new Replication.Cluster(List.of("f1", "f2", "f3"), "async");
        for (int i = 0; i < 6; i++) {
            c.write("k" + i, String.valueOf(i));
        }
        c.deliver("f1", 2);
        c.deliver("f2", 5);
        c.deliver("f3", 3);
        assertEquals(1, c.failover());
        assertEquals(5, c.leader.applied);
        assertEquals("leader", c.leader.name);
        assertEquals(2, c.followers.size());
        assertFalse(c.followers.containsKey("f2"));
    }
}
