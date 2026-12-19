"""Integration tests against REAL services. Skipped unless the env vars are set:
REDIS_URL, POSTGRES_DSN, KAFKA_BOOTSTRAP."""
import os
import threading
import time
import uuid

import pytest

pytestmark = pytest.mark.integration

REDIS_URL = os.environ.get("REDIS_URL")
POSTGRES_DSN = os.environ.get("POSTGRES_DSN")
KAFKA_BOOTSTRAP = os.environ.get("KAFKA_BOOTSTRAP")

needs_redis = pytest.mark.skipif(not REDIS_URL, reason="REDIS_URL not set")
needs_pg = pytest.mark.skipif(not POSTGRES_DSN, reason="POSTGRES_DSN not set")
needs_kafka = pytest.mark.skipif(not (POSTGRES_DSN and KAFKA_BOOTSTRAP),
                                 reason="POSTGRES_DSN and KAFKA_BOOTSTRAP not both set")


@pytest.fixture
def redis_client():
    import redis
    r = redis.Redis.from_url(REDIS_URL)
    yield r
    r.close()


@pytest.fixture
def ns():
    return uuid.uuid4().hex[:8] + ":"   # isolates keys between runs


@needs_redis
def test_redis_rate_limiter(redis_client, ns):
    from ratelimiter import RedisTokenBucket
    t = [100.0]
    rl = RedisTokenBucket(redis_client, 3, 1, lambda: t[0], prefix="rl:" + ns)
    assert [rl.allow("a") for _ in range(4)] == [True, True, True, False]
    t[0] = 102.0
    assert rl.allow("a") and rl.allow("a") and not rl.allow("a")
    assert 0 < redis_client.pttl("rl:" + ns + "a") <= 3000
    redis_client.delete("rl:" + ns + "a")


@needs_redis
def test_redis_rate_limiter_atomic_under_threads(redis_client, ns):
    from ratelimiter import RedisTokenBucket
    rl = RedisTokenBucket(redis_client, 50, 0.0001, lambda: 1000.0, prefix="rl:" + ns)
    results = []

    def worker():
        for _ in range(20):
            results.append(rl.allow("shared"))

    ts = [threading.Thread(target=worker) for _ in range(10)]
    [x.start() for x in ts]
    [x.join() for x in ts]
    assert sum(results) == 50 and len(results) == 200
    redis_client.delete("rl:" + ns + "shared")


@needs_redis
def test_redis_lock_lease_fencing(redis_client, ns):
    from lock import FencedResource, RedisLockService, StaleTokenError
    svc = RedisLockService(redis_client, prefix="lock:" + ns)
    res = FencedResource()
    a = svc.acquire("job", "A", ttl_ms=100)
    assert a and svc.acquire("job", "B") is None
    time.sleep(0.25)
    b = svc.acquire("job", "B")
    assert b.token > a.token
    assert svc.release(a) is False and svc.holder("job") == "B"
    res.write(b.token, "B")
    with pytest.raises(StaleTokenError):
        res.write(a.token, "A")
    assert svc.release(b)
    redis_client.delete("lock:" + ns + "job:token")


@needs_redis
def test_redis_lock_single_winner_under_threads(redis_client, ns):
    from lock import RedisLockService
    svc = RedisLockService(redis_client, prefix="lock:" + ns)
    wins = []

    def worker(i):
        lease = svc.acquire("race", "w%d" % i, ttl_ms=5000)
        if lease:
            wins.append(lease)

    ts = [threading.Thread(target=worker, args=(i,)) for i in range(20)]
    [x.start() for x in ts]
    [x.join() for x in ts]
    assert len(wins) == 1 and wins[0].token == 1
    svc.release(wins[0])
    redis_client.delete("lock:" + ns + "race:token")


@pytest.fixture
def pg_store():
    import psycopg2
    from outbox.postgres import PostgresOutboxStore
    schema = os.path.join(os.path.dirname(__file__), "..", "outbox", "schema.sql")
    conn = psycopg2.connect(POSTGRES_DSN)
    with conn, conn.cursor() as cur:
        cur.execute(open(schema).read())
        cur.execute("TRUNCATE orders, outbox RESTART IDENTITY")
    conn.close()
    return PostgresOutboxStore(POSTGRES_DSN)


@needs_pg
def test_pg_order_and_outbox_atomic(pg_store):
    import psycopg2
    pg_store.place_order("o1", 10)
    with pytest.raises(RuntimeError):
        pg_store.place_order("o2", 20, fail_after_insert=True)
    conn = psycopg2.connect(POSTGRES_DSN)
    with conn, conn.cursor() as cur:
        cur.execute("SELECT count(*) FROM orders"); assert cur.fetchone()[0] == 1
        cur.execute("SELECT count(*) FROM outbox"); assert cur.fetchone()[0] == 1
    conn.close()


@needs_pg
def test_pg_skip_locked_disjoint_batches(pg_store):
    for i in range(4):
        pg_store.place_order("o%d" % i, i)
    with pg_store.transaction() as tx1:
        first = tx1.fetch_unsent(2)
        with pg_store.transaction() as tx2:
            second = tx2.fetch_unsent(10)
        assert {r["id"] for r in first}.isdisjoint({r["id"] for r in second})
        assert len(first) == 2 and len(second) == 2


@needs_kafka
def test_outbox_to_kafka_end_to_end(pg_store):
    from outbox import DedupingConsumer, Relay, unsent
    from outbox.kafka_io import KafkaPublisher, read_messages
    topic = "outbox-test-" + uuid.uuid4().hex[:8]
    pub = KafkaPublisher(KAFKA_BOOTSTRAP, topic)
    try:
        for i in range(3):
            pg_store.place_order("k%d" % i, i)
        relay = Relay(pg_store, pub, batch_size=10)
        assert relay.run_once() == 3 and relay.run_once() == 0
        msgs = read_messages(KAFKA_BOOTSTRAP, topic, "g-" + uuid.uuid4().hex[:6], 10000)
        assert [m["event_id"] for m in msgs] == [1, 2, 3]
        c = DedupingConsumer()
        assert c.consume_all(msgs + msgs) == 3      # replayed duplicates ignored
    finally:
        pub.close()
