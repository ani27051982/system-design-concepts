# 04. CDN

A CDN edge cache sits between users and your origin. Responses carry a Cache-Control max-age; while fresh the edge serves them without contacting the origin. When stale, the edge revalidates with an ETag and the origin can answer 304 Not Modified with no body. Content-hashed file names (app.3f2a9c1b.js) allow assets to be cached for a year because new content gets a new URL, and request collapsing makes many concurrent misses share one origin fetch.

```mermaid
sequenceDiagram
    participant U as Users (40)
    participant E as Edge
    participant O as Origin
    U->>E: GET /app.js (40 concurrent misses)
    E->>O: GET /app.js (one collapsed request)
    O-->>E: 200 body, ETag, max-age
    E-->>U: 200 to all 40 waiters
    Note over E: later, entry is stale
    U->>E: GET /app.js
    E->>O: GET with If-None-Match
    O-->>E: 304 Not Modified
    E-->>U: 200 from cached body
```

## Tradeoffs

- Long max-age gives the best hit rate but makes changes slow to appear unless URLs are versioned or purged.
- Content-hashed names solve invalidation for assets but not for HTML, which keeps a short max-age.
- Revalidation saves bandwidth but still costs a round trip to the origin.
- Request collapsing protects the origin from a thundering herd but makes waiters share one slow or failing fetch.
- Purging is powerful but eventually consistent across edge locations.

## Interview angle

- Explain Cache-Control (max-age, no-store, s-maxage) and ETag / If-None-Match flows.
- Expect 'how do you deploy a new JS bundle without stale caches?': hashed filenames plus short-lived HTML.
- Describe how an origin survives a viral spike: collapsing, origin shield, tiered caching.
- Know what must not be cached at the edge (personalised or authenticated responses) and how Vary affects it.

## In the wild

CDNs such as Cloudflare, Akamai and Amazon CloudFront cache by HTTP caching headers and support conditional requests, and build tools commonly emit content-hashed asset file names.

## Code

- [python/cdn.py](../../python/cdn.py)
- [python/tests/test_cdn.py](../../python/tests/test_cdn.py)
- [java/src/main/java/Cdn.java](../../java/src/main/java/Cdn.java)
- [java/src/test/java/CdnTest.java](../../java/src/test/java/CdnTest.java)

## Run

```bash
# Python tests (from the repo root)
cd python && python3 -m pytest -q tests/test_cdn.py && python3 cdn.py && cd ..

# Java tests (needs Java 17+ and Maven)
cd java && mvn -q test -Dtest=CdnTest && cd ..

# Java demo without Maven
mkdir -p out && javac -d out java/src/main/java/Cdn.java && java -cp out Cdn
```
