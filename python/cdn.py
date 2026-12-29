"""CDN: edge cache with max-age, ETag revalidation, hashed names, collapsing.

What it is: an edge node in front of an origin. Responses carry a Cache-Control
max-age; while fresh the edge serves them without touching the origin. Once
stale, the edge revalidates with If-None-Match: the origin answers 304 (no body)
if the ETag still matches. Content-hashed asset names (app.<hash>.js) let assets
be cached "forever" because changed content gets a new URL. Request collapsing
makes N concurrent misses for the same URL share one origin fetch.

Production note: real CDNs add tiered caches, stale-while-revalidate,
stale-if-error, Vary handling, purge APIs, size limits, and per-POP memory/disk
eviction; this edge caches without bound and treats every origin error as fatal.
"""
import hashlib
import threading
from typing import Callable, Dict, NamedTuple, Optional


class NotFoundError(Exception):
    """The origin has no such path."""


class OriginResponse(NamedTuple):
    status: int            # 200 or 304
    body: Optional[bytes]  # None for 304
    etag: str
    max_age: float


class EdgeResult(NamedTuple):
    body: bytes
    status: str  # HIT, MISS, REVALIDATED or COLLAPSED


def hashed_name(name: str, body: bytes) -> str:
    """app.js + content -> app.<8 hex of sha1>.js (cache-bust by renaming)."""
    digest = hashlib.sha1(body).hexdigest()[:8]
    stem, dot, ext = name.rpartition(".")
    return "%s.%s.%s" % (stem, digest, ext) if dot else "%s.%s" % (name, digest)


class Origin:
    def __init__(self) -> None:
        self._files: Dict[str, bytes] = {}
        self._max_age: Dict[str, float] = {}
        self.calls = 0
        self.not_modified = 0
        self.gate: Optional[threading.Event] = None  # tests: hold fetches open
        self.entered = threading.Event()
        self._lock = threading.Lock()

    def publish(self, path: str, body: bytes, max_age: float = 60) -> None:
        self._files[path] = body
        self._max_age[path] = max_age

    def publish_asset(self, name: str, body: bytes) -> str:
        """Publish under a content-hashed name with a one-year max-age."""
        path = "/" + hashed_name(name, body)
        self.publish(path, body, max_age=365 * 24 * 3600)
        return path

    def fetch(self, path: str, if_none_match: Optional[str] = None) -> OriginResponse:
        with self._lock:
            self.calls += 1
        self.entered.set()
        if self.gate is not None:
            self.gate.wait(timeout=10)
        if path not in self._files:
            raise NotFoundError(path)
        body = self._files[path]
        etag = '"%s"' % hashlib.sha1(body).hexdigest()
        if if_none_match == etag:
            with self._lock:
                self.not_modified += 1
            return OriginResponse(304, None, etag, self._max_age[path])
        return OriginResponse(200, body, etag, self._max_age[path])


class _Entry:
    def __init__(self, body: bytes, etag: str, expires: float) -> None:
        self.body, self.etag, self.expires = body, etag, expires


class _Flight:
    def __init__(self) -> None:
        self.done = threading.Event()
        self.result: Optional[EdgeResult] = None
        self.error: Optional[BaseException] = None


class Edge:
    def __init__(self, origin: Origin, clock: Callable[[], float], wait_seconds: float = 30) -> None:
        self.origin = origin
        self._clock = clock
        self.wait_seconds = wait_seconds  # how long a collapsed request waits for the leader
        self._cache: Dict[str, _Entry] = {}
        self._inflight: Dict[str, _Flight] = {}
        self._lock = threading.Lock()
        self.collapsed = 0

    def get(self, path: str) -> EdgeResult:
        with self._lock:
            entry = self._cache.get(path)
            if entry is not None and self._clock() < entry.expires:
                return EdgeResult(entry.body, "HIT")
            flight = self._inflight.get(path)
            if flight is None:
                flight = self._inflight[path] = _Flight()
                leader = True
            else:
                leader = False
                self.collapsed += 1
        if not leader:
            if not flight.done.wait(timeout=self.wait_seconds):
                raise TimeoutError("origin fetch of %s takes too long" % path)
            if flight.error is not None:
                raise flight.error
            assert flight.result is not None
            return EdgeResult(flight.result.body, "COLLAPSED")
        try:
            flight.result = self._fill(path, entry)
        except BaseException as exc:
            flight.error = exc
            raise
        finally:
            with self._lock:
                del self._inflight[path]
            flight.done.set()
        return flight.result

    def _fill(self, path: str, stale: Optional[_Entry]) -> EdgeResult:
        etag = stale.etag if stale else None
        resp = self.origin.fetch(path, etag)
        now = self._clock()
        if resp.status == 304:
            assert stale is not None  # 304 only follows a conditional fetch
            stale.expires = now + resp.max_age
            return EdgeResult(stale.body, "REVALIDATED")
        assert resp.body is not None
        self._cache[path] = _Entry(resp.body, resp.etag, now + resp.max_age)
        return EdgeResult(resp.body, "MISS")


if __name__ == "__main__":
    t = [0.0]
    o = Origin()
    o.publish("/a", b"hi", max_age=10)
    e = Edge(o, lambda: t[0])
    assert e.get("/a").status == "MISS" and e.get("/a").status == "HIT"
    print("cdn ok")
