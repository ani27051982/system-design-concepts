# 22. Distributed Locks and Fencing Tokens

A distributed lock is usually a lease: the holder owns the lock only until a timeout. If the holder pauses (a GC stall, a network partition) past that timeout, another client is granted the lock while the first still believes it holds it. A lease alone cannot prevent the resulting double write. Fencing tokens fix this: every grant carries a strictly increasing number, and the protected resource rejects any write whose token is lower than the highest it has seen.

```mermaid
sequenceDiagram
    participant A as Client A
    participant L as Lock service
    participant B as Client B
    participant R as Resource
    A->>L: acquire
    L-->>A: lease, token 1
    A->>R: write (token 1) accepted
    Note over A: A pauses, lease expires
    B->>L: acquire
    L-->>B: lease, token 2
    B->>R: write (token 2) accepted
    A->>R: write (token 1)
    R-->>A: rejected, stale token
```

## Tradeoffs

- Leases avoid deadlock when a holder crashes, but they make mutual exclusion time-based and therefore only as safe as the timing assumptions.
- Fencing needs the resource to cooperate; if the storage cannot check tokens, the lock gives only efficiency, not correctness.
- Short leases free the lock quickly after a crash but force frequent renewals and raise the chance of expiry mid-work.
- A single lock service is a point of failure; replicating it needs consensus, which adds latency.

## Interview angle

- Is a lock with a TTL safe on its own? Walk through the paused-client scenario.
- How do fencing tokens work, and where must they be checked?
- When would you avoid a distributed lock entirely (idempotent writes, optimistic concurrency, a single-writer queue)?
- Why is a lock service built on consensus (etcd, ZooKeeper) rather than a plain Redis key for correctness-critical use?

## In the wild

Martin Kleppmann's essay on distributed locking popularised fencing tokens and critiqued TTL-only Redis locks. ZooKeeper's zxid and etcd's revision numbers are commonly used as fencing tokens.

## Code

- [Python implementation](../../python/distributed_locks.py)
- [Python tests](../../python/tests/test_distributed_locks.py)
- [Java implementation](../../java/src/main/java/DistributedLocks.java)
- [Java tests](../../java/src/test/java/DistributedLocksTest.java)

## Run

```bash
# Python tests (from the repo root)
cd python && python3 -m pytest -q tests/test_distributed_locks.py && python3 distributed_locks.py && cd ..

# Java tests (needs Java 17+ and Maven)
cd java && mvn -q test -Dtest=DistributedLocksTest && cd ..

# Java demo without Maven
mkdir -p out && javac -d out java/src/main/java/DistributedLocks.java && java -cp out DistributedLocks
```
