import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Full-text search in miniature: analyzer (lowercase, stop words, tiny stemmer),
 * inverted index and BM25 ranking.
 *
 * Production note: use Lucene/Elasticsearch/OpenSearch: a real stemmer, positional postings
 * for phrases, compressed on-disk segments, sharding and field boosts.
 */
public class SearchInvertedIndex {
    static final Set<String> STOP_WORDS = new HashSet<>(Arrays.asList(
            "a", "an", "the", "and", "or", "of", "to", "in", "is", "are", "was", "were",
            "it", "for", "on", "with", "as", "at", "by", "be", "this", "that"));
    private static final Pattern TOKEN = Pattern.compile("[a-z0-9]+");

    private static String undouble(String w) {
        int n = w.length();
        if (w.charAt(n - 1) == w.charAt(n - 2) && "lsz".indexOf(w.charAt(n - 1)) < 0) {
            return w.substring(0, n - 1);
        }
        return w;
    }

    /** Tiny suffix stripper: sses, ies, ing, ed, plural s. */
    public static String stem(String w) {
        int n = w.length();
        if (n <= 3) return w;
        if (w.endsWith("sses")) return w.substring(0, n - 2);
        if (w.endsWith("ies") && n > 4) return w.substring(0, n - 3) + "y";
        if (w.endsWith("ing") && n > 5) return undouble(w.substring(0, n - 3));
        if (w.endsWith("ed") && n > 4) return undouble(w.substring(0, n - 2));
        if (w.endsWith("s") && !w.endsWith("ss") && !w.endsWith("us")) return w.substring(0, n - 1);
        return w;
    }

    public static List<String> analyze(String text) {
        List<String> out = new ArrayList<>();
        Matcher m = TOKEN.matcher(text.toLowerCase(Locale.ROOT));
        while (m.find()) {
            String t = m.group();
            if (!STOP_WORDS.contains(t)) out.add(stem(t));
        }
        return out;
    }

    public static final class Hit {
        public final String docId;
        public final double score;
        Hit(String docId, double score) { this.docId = docId; this.score = score; }
    }

    public static class InvertedIndex {
        private final double k1;
        private final double b;
        private final Map<String, Map<String, Integer>> postings = new HashMap<>();
        private final Map<String, Integer> lengths = new TreeMap<>();

        public InvertedIndex() { this(1.5, 0.75); }
        public InvertedIndex(double k1, double b) { this.k1 = k1; this.b = b; }

        public void add(String docId, String text) {
            if (lengths.containsKey(docId)) throw new IllegalArgumentException("duplicate doc id: " + docId);
            List<String> terms = analyze(text);
            lengths.put(docId, terms.size());
            Map<String, Integer> tf = new HashMap<>();
            for (String t : terms) tf.merge(t, 1, Integer::sum);
            for (Map.Entry<String, Integer> e : tf.entrySet()) {
                postings.computeIfAbsent(e.getKey(), k -> new HashMap<>()).put(docId, e.getValue());
            }
        }

        private double idf(String term) {
            int n = postings.get(term).size();
            int total = lengths.size();
            return Math.log(1 + (total - n + 0.5) / (n + 0.5));
        }

        public List<Hit> search(String query, int topK) {
            List<Hit> result = new ArrayList<>();
            if (lengths.isEmpty()) return result;
            double sum = 0;
            for (int len : lengths.values()) sum += len;
            double avgLen = sum / lengths.size();
            Map<String, Double> scores = new HashMap<>();
            for (String term : new HashSet<>(analyze(query))) {
                Map<String, Integer> docs = postings.get(term);
                if (docs == null) continue;
                double idf = idf(term);
                for (Map.Entry<String, Integer> e : docs.entrySet()) {
                    double tf = e.getValue();
                    double norm = 1 - b + b * lengths.get(e.getKey()) / avgLen;
                    scores.merge(e.getKey(), idf * tf * (k1 + 1) / (tf + k1 * norm), Double::sum);
                }
            }
            for (Map.Entry<String, Double> e : scores.entrySet()) result.add(new Hit(e.getKey(), e.getValue()));
            result.sort((x, y) -> {
                int c = Double.compare(y.score, x.score);
                return c != 0 ? c : x.docId.compareTo(y.docId);
            });
            return result.size() > topK ? new ArrayList<>(result.subList(0, topK)) : result;
        }

        public List<Hit> search(String query) { return search(query, 10); }
    }

    static void expectEquals(Object expected, Object actual) {
        if (!expected.equals(actual)) throw new AssertionError("expected " + expected + " but was " + actual);
    }

    public static void main(String[] a) {
        InvertedIndex idx = new InvertedIndex();
        idx.add("d1", "Searching the logs for errors");
        idx.add("d2", "Cooking pasta at home");
        List<Hit> hits = idx.search("search error");
        expectEquals(1, hits.size());
        expectEquals("d1", hits.get(0).docId);
        System.out.println("SearchInvertedIndex ok");
    }
}
