import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * SQL vs NoSQL: normalized tables with a join versus embedded documents.
 *
 * The same data (users and orders) is modelled two ways with an operation counter where one
 * row/document read or write costs 1 op. NormalizedStore reads an order plus its user in 2 ops
 * (a join), renames a user in 1 op and enforces the foreign key. EmbeddedStore reads in 1 op but
 * a rename rewrites every document embedding the user (1 op per copy), and a missed copy is stale.
 *
 * Production note: real engines add indexes, planners, transactions and schema enforcement;
 * document stores batch or asynchronously fan out updates and tolerate temporarily stale copies.
 */
public class SqlVsNosql {

    public static class Ops {
        public int count = 0;

        public void reset() {
            count = 0;
        }
    }

    public static class OrderView {
        public final int orderId;
        public final String item;
        public final String userName;

        OrderView(int orderId, String item, String userName) {
            this.orderId = orderId;
            this.item = item;
            this.userName = userName;
        }
    }

    public static class NormalizedStore {
        public final Ops ops = new Ops();
        public final Map<Integer, String> users = new HashMap<>();
        private final Map<Integer, int[]> orderUser = new HashMap<>(); // orderId -> {userId}
        private final Map<Integer, String> orderItem = new HashMap<>();

        public void addUser(int userId, String name) {
            users.put(userId, name);
            ops.count++;
        }

        public void addOrder(int orderId, int userId, String item) {
            ops.count++; // foreign-key check reads the users row
            if (!users.containsKey(userId)) {
                throw new IllegalArgumentException("foreign key violation: no user " + userId);
            }
            orderUser.put(orderId, new int[] {userId});
            orderItem.put(orderId, item);
            ops.count++;
        }

        public boolean hasOrder(int orderId) {
            return orderUser.containsKey(orderId);
        }

        public OrderView getOrderWithUser(int orderId) {
            int[] u = orderUser.get(orderId);
            if (u == null) {
                throw new IllegalArgumentException("no order " + orderId);
            }
            ops.count++;
            String name = users.get(u[0]);
            ops.count++; // the join
            return new OrderView(orderId, orderItem.get(orderId), name);
        }

        /** Renames a user; returns number of rows touched. */
        public int renameUser(int userId, String newName) {
            if (!users.containsKey(userId)) {
                throw new IllegalArgumentException("no user " + userId);
            }
            users.put(userId, newName);
            ops.count++;
            return 1;
        }
    }

    public static class EmbeddedStore {
        public final Ops ops = new Ops();
        private final Map<Integer, String[]> docs = new HashMap<>(); // {userId, userName, item}

        public void addOrder(int orderId, int userId, String userName, String item) {
            docs.put(orderId, new String[] {String.valueOf(userId), userName, item});
            ops.count++;
        }

        public OrderView getOrderWithUser(int orderId) {
            String[] d = docs.get(orderId);
            if (d == null) {
                throw new IllegalArgumentException("no order " + orderId);
            }
            ops.count++;
            return new OrderView(orderId, d[2], d[1]);
        }

        /** Renames in every embedded copy; returns number of documents rewritten. */
        public int renameUser(int userId, String newName) {
            int touched = 0;
            for (String[] d : docs.values()) {
                if (d[0].equals(String.valueOf(userId))) {
                    d[1] = newName;
                    ops.count++;
                    touched++;
                }
            }
            return touched;
        }

        public List<String> namesForUser(int userId) {
            List<String> out = new ArrayList<>();
            for (String[] d : docs.values()) {
                if (d[0].equals(String.valueOf(userId))) {
                    out.add(d[1]);
                }
            }
            return out;
        }
    }

    static void check(Object expected, Object actual, String message) {
        if (!java.util.Objects.equals(expected, actual)) {
            throw new AssertionError(message);
        }
    }

    public static void main(String[] a) {
        NormalizedStore n = new NormalizedStore();
        EmbeddedStore e = new EmbeddedStore();
        n.addUser(1, "Ann");
        for (int i = 0; i < 3; i++) {
            n.addOrder(i, 1, "book");
            e.addOrder(i, 1, "Ann", "book");
        }
        n.ops.reset();
        e.ops.reset();
        n.getOrderWithUser(0);
        e.getOrderWithUser(0);
        check(2, n.ops.count, "unexpected op counts");
        check(1, e.ops.count, "unexpected op counts");
        System.out.println("SqlVsNosql ok");
    }
}
