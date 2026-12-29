# 14. Idempotency

Networks drop responses, so clients retry, and a retried "charge the card" must not charge twice. An idempotency key makes the retry safe: the first request with a key runs and its result is stored; duplicates replay that result. This module also detects key reuse with a different body (by hash), makes concurrent in-flight duplicates wait for the first call so the operation runs only once for all of them, and expires records after a TTL.

```mermaid
sequenceDiagram
    participant C as Client
    participant S as Idempotency store
    participant Op as Operation
    C->>S: request (key K, body hash H)
    alt K unseen or expired
        S->>Op: execute once
        Op-->>S: result
        S-->>C: result (stored under K)
    else K seen, same H
        S-->>C: replay stored result
    else K seen, different H
        S-->>C: conflict (422)
    end
```

## Tradeoffs

- Storing results costs memory/storage and needs a retention window; too short and late retries re-execute.
- In-flight duplicates must wait or be rejected; waiting hides latency but ties up callers.
- The atomic insert-if-absent on the key is the critical section, so the store must be strongly consistent for this key.
- Failed operations are not cached here, which favours retry but needs the operation itself to be safe to re-run after a partial failure.

## Interview angle

- Say where the key comes from (client-generated UUID per logical operation) and what it is scoped to (customer plus endpoint).
- Explain the conflict case: same key, different payload is a client bug and must not silently replay.
- Handle the crash case: an in-flight record needs a lease so it does not block forever.
- Contrast with natural idempotency (PUT, upserts) and with at-least-once queues plus a dedupe table.

## In the wild

Stripe's API documents `Idempotency-Key` headers for safely retrying POST requests, and many payment APIs follow the same convention.

## Code

- [Python implementation](../../python/idempotency.py)
- [Python tests](../../python/tests/test_idempotency.py)
- [Java implementation](../../java/src/main/java/Idempotency.java)
- [Java tests](../../java/src/test/java/IdempotencyTest.java)

## Run

```bash
# Python tests (from the repo root)
cd python && python3 -m pytest -q tests/test_idempotency.py && python3 idempotency.py && cd ..

# Java tests (needs Java 17+ and Maven)
cd java && mvn -q test -Dtest=IdempotencyTest && cd ..

# Java demo without Maven
mkdir -p out && javac -d out java/src/main/java/Idempotency.java && java -cp out Idempotency
```
