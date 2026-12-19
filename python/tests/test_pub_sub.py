import pytest

import pub_sub
from pub_sub import Topic


def test_same_key_same_partition():
    t = Topic("t", 8)
    parts = {t.publish("user-42", str(i)).partition for i in range(20)}
    assert len(parts) == 1


def test_partition_is_stable_and_in_range():
    t1, t2 = Topic("a", 5), Topic("b", 5)
    for k in ("x", "y", "order-9"):
        assert t1.partition_for(k) == t2.partition_for(k)
        assert 0 <= t1.partition_for(k) < 5


def test_order_preserved_within_key():
    t = Topic("t", 4)
    for i in range(10):
        t.publish("k", "v%d" % i)
    p = t.partition_for("k")
    assert [m.value for m in t.log(p)] == ["v%d" % i for i in range(10)]
    assert [m.offset for m in t.log(p)] == list(range(10))


def test_keys_spread_over_partitions():
    t = Topic("t", 4)
    parts = {t.publish("key-%d" % i, "v").partition for i in range(100)}
    assert parts == {0, 1, 2, 3}


def test_groups_have_independent_offsets():
    t = Topic("t", 1)
    for i in range(5):
        t.publish("k", str(i))
    first = t.consume("A", 0, 3)
    assert [m.value for m in first] == ["0", "1", "2"]
    assert t.committed("A", 0) == 3
    assert t.committed("B", 0) == 0
    assert [m.value for m in t.consume("B", 0)] == ["0", "1", "2", "3", "4"]
    assert [m.value for m in t.consume("A", 0)] == ["3", "4"]


def test_poll_without_commit_redelivers():
    t = Topic("t", 1)
    t.publish("k", "x")
    assert t.poll("g", 0) == t.poll("g", 0)
    t.commit("g", 0, 1)
    assert t.poll("g", 0) == []


def test_lag_and_seek_replay():
    t = Topic("t", 2)
    for i in range(6):
        t.publish("k%d" % i, "v")
    assert t.lag("g") == 6
    for p in range(2):
        t.consume("g", p)
    assert t.lag("g") == 0
    t.seek("g", 0, None)
    assert t.lag("g") == len(t.log(0))


def test_late_group_reads_full_history():
    t = Topic("t", 1)
    t.publish("k", "old")
    t.consume("early", 0)
    t.publish("k", "new")
    assert [m.value for m in t.consume("late", 0)] == ["old", "new"]


def test_errors():
    with pytest.raises(ValueError):
        Topic("t", 0)
    t = Topic("t", 2)
    with pytest.raises(IndexError):
        t.poll("g", 5)
    with pytest.raises(ValueError):
        t.commit("g", 0, 3)


def test_num_partitions_and_consume_on_empty_partition():
    t = Topic("t", 3)
    assert t.num_partitions == 3
    assert t.consume("g", 1, 5) == []
    assert t.committed("g", 1) == 0
    assert t.lag("g") == 0
