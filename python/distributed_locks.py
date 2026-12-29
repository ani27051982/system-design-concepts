"""Lease-based distributed lock service with fencing tokens.

What it is: a lock service hands out time-limited leases. Every grant carries a
strictly increasing fencing token. A lease can expire while its holder is paused
(GC, network stall) and still believes it owns the lock, so the protected
resource must remember the highest token it has seen and reject lower ones.
The lease alone is not enough; the fencing token is what makes it safe.

Production note: a real lock service (ZooKeeper, etcd, Chubby) replicates its
state with consensus, uses monotonic clocks, and persists the token counter.
This is a single in-memory process with an injectable clock.
"""
import time
from typing import Callable, Dict, List, NamedTuple, Optional, Tuple


class Lease(NamedTuple):
    name: str
    owner: str
    token: int
    expires_at: float


class StaleTokenError(Exception):
    """The resource saw a newer fencing token and refuses this write."""


class LockService:
    def __init__(self, clock: Callable[[], float] = time.monotonic,
                 default_ttl: float = 10.0) -> None:
        self._clock = clock
        self._default_ttl = default_ttl
        self._leases: Dict[str, Lease] = {}
        self._next_token: Dict[str, int] = {}

    def _live(self, name: str) -> Optional[Lease]:
        lease = self._leases.get(name)
        if lease is not None and self._clock() < lease.expires_at:
            return lease
        return None

    def acquire(self, name: str, owner: str, ttl: Optional[float] = None) -> Optional[Lease]:
        """Return a new lease, or None while a live lease exists (your own included)."""
        if self._live(name) is not None:
            return None
        ttl = self._default_ttl if ttl is None else ttl
        if ttl <= 0:
            raise ValueError("ttl must be positive")
        token = self._next_token.get(name, 0) + 1
        self._next_token[name] = token
        lease = Lease(name, owner, token, self._clock() + ttl)
        self._leases[name] = lease
        return lease

    def renew(self, lease: Lease, ttl: Optional[float] = None) -> Optional[Lease]:
        """Extend a still-live lease; None if it expired or was superseded."""
        current = self._live(lease.name)
        if current is None or current.token != lease.token:
            return None
        ttl = self._default_ttl if ttl is None else ttl
        if ttl <= 0:
            raise ValueError("ttl must be positive")
        renewed = current._replace(expires_at=self._clock() + ttl)
        self._leases[lease.name] = renewed
        return renewed

    def release(self, lease: Lease) -> bool:
        current = self._leases.get(lease.name)
        if current is None or current.token != lease.token:
            return False
        del self._leases[lease.name]
        return True

    def holder(self, name: str) -> Optional[str]:
        lease = self._live(name)
        return lease.owner if lease else None


class FencedResource:
    """A storage that accepts writes only with a token >= the highest seen."""

    def __init__(self) -> None:
        self.max_token = 0
        self.value: Optional[str] = None
        self.log: List[Tuple[int, str]] = []

    def write(self, token: int, value: str) -> None:
        if token < self.max_token:
            raise StaleTokenError("token %d < highest seen %d" % (token, self.max_token))
        self.max_token = token
        self.value = value
        self.log.append((token, value))


if __name__ == "__main__":
    t = [0.0]
    svc = LockService(clock=lambda: t[0], default_ttl=5)
    res = FencedResource()
    a = svc.acquire("job", "A")
    t[0] = 6
    b = svc.acquire("job", "B")
    res.write(b.token, "B")
    try:
        res.write(a.token, "A")
        raise SystemExit("stale write accepted")
    except StaleTokenError:
        pass
    print("distributed_locks ok")
