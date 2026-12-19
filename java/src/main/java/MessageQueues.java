import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * SQS-style queue: visibility timeout, ack, redelivery, max receive count, DLQ.
 *
 * Production note: persist messages, shard, long-poll, make consumers idempotent
 * (duplicates are normal), alarm on DLQ depth, support change-visibility.
 * Time is in milliseconds from an injectable clock.
 */
public class MessageQueues {

    public static class Message {
        public final long id;
        public final String body;
        public int receiveCount;
        public String receipt;
        long visibleAt;

        Message(long id, String body) {
            this.id = id;
            this.body = body;
        }
    }

    public static class Queue {
        private final LongSupplier clock;
        private final long visibilityTimeoutMs;
        private final int maxReceiveCount;
        private final Queue deadLetter;
        private final List<Message> messages = new ArrayList<>();
        private final Map<String, Message> byReceipt = new HashMap<>();
        private long nextId = 1;
        private long nextReceipt = 1;

        public Queue(LongSupplier clock, long visibilityTimeoutMs, int maxReceiveCount, Queue deadLetter) {
            if (visibilityTimeoutMs <= 0 || maxReceiveCount < 1) {
                throw new IllegalArgumentException("visibilityTimeout > 0 and maxReceiveCount >= 1 required");
            }
            this.clock = clock;
            this.visibilityTimeoutMs = visibilityTimeoutMs;
            this.maxReceiveCount = maxReceiveCount;
            this.deadLetter = deadLetter;
        }

        public Queue(LongSupplier clock) {
            this(clock, 30_000, 3, null);
        }

        public long send(String body) {
            Message m = new Message(nextId++, body);
            messages.add(m);
            return m.id;
        }

        public List<Message> receive(int max) {
            long now = clock.getAsLong();
            List<Message> out = new ArrayList<>();
            for (Message m : new ArrayList<>(messages)) {
                if (out.size() >= max) {
                    break;
                }
                if (m.visibleAt > now) {
                    continue;
                }
                if (m.receiveCount >= maxReceiveCount) {
                    moveToDeadLetter(m);
                    continue;
                }
                m.receiveCount++;
                m.visibleAt = now + visibilityTimeoutMs;
                if (m.receipt != null) {
                    byReceipt.remove(m.receipt); // invalidate the previous delivery
                }
                m.receipt = "r" + nextReceipt++;
                byReceipt.put(m.receipt, m);
                out.add(m);
            }
            return out;
        }

        private void moveToDeadLetter(Message m) {
            messages.remove(m);
            byReceipt.remove(m.receipt);
            if (deadLetter != null) {
                deadLetter.send(m.body);
            }
        }

        /** Delete the message; false if the receipt is unknown or superseded. */
        public boolean ack(String receipt) {
            Message m = byReceipt.remove(receipt);
            if (m == null) {
                return false;
            }
            messages.remove(m);
            return true;
        }

        public int depth() {
            return messages.size();
        }

        public int visible() {
            long now = clock.getAsLong();
            int n = 0;
            for (Message m : messages) {
                if (m.visibleAt <= now) {
                    n++;
                }
            }
            return n;
        }

        /** Move exhausted, currently visible messages to the DLQ. */
        public int sweep() {
            long now = clock.getAsLong();
            List<Message> dead = new ArrayList<>();
            for (Message m : messages) {
                if (m.visibleAt <= now && m.receiveCount >= maxReceiveCount) {
                    dead.add(m);
                }
            }
            for (Message m : dead) {
                moveToDeadLetter(m);
            }
            return dead.size();
        }
    }

    static void check(boolean ok) {
        if (!ok) {
            throw new AssertionError("self-check failed");
        }
    }

    public static void main(String[] a) {
        long[] t = {0};
        LongSupplier clock = () -> t[0];
        Queue dlq = new Queue(clock);
        Queue q = new Queue(clock, 10_000, 2, dlq);
        q.send("poison");
        for (int i = 0; i < 2; i++) {
            check(Integer.valueOf(q.receive(1).size()).equals(1));
            t[0] += 10_000;
        }
        check(q.receive(1).isEmpty() & Integer.valueOf(q.depth()).equals(0) & Integer.valueOf(dlq.depth()).equals(1));
        System.out.println("MessageQueues ok");
    }
}
