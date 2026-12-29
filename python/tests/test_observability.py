import pytest

from observability import Histogram, Metrics, StructuredLogger, Tracer


class Clock:
    def __init__(self):
        self.t = 100.0

    def __call__(self):
        return self.t


def test_parent_and_child_span_links():
    c = Clock()
    tr = Tracer(clock=c)
    with tr.span("request") as root:
        with tr.span("db") as child:
            with tr.span("sql") as grand:
                pass
    assert root.parent_id is None
    assert child.parent_id == root.span_id
    assert grand.parent_id == child.span_id
    assert len({root.span_id, child.span_id, grand.span_id}) == 3


def test_one_trace_id_per_request():
    tr = Tracer(clock=Clock())
    with tr.span("r1") as a:
        with tr.span("c1") as a_child:
            pass
    with tr.span("r2") as b:
        with tr.span("c2") as b_child:
            pass
    assert a.trace_id == a_child.trace_id
    assert b.trace_id == b_child.trace_id
    assert a.trace_id != b.trace_id


def test_durations_come_from_injected_clock():
    c = Clock()
    tr = Tracer(clock=c)
    with tr.span("outer") as outer:
        c.t += 1.0
        with tr.span("inner") as inner:
            c.t += 0.5
        c.t += 0.25
    assert inner.duration == 0.5
    assert outer.duration == 1.75


def test_open_span_has_no_duration():
    tr = Tracer(clock=Clock())
    with tr.span("x") as s:
        with pytest.raises(ValueError):
            s.duration


def test_span_finished_even_when_body_raises_and_stack_unwinds():
    tr = Tracer(clock=Clock())
    with pytest.raises(RuntimeError):
        with tr.span("boom"):
            raise RuntimeError("x")
    assert tr.current() is None
    assert [s.name for s in tr.finished] == ["boom"]


def test_logger_stamps_correlation_id_of_current_trace():
    c = Clock()
    tr = Tracer(clock=c)
    lg = StructuredLogger(tr, clock=c)
    with tr.span("r1") as r1:
        with tr.span("child"):
            lg.log("INFO", "inside child", user="u1")
    with tr.span("r2") as r2:
        lg.log("WARN", "second request")
    lg.log("INFO", "outside any request")
    assert lg.records[0]["correlation_id"] == r1.trace_id
    assert lg.records[0]["user"] == "u1"
    assert lg.records[0]["ts"] == 100.0
    assert lg.records[1]["correlation_id"] == r2.trace_id
    assert lg.records[1]["level"] == "WARN"
    assert lg.records[2]["correlation_id"] is None


def test_exact_percentiles_on_known_list():
    h = Histogram()
    for v in range(100, 0, -1):  # 100..1 inserted unsorted
        h.observe(v)
    assert h.percentile(50) == 50
    assert h.percentile(95) == 95
    assert h.percentile(99) == 99
    assert h.percentile(100) == 100


def test_percentile_small_sample_nearest_rank():
    h = Histogram()
    for v in [15, 20, 35, 40, 50]:
        h.observe(v)
    assert h.percentile(30) == 20
    assert h.percentile(40) == 20
    assert h.percentile(50) == 35
    assert h.percentile(99) == 50


def test_percentile_errors():
    h = Histogram()
    with pytest.raises(ValueError):
        h.percentile(50)
    h.observe(1)
    with pytest.raises(ValueError):
        h.percentile(0)
    with pytest.raises(ValueError):
        h.percentile(101)


def test_counter_and_metrics_registry():
    m = Metrics()
    m.counter("requests").inc()
    m.counter("requests").inc(4)
    assert m.counter("requests").value == 5
    with pytest.raises(ValueError):
        m.counter("requests").inc(-1)
    m.histogram("lat").observe(0.2)
    assert m.histogram("lat").count == 1


def test_span_durations_feed_histogram():
    c = Clock()
    tr = Tracer(clock=c)
    h = Histogram()
    for d in (0.1, 0.2, 0.3, 0.4):
        with tr.span("req") as s:
            c.t += d
        h.observe(s.duration)
    assert h.percentile(50) == pytest.approx(0.2)
    assert h.percentile(99) == pytest.approx(0.4)


def test_percentile_is_not_pushed_up_by_rounding():
    h = Histogram()
    for v in range(1, 1001):
        h.observe(v)
    assert h.percentile(16.1) == 161
    assert h.percentile(99.9) == 999
    assert h.percentile(1e-12) == 1
