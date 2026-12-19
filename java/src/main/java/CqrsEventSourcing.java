import java.util.*;

/**
 * CQRS + event sourcing: append-only store with optimistic concurrency,
 * account aggregate, snapshots and a read-model projection.
 * Production note: durable store with unique (stream, version), persisted
 * snapshots/checkpoints, idempotent rebuildable projections, event upcasting.
 */
public class CqrsEventSourcing {
    private CqrsEventSourcing() {}

    public static class ConcurrencyException extends RuntimeException {
        public ConcurrencyException(String m) { super(m); }
    }

    public static class InsufficientFunds extends RuntimeException {
        public InsufficientFunds(String m) { super(m); }
    }

    public static class Event {
        public final String type; public final long amount;
        public Event(String type, long amount) { this.type = type; this.amount = amount; }
        @Override public boolean equals(Object o) {
            return o instanceof Event && ((Event) o).type.equals(type) && ((Event) o).amount == amount;
        }
        @Override public int hashCode() { return Objects.hash(type, amount); }
    }

    public static class LogEntry {
        public final String stream; public final Event event;
        LogEntry(String s, Event e) { stream = s; event = e; }
    }

    public static class EventStore {
        private final Map<String, List<Event>> streams = new HashMap<>();
        public final List<LogEntry> log = new ArrayList<>();

        public int version(String stream) {
            List<Event> l = streams.get(stream);
            return l == null ? 0 : l.size();
        }

        public int append(String stream, List<Event> events, int expectedVersion) {
            if (version(stream) != expectedVersion)
                throw new ConcurrencyException("expected v" + expectedVersion + " but at v" + version(stream));
            streams.computeIfAbsent(stream, k -> new ArrayList<>()).addAll(events);
            for (Event e : events) log.add(new LogEntry(stream, e));
            return version(stream);
        }

        /** Events in [from, to); to < 0 means "to the end". */
        public List<Event> read(String stream, int from, int to) {
            List<Event> l = streams.getOrDefault(stream, new ArrayList<>());
            int end = to < 0 ? l.size() : Math.min(to, l.size());
            return new ArrayList<>(l.subList(Math.min(from, end), end));
        }
    }

    public static class Account {
        public long balance; public int version;
        public Account() {}
        public Account(long balance, int version) { this.balance = balance; this.version = version; }

        public void apply(Event e) {
            if (e.type.equals("Deposited")) balance += e.amount;
            else if (e.type.equals("Withdrawn")) balance -= e.amount;
            else throw new IllegalArgumentException("unknown event " + e.type);
            version++;
        }

        public List<Event> deposit(long amount) {
            if (amount <= 0) throw new IllegalArgumentException("amount must be positive");
            return List.of(new Event("Deposited", amount));
        }

        public List<Event> withdraw(long amount) {
            if (amount <= 0) throw new IllegalArgumentException("amount must be positive");
            if (amount > balance) throw new InsufficientFunds("balance " + balance + " < " + amount);
            return List.of(new Event("Withdrawn", amount));
        }
    }

    public static class AccountService {
        private final EventStore store; private final int snapshotEvery;
        public final Map<String, long[]> snapshots = new HashMap<>(); // stream -> {version, balance}
        public int eventsReplayed;

        public AccountService(EventStore store, int snapshotEvery) {
            this.store = store; this.snapshotEvery = snapshotEvery;
        }

        /** atVersion < 0 means latest. */
        public Account load(String stream, int atVersion, boolean useSnapshot) {
            Account acct = new Account();
            long[] snap = snapshots.get(stream);
            if (useSnapshot && snap != null && (atVersion < 0 || snap[0] <= atVersion))
                acct = new Account(snap[1], (int) snap[0]);
            for (Event e : store.read(stream, acct.version, atVersion)) {
                acct.apply(e);
                eventsReplayed++;
            }
            return acct;
        }

        public Account load(String stream) { return load(stream, -1, true); }

        private int save(String stream, Account acct, List<Event> events, int expectedVersion) {
            int expected = expectedVersion < 0 ? acct.version : expectedVersion;
            int nv = store.append(stream, events, expected);
            if (snapshotEvery > 0 && nv / snapshotEvery > acct.version / snapshotEvery) {
                Account full = load(stream, -1, false);
                snapshots.put(stream, new long[] {full.version, full.balance});
            }
            return nv;
        }

        /** expectedVersion < 0 means "use the version just loaded". */
        public int deposit(String stream, long amount, int expectedVersion) {
            Account a = load(stream);
            return save(stream, a, a.deposit(amount), expectedVersion);
        }

        public int withdraw(String stream, long amount, int expectedVersion) {
            Account a = load(stream);
            return save(stream, a, a.withdraw(amount), expectedVersion);
        }
    }

    public static class BalanceReadModel {
        public int position;
        public final Map<String, Long> balances = new HashMap<>();
        public final Map<String, Integer> txCount = new HashMap<>();

        public int catchUp(EventStore store) {
            int n = 0;
            while (position < store.log.size()) {
                LogEntry le = store.log.get(position);
                long sign = le.event.type.equals("Deposited") ? 1 : -1;
                balances.merge(le.stream, sign * le.event.amount, Long::sum);
                txCount.merge(le.stream, 1, Integer::sum);
                position++; n++;
            }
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
        EventStore store = new EventStore();
        AccountService svc = new AccountService(store, 2);
        svc.deposit("a", 100, -1);
        svc.withdraw("a", 30, -1);
        svc.deposit("a", 5, -1);
        checkEq(75L, svc.load("a").balance);
        checkEq(100L, svc.load("a", 1, true).balance);
        BalanceReadModel rm = new BalanceReadModel();
        rm.catchUp(store);
        checkEq(75L, rm.balances.get("a"));
        System.out.println("CqrsEventSourcing ok");
    }
}
