"""Circuit breaker: closed -> open -> half-open state machine around a dependency.

What it is: after ``failure_threshold`` consecutive failures the breaker opens and
rejects calls immediately (never touching the dependency). After ``cooldown``
seconds it goes half-open and lets up to ``probe_limit`` probe calls through; a
successful probe closes the circuit, a failed probe re-opens it. An optional
fallback supplies a degraded answer when the call is rejected or fails.

Production note: add thread safety, count failures in a rolling window or by
error rate rather than only consecutively, ignore client errors (4xx), export
state-change metrics, and keep one breaker per dependency/endpoint.
"""
from typing import Callable, Optional, TypeVar

T = TypeVar("T")

CLOSED = "closed"
OPEN = "open"
HALF_OPEN = "half_open"


class CircuitOpenError(Exception):
    """Raised when a call is rejected because the circuit is open."""


class CircuitBreaker:
    def __init__(self, failure_threshold: int, cooldown: float,
                 clock: Callable[[], float], probe_limit: int = 1) -> None:
        if failure_threshold <= 0 or probe_limit <= 0 or cooldown < 0:
            raise ValueError("invalid breaker configuration")
        self.failure_threshold = failure_threshold
        self.cooldown = cooldown
        self.probe_limit = probe_limit
        self._clock = clock
        self._state = CLOSED
        self._failures = 0
        self._opened_at = 0.0
        self._probes_in_flight = 0
        self.rejected = 0

    @property
    def state(self) -> str:
        if self._state == OPEN and self._clock() - self._opened_at >= self.cooldown:
            self._state = HALF_OPEN
            self._probes_in_flight = 0
        return self._state

    def _trip(self) -> None:
        self._state = OPEN
        self._opened_at = self._clock()
        self._failures = 0
        self._probes_in_flight = 0

    def call(self, fn: Callable[[], T], fallback: Optional[Callable[[], T]] = None) -> T:
        state = self.state
        if state == OPEN or (state == HALF_OPEN and self._probes_in_flight >= self.probe_limit):
            self.rejected += 1
            if fallback is not None:
                return fallback()
            raise CircuitOpenError("circuit is open")
        is_probe = state == HALF_OPEN
        if is_probe:
            self._probes_in_flight += 1
        try:
            result = fn()
        except Exception:
            if is_probe:
                self._trip()
            else:
                self._failures += 1
                if self._failures >= self.failure_threshold:
                    self._trip()
            if fallback is not None:
                return fallback()
            raise
        except BaseException:
            # cancelled or interrupted: no verdict on the dependency, but the probe
            # slot must be given back or the breaker would reject calls for ever
            if is_probe:
                self._probes_in_flight = max(0, self._probes_in_flight - 1)
            raise
        if is_probe:
            self._state = CLOSED
            self._probes_in_flight = 0
        self._failures = 0
        return result


if __name__ == "__main__":
    now = [0.0]
    cb = CircuitBreaker(2, 10.0, lambda: now[0])

    def boom() -> int:
        raise RuntimeError("down")

    for _ in range(2):
        try:
            cb.call(boom)
        except RuntimeError:
            pass
    assert cb.state == OPEN
    now[0] = 10.0
    assert cb.state == HALF_OPEN
    assert cb.call(lambda: 1) == 1 and cb.state == CLOSED
    print("circuit_breaker ok")
