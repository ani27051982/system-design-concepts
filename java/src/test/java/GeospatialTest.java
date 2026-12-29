import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GeospatialTest {
    @Test
    void geohashReferenceValues() {
        assertEquals("u4pruydqqvj", Geospatial.encode(57.64911, 10.40744, 11));
        assertEquals("ezs42", Geospatial.encode(42.6, -5.6, 5));
    }

    @Test
    void decodeIsWithinCellAndRoundTrips() {
        double[] c = Geospatial.decode("ezs42");
        assertEquals(42.6, c[0], 0.03);
        assertEquals(-5.6, c[1], 0.03);
        assertEquals("ezs42", Geospatial.encode(c[0], c[1], 5));
        double[] b = Geospatial.bounds("ezs42");
        assertTrue(b[0] < 42.6 && 42.6 < b[1] && b[2] < -5.6 && -5.6 < b[3]);
    }

    @Test
    void longerGeohashExtendsPrefix() {
        String lng = Geospatial.encode(57.64911, 10.40744, 11);
        assertEquals(lng.substring(0, 6), Geospatial.encode(57.64911, 10.40744, 6));
    }

    @Test
    void neighborsAreEightDistinctAdjacentCells() {
        List<String> ns = Geospatial.neighbors("ezs42");
        assertEquals(8, ns.size());
        assertEquals(8, new HashSet<>(ns).size());
        assertFalse(ns.contains("ezs42"));
        assertTrue(ns.contains("ezs48"));
        double[] me = Geospatial.bounds("ezs42");
        for (String n : ns) {
            double[] b = Geospatial.bounds(n);
            assertTrue(b[0] <= me[1] + 1e-9 && b[1] >= me[0] - 1e-9);
            assertTrue(b[2] <= me[3] + 1e-9 && b[3] >= me[2] - 1e-9);
        }
    }

    @Test
    void neighborsWrapLongitudeAndSkipBeyondPole() {
        String east = Geospatial.encode(10.0, 179.99, 4);
        boolean wrapped = false;
        for (String n : Geospatial.neighbors(east)) if (Geospatial.bounds(n)[2] < -179) wrapped = true;
        assertTrue(wrapped);
        assertEquals(5, Geospatial.neighbors(Geospatial.encode(89.99, 0.0, 3)).size());
    }

    @Test
    void haversineKnownDistanceAndSymmetry() {
        double d = Geospatial.haversineKm(51.5074, -0.1278, 48.8566, 2.3522);
        assertTrue(d > 340 && d < 347);
        assertEquals(0.0, Geospatial.haversineKm(0, 0, 0, 0), 1e-12);
        assertEquals(Geospatial.haversineKm(51.5, -0.1, 48.8, 2.3), Geospatial.haversineKm(48.8, 2.3, 51.5, -0.1), 1e-9);
    }

    @Test
    void pointNearCellEdgeFoundViaNeighbors() {
        double[] b = Geospatial.bounds("ezs42");
        double midLat = (b[0] + b[1]) / 2;
        double aLon = b[3] - 0.0002, bLon = b[3] + 0.0002;
        assertNotEquals(Geospatial.encode(midLat, aLon, 5), Geospatial.encode(midLat, bLon, 5));
        Geospatial.GeohashIndex idx = new Geospatial.GeohashIndex(5);
        idx.add("b", midLat, bLon);
        List<Geospatial.Hit> hits = idx.radiusSearch(midLat, aLon, 1.0);
        assertEquals(1, hits.size());
        assertEquals("b", hits.get(0).id);
    }

    @Test
    void radiusUsesTrueDistanceNotBoundingSquare() {
        Geospatial.GeohashIndex idx = new Geospatial.GeohashIndex(5);
        idx.add("axis", 0.0, 0.008);
        idx.add("corner", 0.0085, 0.0085);
        List<Geospatial.Hit> hits = idx.radiusSearch(0.0, 0.0, 1.0);
        assertEquals(1, hits.size());
        assertEquals("axis", hits.get(0).id);
        assertEquals(0.89, hits.get(0).km, 0.02);
    }

    @Test
    void radiusResultsSortedByDistanceAndOversizeRadiusRejected() {
        Geospatial.GeohashIndex idx = new Geospatial.GeohashIndex(5);
        idx.add("far", 0.0, 0.009);
        idx.add("near", 0.0, 0.001);
        idx.add("mid", 0.0, 0.005);
        List<Geospatial.Hit> hits = idx.radiusSearch(0.0, 0.0, 2.0);
        assertEquals("near", hits.get(0).id);
        assertEquals("mid", hits.get(1).id);
        assertEquals("far", hits.get(2).id);
        assertThrows(IllegalArgumentException.class, () -> idx.radiusSearch(0.0, 0.0, 50.0));
    }

    @Test
    void quadTreeSplitsAndBoxQueryExact() {
        Geospatial.QuadTree qt = new Geospatial.QuadTree(-90, -180, 90, 180, 2, 12);
        for (int i = 0; i < 10; i++) assertTrue(qt.insert("p" + i, i, i * 2.0));
        assertTrue(qt.nodeCount() > 1);
        Set<String> got = new HashSet<>();
        for (Geospatial.Point p : qt.queryBox(2.0, 4.0, 5.0, 10.0)) got.add(p.id);
        assertEquals(Set.of("p2", "p3", "p4", "p5"), got);
        assertEquals(10, qt.queryBox(-90, -180, 90, 180).size());
    }

    @Test
    void quadTreeRejectsOutOfBoundsAndSurvivesDuplicates() {
        Geospatial.QuadTree qt = new Geospatial.QuadTree(0, 0, 10, 10, 1, 5);
        assertFalse(qt.insert("x", 11.0, 1.0));
        for (int i = 0; i < 20; i++) assertTrue(qt.insert("d" + i, 5.0, 5.0));
        assertEquals(20, qt.queryBox(5.0, 5.0, 5.0, 5.0).size());
    }

    @Test
    void neighborsAtSouthPoleSkipBeyondPole() {
        assertEquals(5, Geospatial.neighbors(Geospatial.encode(-89.99, 0.0, 3)).size());
    }

    @Test
    void neighborsOfEmptyGeohashAreNone() {
        assertTrue(Geospatial.neighbors("").isEmpty());
    }

    @Test
    void neighborsWrapWestAcrossAntimeridian() {
        String west = Geospatial.encode(10.0, -179.99, 4);
        boolean wrapped = false;
        for (String n : Geospatial.neighbors(west)) if (Geospatial.bounds(n)[3] > 179) wrapped = true;
        assertTrue(wrapped);
    }

    @Test
    void quadTreeRejectsEachSideOfBoundsAndNaN() {
        Geospatial.QuadTree qt = new Geospatial.QuadTree(0, 0, 10, 10, 4, 5);
        assertFalse(qt.insert("a", -1.0, 5.0));
        assertFalse(qt.insert("b", 11.0, 5.0));
        assertFalse(qt.insert("c", 5.0, -1.0));
        assertFalse(qt.insert("d", 5.0, 11.0));
        assertFalse(qt.insert("e", Double.NaN, 5.0));
        assertFalse(qt.insert("f", 5.0, Double.NaN));
        assertEquals(0, qt.queryBox(0, 0, 10, 10).size());
        assertTrue(qt.insert("edge", 10.0, 10.0));
        assertTrue(qt.insert("origin", 0.0, 0.0));
        assertEquals(2, qt.queryBox(0, 0, 10, 10).size());
    }

    @Test
    void quadTreeNaNRejectedAfterSplit() {
        Geospatial.QuadTree qt = new Geospatial.QuadTree(0, 0, 10, 10, 1, 5);
        assertTrue(qt.insert("a", 1.0, 1.0));
        assertTrue(qt.insert("b", 9.0, 9.0));
        assertTrue(qt.nodeCount() > 1);
        assertFalse(qt.insert("n", Double.NaN, Double.NaN));
        assertEquals(2, qt.queryBox(0, 0, 10, 10).size());
    }

    @Test
    void quadTreeInsertsLandInEveryQuadrant() {
        Geospatial.QuadTree qt = new Geospatial.QuadTree(0, 0, 10, 10, 1, 5);
        assertTrue(qt.insert("sw", 1.0, 1.0));
        assertTrue(qt.insert("se", 1.0, 9.0));
        assertTrue(qt.insert("nw", 9.0, 1.0));
        assertTrue(qt.insert("ne", 9.0, 9.0));
        assertEquals(1, qt.queryBox(0, 0, 4, 4).size());
        assertEquals(1, qt.queryBox(6, 6, 10, 10).size());
        assertEquals(4, qt.queryBox(0, 0, 10, 10).size());
    }

    @Test
    void queryBoxFiltersPointsOutsideBoxOnEverySide() {
        Geospatial.QuadTree qt = new Geospatial.QuadTree(0, 0, 10, 10, 10, 5);
        qt.insert("p", 5.0, 5.0);
        assertEquals(1, qt.queryBox(4, 4, 6, 6).size());
        assertEquals(0, qt.queryBox(6, 0, 10, 10).size());   // point below lat range
        assertEquals(0, qt.queryBox(0, 0, 4, 10).size());    // point above lat range
        assertEquals(0, qt.queryBox(0, 6, 10, 10).size());   // point left of lon range
        assertEquals(0, qt.queryBox(0, 0, 10, 4).size());    // point right of lon range
        assertEquals(0, qt.queryBox(20, 20, 30, 30).size()); // box entirely outside the tree
        assertEquals(0, qt.queryBox(-30, 0, -20, 10).size());
        assertEquals(0, qt.queryBox(0, 20, 10, 30).size());
        assertEquals(0, qt.queryBox(0, -30, 10, -20).size());
    }

    @Test
    void mainPrintsOk() {
        java.io.PrintStream old = System.out;
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        System.setOut(new java.io.PrintStream(buf));
        try {
            Geospatial.main(new String[0]);
        } finally {
            System.setOut(old);
        }
        assertTrue(buf.toString().contains("Geospatial ok"));
    }

    @Test
    void selfCheckHelperThrowsOnlyOnFalse() {
        Geospatial.check(true);
        assertThrows(AssertionError.class, () -> Geospatial.check(false));
    }

    @Test
    void radiusThatReachesPastTheNeighborCellsIsRejected() {
        // 45 degree cells: near 44.57 north this circle reaches 45.4 degrees east and west
        Geospatial.GeohashIndex idx = new Geospatial.GeohashIndex(1);
        assertThrows(IllegalArgumentException.class, () -> idx.radiusSearch(44.57, -45.18, 3531.6));
        assertThrows(IllegalArgumentException.class,
            () -> new Geospatial.GeohashIndex(3).radiusSearch(89.9, 10.0, 50.0)); // contains the pole
    }
}
