import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class IndexingTest {

    @Test
    void sortedIndexPutGetOverwriteDelete() {
        Indexing.SortedIndex idx = new Indexing.SortedIndex();
        for (String k : new String[] {"m", "c", "x", "a"}) {
            idx.put(k, k.toUpperCase());
        }
        assertEquals(List.of("a", "c", "m", "x"), idx.keys);
        idx.put("c", "NEW");
        assertEquals("NEW", idx.get("c"));
        assertNull(idx.get("zzz"));
        assertTrue(idx.delete("m"));
        assertFalse(idx.delete("m"));
        assertEquals(List.of("a", "c", "x"), idx.keys);
    }

    @Test
    void sortedIndexRangeScanIsOrderedAndHalfOpen() {
        Indexing.SortedIndex idx = new Indexing.SortedIndex();
        for (String k : new String[] {"e", "b", "d", "a", "c", "f"}) {
            idx.put(k, k + k);
        }
        List<Indexing.Pair> r = idx.range("b", "e");
        assertEquals(3, r.size());
        assertEquals("b", r.get(0).key);
        assertEquals("cc", r.get(1).value);
        assertEquals("d", r.get(2).key);
        assertTrue(idx.range("x", "z").isEmpty());
        assertTrue(idx.range("a", "a").isEmpty());
    }

    @Test
    void sortedIndexLookupIsLogarithmic() {
        Indexing.SortedIndex idx = new Indexing.SortedIndex();
        for (int i = 0; i < 1024; i++) {
            idx.put(String.format("k%05d", i), "v");
        }
        idx.get("k00777");
        assertTrue(idx.probes <= 11, "probes " + idx.probes);
    }

    @Test
    void lsmNewestValueWinsAcrossRuns() {
        Indexing.MiniLsm lsm = new Indexing.MiniLsm(2);
        lsm.put("a", "1");
        lsm.put("b", "x");
        lsm.put("a", "2");
        lsm.put("c", "y");
        assertEquals(2, lsm.runs.size());
        assertEquals("2", lsm.get("a"));
    }

    @Test
    void lsmMemtableShadowsRuns() {
        Indexing.MiniLsm lsm = new Indexing.MiniLsm(2);
        lsm.put("a", "old");
        lsm.put("b", "x");
        lsm.put("a", "fresh");
        assertEquals("fresh", lsm.get("a"));
        assertEquals(0, lsm.runsRead);
    }

    @Test
    void lsmTombstoneMasksOlderData() {
        Indexing.MiniLsm lsm = new Indexing.MiniLsm(2);
        lsm.put("a", "1");
        lsm.put("b", "2");
        lsm.delete("a");
        lsm.put("c", "3");
        assertNull(lsm.get("a"));
        assertEquals("2", lsm.get("b"));
        for (Indexing.Pair p : lsm.range("a", "z")) {
            assertNotEquals("a", p.key);
        }
    }

    @Test
    void compactionPreservesResultsAndReadsOneRun() {
        Indexing.MiniLsm lsm = new Indexing.MiniLsm(3);
        for (int i = 0; i < 30; i++) {
            lsm.put(String.format("k%02d", i % 10), "v" + i);
        }
        lsm.delete("k03");
        lsm.delete("k07");
        lsm.flush();
        assertTrue(lsm.runs.size() > 3);
        String[] before = new String[10];
        for (int j = 0; j < 10; j++) {
            before[j] = lsm.get(String.format("k%02d", j));
        }
        lsm.get("k00");
        int readsBefore = lsm.runsRead;
        lsm.compact();
        assertEquals(1, lsm.runs.size());
        for (int j = 0; j < 10; j++) {
            assertEquals(before[j], lsm.get(String.format("k%02d", j)));
        }
        assertNull(lsm.get("k03"));
        assertEquals("v20", lsm.get("k00"));
        assertEquals(1, lsm.runsRead);
        assertTrue(readsBefore > 1);
    }

    @Test
    void compactionDropsTombstonesAndShadowedValues() {
        Indexing.MiniLsm lsm = new Indexing.MiniLsm(2);
        lsm.put("a", "1");
        lsm.put("b", "2");
        lsm.delete("a");
        lsm.put("c", "3");
        lsm.compact();
        assertEquals(1, lsm.runs.size());
        assertEquals(2, lsm.runs.get(0).size());
        assertFalse(lsm.runs.get(0).containsKey("a"));
    }

    @Test
    void compactionOfEverythingDeletedLeavesNoRuns() {
        Indexing.MiniLsm lsm = new Indexing.MiniLsm(1);
        lsm.put("a", "1");
        lsm.delete("a");
        lsm.compact();
        assertTrue(lsm.runs.isEmpty());
        assertNull(lsm.get("a"));
    }

    @Test
    void lsmRangeScanMergesNewestAndSkipsDeleted() {
        Indexing.MiniLsm lsm = new Indexing.MiniLsm(2);
        lsm.put("a", "1");
        lsm.put("b", "2");
        lsm.put("c", "3");
        lsm.put("b", "2b");
        lsm.delete("c");
        List<Indexing.Pair> r = lsm.range("a", "z");
        assertEquals(2, r.size());
        assertEquals("a", r.get(0).key);
        assertEquals("2b", r.get(1).value);
    }

    @Test
    void badMemtableLimit() {
        assertThrows(IllegalArgumentException.class, () -> new Indexing.MiniLsm(0));
    }

    @Test
    void mainPrintsOk() {
        java.io.PrintStream old = System.out;
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        System.setOut(new java.io.PrintStream(buf));
        try {
            Indexing.main(new String[0]);
        } finally {
            System.setOut(old);
        }
        assertTrue(buf.toString().contains("Indexing ok"));
    }

    @Test
    void checkThrowsOnlyWhenFalse() {
        Indexing.check("a", "a", "fine");
        Indexing.check(null, null, "fine");
        AssertionError err = assertThrows(AssertionError.class, () -> Indexing.check("a", "b", "boom"));
        assertEquals("boom", err.getMessage());
        assertThrows(AssertionError.class, () -> Indexing.check(null, "b", "boom"));
        assertThrows(AssertionError.class, () -> Indexing.check(1, null, "boom"));
    }

    @Test
    void classCanBeInstantiated() {
        assertNotNull(new Indexing());
    }

    @Test
    void sortedIndexOnEmptyAndBoundaries() {
        Indexing.SortedIndex idx = new Indexing.SortedIndex();
        assertNull(idx.get("a"));
        assertFalse(idx.delete("a"));
        assertTrue(idx.range("a", "z").isEmpty());
        idx.put("b", "B");
        assertNull(idx.get("a"));
        assertNull(idx.get("c"));
        assertEquals(1, idx.range("a", "z").size());
    }

    @Test
    void lsmGetMissesEverywhere() {
        Indexing.MiniLsm lsm = new Indexing.MiniLsm(2);
        assertNull(lsm.get("a"));
        assertEquals(0, lsm.runsRead);
        lsm.put("a", "1");
        lsm.put("b", "2");
        assertNull(lsm.get("zz"));
        assertEquals(1, lsm.runsRead);
        lsm.flush();
        assertEquals(1, lsm.runs.size());
    }
}
