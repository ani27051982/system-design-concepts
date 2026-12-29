import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.DoubleSupplier;

/**
 * Mini observability toolkit: tracer (trace/span ids, parent links), structured logger with
 * a correlation id, counters, and a histogram with exact nearest-rank percentiles.
 *
 * Production note: use OpenTelemetry with cross-process context propagation, sampling and
 * streaming histograms (HDR, t-digest). The span stack here is per tracer, not per thread.
 */
public class Observability {

    public static class Span {
        public final String name;
        public final String traceId;
        public final String spanId;
        public final String parentId;
        public final double start;
        private Double end;

        Span(String name, String traceId, String spanId, String parentId, double start) {
            this.name = name; this.traceId = traceId; this.spanId = spanId;
            this.parentId = parentId; this.start = start;
        }

        public double duration() {
            if (end == null) throw new IllegalStateException("span " + name + " is still open");
            return end - start;
        }
    }

    public static class Tracer {
        private final DoubleSupplier clock;
        private final List<Span> stack = new ArrayList<>();
        public final List<Span> finished = new ArrayList<>();
        private int traceSeq = 0;
        private int spanSeq = 0;

        public Tracer(DoubleSupplier clock) { this.clock = clock; }

        public Span current() { return stack.isEmpty() ? null : stack.get(stack.size() - 1); }

        public Span start(String name) {
            Span parent = current();
            String trace = parent != null ? parent.traceId : "trace-" + (++traceSeq);
            Span s = new Span(name, trace, "span-" + (++spanSeq),
                    parent != null ? parent.spanId : null, clock.getAsDouble());
            stack.add(s);
            return s;
        }

        public void end(Span s) {
            if (current() != s) throw new IllegalStateException("spans must end in LIFO order");
            s.end = clock.getAsDouble();
            stack.remove(stack.size() - 1);
            finished.add(s);
        }
    }

    public static class StructuredLogger {
        private final Tracer tracer;
        private final DoubleSupplier clock;
        public final List<Map<String, Object>> records = new ArrayList<>();

        public StructuredLogger(Tracer tracer, DoubleSupplier clock) {
            this.tracer = tracer; this.clock = clock;
        }

        public Map<String, Object> log(String level, String message, Map<String, Object> fields) {
            Span cur = tracer.current();
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("ts", clock.getAsDouble());
            r.put("level", level);
            r.put("message", message);
            r.put("correlation_id", cur == null ? null : cur.traceId);
            r.putAll(fields);
            records.add(r);
            return r;
        }

        public Map<String, Object> log(String level, String message) {
            return log(level, message, new HashMap<>());
        }
    }

    public static class Counter {
        private long value;
        public void inc(long n) {
            if (n < 0) throw new IllegalArgumentException("counters only go up");
            value += n;
        }
        public void inc() { inc(1); }
        public long value() { return value; }
    }

    public static class Histogram {
        private final List<Double> samples = new ArrayList<>();

        public void observe(double v) { samples.add(v); }
        public int count() { return samples.size(); }

        /** Exact nearest-rank percentile. */
        public double percentile(double p) {
            if (samples.isEmpty()) throw new IllegalStateException("no samples");
            if (p <= 0 || p > 100) throw new IllegalArgumentException("p must be in (0, 100]");
            List<Double> sorted = new ArrayList<>(samples);
            Collections.sort(sorted);
            // 16.1% of 1000 samples is computed as 161.00000000000003: do not round that up to 162
            int rank = (int) Math.ceil(p * sorted.size() / 100.0 - 1e-9);
            return sorted.get(Math.max(rank, 1) - 1);
        }
    }

    public static class Metrics {
        private final Map<String, Counter> counters = new HashMap<>();
        private final Map<String, Histogram> histograms = new HashMap<>();
        public Counter counter(String name) { return counters.computeIfAbsent(name, k -> new Counter()); }
        public Histogram histogram(String name) { return histograms.computeIfAbsent(name, k -> new Histogram()); }
    }

    static void expectEquals(Object expected, Object actual) {
        if (!expected.equals(actual)) throw new AssertionError("expected " + expected + " but was " + actual);
    }

    public static void main(String[] a) {
        double[] t = {0};
        Tracer tr = new Tracer(() -> t[0]);
        StructuredLogger lg = new StructuredLogger(tr, () -> t[0]);
        Span root = tr.start("request");
        Span db = tr.start("db");
        t[0] += 0.25;
        lg.log("INFO", "query done");
        tr.end(db);
        tr.end(root);
        expectEquals(root.spanId, db.parentId);
        expectEquals("trace-1", lg.records.get(0).get("correlation_id"));
        System.out.println("Observability ok");
    }
}
