import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class ConsensusTest {
    static Consensus.Cluster cluster(int n) {
        Consensus.Node[] ns = new Consensus.Node[n];
        for (int i = 0; i < n; i++) ns[i] = new Consensus.Node("" + "abcde".charAt(i));
        return new Consensus.Cluster(ns);
    }

    @Test
    void electsLeaderWithMajority() {
        Consensus.Cluster c = cluster(3);
        assertTrue(c.elect("a"));
        assertEquals(Consensus.State.LEADER, c.nodes.get("a").state);
        assertEquals(1, c.nodes.get("a").currentTerm);
        assertEquals("a", c.nodes.get("b").votedFor);
    }

    @Test
    void isolatedCandidateCannotWin() {
        Consensus.Cluster c = cluster(5);
        c.isolated.add("a");
        assertFalse(c.elect("a"));
        assertEquals(Consensus.State.CANDIDATE, c.nodes.get("a").state);
        assertEquals(1, c.nodes.get("a").votes.size());
    }

    @Test
    void minorityPartitionCannotWinButMajorityCan() {
        Consensus.Cluster c = cluster(5);
        c.isolated.add("d");
        c.isolated.add("e");
        assertTrue(c.elect("a"));
        c.isolated.clear();
        c.isolated.addAll(List.of("a", "b", "c"));
        assertFalse(c.elect("d"));
    }

    @Test
    void eachNodeVotesOncePerTerm() {
        Consensus.Node n = new Consensus.Node("x");
        assertTrue(n.onRequestVote(1, "a", 0, 0).granted);
        assertFalse(n.onRequestVote(1, "b", 0, 0).granted);
        assertTrue(n.onRequestVote(1, "a", 0, 0).granted);
        assertTrue(n.onRequestVote(2, "b", 0, 0).granted);
    }

    @Test
    void secondCandidateInSameTermLoses() {
        Consensus.Cluster c = cluster(3);
        assertTrue(c.elect("a"));
        c.nodes.get("b").currentTerm = 0;
        c.nodes.get("b").votedFor = null;
        assertFalse(c.elect("b"));
        assertEquals(List.of("a"), c.leaders());
        assertEquals("a", c.nodes.get("c").votedFor);
    }

    @Test
    void staleLogLosesElection() {
        Consensus.Cluster c = new Consensus.Cluster(
            new Consensus.Node("a", 1), new Consensus.Node("b", 1, 2), new Consensus.Node("c", 1, 2));
        assertFalse(c.elect("a"));
        assertNotEquals(Consensus.State.LEADER, c.nodes.get("a").state);
    }

    @Test
    void longerLogSameLastTermWinsShorterLoses() {
        Consensus.Node n = new Consensus.Node("x", 1, 1, 1);
        assertFalse(n.onRequestVote(2, "a", 1, 2).granted);
        assertTrue(n.onRequestVote(2, "b", 1, 3).granted);
    }

    @Test
    void higherLastTermBeatsLongerLog() {
        Consensus.Node n = new Consensus.Node("x", 1, 1, 1, 1);
        assertTrue(n.onRequestVote(2, "a", 2, 1).granted);
    }

    @Test
    void staleLeaderStepsDownOnHigherTerm() {
        Consensus.Cluster c = cluster(3);
        assertTrue(c.elect("a"));
        c.isolated.add("a");
        assertTrue(c.elect("b"));
        assertEquals(Consensus.State.LEADER, c.nodes.get("a").state);
        c.isolated.clear();
        c.heartbeat("a");
        assertEquals(Consensus.State.FOLLOWER, c.nodes.get("a").state);
        assertEquals(2, c.nodes.get("a").currentTerm);
        assertEquals(List.of("b"), c.leaders());
    }

    @Test
    void oldTermRequestsAndHeartbeatsRejected() {
        Consensus.Node n = new Consensus.Node("x");
        n.observeTerm(5);
        Consensus.VoteReply r = n.onRequestVote(3, "a", 0, 0);
        assertFalse(r.granted);
        assertEquals(5, r.term);
        assertFalse(n.onHeartbeat(2, "old"));
        assertTrue(n.onHeartbeat(5, "new"));
    }

    @Test
    void candidateSeeingHigherTermReplyStepsDown() {
        Consensus.Cluster c = cluster(3);
        c.nodes.get("b").observeTerm(5);
        assertFalse(c.elect("a"));
        assertEquals(Consensus.State.FOLLOWER, c.nodes.get("a").state);
        assertEquals(5, c.nodes.get("a").currentTerm);
        assertNull(c.nodes.get("a").votedFor);
        assertTrue(c.leaders().isEmpty());
    }

    @Test
    void heartbeatCountsAcceptedAndSkipsIsolated() {
        Consensus.Cluster c = cluster(3);
        assertTrue(c.elect("a"));
        assertEquals(2, c.heartbeat("a"));
        c.isolated.add("c");
        assertEquals(1, c.heartbeat("a"));
        c.isolated.clear();
        c.isolated.add("a");
        assertEquals(0, c.heartbeat("a"));
        assertEquals(2, c.majority());
    }

    @Test
    void classIsInstantiable() {
        assertNotNull(new Consensus());
        assertEquals(3, Consensus.State.values().length);
    }

    @Test
    void mainPrintsOk() {
        java.io.PrintStream old = System.out;
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        try {
            System.setOut(new java.io.PrintStream(buf));
            Consensus.main(new String[0]);
        } finally {
            System.setOut(old);
        }
        assertTrue(buf.toString().contains("Consensus ok"));
    }

    @Test
    void selfCheckPassesOnTrueAndThrowsOnFalse() {
        Consensus.check(true);
        assertThrows(IllegalStateException.class, () -> Consensus.check(false));
    }

    @Test
    void oldLeaderDoesNotDeposeTheNewOne() {
        Consensus.Cluster c = cluster(5);
        assertTrue(c.elect("a"));
        c.isolated.add("a");
        assertTrue(c.elect("e"));
        c.isolated.clear();
        assertEquals(0, c.heartbeat("a")); // b answers with term 2, and a stops there
        assertEquals(Consensus.State.FOLLOWER, c.nodes.get("a").state);
        assertEquals(List.of("e"), c.leaders());
    }

    @Test
    void onlyALeaderSendsHeartbeats() {
        assertThrows(IllegalStateException.class, () -> cluster(3).heartbeat("a"));
    }
}
