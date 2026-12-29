# 07. Replication

Replication keeps copies of data on several nodes for durability and read scale. In a leader-follower setup the leader orders writes and ships them to followers. Synchronous replication waits for followers, so there is no lag and no loss on failover but higher write latency. Asynchronous replication returns immediately, so followers lag, reads from them can be stale, and promoting a follower loses the unreplicated tail. Read-your-writes can be restored by routing a client to the leader (or a caught-up follower) after it writes.

```mermaid
sequenceDiagram
    participant C as Client
    participant L as Leader
    participant F as Follower
    C->>L: write k=v
    L->>L: append to log (seq 1)
    L-->>C: ack (async mode)
    L->>F: ship entry seq 1
    C->>F: read k (before delivery)
    F-->>C: stale: k missing
    C->>L: read k (read-your-writes)
    L-->>C: v
```

## Tradeoffs

- Sync replication gives zero loss on failover but each write waits on the slowest follower and an unavailable follower can block writes.
- Async replication is fast and available, at the cost of stale follower reads and lost writes on failover.
- Read-your-writes routing keeps the user experience consistent but sends more load to the leader.
- Promoting the most caught-up follower minimizes loss but real systems need consensus to avoid two leaders.

## Interview angle

- Explain replication lag and the anomalies it causes (stale reads, reading your own write missing).
- What does failover lose in async vs sync mode, and how would you measure it?
- How do you prevent split brain when the old leader comes back?
- When would you pick semi-synchronous replication?

## In the wild

PostgreSQL offers asynchronous and synchronous streaming replication, MySQL offers asynchronous and semi-synchronous replication, and Amazon Aurora and RDS read replicas are widely used for read scaling.

## Code

- [Python implementation](../../python/replication.py)
- [Python tests](../../python/tests/test_replication.py)
- [Java implementation](../../java/src/main/java/Replication.java)
- [Java tests](../../java/src/test/java/ReplicationTest.java)

## Run

```bash
# Python tests (from the repo root)
cd python && python3 -m pytest -q tests/test_replication.py && python3 replication.py && cd ..

# Java tests (needs Java 17+ and Maven)
cd java && mvn -q test -Dtest=ReplicationTest && cd ..

# Java demo without Maven
mkdir -p out && javac -d out java/src/main/java/Replication.java && java -cp out Replication
```
