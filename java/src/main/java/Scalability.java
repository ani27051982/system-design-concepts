import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Scalability: stateless app servers vs sticky sessions with local state.
 *
 * In shared mode servers are stateless and the cart lives in a shared store, so
 * instances can be added or killed freely. In sticky mode each session is pinned
 * to one instance holding the cart in local memory, which is lost if it dies.
 *
 * Production note: use an external store (Redis, DynamoDB) with TTLs and
 * replication, a real load balancer with health checks, and graceful draining.
 */
public class Scalability {

    public static class NoInstancesException extends RuntimeException {
        public NoInstancesException(String m) { super(m); }
    }

    public static class SharedStore {
        private final Map<String, List<String>> carts = new HashMap<>();

        public List<String> get(String session) {
            return new ArrayList<>(carts.getOrDefault(session, new ArrayList<>()));
        }

        public void append(String session, String item) {
            carts.computeIfAbsent(session, k -> new ArrayList<>()).add(item);
        }
    }

    public static class AppServer {
        public final String name;
        private final SharedStore store;
        private final Map<String, List<String>> local = new HashMap<>();

        AppServer(String name, SharedStore store) {
            this.name = name;
            this.store = store;
        }

        void addToCart(String session, String item) {
            if (store != null) {
                store.append(session, item);
            } else {
                local.computeIfAbsent(session, k -> new ArrayList<>()).add(item);
            }
        }

        List<String> getCart(String session) {
            if (store != null) {
                return store.get(session);
            }
            return new ArrayList<>(local.getOrDefault(session, new ArrayList<>()));
        }
    }

    public static class Cluster {
        private final boolean shared;
        private final SharedStore store;
        private final Map<String, AppServer> servers = new LinkedHashMap<>();
        private final Map<String, String> pins = new HashMap<>();
        private int rr = 0;
        private int counter = 0;

        public Cluster(boolean shared) {
            this.shared = shared;
            this.store = shared ? new SharedStore() : null;
        }

        public String addInstance() {
            counter++;
            String name = "app-" + counter;
            servers.put(name, new AppServer(name, store));
            return name;
        }

        public void killInstance(String name) {
            if (servers.remove(name) == null) {
                throw new IllegalArgumentException("unknown instance " + name);
            }
            pins.values().removeIf(n -> n.equals(name));
        }

        public List<String> instances() {
            return new ArrayList<>(servers.keySet());
        }

        private AppServer route(String session) {
            if (servers.isEmpty()) {
                throw new NoInstancesException("no app servers alive");
            }
            if (!shared) {
                String pinned = pins.get(session);
                if (pinned != null) {
                    return servers.get(pinned);
                }
            }
            List<String> names = new ArrayList<>(servers.keySet());
            // floorMod: rr turns negative after 2^31 requests, and % would then give a negative index
            String name = names.get(Math.floorMod(rr, names.size()));
            rr++;
            if (!shared) {
                pins.put(session, name);
            }
            return servers.get(name);
        }

        public String addToCart(String session, String item) {
            AppServer s = route(session);
            s.addToCart(session, item);
            return s.name;
        }

        public List<String> getCart(String session) {
            return route(session).getCart(session);
        }
    }

    public static void main(String[] a) {
        Cluster c = new Cluster(true);
        String first = c.addInstance();
        c.addToCart("s1", "book");
        c.addInstance();
        c.killInstance(first);
        System.out.println("Scalability ok: cart after killing " + first + " = " + c.getCart("s1"));
    }
}
