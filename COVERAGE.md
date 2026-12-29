# Test coverage

Both languages measure **100%**. The build fails if coverage drops below 100% (`fail_under = 100` in `python/.coveragerc`, JaCoCo `check` rule in `java/pom.xml`).

## Java (JaCoCo 0.8.12): 520 JUnit 5 tests, all passing

| Counter | Covered |
|---|---|
| Lines | 2315 of 2315 (100%) |
| Branches | 1016 of 1016 (100%) |
| Instructions | 12862 of 12862 (100%) |
| Methods | 546 of 546 (100%) |

Run: `cd java && mvn verify`, then open `java/target/site/jacoco/index.html`. A snapshot of the report is in `coverage-reports/java-jacoco/` (open `html/index.html`; raw `jacoco.xml` and `jacoco.csv` are next to it).

How it was measured: `mvn verify` with Maven 3.9, real JUnit 5.10.2 (Surefire 3.2.5) and JaCoCo 0.8.12: 520 tests, 0 failures, and the same figures as above. CI runs the same build on Java 17 on every push.

## Python (pytest-cov, line + branch): 371 tests, all passing

| Statements | Missed | Branches | Partial | Cover |
|---|---|---|---|---|
| 2061 | 0 | 562 | 0 | 100% |

Run (from `python/`): `pytest --cov --cov-config=.coveragerc --cov-report=term-missing --cov-report=xml --cov-report=html`. The snapshot is `coverage-reports/python-coverage.xml`; the HTML report is written to `python/htmlcov/`. `if __name__ == "__main__":` demo blocks are excluded.

## Tests that need real services

`distributed/` has 36 unit tests that run without services and 7 integration tests that need Redis, Postgres and Kafka. All 43 pass against the `docker compose` services (Redis 7, Postgres 16, Kafka 3.8 in KRaft mode), and CI runs them on every push. Together they cover 99% of lines and branches in `ratelimiter/`, `lock/` and `outbox/`; CI fails below 90%. See `distributed/README.md`.

## What 100% does and does not prove

It proves every line and branch of the teaching code is exercised by a test that asserts behaviour, and each implementation was also broken on purpose to confirm tests fail. It does not prove production readiness: the code is in-memory and single-process, as each file's header says.
