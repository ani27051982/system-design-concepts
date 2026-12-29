# distributed/ — Docker Compose demos for the in-memory teaching code

Real-store counterparts of `../python/rate_limiting.py`, `distributed_locks.py` and `outbox_cdc.py`, with the same names and ideas.

| Dir | What | Store |
|---|---|---|
| `ratelimiter/` | Token bucket in one atomic Lua script (EVALSHA), per-client keys with TTL, injectable clock passed as an argument | Redis 7 |
| `lock/` | Lease lock (`SET NX PX`), fencing token (`INCR`), Lua compare-and-delete release, `FencedResource` that rejects stale tokens | Redis 7 |
| `outbox/` | `schema.sql` (orders + outbox), relay using `SELECT ... FOR UPDATE SKIP LOCKED`, Kafka publisher behind a tiny `Publisher` interface, deduping consumer by event id | Postgres 16 + Kafka (KRaft) |

Design notes: lock acquire is a single Lua script (if the lease key is free: INCR, then SET with the new token) so a loser never burns a token and tokens cannot be granted out of order. Outbox delivery is at-least-once; ordering across concurrent relays is not guaranteed. The consumer's `seen` set is in memory (use a durable store in production). The lock is single-node Redis, not consensus-grade.

## Run

```bash
cd distributed
pip install -r requirements.txt

# Unit tests: no services needed (fakeredis + in-memory fakes)
python3 -m pytest -q

# Integration tests: real services
docker compose up -d          # wait until `docker compose ps` shows all healthy
REDIS_URL=redis://localhost:6379/0 \
POSTGRES_DSN=postgresql://app:app@localhost:5432/app \
KAFKA_BOOTSTRAP=localhost:9092 \
python3 -m pytest -q -m integration
docker compose down -v
```

Integration tests are skipped automatically when their env vars are unset. Compose credentials (`app/app`) are local-dev defaults, overridable via `POSTGRES_USER/PASSWORD/DB`; the ports are open on this computer only (`127.0.0.1`).

## What was and was not verified

Verified:
- `docker compose up -d --wait` brings up `redis:7`, `postgres:16` (schema loaded by the init mount) and `apache/kafka:3.8.0` (single-node KRaft), and all three healthchecks pass.
- All 7 integration tests pass against those containers: Redis rate limiter (including 10-thread atomicity), Redis lease lock with fencing tokens (including a 20-thread single winner), Postgres order and outbox in one transaction, `SKIP LOCKED` disjoint batches, and the outbox relay publishing to a real Kafka topic and reading the events back in order, with the deduping consumer ignoring replays.
- The 36 unit tests pass with no services (`fakeredis` with real Lua, in-memory fakes).
- Unit plus integration tests cover 99% of lines and branches in `ratelimiter/`, `lock/` and `outbox/`.
- CI (`distributed-integration` job) starts the same compose services and runs all of this on every push, failing if any integration test is skipped or coverage drops below 90%.
- Mutation sanity checks (each made tests fail, then reverted): removing the bucket capacity cap; making release an unconditional DEL; removing the SKIP-LOCKED row skip in the fake; removing the stale-token check; letting the bucket's clock go back; skipping `mark_sent`.

Not verified:
- Redis failover, real clock skew, and TTL behaviour under production-like conditions.
- Multi-broker Kafka, broker restarts and producer retries; the compose broker is a single local node.
