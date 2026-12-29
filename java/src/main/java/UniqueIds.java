import java.util.function.LongSupplier;

/**
 * Snowflake-style unique ids: 41-bit timestamp, 10-bit machine id, 12-bit sequence.
 *
 * Production note: assign machine ids centrally, guard the last timestamp across
 * restarts, and alert on clock skew. The default sleeper here is a short real sleep.
 */
public class UniqueIds {
    public static final int MACHINE_BITS = 10;
    public static final int SEQUENCE_BITS = 12;
    public static final long MAX_MACHINE = (1L << MACHINE_BITS) - 1;
    public static final long MAX_SEQUENCE = (1L << SEQUENCE_BITS) - 1;
    public static final long MAX_TIMESTAMP = (1L << 41) - 1;
    /** 2020-01-01T00:00:00Z */
    public static final long DEFAULT_EPOCH_MS = 1577836800000L;

    public static class ClockMovedBackwardsException extends RuntimeException {
        public ClockMovedBackwardsException(String m) { super(m); }
    }

    public static final class Decoded {
        public final long timestampMs;
        public final long machineId;
        public final long sequence;
        Decoded(long t, long m, long s) { timestampMs = t; machineId = m; sequence = s; }
    }

    public static class SnowflakeGenerator {
        private final long machineId;
        private final LongSupplier clockMs;
        private final long epochMs;
        private final Runnable sleeper;
        private long lastMs = -1;
        private long sequence = 0;

        public SnowflakeGenerator(long machineId, LongSupplier clockMs, long epochMs, Runnable sleeper) {
            if (machineId < 0 || machineId > MAX_MACHINE) {
                throw new IllegalArgumentException("machineId must be in 0.." + MAX_MACHINE);
            }
            this.machineId = machineId;
            this.clockMs = clockMs;
            this.epochMs = epochMs;
            this.sleeper = sleeper;
        }

        public SnowflakeGenerator(long machineId, LongSupplier clockMs) {
            this(machineId, clockMs, DEFAULT_EPOCH_MS, () -> {
                try { Thread.sleep(1); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            });
        }

        public synchronized long nextId() {
            long now = clockMs.getAsLong();
            if (now < lastMs) {
                throw new ClockMovedBackwardsException("clock moved back by " + (lastMs - now) + " ms");
            }
            long next = 0;
            if (now == lastMs) {
                next = (sequence + 1) & MAX_SEQUENCE;
                if (next == 0) {
                    while (now <= lastMs) {
                        sleeper.run();
                        now = clockMs.getAsLong();
                    }
                }
            }
            // only now: if the wait is interrupted, the old state still blocks reused ids
            sequence = next;
            lastMs = now;
            long offset = now - epochMs;
            if (offset < 0 || offset > MAX_TIMESTAMP) {
                throw new IllegalArgumentException("timestamp outside the 41-bit range for this epoch");
            }
            return (offset << (MACHINE_BITS + SEQUENCE_BITS)) | (machineId << SEQUENCE_BITS) | sequence;
        }
    }

    public static Decoded decode(long id, long epochMs) {
        long seq = id & MAX_SEQUENCE;
        long machine = (id >> SEQUENCE_BITS) & MAX_MACHINE;
        long offset = id >> (SEQUENCE_BITS + MACHINE_BITS);
        return new Decoded(offset + epochMs, machine, seq);
    }

    public static Decoded decode(long id) {
        return decode(id, DEFAULT_EPOCH_MS);
    }

    static void expectEquals(long expected, long actual) {
        if (expected != actual) throw new AssertionError("expected " + expected + " but was " + actual);
    }

    public static void main(String[] a) {
        long[] t = {DEFAULT_EPOCH_MS + 5};
        SnowflakeGenerator g = new SnowflakeGenerator(7, () -> t[0]);
        long x = g.nextId(), y = g.nextId();
        expectEquals(1L, y - x);
        expectEquals(7L, decode(x).machineId);
        System.out.println("UniqueIds ok");
    }
}
