# 21. Unique ID Generation (Snowflake)

Many machines need to mint ids without calling a central counter on every write. A Snowflake-style id packs a 41-bit millisecond timestamp (since a custom epoch), a 10-bit machine id and a 12-bit per-millisecond sequence into 64 bits. Ids are unique across machines, sort roughly by creation time, and one machine can issue 4096 ids per millisecond. The generator waits for the next millisecond when the sequence overflows and refuses to issue ids if the clock moves backwards, since that could duplicate an id. If the wait is interrupted, the old state must stay: a sequence that has already wrapped to 0 would hand out old ids again.

```mermaid
flowchart TD
    A["next_id()"] --> B["read clock in ms"]
    B --> C{"now < last_ms?"}
    C -->|yes| E["raise ClockMovedBackwards"]
    C -->|no| D{"now == last_ms?"}
    D -->|no| F["sequence = 0"]
    D -->|yes| G["sequence = (sequence + 1) & 4095"]
    G --> H{"sequence == 0?"}
    H -->|yes| I["wait until next millisecond"]
    H -->|no| J
    I --> J["compose: timestamp | machine | sequence"]
    F --> J
```

## Tradeoffs

- Needs no coordination per id, but every machine needs a unique machine id assigned somewhere (config, etcd, ZooKeeper).
- Time-ordered ids are index friendly (append-heavy B-trees) but leak creation time and rough volume.
- Correctness depends on the clock: NTP steps backwards can duplicate ids, so refuse or wait rather than continue.
- 41 bits of milliseconds last about 69 years from the epoch; the layout trades range for sequence and machine bits.
- Ordering is only per machine; across machines ids are roughly, not strictly, ordered.

## Interview angle

- Why not auto-increment or UUIDv4? Compare coordination, size, sortability and index locality.
- What happens when the clock goes backwards, and when 4096 ids are requested in one millisecond?
- How do you assign machine ids safely when instances autoscale and restart?
- Where does the 64-bit layout break down, and what would you change for more machines?

## In the wild

Twitter introduced Snowflake for tweet ids, and Instagram and Discord have described similar time-prefixed 64-bit id schemes. ULID and UUIDv7 follow the same idea of putting a timestamp first.

## Code

- [Python implementation](../../python/unique_ids.py)
- [Python tests](../../python/tests/test_unique_ids.py)
- [Java implementation](../../java/src/main/java/UniqueIds.java)
- [Java tests](../../java/src/test/java/UniqueIdsTest.java)

## Run

```bash
# Python tests (from the repo root)
cd python && python3 -m pytest -q tests/test_unique_ids.py && python3 unique_ids.py && cd ..

# Java tests (needs Java 17+ and Maven)
cd java && mvn -q test -Dtest=UniqueIdsTest && cd ..

# Java demo without Maven
mkdir -p out && javac -d out java/src/main/java/UniqueIds.java && java -cp out UniqueIds
```
