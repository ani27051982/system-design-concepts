# 20. Bloom Filter

A Bloom filter answers "is this item in the set?" using a small bit array and k hash functions. If any of the item's k bits is 0 it is definitely absent; if all are 1 it is probably present. There are no false negatives, and the false-positive rate is tuned by sizing: m = -n ln(p) / (ln 2)^2 bits and k = (m/n) ln 2 hashes. It is used to skip expensive lookups for items that cannot exist.

```mermaid
flowchart LR
    Q["lookup(key)"] --> H["k hashes of key"]
    H --> B{"all k bits set?"}
    B -->|"no"| N["Definitely absent: skip the disk or DB read"]
    B -->|"yes"| M["Probably present: do the real lookup"]
```

## Tradeoffs
- Memory is tiny (about 9.6 bits per item at 1% error) but errors are one-sided: only false positives.
- Lower error rate costs more bits and more hash computations.
- Exceeding the planned item count degrades the error rate quickly.
- Plain filters cannot delete; counting or cuckoo filters can, at higher cost.

## Interview angle
- Why can it have false positives but never false negatives?
- How do you size one for n items and error rate p?
- Where does it help (LSM reads, cache penetration, dedupe)?
- What happens if you insert more than the expected items?

## In the wild
Bloom filters are used in LSM-tree databases such as Cassandra, HBase and RocksDB to avoid reading on-disk files that lack a key, and in Chrome's early Safe Browsing design.

## Code
- [Python implementation](../../python/bloom_filter.py)
- [Python tests](../../python/tests/test_bloom_filter.py)
- [Java implementation](../../java/src/main/java/BloomFilter.java)
- [Java tests](../../java/src/test/java/BloomFilterTest.java)

## Run

```bash
# Python tests (from the repo root)
cd python && python3 -m pytest -q tests/test_bloom_filter.py && python3 bloom_filter.py && cd ..

# Java tests (needs Java 17+ and Maven)
cd java && mvn -q test -Dtest=BloomFilterTest && cd ..

# Java demo without Maven
mkdir -p out && javac -d out java/src/main/java/BloomFilter.java && java -cp out BloomFilter
```
