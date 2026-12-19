# 09. SQL vs NoSQL

The choice between relational and document modelling is largely about data shape and access patterns. A normalized model stores each fact once and joins at read time, so an update touches one row but a read of an order with its user costs two lookups. An embedded document model copies the user into each order so the read is a single lookup, but renaming the user must rewrite every copy. This concept counts the operations in both models to make the tradeoff measurable.

```mermaid
flowchart LR
    subgraph Normalized
        O["orders row"] -->|"join on user_id"| U["users row"]
    end
    subgraph Embedded
        D["order document with embedded user"]
    end
    R1["read order + user"] -->|"2 ops"| O
    R2["read order + user"] -->|"1 op"| D
    N["rename user"] -->|"1 row"| U
    N2["rename user"] -->|"every copy"| D
```

## Tradeoffs

- Embedding makes the common read a single lookup and keeps related data together.
- Duplicated data multiplies write cost and risks stale copies when fan-out updates are missed.
- Normalization gives integrity (foreign keys) and flexible ad-hoc queries at the cost of joins.
- Many systems mix both: normalized source of truth plus denormalized read models.

## Interview angle

- How do you decide between embedding and referencing?
- What consistency problems appear when denormalized copies diverge, and how do you repair them?
- Which access patterns make joins expensive at scale and how do you mitigate them?
- Why is 'SQL vs NoSQL' a false binary today?

## In the wild

Relational databases like PostgreSQL and MySQL are built around joins and foreign keys, while document stores such as MongoDB explicitly recommend embedding data that is read together.

## Code

- [Python implementation](../../python/sql_vs_nosql.py)
- [Python tests](../../python/tests/test_sql_vs_nosql.py)
- [Java implementation](../../java/src/main/java/SqlVsNosql.java)
- [Java tests](../../java/src/test/java/SqlVsNosqlTest.java)

## Run

```bash
# Python tests (from the repo root)
cd python && python3 -m pytest -q tests/test_sql_vs_nosql.py && python3 sql_vs_nosql.py && cd ..

# Java tests (needs Java 17+ and Maven)
cd java && mvn -q test -Dtest=SqlVsNosqlTest && cd ..

# Java demo without Maven
mkdir -p out && javac -d out java/src/main/java/SqlVsNosql.java && java -cp out SqlVsNosql
```
