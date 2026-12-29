"""Capstone: URL shortener combining the earlier building blocks.

What it is: shorten() issues a code (base62 of a Snowflake-like id, or a custom
alias), stores it in a sharded store, and is rate limited per client. resolve()
reads through an LRU cache, answers 301 (permanent, browsers cache it, fewer
hits and less analytics) or 302 (temporary, every click reaches us), returns 404
for unknown codes and queues a click event for asynchronous analytics.

Production note: replace each in-memory piece with the real thing: distributed
id generation with unique machine ids, a replicated sharded database, Redis for
the cache and rate limits, Kafka/SQS for click events, URL validation and abuse
checks, and a consumer that aggregates clicks off the request path.
"""
import hashlib
from collections import OrderedDict, deque
from typing import Callable, Deque, Dict, List, Optional, Tuple

ALPHABET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
EPOCH_MS = 1_700_000_000_000


class RateLimited(Exception):
    pass


class AliasTaken(Exception):
    pass


def base62_encode(n: int) -> str:
    if n < 0:
        raise ValueError("negative id")
    if n == 0:
        return ALPHABET[0]
    out = []
    while n:
        n, r = divmod(n, 62)
        out.append(ALPHABET[r])
    return "".join(reversed(out))


def base62_decode(s: str) -> int:
    n = 0
    for c in s:
        n = n * 62 + ALPHABET.index(c)
    return n


class IdGenerator:
    """Tiny Snowflake: 41-bit ms timestamp | 10-bit machine | 12-bit sequence."""

    def __init__(self, machine_id: int, clock_ms: Callable[[], int]) -> None:
        self.machine_id, self.clock_ms = machine_id & 0x3FF, clock_ms
        self.last_ms, self.seq = -1, 0

    def next_id(self) -> int:
        now = self.clock_ms()
        if now < self.last_ms:
            raise RuntimeError("clock moved backwards")
        if now == self.last_ms:
            if self.seq == 0xFFF:  # keep the state: wrapping to 0 would hand out old ids again
                raise RuntimeError("sequence exhausted for this millisecond")
            self.seq += 1
        else:
            self.seq = 0
        self.last_ms = now
        return ((now - EPOCH_MS) << 22) | (self.machine_id << 12) | self.seq


class ShardRouter:
    def __init__(self, num_shards: int) -> None:
        self.shards: List[Dict[str, Dict[str, object]]] = [{} for _ in range(num_shards)]
        self.reads = 0

    def _shard(self, code: str) -> Dict[str, Dict[str, object]]:
        h = int(hashlib.md5(code.encode()).hexdigest(), 16)
        return self.shards[h % len(self.shards)]

    def put_if_absent(self, code: str, record: Dict[str, object]) -> bool:
        shard = self._shard(code)
        if code in shard:
            return False
        shard[code] = record
        return True

    def get(self, code: str) -> Optional[Dict[str, object]]:
        self.reads += 1
        return self._shard(code).get(code)


class LruCache:
    def __init__(self, capacity: int) -> None:
        self.capacity = capacity
        self._d: "OrderedDict[str, Dict[str, object]]" = OrderedDict()
        self.hits = self.misses = 0

    def get(self, key: str) -> Optional[Dict[str, object]]:
        if key in self._d:
            self._d.move_to_end(key)
            self.hits += 1
            return self._d[key]
        self.misses += 1
        return None

    def put(self, key: str, value: Dict[str, object]) -> None:
        self._d[key] = value
        self._d.move_to_end(key)
        while len(self._d) > self.capacity:
            self._d.popitem(last=False)

    def __contains__(self, key: str) -> bool:
        return key in self._d


class TokenBucket:
    def __init__(self, capacity: int, refill_per_sec: float, clock: Callable[[], float]) -> None:
        self.capacity, self.rate, self.clock = capacity, refill_per_sec, clock
        self.tokens, self.last = float(capacity), clock()

    def allow(self) -> bool:
        now = max(self.clock(), self.last)  # a clock step back neither takes nor adds tokens
        self.tokens = min(self.capacity, self.tokens + (now - self.last) * self.rate)
        self.last = now
        if self.tokens >= 1:
            self.tokens -= 1
            return True
        return False


class UrlShortener:
    def __init__(self, clock_ms: Callable[[], int], num_shards: int = 4, cache_size: int = 100,
                 rate_capacity: int = 5, rate_per_sec: float = 1.0, machine_id: int = 1) -> None:
        self.clock_ms = clock_ms
        self.ids = IdGenerator(machine_id, clock_ms)
        self.store = ShardRouter(num_shards)
        self.cache = LruCache(cache_size)
        self._rate = (rate_capacity, rate_per_sec)
        self._buckets: Dict[str, TokenBucket] = {}
        self.click_queue: Deque[Dict[str, object]] = deque()

    def shorten(self, client: str, url: str, alias: Optional[str] = None,
                permanent: bool = False) -> str:
        if not (url.startswith("http://") or url.startswith("https://")):
            raise ValueError("url must be http(s)")
        bucket = self._buckets.setdefault(client, TokenBucket(
            self._rate[0], self._rate[1], lambda: self.clock_ms() / 1000.0))
        if not bucket.allow():
            raise RateLimited(client)
        record = {"url": url, "status": 301 if permanent else 302}
        if alias is not None:
            if not (3 <= len(alias) <= 20 and all(c in ALPHABET for c in alias)):
                raise ValueError("alias must be 3-20 base62 characters")
            if not self.store.put_if_absent(alias, record):
                raise AliasTaken(alias)
            return alias
        while True:
            code = base62_encode(self.ids.next_id())
            if self.store.put_if_absent(code, record):
                return code

    def resolve(self, code: str, client: str = "anon") -> Tuple[int, Optional[str]]:
        record = self.cache.get(code)
        if record is None:
            record = self.store.get(code)
            if record is None:
                return 404, None
            self.cache.put(code, record)
        self.click_queue.append({"code": code, "client": client, "ts": self.clock_ms()})
        return int(record["status"]), str(record["url"])  # type: ignore[arg-type]

    def drain_analytics(self) -> Dict[str, int]:
        """The async consumer: aggregate and clear queued click events."""
        counts: Dict[str, int] = {}
        while self.click_queue:
            ev = self.click_queue.popleft()
            counts[str(ev["code"])] = counts.get(str(ev["code"]), 0) + 1
        return counts


if __name__ == "__main__":
    now = [1_700_000_100_000]
    svc = UrlShortener(lambda: now[0])
    code = svc.shorten("c1", "https://example.com/a/very/long/path")
    assert svc.resolve(code) == (302, "https://example.com/a/very/long/path")
    assert svc.resolve("nope") == (404, None)
    print("capstone_url_shortener ok")
