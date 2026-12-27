# 08. CAP and PACELC

CAP says that during a network partition a replicated store must choose between consistency and availability; PACELC adds that even without a partition you trade latency against consistency. A quorum store makes the dial concrete: with N replicas, W write acks and R read acks, `W + R > N` guarantees that every read overlaps the latest write, while `W=1, R=1` is fast but can return stale data. When fewer than W or R replicas are reachable the store refuses the operation rather than guess.

```mermaid
flowchart TD
    W["write k=v (W=2)"] --> R0["replica 0: v1"]
    W --> R1["replica 1: v1"]
    R2["replica 2: old"]
    RD["read (R=2)"] --> R1
    RD --> R2
    RD --> M["return highest version: v1"]
    RD -.-> P["partition: fewer than R reachable"] --> E["QuorumError (choose C over A)"]
```

## Tradeoffs

- Larger W and R give stronger reads but higher latency and lower availability under failures.
- Small W and R give low latency and high availability but allow stale reads (eventual consistency).
- Highest-version-wins is simple but silently drops concurrent updates; vector clocks or CRDTs are needed to merge them.
- Refusing below quorum preserves consistency but means clients see errors during a partition.

## Interview angle

- State CAP and PACELC precisely and place a real database on each axis.
- Why does W + R > N guarantee reading the latest write, and when does it still not give linearizability?
- What are read repair and anti-entropy for?
- How do you choose N, W and R for a shopping cart versus a bank ledger?

## In the wild

Dynamo-style stores, following Amazon's Dynamo paper, and Apache Cassandra expose tunable consistency levels based on exactly this N/W/R quorum idea.

## Code

- [Python implementation](../../python/cap_pacelc.py)
- [Python tests](../../python/tests/test_cap_pacelc.py)
- [Java implementation](../../java/src/main/java/CapPacelc.java)
- [Java tests](../../java/src/test/java/CapPacelcTest.java)

## Run

```bash
# Python tests (from the repo root)
cd python && python3 -m pytest -q tests/test_cap_pacelc.py && python3 cap_pacelc.py && cd ..

# Java tests (needs Java 17+ and Maven)
cd java && mvn -q test -Dtest=CapPacelcTest && cd ..

# Java demo without Maven
mkdir -p out && javac -d out java/src/main/java/CapPacelc.java && java -cp out CapPacelc
```
