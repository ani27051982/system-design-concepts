# 03. Caching

A cache keeps hot data in fast memory so repeated reads skip the slow source. This demo has a bounded LRU cache with TTL (the least recently used entry is evicted; an entry expires exactly at stored time plus TTL), and three ways to use it: cache-aside (the app fills the cache on a miss), write-through (writes hit store and cache together) and write-back (writes hit the cache and reach the store later).

```mermaid
flowchart TD
    A["App"] -->|"1. get"| C["LRU cache with TTL"]
    C -->|"hit"| A
    C -->|"2. miss"| S[("Source of truth")]
    S -->|"3. value"| A
    A -->|"4. fill"| C
    A -.->|"write-through: write both"| S
    C -.->|"write-back: flush dirty on evict"| S
```

## Tradeoffs

- Cache-aside is simple and tolerant of cache failure but can serve stale data and suffers cache stampedes on hot keys.
- Write-through keeps cache and store consistent at the cost of write latency.
- Write-back is fast for writes but unflushed data is lost if the cache node crashes.
- Short TTLs bound staleness but lower hit rate; there is no free lunch between freshness and load on the source.
- Invalidation is the hard part: deleting on write is easy to get subtly wrong under concurrency.

## Interview angle

- Walk through the four patterns and pick one for a read-heavy product page vs a write-heavy counter.
- Expect 'cache stampede' and 'thundering herd' follow-ups: request collapsing, locking, jittered TTLs.
- Know how to size and evict: LRU vs LFU, memory limits, hit-rate monitoring.
- Explain what you do when the cache is down: the system must still work, only slower.

## In the wild

Redis and Memcached are widely used as application caches, and the cache-aside pattern is the commonly documented default for them.

## Code

- [python/caching.py](../../python/caching.py)
- [python/tests/test_caching.py](../../python/tests/test_caching.py)
- [java/src/main/java/Caching.java](../../java/src/main/java/Caching.java)
- [java/src/test/java/CachingTest.java](../../java/src/test/java/CachingTest.java)

## Run

```bash
# Python tests (from the repo root)
cd python && python3 -m pytest -q tests/test_caching.py && python3 caching.py && cd ..

# Java tests (needs Java 17+ and Maven)
cd java && mvn -q test -Dtest=CachingTest && cd ..

# Java demo without Maven
mkdir -p out && javac -d out java/src/main/java/Caching.java && java -cp out Caching
```
