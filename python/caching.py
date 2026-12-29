"""Caching: LRU cache with TTL, plus cache-aside, write-through, write-back.

What it is: a bounded in-memory LRU cache (least recently used entry is evicted
first, reads refresh recency) with an optional TTL (an entry is valid while
now < stored_at + ttl, so it is expired exactly at the boundary). On top of it:
cache-aside (read through to the source on a miss and fill), write-through
(write the store and the cache together) and write-back (write the cache now,
flush dirty entries to the store later or on eviction).

Production note: use a shared cache (Redis/Memcached) when many app servers
need coherent data, add stampede protection, jittered TTLs and metrics, and make
write-back durable (a crash here loses unflushed writes).
"""
from collections import OrderedDict
from typing import Any, Callable, Dict, Optional, Set, Tuple

MISS = object()


class LRUCache:
    def __init__(self, capacity: int, ttl: Optional[float] = None,
                 clock: Callable[[], float] = lambda: 0.0,
                 on_evict: Optional[Callable[[Any, Any], None]] = None) -> None:
        if capacity <= 0:
            raise ValueError("capacity must be positive")
        self.capacity = capacity
        self.ttl = ttl
        self._clock = clock
        self._on_evict = on_evict
        self._data: "OrderedDict[Any, Tuple[Any, Optional[float]]]" = OrderedDict()

    def _drop(self, key: Any) -> None:
        value, _ = self._data.pop(key)
        if self._on_evict:
            self._on_evict(key, value)

    def get(self, key: Any, default: Any = MISS) -> Any:
        item = self._data.get(key)
        if item is None:
            return default
        if item[1] is not None and self._clock() >= item[1]:
            self._drop(key)
            return default
        self._data.move_to_end(key)  # most recently used
        return item[0]

    def put(self, key: Any, value: Any) -> None:
        expires = None if self.ttl is None else self._clock() + self.ttl
        if key in self._data:
            del self._data[key]
        self._data[key] = (value, expires)
        while len(self._data) > self.capacity:
            self._drop(next(iter(self._data)))  # least recently used

    def peek(self, key: Any) -> Any:
        """The stored value, even if expired, without touching its recency."""
        item = self._data.get(key)
        return MISS if item is None else item[0]

    def delete(self, key: Any) -> None:
        self._data.pop(key, None)

    def keys(self) -> list:
        """Keys from least to most recently used (may include expired)."""
        return list(self._data)

    def __len__(self) -> int:
        return len(self._data)


class CacheAside:
    """The application checks the cache, then the source, then fills the cache."""

    def __init__(self, cache: LRUCache, source: Callable[[Any], Any]) -> None:
        self.cache = cache
        self.source = source
        self.source_calls = 0

    def get(self, key: Any) -> Any:
        value = self.cache.get(key)
        if value is MISS:
            self.source_calls += 1
            value = self.source(key)
            self.cache.put(key, value)
        return value


class WriteThrough:
    """Every write goes to the store and the cache together."""

    def __init__(self, cache: LRUCache, store: Dict[Any, Any]) -> None:
        self.cache = cache
        self.store = store
        self.store_writes = 0

    def put(self, key: Any, value: Any) -> None:
        self.store[key] = value
        self.store_writes += 1
        self.cache.put(key, value)

    def get(self, key: Any) -> Any:
        value = self.cache.get(key)
        if value is MISS:
            value = self.store[key]
            self.cache.put(key, value)
        return value


class WriteBack:
    """Writes hit the cache only; dirty entries reach the store on flush/evict."""

    def __init__(self, capacity: int, store: Dict[Any, Any],
                 clock: Callable[[], float] = lambda: 0.0,
                 ttl: Optional[float] = None) -> None:
        self.store = store
        self.store_writes = 0
        self.dirty: Set[Any] = set()
        self.cache = LRUCache(capacity, ttl, clock, on_evict=self._evicted)

    def _evicted(self, key: Any, value: Any) -> None:
        if key in self.dirty:
            self.dirty.discard(key)
            self.store[key] = value
            self.store_writes += 1

    def put(self, key: Any, value: Any) -> None:
        self.dirty.add(key)
        self.cache.put(key, value)

    def get(self, key: Any) -> Any:
        value = self.cache.get(key)
        if value is MISS:
            value = self.store[key]
            self.cache.put(key, value)
        return value

    def flush(self) -> int:
        """Write every dirty entry to the store. Returns how many were written."""
        n = 0
        for key in list(self.dirty):
            # peek, not get: a flush is not a use, so it must not change what is
            # evicted next, and an expired entry still holds the newest write
            value = self.cache.peek(key)
            if value is not MISS:
                self.store[key] = value
                self.store_writes += 1
                n += 1
        self.dirty.clear()
        return n


if __name__ == "__main__":
    c = LRUCache(2)
    c.put("a", 1)
    c.put("b", 2)
    c.get("a")
    c.put("c", 3)
    assert c.get("b") is MISS and c.get("a") == 1
    print("caching ok")
