# 11. Rate Limiting

Rate limiting caps how fast a client can use a system, protecting shared capacity from abuse, bugs and noisy neighbours. This module implements a token bucket (allows bursts up to a capacity, refills at a steady rate) and a sliding-window log (at most N requests in any trailing window, no boundary burst), plus a per-client wrapper so one caller cannot starve the others.

```mermaid
flowchart TD
    R["Request from client"] --> K{"Limiter for client exists?"}
    K -- no --> C["Create limiter"]
    K -- yes --> L["Refill tokens from elapsed time"]
    C --> L
    L --> T{"Tokens >= cost?"}
    T -- yes --> A["Spend tokens, allow (200)"]
    T -- no --> D["Reject (429, Retry-After)"]
```

## Tradeoffs

- Token bucket is cheap (two numbers per client) and burst-friendly; the sliding-window log is exact but stores one timestamp per request.
- Fixed windows are simplest but allow up to 2x the limit around a boundary; the log avoids that at the cost of memory.
- Limiting per client protects fairness, but keys that are too fine-grained (per IP) can be evaded and too coarse (per tenant) lets one user hurt peers.
- A distributed limiter needs shared atomic state; local limiters are fast but only approximate the global rate.
- Clocks differ between servers. If the bucket's time may go back, two servers one second apart refill the same second again and again, so the refill time here only moves forward.

## Interview angle

- Pick the algorithm from the requirement: bursts allowed (token bucket) vs strict rolling count (window log).
- Explain where limits live: gateway, per service, per client, per endpoint, and what the client sees (429 plus Retry-After).
- Discuss atomicity in Redis (Lua script or INCR with expiry) and what happens when the limiter store is down (fail open vs closed).
- Mention an injectable clock: it makes refill and window edges testable.

## In the wild

Token-bucket limits are used by many public APIs; AWS API Gateway throttling is a well-known one. Nginx's `limit_req` uses the closely related leaky bucket: requests above the rate wait in a queue of limited length instead of passing at once.

## Code

- [Python implementation](../../python/rate_limiting.py)
- [Python tests](../../python/tests/test_rate_limiting.py)
- [Java implementation](../../java/src/main/java/RateLimiting.java)
- [Java tests](../../java/src/test/java/RateLimitingTest.java)

## Run

```bash
# Python tests (from the repo root)
cd python && python3 -m pytest -q tests/test_rate_limiting.py && python3 rate_limiting.py && cd ..

# Java tests (needs Java 17+ and Maven)
cd java && mvn -q test -Dtest=RateLimitingTest && cd ..

# Java demo without Maven
mkdir -p out && javac -d out java/src/main/java/RateLimiting.java && java -cp out RateLimiting
```
