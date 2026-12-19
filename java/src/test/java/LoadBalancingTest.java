import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class LoadBalancingTest {

    private static LoadBalancing.LoadBalancer rr(String... n) {
        return new LoadBalancing.LoadBalancer(List.of(n), LoadBalancing.Strategy.ROUND_ROBIN);
    }

    private static LoadBalancing.LoadBalancer lc(String... n) {
        return new LoadBalancing.LoadBalancer(List.of(n), LoadBalancing.Strategy.LEAST_CONNECTIONS);
    }

    @Test
    void roundRobinOrder() {
        LoadBalancing.LoadBalancer lb = rr("a", "b", "c");
        String[] expected = {"a", "b", "c", "a", "b", "c", "a"};
        for (String e : expected) {
            assertEquals(e, lb.acquire());
        }
    }

    @Test
    void unhealthyNodeSkipped() {
        LoadBalancing.LoadBalancer lb = rr("a", "b", "c");
        lb.markDown("b");
        assertEquals("a", lb.acquire());
        assertEquals("c", lb.acquire());
        assertEquals("a", lb.acquire());
        assertEquals("c", lb.acquire());
    }

    @Test
    void restoredNodeRejoins() {
        LoadBalancing.LoadBalancer lb = rr("a", "b", "c");
        lb.markDown("b");
        assertEquals("a", lb.acquire());
        assertEquals("c", lb.acquire());
        lb.markUp("b");
        assertEquals("a", lb.acquire());
        assertEquals("b", lb.acquire());
        assertEquals("c", lb.acquire());
    }

    @Test
    void allDownThrows() {
        LoadBalancing.LoadBalancer lb = rr("a", "b");
        lb.markDown("a");
        lb.markDown("b");
        assertThrows(LoadBalancing.NoHealthyNodesException.class, () -> lb.acquire());
    }

    @Test
    void emptyPoolThrows() {
        LoadBalancing.LoadBalancer lb = rr();
        assertThrows(LoadBalancing.NoHealthyNodesException.class, () -> lb.acquire());
    }

    @Test
    void leastConnectionsPicksIdleNode() {
        LoadBalancing.LoadBalancer lb = lc("a", "b", "c");
        assertEquals("a", lb.acquire());
        assertEquals("b", lb.acquire());
        assertEquals("c", lb.acquire());
        lb.release("b");
        assertEquals("b", lb.acquire());
    }

    @Test
    void leastConnectionsPrefersLighterNodeOverOrder() {
        LoadBalancing.LoadBalancer lb = lc("a", "b");
        lb.setActive("a", 3);
        lb.setActive("b", 1);
        assertEquals("b", lb.acquire());
        assertEquals(2, lb.active("b"));
        assertEquals(3, lb.active("a"));
    }

    @Test
    void leastConnectionsSkipsUnhealthyIdleNode() {
        LoadBalancing.LoadBalancer lb = lc("a", "b");
        lb.setActive("a", 5);
        lb.markDown("b");
        assertEquals("a", lb.acquire());
    }

    @Test
    void healthCheckProbeUpdatesFlags() {
        LoadBalancing.LoadBalancer lb = rr("a", "b", "c");
        lb.healthCheck(n -> !n.equals("c"));
        assertEquals(List.of("a", "b"), lb.healthyNodes());
        lb.healthCheck(n -> true);
        assertEquals(List.of("a", "b", "c"), lb.healthyNodes());
    }

    @Test
    void releaseWithoutAcquireThrows() {
        LoadBalancing.LoadBalancer lb = rr("a");
        assertThrows(IllegalStateException.class, () -> lb.release("a"));
    }

    @Test
    void mainPrintsOk() {
        java.io.PrintStream old = System.out;
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        System.setOut(new java.io.PrintStream(buf));
        try {
            LoadBalancing.main(new String[0]);
        } finally {
            System.setOut(old);
        }
        assertTrue(buf.toString().contains("LoadBalancing ok"));
        assertTrue(buf.toString().contains(": a, c"));
    }

    @Test
    void classIsInstantiable() {
        assertNotNull(new LoadBalancing());
    }

    @Test
    void roundRobinSkipsSeveralDownNodesAndWraps() {
        LoadBalancing.LoadBalancer lb = rr("a", "b", "c", "d");
        lb.markDown("a");
        lb.markDown("b");
        assertEquals("c", lb.acquire());
        assertEquals("d", lb.acquire());
        assertEquals("c", lb.acquire());
        assertEquals(List.of("c", "d"), lb.healthyNodes());
    }

    @Test
    void activeCountsTrackAcquireAndRelease() {
        LoadBalancing.LoadBalancer lb = lc("a", "b");
        assertEquals(0L, lb.active("a"));
        assertEquals("a", lb.acquire());
        assertEquals(1L, lb.active("a"));
        lb.setActive("b", 7);
        assertEquals(7L, lb.active("b"));
        lb.release("a");
        assertEquals(0L, lb.active("a"));
    }

    @Test
    void leastConnectionsTieKeepsFirstNode() {
        LoadBalancing.LoadBalancer lb = lc("a", "b");
        lb.setActive("a", 2);
        lb.setActive("b", 2);
        assertEquals("a", lb.acquire());
    }
}
