"""Rate limiting: token bucket and sliding-window-log limiters with per-client limits.

What it is: two classic algorithms that decide whether a request may proceed.
The token bucket allows bursts up to ``capacity`` and refills at ``refill_rate``
tokens/second. The sliding-window log remembers each accepted timestamp and
allows at most ``limit`` requests in any trailing ``window`` seconds.

Production note: keep the state in a shared store (e.g. Redis with a Lua script
so check-and-update is atomic), add locking if used from threads, evict idle
clients, and return Retry-After / RateLimit headers to callers.
"""
from collections import deque
from typing import Callable, Deque, Dict


class TokenBucket:
    def __init__(self, capacity: float, refill_rate: float, clock: Callable[[], float]) -> None:
        if capacity <= 0 or refill_rate <= 0:
            raise ValueError("capacity and refill_rate must be positive")
        self.capacity = float(capacity)
        self.refill_rate = float(refill_rate)
        self._clock = clock
        self._tokens = float(capacity)
        self._last = clock()

    def _refill(self) -> None:
        # A clock that steps back must not refill the same second twice, so _last never goes back.
        now = max(self._clock(), self._last)
        self._tokens = min(self.capacity, self._tokens + (now - self._last) * self.refill_rate)
        self._last = now

    def allow(self, cost: float = 1.0) -> bool:
        if cost <= 0:
            raise ValueError("cost must be positive")
        self._refill()
        if self._tokens >= cost:
            self._tokens -= cost
            return True
        return False

    @property
    def tokens(self) -> float:
        self._refill()
        return self._tokens


class SlidingWindowLog:
    def __init__(self, limit: int, window: float, clock: Callable[[], float]) -> None:
        if limit <= 0 or window <= 0:
            raise ValueError("limit and window must be positive")
        self.limit = limit
        self.window = float(window)
        self._clock = clock
        self._log: Deque[float] = deque()

    def allow(self) -> bool:
        now = self._clock()
        # An entry at time t covers [t, t + window); at exactly t + window it has expired.
        while self._log and self._log[0] <= now - self.window:
            self._log.popleft()
        if len(self._log) < self.limit:
            self._log.append(now)
            return True
        return False

    def retry_after(self) -> float:
        """Seconds until a slot frees up (0 if a request would be allowed now)."""
        now = self._clock()
        live = [t for t in self._log if t > now - self.window]
        if len(live) < self.limit:
            return 0.0
        return live[0] + self.window - now


class PerClientLimiter:
    """One independent limiter per client id, created lazily from a factory."""

    def __init__(self, factory: Callable[[], object]) -> None:
        self._factory = factory
        self._limiters: Dict[str, object] = {}

    def allow(self, client_id: str) -> bool:
        limiter = self._limiters.get(client_id)
        if limiter is None:
            limiter = self._factory()
            self._limiters[client_id] = limiter
        return limiter.allow()  # type: ignore[attr-defined]

    def clients(self) -> int:
        return len(self._limiters)


if __name__ == "__main__":
    t = [0.0]
    bucket = TokenBucket(3, 1, lambda: t[0])
    assert [bucket.allow() for _ in range(4)] == [True, True, True, False]
    t[0] = 2.0
    assert bucket.allow() and bucket.allow() and not bucket.allow()
    log = SlidingWindowLog(2, 10, lambda: t[0])
    assert log.allow() and log.allow() and not log.allow()
    print("rate_limiting ok")
