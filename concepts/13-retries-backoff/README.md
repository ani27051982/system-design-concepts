# 13. Retries and Backoff

Transient failures are normal in distributed systems, so callers retry, but naive retries amplify outages. This module implements exponential backoff (delay doubles per attempt up to a cap), full jitter (the actual sleep is random between 0 and that ceiling so clients do not retry in lockstep), a retryable vs non-retryable error split, and a retry budget that limits retries as a fraction of successful traffic.

```mermaid
flowchart TD
    S["Call operation"] --> O{"Succeeded?"}
    O -- yes --> OK["Return result, refill budget"]
    O -- no --> RT{"Retryable error?"}
    RT -- no --> F["Raise immediately"]
    RT -- yes --> M{"Attempts left and budget available?"}
    M -- no --> X["Give up (RetriesExhausted)"]
    M -- yes --> W["Sleep random(0, min(cap, base * 2^n))"]
    W --> S
```

## Tradeoffs

- Backoff gives the dependency room to recover but increases tail latency for the caller.
- Jitter spreads load at the price of less predictable individual delays.
- A retry budget caps amplification during long outages, but some requests that might have succeeded are failed early.
- Retrying is only safe for idempotent operations; otherwise pair it with idempotency keys.

## Interview angle

- Explain why fixed-interval retries cause thundering herds and how jitter fixes it.
- Classify errors: timeouts and 503s retry, 4xx validation and auth errors do not.
- Retries multiply across layers (3 layers x 3 tries = 27 calls): talk about budgets, deadlines and retrying at one layer only.
- Combine with a circuit breaker for sustained failure.

## In the wild

The AWS Architecture Blog's "Exponential Backoff and Jitter" article popularised full jitter, and most cloud SDKs retry with capped, jittered backoff by default.

## Code

- [Python implementation](../../python/retries_backoff.py)
- [Python tests](../../python/tests/test_retries_backoff.py)
- [Java implementation](../../java/src/main/java/RetriesBackoff.java)
- [Java tests](../../java/src/test/java/RetriesBackoffTest.java)

## Run

```bash
# Python tests (from the repo root)
cd python && python3 -m pytest -q tests/test_retries_backoff.py && python3 retries_backoff.py && cd ..

# Java tests (needs Java 17+ and Maven)
cd java && mvn -q test -Dtest=RetriesBackoffTest && cd ..

# Java demo without Maven
mkdir -p out && javac -d out java/src/main/java/RetriesBackoff.java && java -cp out RetriesBackoff
```
