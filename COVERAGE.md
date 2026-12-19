# Test coverage

Both languages measure **100%**. The build fails if coverage drops below 100% (`fail_under = 100` in `python/.coveragerc`, JaCoCo `check` rule in `java/pom.xml`).

## Java (JaCoCo 0.8.12): 503 JUnit 5 tests, all passing

| Counter | Covered |
|---|---|
| Lines | 2293 of 2293 (100%) |
| Branches | 988 of 988 (100%) |
| Instructions | 12686 of 12686 (100%) |
| Methods | 541 of 541 (100%) |

Run: `cd java && mvn verify`, then open `java/target/site/jacoco/index.html`. A snapshot of the report I measured is in `coverage-reports/java-jacoco/` (open `html/index.html`; raw `jacoco.xml` and `jacoco.csv` are next to it). The result was identical on four repeated runs.

How it was measured: `mvn verify` with Maven 3.9, real JUnit 5.10.2 (Surefire 3.2.5) and JaCoCo 0.8.12: 503 tests, 0 failures, and the same figures as above. CI runs the same build on Java 17 on every push.

## Python (pytest-cov, line + branch): 348 tests, all passing

| Statements | Missed | Branches | Partial | Cover |
|---|---|---|---|---|
| 2032 | 0 | 542 | 0 | 100% |

Run (from `python/`): `pytest --cov --cov-config=.coveragerc --cov-report=term-missing --cov-report=xml --cov-report=html`. Snapshots: `coverage-reports/python-coverage.xml` and `coverage-reports/python-html/index.html`. `if __name__ == "__main__":` demo blocks are excluded.

## Tests that need real services

`distributed/` has 34 unit tests that run without services and 7 integration tests that need Redis, Postgres and Kafka. All 41 pass against the `docker compose` services (Redis 7, Postgres 16, Kafka 3.8 in KRaft mode), and CI runs them on every push. Together they cover 99% of lines and branches in `ratelimiter/`, `lock/` and `outbox/`; CI fails below 90%. See `distributed/README.md`.

## What 100% does and does not prove

It proves every line and branch of the teaching code is exercised by a test that asserts behaviour, and each implementation was also broken on purpose to confirm tests fail. It does not prove production readiness: the code is in-memory and single-process, as each file's header says.
