# 26. Transactional Outbox and CDC

Writing to your database and publishing an event to a broker are two systems, so one can succeed while the other fails. The outbox pattern writes the business row and an "event to publish" row in the same database transaction. A relay (polling, or change data capture tailing the log) then publishes unsent rows and marks them sent. Delivery becomes at-least-once, so consumers dedupe by event id.

```mermaid
sequenceDiagram
    participant S as Service
    participant D as Database
    participant R as Relay
    participant B as Broker
    participant C as Consumer
    S->>D: BEGIN, insert order + outbox row, COMMIT
    R->>D: read unsent outbox rows
    R->>B: publish event
    R->>D: mark row sent
    B->>C: deliver event
    C->>C: skip if event id already seen
```

## Tradeoffs
- Atomicity between state and event, at the cost of an extra table and a relay to operate.
- Transactions overlap: each may add only its own rows. The demo database once swapped in whole copied tables at commit, and the last commit erased the other's order.
- At-least-once delivery: a crash between publish and "mark sent" produces duplicates by design.
- Polling is simple but adds latency and load; log-based CDC is lower latency but heavier to run.
- Per-aggregate ordering is easy; global ordering across the table is not guaranteed.
- The outbox table needs cleanup of sent rows.

## Interview angle
- Explain the dual-write problem and why "commit, then publish" loses events on a crash.
- Say why exactly-once is really at-least-once plus idempotent consumers.
- Compare polling relay with CDC from the write-ahead log.
- Discuss ordering, retention of sent rows, and relay failover.

## In the wild
Debezium implements an outbox event router on top of change data capture, and the pattern is widely documented for microservices built on Kafka.

## Code
- [python/outbox_cdc.py](../../python/outbox_cdc.py)
- [python/tests/test_outbox_cdc.py](../../python/tests/test_outbox_cdc.py)
- [java/src/main/java/OutboxCdc.java](../../java/src/main/java/OutboxCdc.java)
- [java/src/test/java/OutboxCdcTest.java](../../java/src/test/java/OutboxCdcTest.java)

## Run

```bash
# Python tests (from the repo root)
cd python && python3 -m pytest -q tests/test_outbox_cdc.py && python3 outbox_cdc.py && cd ..

# Java tests (needs Java 17+ and Maven)
cd java && mvn -q test -Dtest=OutboxCdcTest && cd ..

# Java demo without Maven
mkdir -p out && javac -d out java/src/main/java/OutboxCdc.java && java -cp out OutboxCdc
```
