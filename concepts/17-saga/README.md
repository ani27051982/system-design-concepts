# 17. Saga: Distributed Transactions with Compensations

A saga replaces one distributed ACID transaction with a sequence of local steps, each paired with a compensating action. If a step fails, the orchestrator runs the compensations of the steps that already completed, in reverse order. The failed step itself is never compensated because it did not complete. Steps are idempotent so retries are safe, and compensation failures are reported rather than hidden. A saga that failed stays failed: running it again only retries the compensations that got stuck, because going forward would build on steps that have been undone.

```mermaid
sequenceDiagram
    participant O as Orchestrator
    participant S1 as Reserve stock
    participant S2 as Charge card
    participant S3 as Ship order
    O->>S1: do
    S1-->>O: ok
    O->>S2: do
    S2-->>O: ok
    O->>S3: do
    S3--xO: fails
    O->>S2: compensate (refund)
    O->>S1: compensate (release stock)
```

## Tradeoffs
- No isolation: other transactions can see intermediate state, so design for it (semantic locks, pending states).
- Orchestration is easy to follow but centralizes logic; choreography is decoupled but harder to trace.
- "Failed" must mean that nothing happened. A call that timed out may have worked, so look up its outcome or compensate that step too.
- Compensations are business actions (refund), not true rollbacks, and may themselves fail.
- Every step and compensation must be idempotent because retries are inevitable.

## Interview angle
- Why not two-phase commit across services?
- What do you do when a compensation fails?
- Orchestration versus choreography: when each?
- How do you make steps idempotent and the orchestrator crash-safe?

## In the wild
Order and booking workflows commonly use sagas; tools such as AWS Step Functions, Temporal and Camunda are widely used to orchestrate them.

## Code
- [Python implementation](../../python/saga.py)
- [Python tests](../../python/tests/test_saga.py)
- [Java implementation](../../java/src/main/java/Saga.java)
- [Java tests](../../java/src/test/java/SagaTest.java)

## Run

```bash
# Python tests (from the repo root)
cd python && python3 -m pytest -q tests/test_saga.py && python3 saga.py && cd ..

# Java tests (needs Java 17+ and Maven)
cd java && mvn -q test -Dtest=SagaTest && cd ..

# Java demo without Maven
mkdir -p out && javac -d out java/src/main/java/Saga.java && java -cp out Saga
```
