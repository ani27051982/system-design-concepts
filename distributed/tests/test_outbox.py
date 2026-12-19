import pytest

from outbox import (BrokerError, CrashAfterPublish, DedupingConsumer, FakePublisher,
                    InMemoryOutboxStore, Relay, unsent)


@pytest.fixture
def env():
    store, pub = InMemoryOutboxStore(), FakePublisher()
    return store, pub, Relay(store, pub, batch_size=10)


def test_order_and_outbox_written_together(env):
    store, pub, relay = env
    store.place_order("o1", 100)
    assert "o1" in store.orders and unsent(store) == [1]


def test_failed_transaction_leaves_nothing(env):
    store, pub, relay = env
    with pytest.raises(RuntimeError):
        store.place_order("o1", 100, fail_after_insert=True)
    assert store.orders == {} and store.outbox == []


def test_duplicate_order_rejected_atomically(env):
    store, pub, relay = env
    store.place_order("o1", 1)
    with pytest.raises(ValueError):
        store.place_order("o1", 2)
    assert len(store.outbox) == 1


def test_relay_publishes_in_order_and_marks_sent(env):
    store, pub, relay = env
    for i in range(3):
        store.place_order("o%d" % i, i)
    assert relay.run_once() == 3
    assert [m["event_id"] for m in pub.messages] == [1, 2, 3]
    assert unsent(store) == []
    assert relay.run_once() == 0


def test_broker_down_keeps_rows_unsent_then_recovers(env):
    store, pub, relay = env
    store.place_order("o1", 1)
    pub.available = False
    assert relay.run_once() == 0 and unsent(store) == [1]
    pub.available = True
    assert relay.run_once() == 1 and unsent(store) == []


def test_partial_failure_marks_only_published_rows(env):
    store, pub, relay = env
    for i in range(3):
        store.place_order("o%d" % i, i)
    pub.fail_after = 2
    assert relay.run_once() == 2
    assert unsent(store) == [3]


def test_batch_size_limits_work(env):
    store, pub, _ = env
    relay = Relay(store, pub, batch_size=2)
    for i in range(5):
        store.place_order("o%d" % i, i)
    assert relay.run_once() == 2 and unsent(store) == [3, 4, 5]


def test_crash_after_publish_causes_duplicate_that_consumer_dedupes(env):
    store, pub, relay = env
    store.place_order("o1", 1)
    pub.crash_after_publishes = 1
    with pytest.raises(CrashAfterPublish):
        relay.run_once()
    assert unsent(store) == [1] and store.locked == set()   # rolled back, lock released
    assert relay.run_once() == 1
    assert len(pub.messages) == 2                           # at-least-once: duplicate
    c = DedupingConsumer()
    assert c.consume_all(pub.messages) == 1
    assert len(c.processed) == 1


def test_skip_locked_concurrent_relays_get_disjoint_batches(env):
    store, pub, _ = env
    for i in range(4):
        store.place_order("o%d" % i, i)
    with store.transaction() as tx1:          # relay 1 holds locks on rows 1-2
        mine = tx1.fetch_unsent(2)
        assert [r["id"] for r in mine] == [1, 2]
        pub2 = FakePublisher()
        assert Relay(store, pub2, batch_size=10).run_once() == 2
        assert [m["event_id"] for m in pub2.messages] == [3, 4]   # skipped locked rows
    assert unsent(store) == [1, 2]            # relay 1 never marked its rows


def test_mark_sent_requires_lock(env):
    store, pub, _ = env
    store.place_order("o1", 1)
    with pytest.raises(ValueError):
        with store.transaction() as tx:
            tx.mark_sent([1])


def test_relay_rejects_bad_batch_size(env):
    store, pub, _ = env
    with pytest.raises(ValueError):
        Relay(store, pub, batch_size=0)


def test_consumer_dedupes_and_retries_after_handler_failure():
    calls = []

    def handler(m):
        calls.append(m["event_id"])
        if len(calls) == 1:
            raise RuntimeError("boom")

    c = DedupingConsumer(handler)
    msg = {"event_id": 7, "type": "x", "payload": {}}
    with pytest.raises(RuntimeError):
        c.consume(msg)
    assert c.consume(msg) is True      # not marked seen after failure
    assert c.consume(msg) is False     # now deduped
    assert calls == [7, 7]


def test_fake_publisher_raises_broker_error():
    p = FakePublisher()
    p.available = False
    with pytest.raises(BrokerError):
        p.publish("k", {})
