# 30. Capstone: URL Shortener

A URL shortener is a small system that exercises many earlier concepts at once: Snowflake-style ids encoded in base62 give unique short codes without coordination, a shard router spreads storage, an LRU cache absorbs hot links, a per-client rate limiter protects creation, and click events go to a queue so analytics never slow a redirect. The choice of 301 (cacheable, fewer hits) versus 302 (every click visible) is a product decision with real tradeoffs.

```mermaid
flowchart LR
    U["Client"] -->|"POST /shorten"| RL{"Rate limit"}
    RL -->|"429"| REJ["Rejected"]
    RL --> ID["Id generator + base62"]
    ID --> SR["Shard router"]
    SR --> DB[("Shards")]
    U2["Client"] -->|"GET /code"| C{"LRU cache"}
    C -->|hit| RD["301 or 302"]
    C -->|miss| SR
    SR -->|"not found"| NF["404"]
    RD --> Q[("Click queue")]
    Q --> AN["Async analytics"]
```

## Tradeoffs
- 301 reduces load but browsers cache it, so later clicks are invisible and edits do not propagate.
- 302 keeps every click on your servers and allows changing the target.
- Time-based ids are coordination-free but expose rough creation time, and they are long: a 64-bit id takes 10 or 11 base62 characters, while a counter of 56 billion links fits in 6.
- Random codes avoid enumeration; sequential-looking codes are guessable.
- Caching hot links is very effective because reads vastly outnumber writes.

## Interview angle
- Estimate storage and read/write ratio, then justify each component.
- Explain base62 length: how many characters cover billions of urls.
- Discuss custom aliases, collisions and abuse prevention.
- Describe how to scale reads (cache, replicas) and move analytics off the hot path.

## In the wild
Public link shorteners such as Bitly are built on this idea, and the design is a classic system design interview exercise.

## Code
- [python/capstone_url_shortener.py](../../python/capstone_url_shortener.py)
- [python/tests/test_capstone_url_shortener.py](../../python/tests/test_capstone_url_shortener.py)
- [java/src/main/java/CapstoneUrlShortener.java](../../java/src/main/java/CapstoneUrlShortener.java)
- [java/src/test/java/CapstoneUrlShortenerTest.java](../../java/src/test/java/CapstoneUrlShortenerTest.java)

## Run

```bash
# Python tests (from the repo root)
cd python && python3 -m pytest -q tests/test_capstone_url_shortener.py && python3 capstone_url_shortener.py && cd ..

# Java tests (needs Java 17+ and Maven)
cd java && mvn -q test -Dtest=CapstoneUrlShortenerTest && cd ..

# Java demo without Maven
mkdir -p out && javac -d out java/src/main/java/CapstoneUrlShortener.java && java -cp out CapstoneUrlShortener
```
