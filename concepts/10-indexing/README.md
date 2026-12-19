# 10. Indexing: B-tree and LSM

Indexes trade write work and space for fast reads. A sorted index (the idea behind B-trees) finds a key by binary search and serves range scans from a contiguous slice, but updates modify the structure in place. A log-structured merge tree buffers writes in a memtable, flushes sorted immutable runs, and lets the newest value win, with tombstones masking deleted keys. Reads may touch many runs, so compaction merges them into one, dropping stale values and tombstones.

```mermaid
flowchart LR
    W["write / delete"] --> MT["memtable"]
    MT -->|"flush when full"| R1["run 3 (newest)"]
    R1 --> R2["run 2"]
    R2 --> R3["run 1 (oldest)"]
    RD["read key"] --> MT
    RD --> R1
    RD --> R2
    RD --> R3
    R1 & R2 & R3 -->|"compaction"| C["single merged run"]
```

## Tradeoffs

- B-tree style indexes give predictable read latency and great range scans but random in-place writes.
- LSM trees turn random writes into sequential ones, good for write-heavy loads, with read and space amplification.
- Compaction restores read performance but consumes I/O and can cause latency spikes.
- Tombstones must be kept until all older data is compacted away or deleted data can reappear.

## Interview angle

- Compare B-tree and LSM tree on read, write and space amplification.
- What is a tombstone and why can't you just remove the key?
- How do bloom filters help LSM reads?
- When would you add a secondary index and what does it cost on writes?

## In the wild

Most relational databases (PostgreSQL, MySQL InnoDB) use B-tree variants for indexes, while RocksDB, LevelDB, Cassandra and HBase are built on LSM trees.

## Code

- [Python implementation](../../python/indexing.py)
- [Python tests](../../python/tests/test_indexing.py)
- [Java implementation](../../java/src/main/java/Indexing.java)
- [Java tests](../../java/src/test/java/IndexingTest.java)

## Run

```bash
# Python tests (from the repo root)
cd python && python3 -m pytest -q tests/test_indexing.py && python3 indexing.py && cd ..

# Java tests (needs Java 17+ and Maven)
cd java && mvn -q test -Dtest=IndexingTest && cd ..

# Java demo without Maven
mkdir -p out && javac -d out java/src/main/java/Indexing.java && java -cp out Indexing
```
