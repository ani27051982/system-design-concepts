import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.LongSupplier;

/**
 * API gateway with auth, routing, and a service registry with heartbeats.
 * 401 for bad token, 404 for no route, 503 when no live instance, otherwise
 * round-robin over live instances. Instances expire without heartbeats.
 *
 * Production note: use a real registry (Consul, etcd, Eureka, Kubernetes),
 * validate signed tokens (JWT), add timeouts, retries, circuit breakers, TLS.
 */
public class ApiGatewayDiscovery {
    public static final class Response {
        public final int status;
        public final String body;

        Response(int status, String body) {
            this.status = status;
            this.body = body;
        }
    }

    public static final class ServiceRegistry {
        private final long ttl;
        private final LongSupplier clock;
        private final Map<String, Map<String, Long>> lastSeen = new HashMap<>();
        private final Map<String, Integer> cursor = new HashMap<>();

        public ServiceRegistry(long ttl, LongSupplier clock) {
            this.ttl = ttl;
            this.clock = clock;
        }

        public void register(String service, String instance) {
            lastSeen.computeIfAbsent(service, k -> new TreeMap<>()).put(instance, clock.getAsLong());
        }

        public void heartbeat(String service, String instance) { register(service, instance); }

        public void deregister(String service, String instance) {
            Map<String, Long> m = lastSeen.get(service);
            if (m != null) m.remove(instance);
        }

        public List<String> liveInstances(String service) {
            Map<String, Long> seen = lastSeen.getOrDefault(service, new TreeMap<>());
            long now = clock.getAsLong();
            seen.values().removeIf(t -> now - t >= ttl);
            return List.copyOf(seen.keySet());
        }

        public String pick(String service) {
            List<String> live = liveInstances(service);
            if (live.isEmpty()) return null;
            int i = cursor.getOrDefault(service, 0);
            cursor.put(service, i + 1);
            return live.get(Math.floorMod(i, live.size())); // i turns negative after 2^31 picks
        }
    }

    public interface Upstream {
        String call(String instance, String path, String body);
    }

    public static final class Gateway {
        private final ServiceRegistry registry;
        private final Set<String> validTokens;
        private final Map<String, String> routes;
        private final Upstream upstream;

        public Gateway(ServiceRegistry registry, Set<String> validTokens, Map<String, String> routes) {
            this(registry, validTokens, routes, (inst, path, body) -> inst + " handled " + path);
        }

        public Gateway(ServiceRegistry registry, Set<String> validTokens, Map<String, String> routes, Upstream upstream) {
            this.registry = registry;
            this.validTokens = new HashSet<>(validTokens);
            this.routes = new LinkedHashMap<>(routes);
            this.upstream = upstream;
        }

        private String match(String path) {
            String bestPrefix = null;
            for (String prefix : routes.keySet()) {
                // whole path segments only: /users must not catch /users-admin
                String base = prefix.endsWith("/") ? prefix.substring(0, prefix.length() - 1) : prefix;
                boolean hit = path.equals(base) || path.startsWith(base + "/");
                if (hit && (bestPrefix == null || prefix.length() > bestPrefix.length())) {
                    bestPrefix = prefix;
                }
            }
            return bestPrefix == null ? null : routes.get(bestPrefix);
        }

        public Response handle(String token, String path, String body) {
            if (token == null || !validTokens.contains(token)) return new Response(401, "unauthorized");
            String service = match(path);
            if (service == null) return new Response(404, "no route");
            String instance = registry.pick(service);
            if (instance == null) return new Response(503, "no healthy instance of " + service);
            return new Response(200, upstream.call(instance, path, body));
        }
    }

    static void check(boolean ok) {
        if (!ok) {
            throw new IllegalStateException("self-check failed");
        }
    }

    static void checkAll(Object... pairs) {
        boolean ok = true;
        for (int i = 0; i < pairs.length; i += 2) {
            ok &= java.util.Objects.equals(pairs[i], pairs[i + 1]);
        }
        check(ok);
    }

    public static void main(String[] a) {
        long[] t = {0};
        ServiceRegistry reg = new ServiceRegistry(10, () -> t[0]);
        reg.register("users", "u1");
        Gateway gw = new Gateway(reg, Set.of("tok"), Map.of("/users", "users"));
        checkAll(200, gw.handle("tok", "/users/1", "").status, 401, gw.handle("bad", "/users/1", "").status);
        System.out.println("ApiGatewayDiscovery ok");
    }
}
