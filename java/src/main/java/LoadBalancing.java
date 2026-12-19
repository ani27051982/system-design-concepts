import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Load balancing: round robin, least connections and health checks.
 *
 * Round robin cycles through nodes in order; least connections picks the node
 * with the fewest in-flight requests. Unhealthy nodes are skipped and rejoin on
 * recovery. If every node is down the balancer throws.
 *
 * Production note: run health checks on a timer with failure/success thresholds,
 * add weights and connection draining, and make the balancer itself redundant.
 */
public class LoadBalancing {

    public static class NoHealthyNodesException extends RuntimeException {
        public NoHealthyNodesException(String m) { super(m); }
    }

    public enum Strategy { ROUND_ROBIN, LEAST_CONNECTIONS }

    public static class LoadBalancer {
        private final Strategy strategy;
        private final List<String> nodes;
        private final Map<String, Boolean> healthy = new HashMap<>();
        private final Map<String, Integer> active = new HashMap<>();
        private int next = 0;

        public LoadBalancer(List<String> nodes, Strategy strategy) {
            this.strategy = strategy;
            this.nodes = new ArrayList<>(nodes);
            for (String n : nodes) {
                healthy.put(n, true);
                active.put(n, 0);
            }
        }

        public void markDown(String node) { healthy.put(node, false); }

        public void markUp(String node) { healthy.put(node, true); }

        public void healthCheck(Predicate<String> probe) {
            for (String n : nodes) {
                healthy.put(n, probe.test(n));
            }
        }

        public List<String> healthyNodes() {
            List<String> out = new ArrayList<>();
            for (String n : nodes) {
                if (healthy.get(n)) {
                    out.add(n);
                }
            }
            return out;
        }

        public int active(String node) { return active.get(node); }

        public void setActive(String node, int count) { active.put(node, count); }

        public String acquire() {
            List<String> up = healthyNodes();
            if (up.isEmpty()) {
                throw new NoHealthyNodesException("all backends are down");
            }
            String node;
            if (strategy == Strategy.ROUND_ROBIN) {
                node = pickRoundRobin();
            } else {
                node = up.get(0);
                for (String n : up) {
                    if (active.get(n) < active.get(node)) {
                        node = n;
                    }
                }
            }
            active.put(node, active.get(node) + 1);
            return node;
        }

        public void release(String node) {
            if (active.get(node) <= 0) {
                throw new IllegalStateException("no in-flight request on " + node);
            }
            active.put(node, active.get(node) - 1);
        }

        private String pickRoundRobin() {
            // acquire() guarantees at least one healthy node, so this terminates.
            while (true) {
                String node = nodes.get(next % nodes.size());
                next = (next + 1) % nodes.size();
                if (healthy.get(node)) {
                    return node;
                }
            }
        }
    }

    public static void main(String[] a) {
        LoadBalancer lb = new LoadBalancer(List.of("a", "b", "c"), Strategy.ROUND_ROBIN);
        lb.markDown("b");
        String one = lb.acquire();
        String two = lb.acquire();
        System.out.println("LoadBalancing ok: " + one + ", " + two);
    }
}
