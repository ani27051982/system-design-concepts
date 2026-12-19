import static org.junit.jupiter.api.Assertions.*;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ScalabilityTest {

    @Test
    void sharedCartSurvivesKillingServingInstance() {
        Scalability.Cluster c = new Scalability.Cluster(true);
        String first = c.addInstance();
        c.addInstance();
        assertEquals(first, c.addToCart("s1", "book"));
        c.killInstance(first);
        assertEquals(List.of("book"), c.getCart("s1"));
    }

    @Test
    void stickyCartLostWhenPinnedInstanceDies() {
        Scalability.Cluster c = new Scalability.Cluster(false);
        String first = c.addInstance();
        c.addInstance();
        assertEquals(first, c.addToCart("s1", "book"));
        c.killInstance(first);
        assertEquals(List.of(), c.getCart("s1"));
    }

    @Test
    void stickySessionStaysOnSameInstance() {
        Scalability.Cluster c = new Scalability.Cluster(false);
        c.addInstance();
        c.addInstance();
        Set<String> names = new HashSet<>();
        for (int i = 0; i < 5; i++) {
            names.add(c.addToCart("s1", "i" + i));
        }
        assertEquals(1, names.size());
        assertEquals(5, c.getCart("s1").size());
    }

    @Test
    void sharedModeSpreadsRequests() {
        Scalability.Cluster c = new Scalability.Cluster(true);
        c.addInstance();
        c.addInstance();
        assertEquals("app-1", c.addToCart("s", "x"));
        assertEquals("app-2", c.addToCart("s", "x"));
        assertEquals("app-1", c.addToCart("s", "x"));
        assertEquals("app-2", c.addToCart("s", "x"));
        assertEquals(4, c.getCart("s").size());
    }

    @Test
    void scaleOutNewInstanceSeesExistingCart() {
        Scalability.Cluster c = new Scalability.Cluster(true);
        c.addInstance();
        c.addToCart("s1", "pen");
        c.addInstance();
        assertEquals("app-2", c.addToCart("s1", "ink"));
        assertEquals(List.of("pen", "ink"), c.getCart("s1"));
    }

    @Test
    void sessionsAreIsolated() {
        Scalability.Cluster c = new Scalability.Cluster(true);
        c.addInstance();
        c.addToCart("a", "x");
        c.addToCart("b", "y");
        assertEquals(List.of("x"), c.getCart("a"));
        assertEquals(List.of("y"), c.getCart("b"));
    }

    @Test
    void noInstancesThrows() {
        Scalability.Cluster c = new Scalability.Cluster(true);
        assertThrows(Scalability.NoInstancesException.class, () -> c.addToCart("s", "x"));
        c.addInstance();
        c.killInstance("app-1");
        assertThrows(Scalability.NoInstancesException.class, () -> c.getCart("s"));
    }

    @Test
    void killUnknownInstanceThrows() {
        Scalability.Cluster c = new Scalability.Cluster(true);
        assertThrows(IllegalArgumentException.class, () -> c.killInstance("nope"));
    }

    @Test
    void stickyRepinsAfterKillAndKeepsNewItems() {
        Scalability.Cluster c = new Scalability.Cluster(false);
        String first = c.addInstance();
        String second = c.addInstance();
        c.addToCart("s1", "a");
        c.killInstance(first);
        assertEquals(second, c.addToCart("s1", "b"));
        assertEquals(List.of("b"), c.getCart("s1"));
    }

    @Test
    void getCartReturnsCopy() {
        Scalability.Cluster c = new Scalability.Cluster(true);
        c.addInstance();
        c.addToCart("s", "x");
        c.getCart("s").add("evil");
        assertEquals(List.of("x"), c.getCart("s"));
    }

    @Test
    void mainPrintsOk() {
        java.io.PrintStream old = System.out;
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        System.setOut(new java.io.PrintStream(buf));
        try {
            Scalability.main(new String[0]);
        } finally {
            System.setOut(old);
        }
        assertTrue(buf.toString().contains("Scalability ok"));
        assertTrue(buf.toString().contains("cart after killing app-1 = [book]"));
    }

    @Test
    void classIsInstantiable() {
        assertNotNull(new Scalability());
    }

    @Test
    void sharedStoreStartsEmptyAndAppendsInOrder() {
        Scalability.SharedStore s = new Scalability.SharedStore();
        assertEquals(List.of(), s.get("x"));
        s.append("x", "a");
        s.append("x", "b");
        assertEquals(List.of("a", "b"), s.get("x"));
    }

    @Test
    void instancesListedInCreationOrderAndShrinkOnKill() {
        Scalability.Cluster c = new Scalability.Cluster(false);
        assertEquals("app-1", c.addInstance());
        assertEquals("app-2", c.addInstance());
        assertEquals(List.of("app-1", "app-2"), c.instances());
        c.killInstance("app-1");
        assertEquals(List.of("app-2"), c.instances());
    }

    @Test
    void stickyCartsOnDifferentInstancesAreIndependent() {
        Scalability.Cluster c = new Scalability.Cluster(false);
        c.addInstance();
        c.addInstance();
        assertEquals("app-1", c.addToCart("s1", "a"));
        assertEquals("app-2", c.addToCart("s2", "b"));
        assertEquals(List.of("a"), c.getCart("s1"));
        assertEquals(List.of("b"), c.getCart("s2"));
        assertEquals("app-1", c.addToCart("s1", "c"));
        assertEquals(List.of("a", "c"), c.getCart("s1"));
    }
}
