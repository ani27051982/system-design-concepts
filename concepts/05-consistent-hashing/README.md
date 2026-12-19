# 05. Consistent Hashing

Consistent hashing assigns keys to nodes so that adding or removing a node only moves a small share of keys. Nodes and keys are hashed onto a circle and each key belongs to the first node clockwise. Each physical node appears many times as virtual nodes, which evens out the load. With hash(key) mod N, going from 4 to 5 nodes moves most keys; with the ring, only about 1/5 move, and only to the new node.

```mermaid
flowchart LR
    K["Key"] -->|"stable hash"| P["Position on ring"]
    P -->|"first vnode clockwise"| V["Virtual node"]
    V --> N1["Node 1"]
    V --> N2["Node 2"]
    V --> N3["Node 3 (new: takes only its arcs)"]
```

## Tradeoffs

- Minimal key movement on membership changes, at the price of a lookup structure (sorted ring) instead of a one-line modulo.
- More virtual nodes give better balance but use more memory and make membership changes touch more entries.
- Plain rings ignore node capacity; weighted vnode counts are needed for heterogeneous hardware.
- Hot keys still land on one node however well the ring is balanced.
- The hash must be stable across processes and languages; a per-process randomised hash silently breaks routing.

## Interview angle

- Explain why hash mod N reshuffles most keys and why the ring moves roughly 1/N.
- Know why virtual nodes exist and how you would pick their count.
- Describe replication on the ring: the next distinct nodes clockwise hold replicas.
- Be ready to compare with a fixed bucket directory (sharding) and rendezvous hashing.

## In the wild

Consistent hashing is used for data placement in Amazon's Dynamo design and in Apache Cassandra, and it is widely used for cache-cluster client routing.

## Code

- [python/consistent_hashing.py](../../python/consistent_hashing.py)
- [python/tests/test_consistent_hashing.py](../../python/tests/test_consistent_hashing.py)
- [java/src/main/java/ConsistentHashing.java](../../java/src/main/java/ConsistentHashing.java)
- [java/src/test/java/ConsistentHashingTest.java](../../java/src/test/java/ConsistentHashingTest.java)

## Run

```bash
# Python tests (from the repo root)
cd python && python3 -m pytest -q tests/test_consistent_hashing.py && python3 consistent_hashing.py && cd ..

# Java tests (needs Java 17+ and Maven)
cd java && mvn -q test -Dtest=ConsistentHashingTest && cd ..

# Java demo without Maven
mkdir -p out && javac -d out java/src/main/java/ConsistentHashing.java && java -cp out ConsistentHashing
```
