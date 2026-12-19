import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CqrsEventSourcingTest {
    CqrsEventSourcing.EventStore store;
    CqrsEventSourcing.AccountService svc;

    @BeforeEach
    void setUp() { build(0); }

    void build(int snapEvery) {
        store = new CqrsEventSourcing.EventStore();
        svc = new CqrsEventSourcing.AccountService(store, snapEvery);
    }

    @Test
    void balanceIsFoldOverEvents() {
        svc.deposit("a", 100, -1);
        svc.withdraw("a", 30, -1);
        svc.deposit("a", 5, -1);
        assertEquals(75, svc.load("a").balance);
        assertEquals(3, svc.load("a").version);
        List<CqrsEventSourcing.Event> evs = store.read("a", 0, -1);
        assertEquals(new CqrsEventSourcing.Event("Withdrawn", 30), evs.get(1));
    }

    @Test
    void timeTravelToAnyVersion() {
        svc.deposit("a", 100, -1);
        svc.withdraw("a", 30, -1);
        svc.deposit("a", 5, -1);
        long[] expected = {0, 100, 70, 75};
        for (int v = 0; v < 4; v++) assertEquals(expected[v], svc.load("a", v, true).balance);
    }

    @Test
    void staleWriterRejectedAndNothingAppended() {
        svc.deposit("a", 100, -1);
        assertThrows(CqrsEventSourcing.ConcurrencyException.class, () -> svc.deposit("a", 50, 0));
        assertEquals(1, store.version("a"));
        assertEquals(100, svc.load("a").balance);
    }

    @Test
    void matchingExpectedVersionSucceeds() {
        svc.deposit("a", 10, -1);
        assertEquals(2, svc.deposit("a", 5, 1));
    }

    @Test
    void snapshotReplayEqualsFullReplayAndReplaysLess() {
        build(3);
        for (int i = 1; i <= 7; i++) svc.deposit("a", i, -1);
        assertEquals(6, svc.snapshots.get("a")[0]);
        svc.eventsReplayed = 0;
        CqrsEventSourcing.Account fast = svc.load("a");
        int fastCost = svc.eventsReplayed;
        svc.eventsReplayed = 0;
        CqrsEventSourcing.Account full = svc.load("a", -1, false);
        assertEquals(full.balance, fast.balance);
        assertEquals(28, fast.balance);
        assertEquals(7, fast.version);
        assertEquals(1, fastCost);
        assertEquals(7, svc.eventsReplayed);
    }

    @Test
    void timeTravelBeforeSnapshotIgnoresSnapshot() {
        build(3);
        for (int i = 1; i <= 7; i++) svc.deposit("a", i, -1);
        assertEquals(3, svc.load("a", 2, true).balance);
        assertEquals(21, svc.load("a", 6, true).balance);
    }

    @Test
    void overdraftRejectedWithoutEvents() {
        svc.deposit("a", 10, -1);
        assertThrows(CqrsEventSourcing.InsufficientFunds.class, () -> svc.withdraw("a", 11, -1));
        assertEquals(1, store.version("a"));
    }

    @Test
    void invalidAmountRejected() {
        assertThrows(IllegalArgumentException.class, () -> svc.deposit("a", 0, -1));
        assertThrows(IllegalArgumentException.class, () -> svc.withdraw("a", -5, -1));
    }

    @Test
    void readModelIsEventuallyConsistentAndIncremental() {
        CqrsEventSourcing.BalanceReadModel rm = new CqrsEventSourcing.BalanceReadModel();
        svc.deposit("a", 100, -1);
        assertNull(rm.balances.get("a"));
        assertEquals(1, rm.catchUp(store));
        svc.withdraw("a", 40, -1);
        svc.deposit("b", 7, -1);
        assertEquals(2, rm.catchUp(store));
        assertEquals(60L, rm.balances.get("a").longValue());
        assertEquals(7L, rm.balances.get("b").longValue());
        assertEquals(2, rm.txCount.get("a").intValue());
        assertEquals(0, rm.catchUp(store));
    }

    @Test
    void streamsAreIndependent() {
        svc.deposit("a", 1, -1);
        svc.deposit("b", 2, -1);
        assertEquals(1, svc.load("a").balance);
        assertEquals(2, svc.load("b").balance);
    }

    @Test
    void eventEqualsAndHashCode() {
        CqrsEventSourcing.Event e = new CqrsEventSourcing.Event("Deposited", 5);
        assertEquals(e, new CqrsEventSourcing.Event("Deposited", 5));
        assertEquals(e.hashCode(), new CqrsEventSourcing.Event("Deposited", 5).hashCode());
        assertNotEquals(e, new CqrsEventSourcing.Event("Withdrawn", 5));
        assertNotEquals(e, new CqrsEventSourcing.Event("Deposited", 6));
        assertNotEquals(e, "Deposited");
        assertNotEquals(e, null);
    }

    @Test
    void unknownEventTypeRejectedByAggregate() {
        CqrsEventSourcing.Account acct = new CqrsEventSourcing.Account(10, 2);
        assertThrows(IllegalArgumentException.class, () -> acct.apply(new CqrsEventSourcing.Event("Bogus", 1)));
        assertEquals(10L, acct.balance);
        assertEquals(2, acct.version);
    }

    @Test
    void readModelSubtractsWithdrawals() {
        svc.deposit("a", 100, -1);
        svc.withdraw("a", 30, -1);
        CqrsEventSourcing.BalanceReadModel rm = new CqrsEventSourcing.BalanceReadModel();
        assertEquals(2, rm.catchUp(store));
        assertEquals(70L, rm.balances.get("a").longValue());
        assertEquals(2, rm.position);
    }

    @Test
    void readOnMissingStreamAndRangeClamping() {
        assertTrue(store.read("none", 0, -1).isEmpty());
        assertEquals(0, store.version("none"));
        svc.deposit("a", 1, -1);
        svc.deposit("a", 2, -1);
        assertEquals(1, store.read("a", 0, 1).size());
        assertEquals(2, store.read("a", 0, 99).size());
        assertTrue(store.read("a", 5, -1).isEmpty());
    }

    @Test
    void mainPrintsOk() {
        java.io.PrintStream old = System.out;
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        System.setOut(new java.io.PrintStream(buf));
        try {
            CqrsEventSourcing.main(new String[0]);
        } finally {
            System.setOut(old);
        }
        assertTrue(buf.toString().contains("CqrsEventSourcing ok"));
    }

    @Test
    void selfCheckHelperThrowsOnlyOnFalse() {
        CqrsEventSourcing.check(true);
        assertThrows(AssertionError.class, () -> CqrsEventSourcing.check(false));
    }

    @Test
    void checkEqComparesByEquality() {
        CqrsEventSourcing.checkEq("a", "a");
        CqrsEventSourcing.checkEq(null, null);
        assertThrows(AssertionError.class, () -> CqrsEventSourcing.checkEq("a", "b"));
        assertThrows(AssertionError.class, () -> CqrsEventSourcing.checkEq(null, "b"));
    }
}
