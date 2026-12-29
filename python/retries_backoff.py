"""Retries with exponential backoff, cap, full jitter, and a retry budget.

What it is: ``backoff_delay`` computes min(cap, base * 2**attempt); with full
jitter the actual sleep is uniform in [0, that value] so clients de-synchronise
instead of stampeding. ``Retrier`` retries only errors classified as retryable
(non-retryable ones surface immediately) and consults a ``RetryBudget`` so
retries cannot multiply load during a long outage.

Production note: use a real sleep/async timer, respect Retry-After and an
overall deadline, make sure the operation is idempotent, and share the budget
per downstream across all callers (a token bucket fed by successful calls).
"""
from typing import Callable, List, Optional, Tuple, Type, TypeVar

T = TypeVar("T")


class RetryableError(Exception):
    """A transient failure (timeout, 503, connection reset)."""


class NonRetryableError(Exception):
    """A permanent failure (400, validation, auth)."""


class RetriesExhausted(Exception):
    def __init__(self, attempts: int, last: Exception) -> None:
        super().__init__("gave up after %d attempts: %s" % (attempts, last))
        self.attempts = attempts
        self.last = last


def backoff_delay(attempt: int, base: float, cap: float,
                  jitter: bool = False, rand: Optional[Callable[[], float]] = None) -> float:
    """Delay before retry number ``attempt`` (0 = first retry)."""
    if attempt < 0 or base <= 0 or cap <= 0:
        raise ValueError("attempt must be >= 0 and base/cap positive")
    ceiling = min(cap, base * (2 ** min(attempt, 62)))
    if not jitter:
        return ceiling
    if rand is None:
        raise ValueError("jitter requires a random source")
    return rand() * ceiling


class RetryBudget:
    """Allows at most ``ratio`` retries per successful call, plus a small burst."""

    def __init__(self, ratio: float = 0.1, initial: float = 10.0, maximum: float = 10.0) -> None:
        self.ratio = ratio
        self.maximum = maximum
        self.tokens = min(initial, maximum)

    def record_success(self) -> None:
        self.tokens = min(self.maximum, self.tokens + self.ratio)

    def try_spend(self) -> bool:
        # ten successes at ratio 0.1 add up to 0.9999999999999999, not to 1.0
        if self.tokens >= 1.0 - 1e-9:
            self.tokens = max(0.0, self.tokens - 1.0)
            return True
        return False


class Retrier:
    def __init__(self, max_attempts: int, base: float, cap: float,
                 rand: Callable[[], float], sleep: Callable[[float], None],
                 retryable: Tuple[Type[BaseException], ...] = (RetryableError,),
                 budget: Optional[RetryBudget] = None, jitter: bool = True) -> None:
        if max_attempts < 1:
            raise ValueError("max_attempts must be >= 1")
        self.max_attempts = max_attempts
        self.base = base
        self.cap = cap
        self.rand = rand
        self.sleep = sleep
        self.retryable = retryable
        self.budget = budget
        self.jitter = jitter
        self.delays: List[float] = []

    def run(self, fn: Callable[[], T]) -> T:
        attempt = 0
        while True:
            try:
                result = fn()
            except self.retryable as exc:
                attempt += 1
                if attempt >= self.max_attempts:
                    raise RetriesExhausted(attempt, exc)
                if self.budget is not None and not self.budget.try_spend():
                    raise RetriesExhausted(attempt, exc)
                delay = backoff_delay(attempt - 1, self.base, self.cap, self.jitter, self.rand)
                self.delays.append(delay)
                self.sleep(delay)
                continue
            if self.budget is not None:
                self.budget.record_success()
            return result


if __name__ == "__main__":
    assert [backoff_delay(i, 1, 10) for i in range(6)] == [1, 2, 4, 8, 10, 10]
    slept: List[float] = []
    state = {"n": 0}

    def flaky() -> str:
        state["n"] += 1
        if state["n"] < 3:
            raise RetryableError("503")
        return "done"

    r = Retrier(5, 1, 10, lambda: 1.0, slept.append, jitter=False)
    assert r.run(flaky) == "done" and slept == [1, 2]
    print("retries_backoff ok")
