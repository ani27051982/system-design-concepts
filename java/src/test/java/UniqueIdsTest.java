import static org.junit.jupiter.api.Assertions.*;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class UniqueIdsTest {
    static final long START = UniqueIds.DEFAULT_EPOCH_MS + 1000;
    long now;
    int waits;

    @BeforeEach
    void setUp() {
        now = START;
        waits = 0;
    }

    UniqueIds.SnowflakeGenerator make(long machine) {
        return new UniqueIds.SnowflakeGenerator(machine, () -> now, UniqueIds.DEFAULT_EPOCH_MS, () -> { waits++; now++; });
    }

    @Test
    void uniqueAcrossMachinesInSameMillisecond() {
        Set<Long> ids = new HashSet<>();
        for (int m = 0; m < 5; m++) {
            UniqueIds.SnowflakeGenerator g = make(m);
            for (int i = 0; i < 100; i++) ids.add(g.nextId());
        }
        assertEquals(500, ids.size());
    }

    @Test
    void strictlyIncreasingPerMachine() {
        UniqueIds.SnowflakeGenerator g = make(3);
        long prev = -1;
        for (int i = 0; i < 50; i++) {
            long id = g.nextId();
            assertTrue(id > prev);
            prev = id;
            if (i % 7 == 0) now += 2;
        }
    }

    @Test
    void machineIdAndTimestampDecodable() {
        now = START + 123;
        UniqueIds.SnowflakeGenerator g = make(513);
        UniqueIds.Decoded d = UniqueIds.decode(g.nextId());
        assertEquals(513, d.machineId);
        assertEquals(START + 123, d.timestampMs);
        assertEquals(0, d.sequence);
        assertEquals(1, UniqueIds.decode(g.nextId()).sequence);
    }

    @Test
    void bitLayout() {
        now = UniqueIds.DEFAULT_EPOCH_MS + 1;
        assertEquals((1L << 22) | (1L << 12), make(1).nextId());
    }

    @Test
    void sequenceRolloverWaitsOneMillisecond() {
        UniqueIds.SnowflakeGenerator g = make(2);
        long last = 0;
        for (int i = 0; i <= UniqueIds.MAX_SEQUENCE; i++) {
            last = g.nextId();
            assertEquals(START, UniqueIds.decode(last).timestampMs);
        }
        assertEquals(0, waits);
        long next = g.nextId();
        assertTrue(waits > 0);
        UniqueIds.Decoded d = UniqueIds.decode(next);
        assertEquals(START + 1, d.timestampMs);
        assertEquals(0, d.sequence);
        assertTrue(next > last);
    }

    @Test
    void backwardsClockRefused() {
        UniqueIds.SnowflakeGenerator g = make(1);
        g.nextId();
        now -= 5;
        assertThrows(UniqueIds.ClockMovedBackwardsException.class, g::nextId);
    }

    @Test
    void recoversAfterClockCatchesUp() {
        UniqueIds.SnowflakeGenerator g = make(1);
        long first = g.nextId();
        now -= 1;
        assertThrows(UniqueIds.ClockMovedBackwardsException.class, g::nextId);
        now += 1;
        assertTrue(g.nextId() > first);
    }

    @Test
    void machineIdRangeValidated() {
        assertThrows(IllegalArgumentException.class, () -> make(-1));
        assertThrows(IllegalArgumentException.class, () -> make(1024));
    }

    @Test
    void timeBeforeEpochRejected() {
        now = UniqueIds.DEFAULT_EPOCH_MS - 10;
        assertThrows(IllegalArgumentException.class, () -> make(1).nextId());
    }

    @Test
    void timestampBeyond41BitsRejected() {
        now = 1L << 41;
        UniqueIds.SnowflakeGenerator g = new UniqueIds.SnowflakeGenerator(1, () -> now, 0L, () -> { now++; });
        assertThrows(IllegalArgumentException.class, g::nextId);
        now = (1L << 41) - 1;
        UniqueIds.SnowflakeGenerator g2 = new UniqueIds.SnowflakeGenerator(1, () -> now, 0L, () -> { now++; });
        assertEquals(((1L << 41) - 1) << 22 | (1L << 12), g2.nextId());
    }

    @Test
    void defaultSleeperWaitsForNextMillisecond() {
        long[] calls = {0};
        UniqueIds.SnowflakeGenerator g = new UniqueIds.SnowflakeGenerator(4, () -> ++calls[0] <= 4097 ? START : START + 1);
        long last = 0;
        for (int i = 0; i <= UniqueIds.MAX_SEQUENCE; i++) last = g.nextId();
        assertEquals(START, UniqueIds.decode(last).timestampMs);
        long next = g.nextId();
        UniqueIds.Decoded d = UniqueIds.decode(next);
        assertEquals(START + 1, d.timestampMs);
        assertEquals(0, d.sequence);
        assertEquals(4, d.machineId);
        assertTrue(next > last);
    }

    @Test
    void defaultSleeperPreservesInterruptFlag() {
        long[] calls = {0};
        UniqueIds.SnowflakeGenerator g = new UniqueIds.SnowflakeGenerator(4, () -> ++calls[0] <= 4097 ? START : START + 1);
        for (int i = 0; i <= UniqueIds.MAX_SEQUENCE; i++) g.nextId();
        Thread.currentThread().interrupt();
        try {
            long id = g.nextId();
            assertEquals(START + 1, UniqueIds.decode(id).timestampMs);
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void decodeWithCustomEpoch() {
        UniqueIds.Decoded d = UniqueIds.decode((5L << 22) | (9L << 12) | 3L, 1000L);
        assertEquals(1005L, d.timestampMs);
        assertEquals(9L, d.machineId);
        assertEquals(3L, d.sequence);
    }

    @Test
    void constantsAreConsistent() {
        assertNotNull(new UniqueIds());
        assertEquals(1023L, UniqueIds.MAX_MACHINE);
        assertEquals(4095L, UniqueIds.MAX_SEQUENCE);
    }

    @Test
    void expectEqualsThrowsOnMismatchOnly() {
        UniqueIds.expectEquals(3L, 3L);
        AssertionError e = assertThrows(AssertionError.class, () -> UniqueIds.expectEquals(3L, 4L));
        assertTrue(e.getMessage().contains("expected 3 but was 4"));
    }

    @Test
    void mainPrintsOk() {
        java.io.PrintStream old = System.out;
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        System.setOut(new java.io.PrintStream(bos));
        try {
            UniqueIds.main(new String[0]);
        } finally {
            System.setOut(old);
        }
        assertTrue(bos.toString().contains("UniqueIds ok"));
    }

    @Test
    void interruptedWaitDoesNotLeadToAnIdTwice() {
        long[] t = {UniqueIds.DEFAULT_EPOCH_MS + 1};
        UniqueIds.SnowflakeGenerator g = new UniqueIds.SnowflakeGenerator(1, () -> t[0], UniqueIds.DEFAULT_EPOCH_MS,
            () -> { throw new IllegalStateException("shutting down"); });
        java.util.Set<Long> ids = new java.util.HashSet<>();
        for (int i = 0; i < 4096; i++) ids.add(g.nextId());
        for (int i = 0; i < 2; i++) assertThrows(IllegalStateException.class, g::nextId);
        t[0]++;
        assertTrue(ids.add(g.nextId()));
    }
}
