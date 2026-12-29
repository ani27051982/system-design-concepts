import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class OutboxCdcTest {
    OutboxCdc.Database db; OutboxCdc.Broker broker; OutboxCdc.Relay relay; OutboxCdc.DedupingConsumer consumer;

    @BeforeEach
    void setUp() {
        db = new OutboxCdc.Database(); broker = new OutboxCdc.Broker();
        relay = new OutboxCdc.Relay(db, broker); consumer = new OutboxCdc.DedupingConsumer();
    }

    @Test
    void commitWritesBothTables() {
        db.placeOrder("o1", 50, false);
        assertEquals(50, db.orders.get("o1").intValue());
        assertEquals(1, db.outbox.size());
        assertEquals("OrderPlaced", db.outbox.get(0).type);
        assertFalse(db.outbox.get(0).sent);
    }

    @Test
    void rollbackLeavesNeitherRow() {
        assertThrows(IllegalStateException.class, () -> db.placeOrder("o1", 50, true));
        assertTrue(db.orders.isEmpty());
        assertTrue(db.outbox.isEmpty());
    }

    @Test
    void rollbackKeepsEarlierCommits() {
        db.placeOrder("o1", 1, false);
        assertThrows(IllegalStateException.class, () -> db.placeOrder("o2", 2, true));
        assertEquals(1, db.orders.size());
        assertEquals(1, db.outbox.size());
    }

    @Test
    void duplicateOrderAbortsWholeTransaction() {
        db.placeOrder("o1", 1, false);
        assertThrows(IllegalArgumentException.class, () -> db.placeOrder("o1", 2, false));
        assertEquals(1, db.orders.get("o1").intValue());
        assertEquals(1, db.outbox.size());
    }

    @Test
    void relayPublishesInOrderAndMarksSent() {
        db.placeOrder("o1", 1, false);
        db.placeOrder("o2", 2, false);
        assertEquals(2, relay.runOnce());
        assertEquals("o1", broker.messages.get(0).orderId);
        assertEquals("o2", broker.messages.get(1).orderId);
        assertTrue(db.unsent().isEmpty());
        assertEquals(0, relay.runOnce());
        assertEquals(2, broker.messages.size());
    }

    @Test
    void brokerOutageLeavesEventUnsentThenPublishedLater() {
        db.placeOrder("o1", 1, false);
        broker.available = false;
        assertEquals(0, relay.runOnce());
        assertEquals(1, db.unsent().size());
        assertTrue(broker.messages.isEmpty());
        broker.available = true;
        assertEquals(1, relay.runOnce());
        assertEquals(1, broker.messages.size());
        assertTrue(db.unsent().isEmpty());
    }

    @Test
    void crashAfterPublishCausesDuplicateConsumerIgnores() {
        db.placeOrder("o1", 1, false);
        relay.crashBeforeMark = true;
        assertThrows(OutboxCdc.CrashAfterPublish.class, () -> relay.runOnce());
        assertEquals(1, db.unsent().size());
        assertEquals(1, broker.messages.size());
        relay.runOnce();
        assertEquals(2, broker.messages.size());
        assertEquals(1, consumer.drain(broker));
        assertEquals(1, consumer.processed.size());
    }

    @Test
    void consumerDedupesByEventId() {
        assertTrue(consumer.consume(new OutboxCdc.Message(1, "t", "o")));
        assertFalse(consumer.consume(new OutboxCdc.Message(1, "t", "o")));
        assertTrue(consumer.consume(new OutboxCdc.Message(2, "t", "o")));
    }

    @Test
    void rolledBackTransactionDoesNotConsumeEventId() {
        assertThrows(IllegalStateException.class, () -> db.placeOrder("o1", 1, true));
        db.placeOrder("o2", 2, false);
        assertEquals(1, db.outbox.get(0).id);
    }

    @Test
    void relayStopsAtBrokerDownAndResumesInOrder() {
        db.placeOrder("o1", 1, false);
        db.placeOrder("o2", 2, false);
        broker.available = false;
        assertEquals(0, relay.runOnce());
        assertEquals(2, db.unsent().size());
        broker.available = true;
        assertEquals(2, relay.runOnce());
        assertEquals(0, db.unsent().size());
        assertEquals("o1", broker.messages.get(0).orderId);
        assertEquals("o2", broker.messages.get(1).orderId);
        assertEquals(0, relay.runOnce());
    }

    @Test
    void crashAfterPublishCausesRedeliveryButConsumerDedupes() {
        db.placeOrder("o1", 1, false);
        relay.crashBeforeMark = true;
        assertThrows(OutboxCdc.CrashAfterPublish.class, () -> relay.runOnce());
        assertFalse(relay.crashBeforeMark);
        assertEquals(1, db.unsent().size());
        assertEquals(1, relay.runOnce());
        assertEquals(2, broker.messages.size());
        assertEquals(1, consumer.drain(broker));
        assertEquals(1, consumer.processed.size());
        assertEquals(0, consumer.drain(broker));
    }

    @Test
    void publishToDownBrokerThrowsBrokerDown() {
        broker.available = false;
        assertThrows(OutboxCdc.BrokerDown.class, () -> broker.publish(new OutboxCdc.Message(1, "t", "o")));
        assertTrue(broker.messages.isEmpty());
    }

    @Test
    void mainPrintsOk() {
        java.io.PrintStream old = System.out;
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        System.setOut(new java.io.PrintStream(buf));
        try {
            OutboxCdc.main(new String[0]);
        } finally {
            System.setOut(old);
        }
        assertTrue(buf.toString().contains("OutboxCdc ok"));
    }

    @Test
    void selfCheckHelperThrowsOnlyOnFalse() {
        OutboxCdc.check(true);
        assertThrows(AssertionError.class, () -> OutboxCdc.check(false));
    }

    @Test
    void checkEqComparesByEquality() {
        OutboxCdc.checkEq("a", "a");
        OutboxCdc.checkEq(null, null);
        assertThrows(AssertionError.class, () -> OutboxCdc.checkEq("a", "b"));
        assertThrows(AssertionError.class, () -> OutboxCdc.checkEq(null, "b"));
    }

    @Test
    void overlappingTransactionsBothSurvive() {
        db.placeOrder("o0", 0, false);
        OutboxCdc.Transaction t1 = db.begin();
        OutboxCdc.Transaction t2 = db.begin();
        t1.insertOrder("o1", 1);
        t1.addOutbox("OrderPlaced", "o1");
        t2.insertOrder("o2", 2);
        t2.addOutbox("OrderPlaced", "o2");
        relay.runOnce(); // marks o0 sent while both are open
        t2.commit();
        t1.commit();
        assertEquals(java.util.Set.of("o0", "o1", "o2"), db.orders.keySet());
        assertEquals(java.util.List.of(2L, 3L), db.unsent());
    }

    @Test
    void sameOrderInTwoOpenTransactionsCommitsOnce() {
        OutboxCdc.Transaction t1 = db.begin();
        t1.insertOrder("o1", 1);
        assertThrows(IllegalArgumentException.class, () -> t1.insertOrder("o1", 1));
        db.placeOrder("o1", 2, false);
        assertThrows(IllegalArgumentException.class, t1::commit);
        assertEquals(2, db.orders.get("o1").intValue());
    }
}
