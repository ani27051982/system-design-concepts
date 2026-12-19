import pytest

from replication import Cluster, Session


def test_async_follower_read_is_stale_until_delivered():
    c = Cluster(["f1", "f2"], mode="async")
    c.write("k", "v1")
    assert c.read_leader("k") == "v1"
    assert c.read_follower("f1", "k") is None
    assert c.lag("f1") == 1
    c.deliver("f1")
    assert c.read_follower("f1", "k") == "v1"
    assert c.read_follower("f2", "k") is None  # f2 still behind
    assert c.lag("f1") == 0 and c.lag("f2") == 1


def test_stale_read_returns_old_value_not_just_missing():
    c = Cluster(["f1"], mode="async")
    c.write("k", "old")
    c.deliver_all()
    c.write("k", "new")
    assert c.read_follower("f1", "k") == "old"
    assert c.read_leader("k") == "new"


def test_sync_followers_never_lag():
    c = Cluster(["f1", "f2"], mode="sync")
    for i in range(5):
        c.write("k%d" % i, str(i))
    assert c.lag("f1") == 0 and c.lag("f2") == 0
    assert c.read_follower("f2", "k4") == "4"


def test_partial_delivery_counts_lag():
    c = Cluster(["f1"], mode="async")
    for i in range(5):
        c.write("k", str(i))
    assert c.deliver("f1", 2) == 2
    assert c.lag("f1") == 3
    assert c.read_follower("f1", "k") == "1"


def test_session_read_your_writes_routes_to_leader_when_follower_behind():
    c = Cluster(["f1"], mode="async")
    s = Session(c)
    s.write("profile", "new")
    assert c.read_follower("f1", "profile") is None  # raw follower read is stale
    assert s.read("profile", "f1") == "new"  # session falls back to the leader


def test_session_uses_follower_once_caught_up():
    c = Cluster(["f1"], mode="async")
    s = Session(c)
    s.write("a", "1")
    c.deliver_all()
    c.write("a", "2")  # another client writes; f1 is behind that, but not behind us
    assert s.read("a", "f1") == "1"


def test_failover_reports_exact_lost_writes_async():
    c = Cluster(["f1", "f2"], mode="async")
    for i in range(10):
        c.write("k%d" % i, str(i))
    c.deliver("f1", 7)
    c.deliver("f2", 4)
    lost = c.failover()
    assert lost == 3  # f1 had 7 of 10
    assert c.leader.applied == 7
    assert c.read_leader("k6") == "6"
    assert c.read_leader("k7") is None
    assert "f1" not in c.followers


def test_failover_after_failover_new_writes_continue_sequence():
    c = Cluster(["f1", "f2"], mode="async")
    for i in range(4):
        c.write("k", str(i))
    c.deliver("f1", 3)
    assert c.failover() == 1
    assert c.write("k", "z") == 4
    c.deliver_all()
    assert c.read_follower("f2", "k") == "z"


def test_failover_loses_nothing_in_sync_mode():
    c = Cluster(["f1", "f2"], mode="sync")
    for i in range(6):
        c.write("k%d" % i, str(i))
    assert c.failover() == 0
    assert c.read_leader("k5") == "5"


def test_error_paths():
    with pytest.raises(ValueError):
        Cluster(["f1"], mode="bogus")
    with pytest.raises(RuntimeError):
        Cluster([], mode="sync").failover()
