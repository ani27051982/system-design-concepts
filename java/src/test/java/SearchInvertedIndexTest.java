import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SearchInvertedIndexTest {
    SearchInvertedIndex.InvertedIndex idx;

    @BeforeEach
    void setUp() {
        idx = new SearchInvertedIndex.InvertedIndex();
    }

    static List<String> ids(List<SearchInvertedIndex.Hit> hits) {
        List<String> out = new ArrayList<>();
        for (SearchInvertedIndex.Hit h : hits) out.add(h.docId);
        return out;
    }

    @Test
    void stemmingRules() {
        assertEquals("class", SearchInvertedIndex.stem("classes"));
        assertEquals("query", SearchInvertedIndex.stem("queries"));
        assertEquals("search", SearchInvertedIndex.stem("searching"));
        assertEquals("run", SearchInvertedIndex.stem("running"));
        assertEquals("jump", SearchInvertedIndex.stem("jumped"));
        assertEquals("stop", SearchInvertedIndex.stem("stopped"));
        assertEquals("cat", SearchInvertedIndex.stem("cats"));
        assertEquals("glass", SearchInvertedIndex.stem("glass"));
        assertEquals("status", SearchInvertedIndex.stem("status"));
        assertEquals("sing", SearchInvertedIndex.stem("sing"));
        assertEquals("bed", SearchInvertedIndex.stem("bed"));
    }

    @Test
    void stopWordsLowercaseAndPunctuation() {
        assertEquals(Arrays.asList("quick", "brown", "fox"), SearchInvertedIndex.analyze("The Quick, BROWN fox!"));
        assertTrue(SearchInvertedIndex.analyze("a an the of to").isEmpty());
    }

    @Test
    void queryAndDocumentMeetAfterStemming() {
        idx.add("d1", "Searching logs");
        assertEquals(Arrays.asList("d1"), ids(idx.search("searched")));
    }

    @Test
    void unknownTermReturnsEmpty() {
        idx.add("d1", "hello world");
        assertTrue(idx.search("zebra").isEmpty());
        assertTrue(idx.search("the of").isEmpty());
        assertTrue(new SearchInvertedIndex.InvertedIndex().search("anything").isEmpty());
    }

    @Test
    void higherTermFrequencyRanksHigher() {
        idx.add("once", "python tutorial basics guide");
        idx.add("thrice", "python python python guide");
        idx.add("filler", "unrelated cooking recipe notes");
        List<SearchInvertedIndex.Hit> hits = idx.search("python");
        assertEquals(Arrays.asList("thrice", "once"), ids(hits));
        assertTrue(hits.get(0).score > hits.get(1).score);
    }

    @Test
    void rareTermOutweighsCommonTerm() {
        idx.add("a", "system alpha");
        idx.add("b", "system beta");
        idx.add("c", "system gamma");
        idx.add("d", "system delta");
        idx.add("rare", "zookeeper omega");
        idx.add("only_common", "system omicron");
        double rare = 0, common = 0;
        for (SearchInvertedIndex.Hit h : idx.search("system zookeeper")) {
            if (h.docId.equals("rare")) rare = h.score;
            if (h.docId.equals("only_common")) common = h.score;
        }
        assertTrue(rare > common);
        assertTrue(common > 0);
    }

    @Test
    void matchingMoreQueryTermsWins() {
        idx.add("both", "redis cache eviction");
        idx.add("one", "redis cluster setup");
        idx.add("none", "pasta recipe");
        assertEquals(Arrays.asList("both", "one"), ids(idx.search("redis cache")));
    }

    @Test
    void shorterDocumentPreferredForSameTf() {
        idx.add("short", "kafka basics");
        idx.add("long", "kafka basics plus many other unrelated words filling this document up");
        assertEquals("short", idx.search("kafka").get(0).docId);
    }

    @Test
    void topKAndDeterministicTies() {
        for (String n : new String[] {"c", "a", "b"}) idx.add(n, "same text");
        assertEquals(Arrays.asList("a", "b"), ids(idx.search("same", 2)));
    }

    @Test
    void duplicateDocIdRejected() {
        idx.add("d", "x y");
        assertThrows(IllegalArgumentException.class, () -> idx.add("d", "other"));
    }

    @Test
    void stemmingEdgeCases() {
        assertEquals("fall", SearchInvertedIndex.stem("falling"));
        assertEquals("buzz", SearchInvertedIndex.stem("buzzing"));
        assertEquals("pass", SearchInvertedIndex.stem("passed"));
        assertEquals("die", SearchInvertedIndex.stem("dies"));
        assertEquals("seed", SearchInvertedIndex.stem("seed"));
        assertEquals("stop", SearchInvertedIndex.stem("stopping"));
        assertEquals("sing", SearchInvertedIndex.stem("singed"));
    }

    @Test
    void documentWithOnlyStopWordsIsIndexedButNeverMatched() {
        idx.add("empty", "the of and");
        idx.add("real", "kafka");
        assertEquals(Arrays.asList("real"), ids(idx.search("kafka")));
        assertTrue(idx.search("the").isEmpty());
    }

    @Test
    void defaultSearchLimitsToTenAndCustomParametersWork() {
        for (int i = 0; i < 12; i++) idx.add("d" + i, "common term");
        assertEquals(10, idx.search("common").size());
        SearchInvertedIndex.InvertedIndex custom = new SearchInvertedIndex.InvertedIndex(1.2, 0.5);
        custom.add("x", "hello");
        List<SearchInvertedIndex.Hit> hits = custom.search("hello", 5);
        assertEquals(1, hits.size());
        assertEquals("x", hits.get(0).docId);
        assertTrue(hits.get(0).score > 0);
        assertNotNull(new SearchInvertedIndex());
    }

    @Test
    void expectEqualsThrowsOnMismatchOnly() {
        SearchInvertedIndex.expectEquals("a", "a");
        AssertionError e = assertThrows(AssertionError.class, () -> SearchInvertedIndex.expectEquals(1, 2));
        assertTrue(e.getMessage().contains("expected 1 but was 2"));
    }

    @Test
    void mainPrintsOk() {
        java.io.PrintStream old = System.out;
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        System.setOut(new java.io.PrintStream(bos));
        try {
            SearchInvertedIndex.main(new String[0]);
        } finally {
            System.setOut(old);
        }
        assertTrue(bos.toString().contains("SearchInvertedIndex ok"));
    }
}
