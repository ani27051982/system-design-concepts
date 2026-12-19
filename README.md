# System Design Concepts: Java + Python, with tests and coverage

[![CI](https://github.com/ani27051982/system-design-concepts/actions/workflows/ci.yml/badge.svg)](https://github.com/ani27051982/system-design-concepts/actions/workflows/ci.yml)
[![python coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/system-design-concepts/badges/python.json)](https://github.com/ani27051982/system-design-concepts/actions/workflows/ci.yml)
[![java coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/system-design-concepts/badges/java.json)](https://github.com/ani27051982/system-design-concepts/actions/workflows/ci.yml)
[![distributed coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/system-design-concepts/badges/distributed.json)](https://github.com/ani27051982/system-design-concepts/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)

30 core system design concepts. Each has a diagram (Mermaid source and PNG), tradeoffs, an interview angle, and a working teaching implementation in **both Python and Java** with its own test suite (pytest and JUnit 5). CI runs everything on every push and publishes coverage reports.

- 60 implementation files (30 Python, 30 Java), 60 test files
- 348 pytest tests and 503 JUnit 5 tests
- 100% line and branch coverage in both languages, enforced in the build (see [COVERAGE.md](COVERAGE.md))
- `distributed/`: Redis rate limiter and lock, Postgres to Kafka outbox, with Docker Compose; CI starts the real services and runs the integration tests on every push

## Layout

```
concepts/NN-name/README.md     explanation, Mermaid diagram, tradeoffs, interview angle
diagrams/mermaid/*.mmd         diagram sources (edit these)
diagrams/png/*.png             rendered diagrams
diagrams/linkedin/*.png        post-ready 1200x627 images (title + diagram)
distributed/                   Docker Compose demos: Redis limiter and lock, Postgres to Kafka outbox
python/*.py, python/tests/     one module and one pytest file per concept
java/src/main/java/            one class per concept (default package, nested helper types)
java/src/test/java/            one JUnit 5 test class per concept
java/pom.xml                   Maven build with JaCoCo coverage
python/.coveragerc             coverage settings (line + branch)
coverage-reports/              snapshots of the Java (JaCoCo) and Python coverage reports
.github/workflows/ci.yml       Python (3.9, 3.12), Java 17, distributed unit and Docker Compose integration jobs, coverage badges
```

## Concept index

| # | Concept | Code |
|---|---|---|
| 01 | [Scalability](concepts/01-scalability/README.md) | Java + Python |
| 02 | [Load Balancing](concepts/02-load-balancing/README.md) | Java + Python |
| 03 | [Caching](concepts/03-caching/README.md) | Java + Python |
| 04 | [CDN](concepts/04-cdn/README.md) | Java + Python |
| 05 | [Consistent Hashing](concepts/05-consistent-hashing/README.md) | Java + Python |
| 06 | [Sharding](concepts/06-sharding/README.md) | Java + Python |
| 07 | [Replication](concepts/07-replication/README.md) | Java + Python |
| 08 | [CAP and PACELC](concepts/08-cap-pacelc/README.md) | Java + Python |
| 09 | [SQL vs NoSQL](concepts/09-sql-vs-nosql/README.md) | Java + Python |
| 10 | [Indexing: B-tree and LSM](concepts/10-indexing/README.md) | Java + Python |
| 11 | [Rate Limiting](concepts/11-rate-limiting/README.md) | Java + Python |
| 12 | [Circuit Breaker](concepts/12-circuit-breaker/README.md) | Java + Python |
| 13 | [Retries and Backoff](concepts/13-retries-backoff/README.md) | Java + Python |
| 14 | [Idempotency](concepts/14-idempotency/README.md) | Java + Python |
| 15 | [Message Queues](concepts/15-message-queues/README.md) | Java + Python |
| 16 | [Pub/Sub with Partitions and Consumer Groups](concepts/16-pub-sub/README.md) | Java + Python |
| 17 | [Saga: Distributed Transactions with Compensations](concepts/17-saga/README.md) | Java + Python |
| 18 | [Consensus: Raft-Style Leader Election](concepts/18-consensus/README.md) | Java + Python |
| 19 | [API Gateway and Service Discovery](concepts/19-api-gateway-discovery/README.md) | Java + Python |
| 20 | [Bloom Filter](concepts/20-bloom-filter/README.md) | Java + Python |
| 21 | [Unique ID Generation (Snowflake)](concepts/21-unique-ids/README.md) | Java + Python |
| 22 | [Distributed Locks and Fencing Tokens](concepts/22-distributed-locks/README.md) | Java + Python |
| 23 | [Observability: Traces, Logs and Metrics](concepts/23-observability/README.md) | Java + Python |
| 24 | [Search with an Inverted Index](concepts/24-search-inverted-index/README.md) | Java + Python |
| 25 | [Real-Time Delivery: WebSockets, Rooms and a Backplane](concepts/25-realtime-websockets/README.md) | Java + Python |
| 26 | [Transactional Outbox and CDC](concepts/26-outbox-cdc/README.md) | Java + Python |
| 27 | [CQRS and Event Sourcing](concepts/27-cqrs-event-sourcing/README.md) | Java + Python |
| 28 | [Blob Storage and Resumable Uploads](concepts/28-blob-storage-uploads/README.md) | Java + Python |
| 29 | [Geospatial Indexing](concepts/29-geospatial/README.md) | Java + Python |
| 30 | [Capstone: URL Shortener](concepts/30-capstone-url-shortener/README.md) | Java + Python |

## Run the tests

```bash
# Python 3.9+
pip install -r python/requirements-dev.txt
cd python && pytest                                   # all 348 tests, fails below 100% coverage
pytest --cov --cov-config=.coveragerc --cov-report=term-missing --cov-report=html   # coverage, report in python/htmlcov

# Java 17+ and Maven
cd java && mvn verify                                 # tests + JaCoCo report in java/target/site/jacoco/index.html
```

## Quick demos (no test framework)

```bash
cd python && for f in *.py; do [ "$f" != conftest.py ] && python3 "$f"; done      # each prints "... ok"
cd .. && mkdir -p out && javac -d out java/src/main/java/*.java
for f in java/src/main/java/*.java; do java -cp out "$(basename "$f" .java)"; done
```

## Re-render diagrams

```bash
npm i -g @mermaid-js/mermaid-cli
for f in diagrams/mermaid/*.mmd; do mmdc -i "$f" -o "diagrams/png/$(basename "${f%.mmd}").png" -b white -s 2 -w 1200; done
```

## Notes

Teaching implementations: in-memory, single-process, with injectable clocks so tests are deterministic. Each file's header says what you would change for production (for example Redis with Lua scripts for a distributed rate limiter, or a real Raft library for consensus). Tests were also sanity-checked by deliberately breaking each implementation once and confirming a test fails. "In the wild" notes come from public papers, engineering blogs and documentation; check the source before quoting specifics.

Licence: MIT.
