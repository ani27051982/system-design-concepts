# 27. CQRS and Event Sourcing

Event sourcing stores every change as an immutable event in an append-only log; current state is a fold over those events, so any past state can be rebuilt by replaying to an earlier version. CQRS separates the write side (commands validated against the aggregate) from the read side (projections built from the log). Optimistic concurrency with an expected version rejects stale writers, and snapshots avoid replaying the whole history.

```mermaid
flowchart LR
    CMD["Command: withdraw"] --> AGG["Load aggregate: snapshot + replay"]
    AGG --> DEC{"Rules OK?"}
    DEC -->|no| ERR["Reject"]
    DEC -->|yes| APP["Append event with expected version"]
    APP --> STORE[("Event store")]
    APP -->|"version mismatch"| CONFLICT["ConcurrencyError"]
    STORE --> PROJ["Projection"]
    PROJ --> RM[("Read model")]
    Q["Query"] --> RM
```

## Tradeoffs
- Full audit history and time travel for free, at the cost of a harder mental model.
- Read models are eventually consistent with the write side.
- Schema evolution of old events needs versioning or upcasting.
- Snapshots trade storage and complexity for faster loads.
- Fits domains with rich history (finance); overkill for simple CRUD.

## Interview angle
- Explain state as a left fold of events and why events are facts in the past tense.
- Describe optimistic concurrency with an expected version versus locking.
- Say when snapshots matter and how projections are rebuilt.
- Discuss eventual consistency of the read model and how the UI copes.

## In the wild
Event stores such as EventStoreDB (now KurrentDB) and the Axon framework are built around this model, and the pattern is common in financial ledgers.

## Code
- [python/cqrs_event_sourcing.py](../../python/cqrs_event_sourcing.py)
- [python/tests/test_cqrs_event_sourcing.py](../../python/tests/test_cqrs_event_sourcing.py)
- [java/src/main/java/CqrsEventSourcing.java](../../java/src/main/java/CqrsEventSourcing.java)
- [java/src/test/java/CqrsEventSourcingTest.java](../../java/src/test/java/CqrsEventSourcingTest.java)

## Run

```bash
# Python tests (from the repo root)
cd python && python3 -m pytest -q tests/test_cqrs_event_sourcing.py && python3 cqrs_event_sourcing.py && cd ..

# Java tests (needs Java 17+ and Maven)
cd java && mvn -q test -Dtest=CqrsEventSourcingTest && cd ..

# Java demo without Maven
mkdir -p out && javac -d out java/src/main/java/CqrsEventSourcing.java && java -cp out CqrsEventSourcing
```
