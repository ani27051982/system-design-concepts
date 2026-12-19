import static org.junit.jupiter.api.Assertions.*;

import java.util.Set;
import java.util.HashSet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SqlVsNosqlTest {
    private SqlVsNosql.NormalizedStore n;
    private SqlVsNosql.EmbeddedStore e;

    private void build(int orders) {
        n = new SqlVsNosql.NormalizedStore();
        e = new SqlVsNosql.EmbeddedStore();
        n.addUser(1, "Ann");
        n.addUser(2, "Bob");
        for (int i = 0; i < orders; i++) {
            n.addOrder(i, 1, "item" + i);
            e.addOrder(i, 1, "Ann", "item" + i);
        }
        e.addOrder(100, 2, "Bob", "other");
        n.addOrder(100, 2, "other");
        n.ops.reset();
        e.ops.reset();
    }

    @BeforeEach
    void setUp() {
        build(5);
    }

    @Test
    void embeddedReadCostsOneOpNormalizedCostsTwo() {
        n.getOrderWithUser(0);
        e.getOrderWithUser(0);
        assertEquals(2, n.ops.count);
        assertEquals(1, e.ops.count);
    }

    @Test
    void bothModelsReturnTheSameAnswer() {
        SqlVsNosql.OrderView a = n.getOrderWithUser(3);
        SqlVsNosql.OrderView b = e.getOrderWithUser(3);
        assertEquals(a.item, b.item);
        assertEquals(a.userName, b.userName);
        assertEquals("Ann", a.userName);
        assertEquals("item3", a.item);
    }

    @Test
    void renameTouchesOneRowNormalizedButEveryCopyEmbedded() {
        assertEquals(1, n.renameUser(1, "Anna"));
        assertEquals(1, n.ops.count);
        assertEquals(5, e.renameUser(1, "Anna"));
        assertEquals(5, e.ops.count);
        assertEquals("Anna", n.getOrderWithUser(0).userName);
        assertEquals("Anna", e.getOrderWithUser(0).userName);
    }

    @Test
    void renameCostScalesWithCopiesOnlyForEmbedded() {
        build(50);
        n.renameUser(1, "A");
        e.renameUser(1, "A");
        assertEquals(1, n.ops.count);
        assertEquals(50, e.ops.count);
    }

    @Test
    void renameDoesNotTouchOtherUsersDocuments() {
        e.renameUser(1, "Anna");
        assertEquals("Bob", e.getOrderWithUser(100).userName);
    }

    @Test
    void embeddedCopyGoesStaleIfNotUpdated() {
        n.renameUser(1, "Anna");
        assertEquals("Anna", n.getOrderWithUser(0).userName);
        assertEquals("Ann", e.getOrderWithUser(0).userName);
        assertEquals(new HashSet<>(Set.of("Ann")), new HashSet<>(e.namesForUser(1)));
    }

    @Test
    void normalizedEnforcesForeignKey() {
        assertThrows(IllegalArgumentException.class, () -> n.addOrder(999, 42, "ghost"));
        assertFalse(n.hasOrder(999));
    }

    @Test
    void normalizedInsertCountsFkCheckPlusWrite() {
        n.addOrder(500, 1, "x");
        assertEquals(2, n.ops.count);
    }

    @Test
    void embeddedInsertIsOneOpAndMissingEntitiesThrow() {
        e.addOrder(501, 1, "Ann", "x");
        assertEquals(1, e.ops.count);
        assertThrows(IllegalArgumentException.class, () -> e.getOrderWithUser(12345));
        assertThrows(IllegalArgumentException.class, () -> n.renameUser(77, "Nobody"));
    }

    @Test
    void opsReset() {
        n.getOrderWithUser(0);
        n.ops.reset();
        assertEquals(0, n.ops.count);
    }

    @Test
    void mainPrintsOk() {
        java.io.PrintStream old = System.out;
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        System.setOut(new java.io.PrintStream(buf));
        try {
            SqlVsNosql.main(new String[0]);
        } finally {
            System.setOut(old);
        }
        assertTrue(buf.toString().contains("SqlVsNosql ok"));
    }

    @Test
    void checkThrowsOnlyWhenFalse() {
        SqlVsNosql.check("a", "a", "fine");
        SqlVsNosql.check(null, null, "fine");
        AssertionError err = assertThrows(AssertionError.class, () -> SqlVsNosql.check("a", "b", "boom"));
        assertEquals("boom", err.getMessage());
        assertThrows(AssertionError.class, () -> SqlVsNosql.check(null, "b", "boom"));
        assertThrows(AssertionError.class, () -> SqlVsNosql.check(1, null, "boom"));
    }

    @Test
    void classCanBeInstantiated() {
        assertNotNull(new SqlVsNosql());
    }

    @Test
    void normalizedMissingOrderThrowsWithoutCountingOps() {
        assertThrows(IllegalArgumentException.class, () -> n.getOrderWithUser(31337));
        assertEquals(0, n.ops.count);
        assertTrue(n.hasOrder(0));
    }

    @Test
    void embeddedRenameOfUnknownUserTouchesNothing() {
        assertEquals(0, e.renameUser(999, "Z"));
        assertEquals(0, e.ops.count);
        assertTrue(e.namesForUser(999).isEmpty());
    }
}
