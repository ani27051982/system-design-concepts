# 06. Sharding

Sharding splits one dataset across several machines so no single node has to hold or serve all of it. The routing rule matters: `hash(key) % N` is simple, but changing N remaps most keys (about 80% going from 4 to 5 shards). A bucket directory hashes keys into a fixed number of buckets (1024) and keeps a bucket-to-shard map, so adding a shard only reassigns that shard's fair share of buckets (about 20%) and only those keys migrate.

```mermaid
flowchart LR
    K["key"] --> H["stable hash"]
    H --> B["bucket = hash % 1024"]
    B --> D["bucket directory"]
    D --> S0["shard 0"]
    D --> S1["shard 1"]
    D --> S2["shard 2"]
    D --> S3["shard 3"]
    D -.->|"new shard takes ~1/5 of buckets"| S4["shard 4"]
```

## Tradeoffs

- Hash mod N is stateless and trivial, but resizing remaps nearly every key.
- A bucket directory is one more thing to store, version and distribute, but makes rebalancing cheap and incremental.
- Too few buckets limits how finely you can balance; pick a count far above any future shard count.
- Hot keys and cross-shard queries/transactions are not solved by either scheme.

## Interview angle

- Why does `hash % N` hurt when you add a node, and what fraction of keys move?
- How would you migrate a bucket online without downtime (dual writes, cutover)?
- How do you pick a shard key, and what happens with a hot key or a skewed distribution?
- Compare with consistent hashing: where is the mapping stored and who owns it?

## In the wild

Many sharded systems use a fixed number of logical partitions mapped to nodes, for example Redis Cluster's 16384 hash slots and Elasticsearch/Kafka-style fixed partition counts.

## Code

- [Python implementation](../../python/sharding.py)
- [Python tests](../../python/tests/test_sharding.py)
- [Java implementation](../../java/src/main/java/Sharding.java)
- [Java tests](../../java/src/test/java/ShardingTest.java)

## Run

```bash
# Python tests (from the repo root)
cd python && python3 -m pytest -q tests/test_sharding.py && python3 sharding.py && cd ..

# Java tests (needs Java 17+ and Maven)
cd java && mvn -q test -Dtest=ShardingTest && cd ..

# Java demo without Maven
mkdir -p out && javac -d out java/src/main/java/Sharding.java && java -cp out Sharding
```
