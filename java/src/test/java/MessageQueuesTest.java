import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MessageQueuesTest {
    long now;
    MessageQueues.Queue dlq;

    @BeforeEach
    void setUp() {
        now = 0;
        dlq = new MessageQueues.Queue(() -> now);
    }

    MessageQueues.Queue make(long vt, int maxRc) {
        return new MessageQueues.Queue(() -> now, vt, maxRc, dlq);
    }

    @Test
    void fifoDeliveryOrder() {
        MessageQueues.Queue q = make(30_000, 3);
        q.send("a");
        q.send("b");
        q.send("c");
        List<MessageQueues.Message> got = q.receive(3);
        assertEquals("a", got.get(0).body);
        assertEquals("b", got.get(1).body);
        assertEquals("c", got.get(2).body);
    }

    @Test
    void visibilityTimeoutHidesInFlightMessage() {
        MessageQueues.Queue q = make(30_000, 3);
        q.send("job");
        assertEquals(1, q.receive(1).size());
        now = 29_999;
        assertTrue(q.receive(1).isEmpty());
        assertEquals(0, q.visible());
        assertEquals(1, q.depth());
    }

    @Test
    void redeliveryAfterTimeout() {
        MessageQueues.Queue q = make(30_000, 3);
        q.send("job");
        long id = q.receive(1).get(0).id;
        now = 30_000;
        List<MessageQueues.Message> again = q.receive(1);
        assertEquals(1, again.size());
        assertEquals(id, again.get(0).id);
        assertEquals(2, again.get(0).receiveCount);
    }

    @Test
    void ackDeletesMessage() {
        MessageQueues.Queue q = make(30_000, 3);
        q.send("job");
        MessageQueues.Message m = q.receive(1).get(0);
        assertTrue(q.ack(m.receipt));
        assertEquals(0, q.depth());
        now = 1_000_000;
        assertTrue(q.receive(1).isEmpty());
    }

    @Test
    void staleReceiptRejectedAfterRedelivery() {
        MessageQueues.Queue q = make(10_000, 3);
        q.send("job");
        String old = q.receive(1).get(0).receipt;
        now = 10_000;
        String fresh = q.receive(1).get(0).receipt;
        assertNotEquals(old, fresh);
        assertFalse(q.ack(old));
        assertEquals(1, q.depth());
        assertTrue(q.ack(fresh));
    }

    @Test
    void unknownAndDoubleAck() {
        MessageQueues.Queue q = make(30_000, 3);
        q.send("job");
        MessageQueues.Message m = q.receive(1).get(0);
        assertFalse(q.ack("nope"));
        assertTrue(q.ack(m.receipt));
        assertFalse(q.ack(m.receipt));
    }

    @Test
    void poisonMessageGoesToDlqAfterMaxReceives() {
        MessageQueues.Queue q = make(10_000, 3);
        q.send("poison");
        for (int i = 0; i < 3; i++) {
            assertEquals(1, q.receive(1).size());
            now += 10_000;
        }
        assertTrue(q.receive(1).isEmpty());
        assertEquals(0, q.depth());
        assertEquals(1, dlq.depth());
        assertEquals("poison", dlq.receive(1).get(0).body);
    }

    @Test
    void healthyMessagesUnaffectedByPoison() {
        MessageQueues.Queue q = make(10_000, 1);
        q.send("poison");
        q.send("good");
        List<MessageQueues.Message> first = q.receive(2);
        assertEquals("good", first.get(1).body);
        assertTrue(q.ack(first.get(1).receipt));
        now = 10_000;
        assertTrue(q.receive(1).isEmpty());
        assertEquals(1, dlq.depth());
        assertEquals(0, q.depth());
    }

    @Test
    void sweepMovesExhaustedMessages() {
        MessageQueues.Queue q = make(10_000, 1);
        q.send("poison");
        q.receive(1);
        assertEquals(0, q.sweep());
        now = 10_000;
        assertEquals(1, q.sweep());
        assertEquals(1, dlq.depth());
    }

    @Test
    void receiveRespectsMaxMessages() {
        MessageQueues.Queue q = make(30_000, 3);
        for (int i = 0; i < 5; i++) {
            q.send("m" + i);
        }
        assertEquals(2, q.receive(2).size());
        assertEquals(3, q.receive(10).size());
    }

    @Test
    void invalidConfig() {
        assertThrows(IllegalArgumentException.class, () -> new MessageQueues.Queue(() -> now, 0, 3, null));
        assertThrows(IllegalArgumentException.class, () -> new MessageQueues.Queue(() -> now, 1, 0, null));
    }

    @Test
    void mainPrintsOk() {
        java.io.PrintStream orig = System.out;
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        System.setOut(new java.io.PrintStream(buf));
        try {
            MessageQueues.main(new String[0]);
        } finally {
            System.setOut(orig);
        }
        assertTrue(buf.toString().contains("MessageQueues ok"));
    }

    @Test
    void selfCheckHelper() {
        MessageQueues.check(true);
        assertThrows(AssertionError.class, () -> MessageQueues.check(false));
    }

    @Test
    void poisonDroppedWhenNoDeadLetterQueue() {
        MessageQueues.Queue q = new MessageQueues.Queue(() -> now, 10_000, 1, null);
        q.send("poison");
        MessageQueues.Message m = q.receive(1).get(0);
        now = 10_000;
        assertTrue(q.receive(1).isEmpty());
        assertEquals(0, q.depth());
        assertFalse(q.ack(m.receipt));
        assertEquals(0, dlq.depth());
    }

    @Test
    void defaultQueueUsesThirtySecondsAndThreeReceives() {
        MessageQueues.Queue q = new MessageQueues.Queue(() -> now);
        q.send("j");
        assertEquals(1, q.receive(1).size());
        now = 29_999;
        assertTrue(q.receive(1).isEmpty());
        now = 30_000;
        assertEquals(1, q.receive(1).size());
        now = 60_000;
        assertEquals(1, q.receive(1).size());
        now = 90_000;
        assertTrue(q.receive(1).isEmpty());
        assertEquals(0, q.depth());
    }

    @Test
    void visibleCountsOnlyVisibleMessages() {
        MessageQueues.Queue q = make(10_000, 3);
        assertEquals(0, q.visible());
        q.send("a");
        q.send("b");
        assertEquals(2, q.visible());
        q.receive(1);
        assertEquals(1, q.visible());
        now = 10_000;
        assertEquals(2, q.visible());
    }

    @Test
    void sweepIgnoresInFlightAndUnexhausted() {
        MessageQueues.Queue q = make(10_000, 2);
        q.send("a");
        q.send("b");
        q.receive(2);
        now = 10_000;
        assertEquals(0, q.sweep());
        q.receive(1);
        assertEquals(0, q.sweep());
        now = 20_000;
        assertEquals(1, q.sweep());
        assertEquals(1, q.depth());
        assertEquals(1, dlq.depth());
    }

    @Test
    void sendReturnsIncreasingIds() {
        MessageQueues.Queue q = make(10_000, 3);
        assertEquals(1L, q.send("a"));
        assertEquals(2L, q.send("b"));
    }

    @Test
    void ackOfDeadLetteredMessageIsFalse() {
        MessageQueues.Queue q = make(10_000, 1);
        q.send("p");
        String receipt = q.receive(1).get(0).receipt;
        now = 10_000;
        assertEquals(1, q.sweep());
        assertFalse(q.ack(receipt));
    }

    @Test
    void receiveZeroReturnsNothing() {
        MessageQueues.Queue q = make(10_000, 3);
        q.send("a");
        assertTrue(q.receive(0).isEmpty());
        assertEquals(1, q.visible());
    }

    @Test
    void outerClassInstantiable() {
        assertNotNull(new MessageQueues());
    }
}
