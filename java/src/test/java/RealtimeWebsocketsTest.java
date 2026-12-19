import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RealtimeWebsocketsTest {
    RealtimeWebsockets.Backplane bp;
    RealtimeWebsockets.GatewayNode n0, n1, n2;

    @BeforeEach
    void setUp() {
        bp = new RealtimeWebsockets.Backplane();
        n0 = new RealtimeWebsockets.GatewayNode("n0", bp);
        n1 = new RealtimeWebsockets.GatewayNode("n1", bp);
        n2 = new RealtimeWebsockets.GatewayNode("n2", bp);
    }

    static List<String> texts(List<RealtimeWebsockets.Message> msgs) {
        List<String> out = new ArrayList<>();
        for (RealtimeWebsockets.Message m : msgs) out.add(m.text);
        return out;
    }

    @Test
    void messagesCrossNodesInOrder() {
        n0.connect("alice"); n1.connect("bob"); n2.connect("carol");
        n0.join("alice", "general"); n1.join("bob", "general"); n2.join("carol", "general");
        for (int i = 0; i < 5; i++) n0.send("alice", "general", "m" + i);
        List<String> expected = Arrays.asList("m0", "m1", "m2", "m3", "m4");
        assertEquals(expected, texts(n1.inbox("bob")));
        assertEquals(expected, texts(n2.inbox("carol")));
        assertEquals(1, n1.inbox("bob").get(0).seq);
        assertEquals(5, n1.inbox("bob").get(4).seq);
    }

    @Test
    void interleavedSendersSeenInSameOrderEverywhere() {
        n0.connect("a"); n1.connect("b");
        n0.join("a", "r"); n1.join("b", "r");
        n0.send("a", "r", "1"); n1.send("b", "r", "2"); n0.send("a", "r", "3");
        assertEquals(Arrays.asList("1", "2", "3"), texts(n0.inbox("a")));
        assertEquals(texts(n0.inbox("a")), texts(n1.inbox("b")));
    }

    @Test
    void senderReceivesOwnMessage() {
        n0.connect("a");
        n0.join("a", "r");
        n0.send("a", "r", "echo");
        assertEquals(Arrays.asList("echo"), texts(n0.inbox("a")));
    }

    @Test
    void roomsAreIsolated() {
        n0.connect("alice"); n1.connect("bob"); n1.connect("dave");
        n0.join("alice", "red"); n1.join("bob", "red"); n1.join("dave", "blue");
        n0.send("alice", "red", "secret");
        assertEquals(Arrays.asList("secret"), texts(n1.inbox("bob")));
        assertTrue(n1.inbox("dave").isEmpty());
    }

    @Test
    void disconnectedUserGetsNothingAndNoReplay() {
        n0.connect("alice"); n1.connect("bob");
        n0.join("alice", "r"); n1.join("bob", "r");
        n0.send("alice", "r", "before");
        n1.disconnect("bob");
        n0.send("alice", "r", "while-away");
        assertThrows(IllegalArgumentException.class, () -> n1.inbox("bob"));
        n1.connect("bob");
        n1.join("bob", "r");
        assertTrue(n1.inbox("bob").isEmpty());
        n0.send("alice", "r", "after");
        assertEquals(Arrays.asList("after"), texts(n1.inbox("bob")));
    }

    @Test
    void backplaneOnlyFansOutToNodesWithMembers() {
        n0.connect("a"); n1.connect("b");
        n0.join("a", "r"); n1.join("b", "r");
        n0.send("a", "r", "x");
        assertEquals(2, bp.deliveries);
        n1.disconnect("b");
        n0.send("a", "r", "y");
        assertEquals(3, bp.deliveries);
    }

    @Test
    void cannotSendWithoutJoiningOrConnecting() {
        n0.connect("a");
        assertThrows(IllegalStateException.class, () -> n0.send("a", "r", "nope"));
        assertThrows(IllegalArgumentException.class, () -> n1.send("ghost", "r", "nope"));
    }

    @Test
    void duplicateConnectRejectedAndLeaveStopsDelivery() {
        n0.connect("a"); n0.connect("b");
        assertThrows(IllegalArgumentException.class, () -> n0.connect("a"));
        n0.join("a", "r"); n0.join("b", "r");
        n0.leave("b", "r");
        n0.send("a", "r", "x");
        assertEquals(Arrays.asList("x"), texts(n0.inbox("a")));
        assertTrue(n0.inbox("b").isEmpty());
    }

    @Test
    void transportComparisonCountsRequests() {
        Map<String, RealtimeWebsockets.TransportStats> r =
                RealtimeWebsockets.compareTransports(new long[] {1500, 4200, 9100}, 10000, 1000);
        assertEquals(10, r.get("polling").requests);
        assertEquals(1, r.get("sse").requests);
        assertEquals(1, r.get("websocket").requests);
        assertEquals((500 + 800 + 900) / 3.0, r.get("polling").avgLatencyMs, 1e-9);
        assertEquals(0.0, r.get("sse").avgLatencyMs, 1e-9);
        assertTrue(r.get("websocket").bidirectional);
        assertFalse(r.get("sse").bidirectional);
    }

    @Test
    void pollingCostIndependentOfTrafficAndValidation() {
        long[] busy = new long[599];
        for (int i = 0; i < busy.length; i++) busy[i] = 100L * (i + 1);
        assertEquals(30, RealtimeWebsockets.compareTransports(new long[0], 60000, 2000).get("polling").requests);
        assertEquals(30, RealtimeWebsockets.compareTransports(busy, 60000, 2000).get("polling").requests);
        assertThrows(IllegalArgumentException.class, () -> RealtimeWebsockets.compareTransports(new long[0], 1000, 0));
    }

    @Test
    void publishToRoomWithoutSubscribersStillSequences() {
        assertEquals(1L, bp.publish("empty", "x", "a"));
        assertEquals(2L, bp.publish("empty", "x", "b"));
        assertEquals(1L, bp.publish("other", "x", "c"));
        assertEquals(0, bp.deliveries);
    }

    @Test
    void unsubscribeFromUnknownRoomIsNoOp() {
        bp.unsubscribe("never-subscribed", n0);
        n0.connect("a");
        n0.join("a", "r");
        bp.unsubscribe("r", n0);
        n0.send("a", "r", "x");
        assertEquals(0, bp.deliveries);
        assertTrue(n0.inbox("a").isEmpty());
    }

    @Test
    void leaveRoomNeverJoinedIsNoOp() {
        n0.connect("a");
        n0.leave("a", "ghost-room");
        n0.join("a", "r");
        n0.send("a", "r", "still works");
        assertEquals(Arrays.asList("still works"), texts(n0.inbox("a")));
    }

    @Test
    void leaveKeepsSubscriptionWhileOtherMembersRemain() {
        n0.connect("a"); n0.connect("b");
        n0.join("a", "r"); n0.join("b", "r");
        n0.leave("a", "r");
        n0.send("b", "r", "hi");
        assertEquals(1, bp.deliveries);
        assertEquals(Arrays.asList("hi"), texts(n0.inbox("b")));
        assertTrue(n0.inbox("a").isEmpty());
    }

    @Test
    void disconnectOnlyLeavesRoomsTheUserBelongsTo() {
        n0.connect("a"); n0.connect("b"); n0.connect("c");
        n0.join("a", "r1"); n0.join("b", "r1"); n0.join("c", "r2");
        n0.disconnect("a");
        n0.send("b", "r1", "x");
        assertEquals(Arrays.asList("x"), texts(n0.inbox("b")));
        assertTrue(n0.inbox("c").isEmpty());
        assertThrows(IllegalArgumentException.class, () -> n0.join("a", "r1"));
        n0.send("c", "r2", "y");
        assertEquals(Arrays.asList("y"), texts(n0.inbox("c")));
    }

    @Test
    void sendRejectedWhenRoomExistsButUserNotMember() {
        n0.connect("a"); n0.connect("b");
        n0.join("a", "r");
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> n0.send("b", "r", "x"));
        assertTrue(e.getMessage().contains("b has not joined r"));
        assertEquals(0, bp.deliveries);
    }

    @Test
    void backplaneMessageForUnknownRoomIgnored() {
        n0.connect("a");
        n0.join("a", "r");
        n0.onBackplaneMessage(new RealtimeWebsockets.Message("elsewhere", 1, "z", "stray"));
        assertTrue(n0.inbox("a").isEmpty());
        RealtimeWebsockets.Message m = new RealtimeWebsockets.Message("r", 7, "z", "direct");
        n0.onBackplaneMessage(m);
        assertSame(m, n0.inbox("a").get(0));
        assertEquals("z", m.sender);
    }

    @Test
    void nonPositiveDurationRejected() {
        assertThrows(IllegalArgumentException.class, () -> RealtimeWebsockets.compareTransports(new long[0], 0, 1000));
        assertThrows(IllegalArgumentException.class, () -> RealtimeWebsockets.compareTransports(new long[0], -5, 1000));
        assertThrows(IllegalArgumentException.class, () -> RealtimeWebsockets.compareTransports(new long[0], 1000, -1));
    }

    @Test
    void emptyEventsGiveZeroAverageLatency() {
        Map<String, RealtimeWebsockets.TransportStats> r =
                RealtimeWebsockets.compareTransports(new long[0], 1500, 1000);
        assertEquals(2L, r.get("polling").requests);
        assertEquals(0.0, r.get("polling").avgLatencyMs, 1e-9);
        assertFalse(r.get("polling").bidirectional);
        assertNotNull(new RealtimeWebsockets());
    }

    @Test
    void expectEqualsThrowsOnMismatchOnly() {
        RealtimeWebsockets.expectEquals("a", "a");
        AssertionError e = assertThrows(AssertionError.class, () -> RealtimeWebsockets.expectEquals("a", "b"));
        assertTrue(e.getMessage().contains("expected a but was b"));
    }

    @Test
    void mainPrintsOk() {
        java.io.PrintStream old = System.out;
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        System.setOut(new java.io.PrintStream(bos));
        try {
            RealtimeWebsockets.main(new String[0]);
        } finally {
            System.setOut(old);
        }
        assertTrue(bos.toString().contains("RealtimeWebsockets ok"));
    }
}
