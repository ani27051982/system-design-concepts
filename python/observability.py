"""Mini observability toolkit: tracing, structured logging and metrics.

What it is: the three pillars in miniature. A tracer creates spans with a trace
id (one per request), span ids and parent links, timed by an injected clock. A
structured logger emits JSON-like records stamped with the current trace id as
a correlation id, so logs and traces join up. Metrics provide a counter and a
histogram that reports exact percentiles (nearest-rank) from every sample.

Production note: real systems use OpenTelemetry with context propagation across
processes (traceparent header), sampling, and bucketed or streaming histograms
(HDR, t-digest) because keeping every sample does not scale. The current-span
stack here is per-tracer, not per-thread or async task.
"""
import itertools
import math
import time
from contextlib import contextmanager
from typing import Any, Callable, Dict, Iterator, List, Optional


class Span:
    def __init__(self, name: str, trace_id: str, span_id: str,
                 parent_id: Optional[str], start: float) -> None:
        self.name = name
        self.trace_id = trace_id
        self.span_id = span_id
        self.parent_id = parent_id
        self.start = start
        self.end: Optional[float] = None

    @property
    def duration(self) -> float:
        if self.end is None:
            raise ValueError("span %s is still open" % self.name)
        return self.end - self.start


class Tracer:
    def __init__(self, clock: Callable[[], float] = time.time) -> None:
        self._clock = clock
        self._stack: List[Span] = []
        self.finished: List[Span] = []
        self._trace_seq = itertools.count(1)
        self._span_seq = itertools.count(1)

    def current(self) -> Optional[Span]:
        return self._stack[-1] if self._stack else None

    @contextmanager
    def span(self, name: str) -> Iterator[Span]:
        parent = self.current()
        trace_id = parent.trace_id if parent else "trace-%d" % next(self._trace_seq)
        s = Span(name, trace_id, "span-%d" % next(self._span_seq),
                 parent.span_id if parent else None, self._clock())
        self._stack.append(s)
        try:
            yield s
        finally:
            s.end = self._clock()
            self._stack.pop()
            self.finished.append(s)


class StructuredLogger:
    def __init__(self, tracer: Tracer, clock: Callable[[], float] = time.time) -> None:
        self._tracer = tracer
        self._clock = clock
        self.records: List[Dict[str, Any]] = []

    def log(self, level: str, message: str, **fields: Any) -> Dict[str, Any]:
        cur = self._tracer.current()
        record: Dict[str, Any] = {"ts": self._clock(), "level": level, "message": message,
                                  "correlation_id": cur.trace_id if cur else None}
        record.update(fields)
        self.records.append(record)
        return record


class Counter:
    def __init__(self) -> None:
        self.value = 0

    def inc(self, n: int = 1) -> None:
        if n < 0:
            raise ValueError("counters only go up")
        self.value += n


class Histogram:
    def __init__(self) -> None:
        self._samples: List[float] = []

    def observe(self, v: float) -> None:
        self._samples.append(v)

    @property
    def count(self) -> int:
        return len(self._samples)

    def percentile(self, p: float) -> float:
        """Exact nearest-rank percentile: smallest sample covering p% of the data."""
        if not self._samples:
            raise ValueError("no samples")
        if not 0 < p <= 100:
            raise ValueError("p must be in (0, 100]")
        ordered = sorted(self._samples)
        # 16.1% of 1000 samples is computed as 161.00000000000003: do not round that up to 162
        rank = max(1, math.ceil(p * len(ordered) / 100.0 - 1e-9))
        return ordered[rank - 1]


class Metrics:
    def __init__(self) -> None:
        self._counters: Dict[str, Counter] = {}
        self._histograms: Dict[str, Histogram] = {}

    def counter(self, name: str) -> Counter:
        return self._counters.setdefault(name, Counter())

    def histogram(self, name: str) -> Histogram:
        return self._histograms.setdefault(name, Histogram())


if __name__ == "__main__":
    t = [0.0]
    tr = Tracer(clock=lambda: t[0])
    lg = StructuredLogger(tr, clock=lambda: t[0])
    with tr.span("request"):
        with tr.span("db"):
            t[0] += 0.25
            lg.log("INFO", "query done")
    assert tr.finished[0].parent_id == tr.finished[1].span_id
    assert lg.records[0]["correlation_id"] == "trace-1"
    print("observability ok")
