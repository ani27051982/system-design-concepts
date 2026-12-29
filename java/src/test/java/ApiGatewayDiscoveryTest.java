import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ApiGatewayDiscoveryTest {
    long now;
    ApiGatewayDiscovery.ServiceRegistry reg;
    ApiGatewayDiscovery.Gateway gw;

    @BeforeEach
    void setUp() {
        now = 0;
        reg = new ApiGatewayDiscovery.ServiceRegistry(10, () -> now);
        gw = new ApiGatewayDiscovery.Gateway(reg, Set.of("good"),
            Map.of("/users", "users", "/orders", "orders", "/users/admin", "admin"));
    }

    @Test
    void missingOrBadTokenIs401() {
        reg.register("users", "u1");
        assertEquals(401, gw.handle(null, "/users/1", "").status);
        assertEquals(401, gw.handle("nope", "/users/1", "").status);
    }

    @Test
    void authCheckedBeforeRouting() {
        assertEquals(401, gw.handle("nope", "/unknown", "").status);
    }

    @Test
    void unknownRouteIs404() {
        reg.register("users", "u1");
        assertEquals(404, gw.handle("good", "/payments/1", "").status);
    }

    @Test
    void noInstancesIs503() {
        ApiGatewayDiscovery.Response r = gw.handle("good", "/users/1", "");
        assertEquals(503, r.status);
        assertTrue(r.body.contains("users"));
    }

    @Test
    void successHitsInstance() {
        reg.register("users", "u1");
        ApiGatewayDiscovery.Response r = gw.handle("good", "/users/7", "");
        assertEquals(200, r.status);
        assertEquals("u1 handled /users/7", r.body);
    }

    @Test
    void roundRobinAcrossInstances() {
        reg.register("users", "u1");
        reg.register("users", "u2");
        reg.register("users", "u3");
        String[] expected = {"u1", "u2", "u3", "u1", "u2", "u3"};
        for (String e : expected) {
            assertTrue(gw.handle("good", "/users/1", "").body.startsWith(e));
        }
    }

    @Test
    void instancesExpireWithoutHeartbeat() {
        reg.register("users", "u1");
        now = 9;
        assertEquals(List.of("u1"), reg.liveInstances("users"));
        now = 10;
        assertTrue(reg.liveInstances("users").isEmpty());
        assertEquals(503, gw.handle("good", "/users/1", "").status);
    }

    @Test
    void heartbeatKeepsInstanceAliveWhileSilentOneExpires() {
        reg.register("users", "u1");
        reg.register("users", "u2");
        now = 8;
        reg.heartbeat("users", "u1");
        now = 15;
        assertEquals(List.of("u1"), reg.liveInstances("users"));
    }

    @Test
    void longestPrefixWins() {
        reg.register("admin", "a1");
        reg.register("users", "u1");
        assertTrue(gw.handle("good", "/users/admin/x", "").body.startsWith("a1"));
        assertTrue(gw.handle("good", "/users/5", "").body.startsWith("u1"));
    }

    @Test
    void deregisterRemovesInstance() {
        reg.register("users", "u1");
        reg.deregister("users", "u1");
        assertEquals(503, gw.handle("good", "/users/1", "").status);
    }

    @Test
    void shorterPrefixDoesNotReplaceLongerOneRegardlessOfOrder() {
        java.util.Map<String, String> routes = new java.util.LinkedHashMap<>();
        routes.put("/users/admin", "admin");
        routes.put("/users", "users");
        ApiGatewayDiscovery.Gateway g = new ApiGatewayDiscovery.Gateway(reg, Set.of("good"), routes);
        reg.register("admin", "a1");
        reg.register("users", "u1");
        assertTrue(g.handle("good", "/users/admin/x", "").body.startsWith("a1"));
        assertTrue(g.handle("good", "/users/x", "").body.startsWith("u1"));
    }

    @Test
    void deregisterUnknownServiceOrInstanceIsNoop() {
        reg.deregister("ghost", "g1");
        reg.register("users", "u1");
        reg.deregister("users", "other");
        assertEquals(List.of("u1"), reg.liveInstances("users"));
        assertTrue(reg.liveInstances("ghost").isEmpty());
        assertNull(reg.pick("ghost"));
    }

    @Test
    void customUpstreamReceivesInstancePathAndBody() {
        ApiGatewayDiscovery.Gateway g = new ApiGatewayDiscovery.Gateway(reg, Set.of("good"),
            Map.of("/users", "users"), (inst, path, body) -> inst + "|" + path + "|" + body);
        reg.register("users", "u1");
        ApiGatewayDiscovery.Response r = g.handle("good", "/users/1", "payload");
        assertEquals(200, r.status);
        assertEquals("u1|/users/1|payload", r.body);
    }

    @Test
    void classIsInstantiable() {
        assertNotNull(new ApiGatewayDiscovery());
    }

    @Test
    void mainPrintsOk() {
        java.io.PrintStream old = System.out;
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        try {
            System.setOut(new java.io.PrintStream(buf));
            ApiGatewayDiscovery.main(new String[0]);
        } finally {
            System.setOut(old);
        }
        assertTrue(buf.toString().contains("ApiGatewayDiscovery ok"));
    }

    @Test
    void selfCheckPassesOnTrueAndThrowsOnFalse() {
        ApiGatewayDiscovery.check(true);
        assertThrows(IllegalStateException.class, () -> ApiGatewayDiscovery.check(false));
    }

    @Test
    void checkAllComparesPairs() {
        ApiGatewayDiscovery.checkAll(1, 1, "a", "a");
        assertThrows(IllegalStateException.class, () -> ApiGatewayDiscovery.checkAll(1, 1, "a", "b"));
    }

    @Test
    void longerPrefixWinsWhenRegisteredAfterShorterOne() {
        long[] t = {0};
        ApiGatewayDiscovery.ServiceRegistry reg = new ApiGatewayDiscovery.ServiceRegistry(10, () -> t[0]);
        reg.register("users", "u1");
        reg.register("admin", "a1");
        java.util.Map<String, String> routes = new java.util.LinkedHashMap<>();
        routes.put("/users", "users");
        routes.put("/users/admin", "admin");
        ApiGatewayDiscovery.Gateway g = new ApiGatewayDiscovery.Gateway(reg, Set.of("good"), routes);
        assertTrue(g.handle("good", "/users/admin/x", "").body.contains("a1"));
        assertTrue(g.handle("good", "/users/7", "").body.contains("u1"));
    }

    @Test
    void prefixMatchesWholePathSegmentsOnly() {
        ApiGatewayDiscovery.ServiceRegistry reg = new ApiGatewayDiscovery.ServiceRegistry(10, () -> 0L);
        reg.register("users", "u1");
        ApiGatewayDiscovery.Gateway gw = new ApiGatewayDiscovery.Gateway(
            reg, java.util.Set.of("tok"), java.util.Map.of("/users", "users"));
        assertEquals(200, gw.handle("tok", "/users", "").status);
        assertEquals(200, gw.handle("tok", "/users/1", "").status);
        assertEquals(404, gw.handle("tok", "/users-admin/1", "").status);
        ApiGatewayDiscovery.Gateway everything = new ApiGatewayDiscovery.Gateway(
            reg, java.util.Set.of("tok"), java.util.Map.of("/", "users"));
        assertEquals(200, everything.handle("tok", "/anything", "").status);
    }
}
