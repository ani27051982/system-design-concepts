import java.util.*;

/**
 * Transactional outbox + relay + deduping consumer.
 * Production note: use a real DB transaction and CDC (e.g. Debezium on the WAL),
 * a durable broker, and a persistent consumer dedupe store.
 */
public class OutboxCdc {
    private OutboxCdc() {}

    public static class BrokerDown extends RuntimeException {
        public BrokerDown(String m) { super(m); }
    }

    public static class CrashAfterPublish extends RuntimeException {
        public CrashAfterPublish(String m) { super(m); }
    }

    public static class Message {
        public final long eventId; public final String type; public final String orderId;
        public Message(long eventId, String type, String orderId) {
            this.eventId = eventId; this.type = type; this.orderId = orderId;
        }
    }

    public static class Broker {
        public boolean available = true;
        public final List<Message> messages = new ArrayList<>();
        public void publish(Message m) {
            if (!available) throw new BrokerDown("broker unavailable");
            messages.add(m);
        }
    }

    public static class OutboxRow {
        public final long id; public final String type; public final String orderId;
        public boolean sent;
        OutboxRow(long id, String type, String orderId) { this.id = id; this.type = type; this.orderId = orderId; }
    }

    public static class Database {
        public final Map<String, Integer> orders = new LinkedHashMap<>();
        public final List<OutboxRow> outbox = new ArrayList<>();
        long nextEventId = 1;

        public Transaction begin() { return new Transaction(this); }

        public List<Long> unsent() {
            List<Long> r = new ArrayList<>();
            for (OutboxRow row : outbox) if (!row.sent) r.add(row.id);
            return r;
        }

        /** One business row + one outbox row, atomically. */
        public void placeOrder(String orderId, int total, boolean failBeforeCommit) {
            Transaction tx = begin();
            tx.insertOrder(orderId, total);
            tx.addOutbox("OrderPlaced", orderId);
            if (failBeforeCommit) {
                tx.rollback();
                throw new IllegalStateException("simulated failure before commit");
            }
            tx.commit();
        }
    }

    /**
     * Stages only its own new rows, so transactions that overlap (or a relay that marks a row
     * sent meanwhile) cannot overwrite each other's work.
     */
    public static class Transaction {
        private final Database db;
        private final Map<String, Integer> orders = new LinkedHashMap<>();
        private final List<String[]> outbox = new ArrayList<>(); // {type, orderId}

        Transaction(Database db) { this.db = db; }

        private void checkNew(String id) {
            if (db.orders.containsKey(id)) throw new IllegalArgumentException("duplicate order " + id);
        }

        public void insertOrder(String id, int total) {
            checkNew(id);
            if (orders.putIfAbsent(id, total) != null) throw new IllegalArgumentException("duplicate order " + id);
        }

        public void addOutbox(String type, String orderId) { outbox.add(new String[] {type, orderId}); }

        /** Checks the unique key again, then adds everything. */
        public void commit() {
            for (String id : orders.keySet()) checkNew(id);
            db.orders.putAll(orders);
            for (String[] r : outbox) db.outbox.add(new OutboxRow(db.nextEventId++, r[0], r[1]));
        }

        public void rollback() { /* the staged rows are simply discarded */ }
    }

    public static class Relay {
        private final Database db; private final Broker broker;
        public boolean crashBeforeMark;
        public Relay(Database db, Broker broker) { this.db = db; this.broker = broker; }

        public int runOnce() {
            int sent = 0;
            for (OutboxRow row : db.outbox) {
                if (row.sent) continue;
                try {
                    broker.publish(new Message(row.id, row.type, row.orderId));
                } catch (BrokerDown e) {
                    break;
                }
                if (crashBeforeMark) {
                    crashBeforeMark = false;
                    throw new CrashAfterPublish("died before marking sent");
                }
                row.sent = true;
                sent++;
            }
            return sent;
        }
    }

    public static class DedupingConsumer {
        private final Set<Long> seen = new HashSet<>();
        public final List<Message> processed = new ArrayList<>();

        public boolean consume(Message m) {
            if (!seen.add(m.eventId)) return false;
            processed.add(m);
            return true;
        }

        public int drain(Broker b) {
            int n = 0;
            for (Message m : new ArrayList<>(b.messages)) if (consume(m)) n++;
            return n;
        }
    }

    static void check(boolean ok) {
        if (!ok) throw new AssertionError("self-check failed");
    }

    static void checkEq(Object expected, Object actual) {
        check(Objects.equals(expected, actual));
    }

    public static void main(String[] a) {
        Database db = new Database(); Broker b = new Broker();
        Relay r = new Relay(db, b); DedupingConsumer c = new DedupingConsumer();
        db.placeOrder("o1", 100, false);
        r.runOnce();
        c.drain(b);
        checkEq(1, c.processed.size());
        System.out.println("OutboxCdc ok");
    }
}
