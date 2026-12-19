# 23. Observability: Traces, Logs and Metrics

Observability lets you ask questions about a running system from the outside. A tracer gives each request a trace id and each unit of work a span with a parent link and a duration, so you can see where time went. A structured logger stamps every record with the current trace id as a correlation id, joining logs to traces. Metrics aggregate: counters for totals and histograms for latency percentiles, which are computed here exactly from every sample (nearest rank).

```mermaid
flowchart LR
    R["Request"] --> S1["Span: request"]
    S1 --> S2["Span: db query"]
    S1 --> L["Structured log"]
    S2 --> L
    L -->|"correlation_id = trace_id"| T["Trace view"]
    S1 -->|"duration"| H["Histogram"]
    H --> P["p50, p95, p99"]
```

## Tradeoffs

- Traces answer where time went in one request, logs answer what happened, metrics answer how the fleet is doing; none replaces the others.
- Tracing every request is costly; real systems sample, which risks missing rare slow requests unless sampling is tail-based.
- Keeping every sample gives exact percentiles but does not scale; bucketed or sketch histograms trade accuracy for bounded memory.
- High-cardinality labels (user id as a metric label) explode metric storage; put them in logs and traces instead.
- Averages hide tail latency; p99 is what your unluckiest users feel.

## Interview angle

- Why track p99 rather than the average, and why can you not average percentiles across hosts?
- How does a trace id propagate across service boundaries?
- How do you debug one slow request across ten services?
- What would you alert on: causes or symptoms? Mention SLOs and burn rate.

## In the wild

OpenTelemetry is the widely adopted vendor-neutral standard for traces, metrics and logs, and Google's Dapper paper described the span and trace model that Zipkin and Jaeger follow. The W3C Trace Context `traceparent` header carries trace ids between services.

## Code

- [Python implementation](../../python/observability.py)
- [Python tests](../../python/tests/test_observability.py)
- [Java implementation](../../java/src/main/java/Observability.java)
- [Java tests](../../java/src/test/java/ObservabilityTest.java)

## Run

```bash
# Python tests (from the repo root)
cd python && python3 -m pytest -q tests/test_observability.py && python3 observability.py && cd ..

# Java tests (needs Java 17+ and Maven)
cd java && mvn -q test -Dtest=ObservabilityTest && cd ..

# Java demo without Maven
mkdir -p out && javac -d out java/src/main/java/Observability.java && java -cp out Observability
```
