# 16. Pub/Sub with Partitions and Consumer Groups

A topic is split into partitions and a message's key is hashed to choose one, so every message for a key lands in the same partition and stays in order. Each consumer group tracks its own offset per partition, so many independent consumers can read the same log at their own pace, replay history, or join late. This decouples producers from consumers while keeping per-key ordering.

```mermaid
flowchart LR
    P["Producer"] -->|"hash(key) mod N"| T{"Topic"}
    T --> P0["Partition 0"]
    T --> P1["Partition 1"]
    T --> P2["Partition 2"]
    P0 --> GA["Group A (offset per partition)"]
    P1 --> GA
    P2 --> GA
    P0 --> GB["Group B (own offsets)"]
    P1 --> GB
    P2 --> GB
```

## Tradeoffs
- Ordering is guaranteed only within a partition, not across the topic.
- More partitions raise parallelism but add overhead and make key-to-partition mapping change if you resize.
- A hot key overloads one partition, since the key fixes the partition.
- Committing before processing risks loss; after processing risks duplicates (at-least-once).

## Interview angle
- Why does ordering hold per key but not globally?
- How do you choose the partition count, and what happens when you change it?
- What is consumer lag and what do you do when it grows?
- Difference between a queue (competing consumers) and pub/sub (groups each see all messages)?

## In the wild
Apache Kafka uses partitioned logs with consumer groups and committed offsets; Google Cloud Pub/Sub and Apache Pulsar offer similar fan-out to independent subscriptions.

## Code
- [Python implementation](../../python/pub_sub.py)
- [Python tests](../../python/tests/test_pub_sub.py)
- [Java implementation](../../java/src/main/java/PubSub.java)
- [Java tests](../../java/src/test/java/PubSubTest.java)

## Run

```bash
# Python tests (from the repo root)
cd python && python3 -m pytest -q tests/test_pub_sub.py && python3 pub_sub.py && cd ..

# Java tests (needs Java 17+ and Maven)
cd java && mvn -q test -Dtest=PubSubTest && cd ..

# Java demo without Maven
mkdir -p out && javac -d out java/src/main/java/PubSub.java && java -cp out PubSub
```
