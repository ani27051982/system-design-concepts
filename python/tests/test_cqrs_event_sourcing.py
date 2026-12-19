import pytest

import cqrs_event_sourcing as es


def make(snapshot_every=0):
    store = es.EventStore()
    return store, es.AccountService(store, snapshot_every)


def test_balance_is_fold_over_events():
    store, svc = make()
    svc.deposit("a", 100)
    svc.withdraw("a", 30)
    svc.deposit("a", 5)
    assert svc.load("a").balance == 75
    assert svc.load("a").version == 3
    assert store.read("a") == [es.Event("Deposited", 100), es.Event("Withdrawn", 30),
                               es.Event("Deposited", 5)]


def test_time_travel_to_any_version():
    _, svc = make()
    svc.deposit("a", 100)
    svc.withdraw("a", 30)
    svc.deposit("a", 5)
    assert [svc.load("a", at_version=v).balance for v in range(4)] == [0, 100, 70, 75]


def test_stale_writer_rejected_and_nothing_appended():
    store, svc = make()
    svc.deposit("a", 100)
    with pytest.raises(es.ConcurrencyError):
        svc.deposit("a", 50, expected_version=0)
    assert store.version("a") == 1
    assert svc.load("a").balance == 100


def test_matching_expected_version_succeeds():
    _, svc = make()
    svc.deposit("a", 10)
    assert svc.deposit("a", 5, expected_version=1) == 2


def test_snapshot_replay_equals_full_replay_and_replays_less():
    _, svc = make(snapshot_every=3)
    for i in range(1, 8):
        svc.deposit("a", i)
    assert svc.snapshots["a"][0] == 6
    svc.events_replayed = 0
    fast = svc.load("a")
    fast_cost = svc.events_replayed
    svc.events_replayed = 0
    full = svc.load("a", use_snapshot=False)
    assert (fast.balance, fast.version) == (full.balance, full.version) == (28, 7)
    assert fast_cost == 1 and svc.events_replayed == 7


def test_time_travel_before_snapshot_ignores_snapshot():
    _, svc = make(snapshot_every=3)
    for i in range(1, 8):
        svc.deposit("a", i)
    assert svc.load("a", at_version=2).balance == 3
    assert svc.load("a", at_version=6).balance == 21


def test_overdraft_rejected_without_events():
    store, svc = make()
    svc.deposit("a", 10)
    with pytest.raises(es.InsufficientFunds):
        svc.withdraw("a", 11)
    assert store.version("a") == 1


def test_invalid_amount_rejected():
    _, svc = make()
    with pytest.raises(ValueError):
        svc.deposit("a", 0)
    with pytest.raises(ValueError):
        svc.withdraw("a", -5)


def test_read_model_is_eventually_consistent_and_incremental():
    store, svc = make()
    rm = es.BalanceReadModel()
    svc.deposit("a", 100)
    assert rm.balances.get("a") is None  # not caught up yet
    assert rm.catch_up(store) == 1
    svc.withdraw("a", 40)
    svc.deposit("b", 7)
    assert rm.catch_up(store) == 2
    assert rm.balances == {"a": 60, "b": 7}
    assert rm.tx_count == {"a": 2, "b": 1}
    assert rm.catch_up(store) == 0


def test_streams_are_independent():
    _, svc = make()
    svc.deposit("a", 1)
    svc.deposit("b", 2)
    assert svc.load("a").balance == 1 and svc.load("b").balance == 2


def test_unknown_event_type_rejected_by_aggregate():
    acct = es.Account(10, 2)
    with pytest.raises(ValueError):
        acct.apply(es.Event("Bogus", 1))
    assert (acct.balance, acct.version) == (10, 2)
