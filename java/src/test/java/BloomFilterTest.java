import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class BloomFilterTest {
    @Test
    void noFalseNegativesThousandsOfItems() {
        BloomFilter bf = new BloomFilter(5000, 0.01);
        for (int i = 0; i < 5000; i++) bf.add("user-" + i);
        for (int i = 0; i < 5000; i++) assertTrue(bf.mightContain("user-" + i));
    }

    @Test
    void falsePositiveRateNearTarget() {
        BloomFilter bf = new BloomFilter(5000, 0.01);
        for (int i = 0; i < 5000; i++) bf.add("in-" + i);
        int trials = 20000;
        int fps = 0;
        for (int i = 0; i < trials; i++) if (bf.mightContain("out-" + i)) fps++;
        double rate = (double) fps / trials;
        assertTrue(rate < 0.02, "rate was " + rate);
        assertTrue(rate > 0.001, "rate was " + rate);
    }

    @Test
    void emptyFilterContainsNothing() {
        BloomFilter bf = new BloomFilter(100, 0.01);
        assertFalse(bf.mightContain("anything"));
    }

    @Test
    void lowerErrorRateNeedsMoreBitsAndHashes() {
        BloomFilter.Size s1 = BloomFilter.optimalSize(1000, 0.1);
        BloomFilter.Size s2 = BloomFilter.optimalSize(1000, 0.01);
        BloomFilter.Size s3 = BloomFilter.optimalSize(1000, 0.001);
        assertTrue(s1.bits < s2.bits && s2.bits < s3.bits);
        assertTrue(s1.hashes < s2.hashes && s2.hashes < s3.hashes);
    }

    @Test
    void knownSizingForOnePercent() {
        BloomFilter.Size s = BloomFilter.optimalSize(1000, 0.01);
        assertEquals(9.585, s.bits / 1000.0, 0.01);
        assertEquals(7, s.hashes);
    }

    @Test
    void moreItemsNeedMoreBits() {
        assertTrue(BloomFilter.optimalSize(10000, 0.01).bits > BloomFilter.optimalSize(1000, 0.01).bits);
    }

    @Test
    void membershipIsDeterministicAcrossInstances() {
        BloomFilter a = new BloomFilter(100, 0.01);
        BloomFilter b = new BloomFilter(100, 0.01);
        a.add("k");
        assertTrue(a.mightContain("k"));
        assertFalse(b.mightContain("k"));
        b.add("k");
        assertEquals(a.fillRatio(), b.fillRatio(), 0.0);
    }

    @Test
    void fillRatioNearHalfAtCapacity() {
        BloomFilter bf = new BloomFilter(2000, 0.01);
        for (int i = 0; i < 2000; i++) bf.add("" + i);
        assertTrue(bf.fillRatio() > 0.4 && bf.fillRatio() < 0.6);
        assertTrue(bf.estimatedFpRate() < 0.02);
        assertEquals(2000, bf.count());
    }

    @Test
    void overfillingRaisesErrorRate() {
        BloomFilter bf = new BloomFilter(1000, 0.01);
        for (int i = 0; i < 10000; i++) bf.add("x" + i);
        int fps = 0;
        for (int i = 0; i < 2000; i++) if (bf.mightContain("y" + i)) fps++;
        assertTrue(fps / 2000.0 > 0.2);
    }

    @Test
    void invalidArguments() {
        assertThrows(IllegalArgumentException.class, () -> BloomFilter.optimalSize(0, 0.01));
        assertThrows(IllegalArgumentException.class, () -> BloomFilter.optimalSize(10, 0.0));
        assertThrows(IllegalArgumentException.class, () -> BloomFilter.optimalSize(10, 1.0));
    }

    @Test
    void accessorsReflectSizingAndCount() {
        BloomFilter bf = new BloomFilter(1000, 0.01);
        BloomFilter.Size s = BloomFilter.optimalSize(1000, 0.01);
        assertEquals(s.bits, bf.numBits());
        assertEquals(s.hashes, bf.numHashes());
        assertEquals(0, bf.count());
        bf.add("a");
        assertEquals(1, bf.count());
        assertEquals(0.0, new BloomFilter(10, 0.5).fillRatio(), 0.0);
    }

    @Test
    void classIsInstantiable() {
        assertNotNull(new BloomFilter(1, 0.5));
    }

    @Test
    void mainPrintsOk() {
        java.io.PrintStream old = System.out;
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        try {
            System.setOut(new java.io.PrintStream(buf));
            BloomFilter.main(new String[0]);
        } finally {
            System.setOut(old);
        }
        assertTrue(buf.toString().contains("BloomFilter ok"));
    }

    @Test
    void unknownDigestAlgorithmIsWrapped() {
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> BloomFilter.digest("NOPE-1", "x"));
        assertNotNull(e.getCause());
        assertEquals(16, BloomFilter.digest("MD5", "abc").length);
    }

    @Test
    void selfCheckPassesOnTrueAndThrowsOnFalse() {
        BloomFilter.check(true);
        assertThrows(IllegalStateException.class, () -> BloomFilter.check(false));
    }
}
