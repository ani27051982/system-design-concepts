import pytest

import circuit_breaker as cbm


class Clock:
    def __init__(self) -> None:
        self.t = 0.0

    def __call__(self) -> float:
        return self.t


class Dep:
    def __init__(self) -> None:
        self.calls = 0
        self.fail = True

    def __call__(self) -> str:
        self.calls += 1
        if self.fail:
            raise RuntimeError("down")
        return "ok"


def trip(b, dep, n):
    for _ in range(n):
        with pytest.raises(RuntimeError):
            b.call(dep)


def test_starts_closed_and_passes_calls():
    b = cbm.CircuitBreaker(3, 10, Clock())
    dep = Dep()
    dep.fail = False
    assert b.state == cbm.CLOSED
    assert b.call(dep) == "ok"


def test_opens_after_threshold_failures():
    b = cbm.CircuitBreaker(3, 10, Clock())
    dep = Dep()
    trip(b, dep, 2)
    assert b.state == cbm.CLOSED
    trip(b, dep, 1)
    assert b.state == cbm.OPEN


def test_success_resets_consecutive_failures():
    b = cbm.CircuitBreaker(3, 10, Clock())
    dep = Dep()
    trip(b, dep, 2)
    dep.fail = False
    b.call(dep)
    dep.fail = True
    trip(b, dep, 2)
    assert b.state == cbm.CLOSED


def test_open_circuit_never_calls_dependency():
    b = cbm.CircuitBreaker(2, 10, Clock())
    dep = Dep()
    trip(b, dep, 2)
    assert dep.calls == 2
    for _ in range(5):
        with pytest.raises(cbm.CircuitOpenError):
            b.call(dep)
    assert dep.calls == 2
    assert b.rejected == 5


def test_half_open_after_cooldown_and_success_closes():
    c = Clock()
    b = cbm.CircuitBreaker(2, 10, c)
    dep = Dep()
    trip(b, dep, 2)
    c.t = 9.99
    assert b.state == cbm.OPEN
    c.t = 10.0
    assert b.state == cbm.HALF_OPEN
    dep.fail = False
    assert b.call(dep) == "ok"
    assert b.state == cbm.CLOSED
    assert dep.calls == 3


def test_failed_probe_reopens_and_restarts_cooldown():
    c = Clock()
    b = cbm.CircuitBreaker(2, 10, c)
    dep = Dep()
    trip(b, dep, 2)
    c.t = 10.0
    trip(b, dep, 1)  # the probe fails
    assert b.state == cbm.OPEN
    c.t = 19.0
    assert b.state == cbm.OPEN  # cooldown restarted at t=10
    c.t = 20.0
    assert b.state == cbm.HALF_OPEN


def test_half_open_limits_probe_calls():
    c = Clock()
    b = cbm.CircuitBreaker(1, 5, c, probe_limit=1)
    dep = Dep()
    trip(b, dep, 1)
    c.t = 5.0
    inner = []

    def probe() -> str:
        # while the probe is in flight, a second caller is rejected
        with pytest.raises(cbm.CircuitOpenError):
            b.call(dep)
        inner.append(1)
        return "ok"

    assert b.call(probe) == "ok"
    assert inner == [1]
    assert dep.calls == 1


def test_fallback_when_open_and_on_failure():
    b = cbm.CircuitBreaker(2, 10, Clock())
    dep = Dep()
    assert b.call(dep, fallback=lambda: "cached") == "cached"  # failure -> fallback
    assert b.call(dep, fallback=lambda: "cached") == "cached"
    assert b.state == cbm.OPEN
    calls = dep.calls
    assert b.call(dep, fallback=lambda: "cached") == "cached"  # open -> fallback
    assert dep.calls == calls


def test_invalid_config():
    with pytest.raises(ValueError):
        cbm.CircuitBreaker(0, 1, Clock())
    with pytest.raises(ValueError):
        cbm.CircuitBreaker(1, -1, Clock())


@pytest.mark.parametrize("closed_first", [True, False])
def test_interrupted_call_gives_the_probe_slot_back(closed_first):
    now = [0.0]
    cb = cbm.CircuitBreaker(1, 10.0, lambda: now[0])

    def interrupted():
        raise KeyboardInterrupt

    def down():
        raise RuntimeError("down")

    if not closed_first:
        with pytest.raises(RuntimeError):
            cb.call(down)
        now[0] = 10.0
        assert cb.state == cbm.HALF_OPEN
    with pytest.raises(KeyboardInterrupt):
        cb.call(interrupted)
    assert cb.call(lambda: "up") == "up"  # not rejected
    assert cb.state == cbm.CLOSED
