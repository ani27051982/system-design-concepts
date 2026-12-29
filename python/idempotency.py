"""Idempotency-key store: make a non-idempotent operation safe to retry.

What it is: a client sends an ``Idempotency-Key`` with each request. The first
request with a key runs the operation and stores the result; duplicates replay
the stored result instead of running it again. Reusing a key with a different
request body (compared by SHA-256 hash) is a conflict. A duplicate that arrives
while the first is still running waits for it and shares its outcome. Records
expire after ``ttl`` seconds. If the operation raises, nothing is stored so the
client may retry.

Production note: persist records in a database/Redis with a unique constraint on
the key (insert-if-absent is the lock), store response status and headers, use a
lease/timeout for in-flight records whose worker crashed, scope keys per
customer, and delete expired records in the background (here a record is only
dropped when its key comes back, so the map keeps growing).
"""
import hashlib
import threading
from typing import Any, Callable, Dict, Optional


class IdempotencyConflict(Exception):
    """The same key was reused with a different request body."""


class _Record:
    def __init__(self, body_hash: str, created: float) -> None:
        self.body_hash = body_hash
        self.created = created
        self.done = threading.Event()
        self.result: Any = None
        self.error: Optional[BaseException] = None


class IdempotencyStore:
    def __init__(self, clock: Callable[[], float], ttl: float = 86400.0) -> None:
        if ttl <= 0:
            raise ValueError("ttl must be positive")
        self._clock = clock
        self._ttl = ttl
        self._lock = threading.Lock()
        self._records: Dict[str, _Record] = {}

    @staticmethod
    def hash_body(body: str) -> str:
        return hashlib.sha256(body.encode("utf-8")).hexdigest()

    def execute(self, key: str, body: str, operation: Callable[[], Any]) -> Any:
        body_hash = self.hash_body(body)
        with self._lock:
            rec = self._records.get(key)
            if rec is not None and rec.done.is_set() \
                    and self._clock() - rec.created >= self._ttl:
                del self._records[key]  # expired
                rec = None
            if rec is None:
                rec = _Record(body_hash, self._clock())
                self._records[key] = rec
                owner = True
            else:
                if rec.body_hash != body_hash:
                    raise IdempotencyConflict("key %r reused with a different body" % key)
                owner = False
        if not owner:
            rec.done.wait()
            if rec.error is not None:
                raise rec.error
            return rec.result
        try:
            rec.result = operation()
        except BaseException as exc:
            rec.error = exc
            with self._lock:
                del self._records[key]  # failures are not cached; the client can retry
            rec.done.set()
            raise
        rec.created = self._clock()
        rec.done.set()
        return rec.result

    def size(self) -> int:
        with self._lock:
            return len(self._records)


if __name__ == "__main__":
    store = IdempotencyStore(lambda: 0.0)
    count = [0]

    def charge() -> str:
        count[0] += 1
        return "charge-1"

    assert store.execute("k", "amount=5", charge) == "charge-1"
    assert store.execute("k", "amount=5", charge) == "charge-1"
    assert count[0] == 1
    print("idempotency ok")
