import pytest

import outbox_cdc as oc


def setup():
    db, broker = oc.Database(), oc.Broker()
    return db, broker, oc.Relay(db, broker), oc.DedupingConsumer()


def test_commit_writes_both_tables():
    db, _, _, _ = setup()
    oc.place_order(db, "o1", 50)
    assert db.orders["o1"]["total"] == 50
    assert len(db.outbox) == 1 and db.outbox[0]["type"] == "OrderPlaced"
    assert db.outbox[0]["sent"] is False


def test_rollback_leaves_neither_row():
    db, _, _, _ = setup()
    with pytest.raises(RuntimeError):
        oc.place_order(db, "o1", 50, fail_after_insert=True)
    assert db.orders == {} and db.outbox == []


def test_rollback_does_not_burn_state_of_earlier_commits():
    db, _, _, _ = setup()
    oc.place_order(db, "o1", 1)
    with pytest.raises(RuntimeError):
        oc.place_order(db, "o2", 2, fail_after_insert=True)
    assert list(db.orders) == ["o1"] and len(db.outbox) == 1


def test_duplicate_order_aborts_whole_transaction():
    db, _, _, _ = setup()
    oc.place_order(db, "o1", 1)
    with pytest.raises(ValueError):
        oc.place_order(db, "o1", 2)
    assert db.orders["o1"]["total"] == 1 and len(db.outbox) == 1


def test_relay_publishes_and_marks_sent():
    db, broker, relay, _ = setup()
    oc.place_order(db, "o1", 1)
    oc.place_order(db, "o2", 2)
    assert relay.run_once() == 2
    assert [m["payload"]["order_id"] for m in broker.messages] == ["o1", "o2"]
    assert oc.unsent(db) == []
    assert relay.run_once() == 0 and len(broker.messages) == 2


def test_broker_outage_leaves_event_unsent_then_published_later():
    db, broker, relay, _ = setup()
    oc.place_order(db, "o1", 1)
    broker.available = False
    assert relay.run_once() == 0
    assert oc.unsent(db) == [1] and broker.messages == []
    broker.available = True
    assert relay.run_once() == 1
    assert len(broker.messages) == 1 and oc.unsent(db) == []


def test_outage_preserves_order_of_events():
    db, broker, relay, _ = setup()
    oc.place_order(db, "o1", 1)
    broker.available = False
    relay.run_once()
    oc.place_order(db, "o2", 2)
    broker.available = True
    relay.run_once()
    assert [m["event_id"] for m in broker.messages] == [1, 2]


def test_crash_after_publish_causes_duplicate_consumer_ignores():
    db, broker, relay, consumer = setup()
    oc.place_order(db, "o1", 1)
    relay.crash_before_mark = True
    with pytest.raises(oc.CrashAfterPublish):
        relay.run_once()
    assert oc.unsent(db) == [1] and len(broker.messages) == 1
    relay.run_once()  # restart: publishes again
    assert len(broker.messages) == 2
    assert consumer.drain(broker) == 1
    assert len(consumer.processed) == 1


def test_consumer_dedupes_by_event_id_only():
    c = oc.DedupingConsumer()
    assert c.consume({"event_id": 1}) is True
    assert c.consume({"event_id": 1}) is False
    assert c.consume({"event_id": 2}) is True


def test_rolled_back_transaction_does_not_consume_event_id():
    db, _, _, _ = setup()
    with pytest.raises(RuntimeError):
        oc.place_order(db, "o1", 1, fail_after_insert=True)
    oc.place_order(db, "o2", 2)
    assert db.outbox[0]["id"] == 1


def test_next_event_id_is_monotonic_from_one():
    db = oc.Database()
    assert [db.next_event_id(), db.next_event_id(), db.next_event_id()] == [1, 2, 3]


def test_overlapping_transactions_both_survive():
    db, broker = oc.Database(), oc.Broker()
    oc.place_order(db, "o0", 1)
    first, second = db.transaction(), db.transaction()
    with first as t1:
        with second as t2:
            t1.insert_order("o1", 1)
            t1.add_outbox("OrderPlaced", {"order_id": "o1"})
            t2.insert_order("o2", 2)
            t2.add_outbox("OrderPlaced", {"order_id": "o2"})
            oc.Relay(db, broker).run_once()  # marks o0 sent while both are open
    assert sorted(db.orders) == ["o0", "o1", "o2"]
    assert [r["sent"] for r in db.outbox] == [True, False, False]
    assert sorted(r["id"] for r in db.outbox) == [1, 2, 3]


def test_same_order_in_two_open_transactions_commits_once():
    db = oc.Database()
    with pytest.raises(ValueError):
        with db.transaction() as t1:
            t1.insert_order("o1", 1)
            with db.transaction() as t2:
                t2.insert_order("o1", 2)
    assert db.orders["o1"]["total"] == 2
    with pytest.raises(ValueError):
        with db.transaction() as t3:
            t3.insert_order("o9", 1)
            t3.insert_order("o9", 1)
    assert "o9" not in db.orders
