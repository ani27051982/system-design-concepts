import static org.junit.jupiter.api.Assertions.*;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ObservabilityTest {
    double now;
    Observability.Tracer tracer;

    @BeforeEach
    void setUp() {
        now = 100.0;
        tracer = new Observability.Tracer(() -> now);
    }

    @Test
    void parentAndChildSpanLinks() {
        Observability.Span root = tracer.start("request");
        Observability.Span child = tracer.start("db");
        Observability.Span grand = tracer.start("sql");
        tracer.end(grand);
        tracer.end(child);
        tracer.end(root);
        assertNull(root.parentId);
        assertEquals(root.spanId, child.parentId);
        assertEquals(child.spanId, grand.parentId);
        assertNotEquals(root.spanId, child.spanId);
        assertNotEquals(child.spanId, grand.spanId);
    }

    @Test
    void oneTraceIdPerRequest() {
        Observability.Span a = tracer.start("r1");
        Observability.Span ac = tracer.start("c1");
        tracer.end(ac);
        tracer.end(a);
        Observability.Span b = tracer.start("r2");
        Observability.Span bc = tracer.start("c2");
        tracer.end(bc);
        tracer.end(b);
        assertEquals(a.traceId, ac.traceId);
        assertEquals(b.traceId, bc.traceId);
        assertNotEquals(a.traceId, b.traceId);
    }

    @Test
    void durationsComeFromInjectedClock() {
        Observability.Span outer = tracer.start("outer");
        now += 1.0;
        Observability.Span inner = tracer.start("inner");
        now += 0.5;
        tracer.end(inner);
        now += 0.25;
        tracer.end(outer);
        assertEquals(0.5, inner.duration(), 1e-9);
        assertEquals(1.75, outer.duration(), 1e-9);
    }

    @Test
    void openSpanHasNoDuration() {
        Observability.Span s = tracer.start("x");
        assertThrows(IllegalStateException.class, s::duration);
    }

    @Test
    void spansMustEndInLifoOrder() {
        Observability.Span outer = tracer.start("outer");
        tracer.start("inner");
        assertThrows(IllegalStateException.class, () -> tracer.end(outer));
    }

    @Test
    void loggerStampsCorrelationId() {
        Observability.StructuredLogger lg = new Observability.StructuredLogger(tracer, () -> now);
        Observability.Span r1 = tracer.start("r1");
        Observability.Span child = tracer.start("child");
        Map<String, Object> f = new HashMap<>();
        f.put("user", "u1");
        lg.log("INFO", "inside child", f);
        tracer.end(child);
        tracer.end(r1);
        Observability.Span r2 = tracer.start("r2");
        lg.log("WARN", "second request");
        tracer.end(r2);
        lg.log("INFO", "outside any request");
        assertEquals(r1.traceId, lg.records.get(0).get("correlation_id"));
        assertEquals("u1", lg.records.get(0).get("user"));
        assertEquals(100.0, (Double) lg.records.get(0).get("ts"), 1e-9);
        assertEquals(r2.traceId, lg.records.get(1).get("correlation_id"));
        assertEquals("WARN", lg.records.get(1).get("level"));
        assertNull(lg.records.get(2).get("correlation_id"));
    }

    @Test
    void exactPercentilesOnKnownList() {
        Observability.Histogram h = new Observability.Histogram();
        for (int v = 100; v >= 1; v--) h.observe(v);
        assertEquals(50.0, h.percentile(50), 1e-9);
        assertEquals(95.0, h.percentile(95), 1e-9);
        assertEquals(99.0, h.percentile(99), 1e-9);
        assertEquals(100.0, h.percentile(100), 1e-9);
    }

    @Test
    void percentileSmallSampleNearestRank() {
        Observability.Histogram h = new Observability.Histogram();
        for (double v : new double[] {15, 20, 35, 40, 50}) h.observe(v);
        assertEquals(20.0, h.percentile(30), 1e-9);
        assertEquals(20.0, h.percentile(40), 1e-9);
        assertEquals(35.0, h.percentile(50), 1e-9);
        assertEquals(50.0, h.percentile(99), 1e-9);
    }

    @Test
    void percentileErrors() {
        Observability.Histogram h = new Observability.Histogram();
        assertThrows(IllegalStateException.class, () -> h.percentile(50));
        h.observe(1);
        assertThrows(IllegalArgumentException.class, () -> h.percentile(0));
        assertThrows(IllegalArgumentException.class, () -> h.percentile(101));
    }

    @Test
    void counterAndRegistry() {
        Observability.Metrics m = new Observability.Metrics();
        m.counter("requests").inc();
        m.counter("requests").inc(4);
        assertEquals(5, m.counter("requests").value());
        assertThrows(IllegalArgumentException.class, () -> m.counter("requests").inc(-1));
        m.histogram("lat").observe(0.2);
        assertEquals(1, m.histogram("lat").count());
    }

    @Test
    void expectEqualsThrowsOnMismatchOnly() {
        Observability.expectEquals("a", "a");
        AssertionError e = assertThrows(AssertionError.class, () -> Observability.expectEquals("a", "b"));
        assertTrue(e.getMessage().contains("expected a but was b"));
        assertThrows(AssertionError.class, () -> Observability.expectEquals("a", null));
    }

    @Test
    void currentIsNullWhenNoSpanOpenAndNewTraceAfterwards() {
        assertNull(tracer.current());
        Observability.Span s = tracer.start("x");
        assertSame(s, tracer.current());
        tracer.end(s);
        assertNull(tracer.current());
        assertEquals(1, tracer.finished.size());
        assertSame(s, tracer.finished.get(0));
        assertNotNull(new Observability());
    }

    @Test
    void mainPrintsOk() {
        java.io.PrintStream old = System.out;
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        System.setOut(new java.io.PrintStream(bos));
        try {
            Observability.main(new String[0]);
        } finally {
            System.setOut(old);
        }
        assertTrue(bos.toString().contains("Observability ok"));
    }

    @Test
    void percentileIsNotPushedUpByRounding() {
        Observability.Histogram h = new Observability.Histogram();
        for (int v = 1; v <= 1000; v++) h.observe(v);
        assertEquals(161, h.percentile(16.1));
        assertEquals(999, h.percentile(99.9));
        assertEquals(1, h.percentile(1e-12));
    }
}
