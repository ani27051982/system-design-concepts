from itertools import combinations

import pytest

from cap_pacelc import QuorumError, QuorumStore


def test_strict_quorums_always_read_latest_for_every_write_and_read_set():
    checked = 0
    for n in range(1, 6):
        for w in range(1, n + 1):
            for r in range(1, n + 1):
                if w + r <= n:
                    continue
                for wset in combinations(range(n), w):
                    for rset in combinations(range(n), r):
                        s = QuorumStore(n, w, r)
                        s.write("k", "old", targets=list(range(n - w, n)))
                        s.write("k", "new", targets=list(wset))
                        assert s.read("k", targets=list(rset)) == "new", (n, w, r, wset, rset)
                        checked += 1
    assert checked > 100


def test_w1_r1_can_read_stale():
    s = QuorumStore(3, 1, 1)
    s.write("k", "v1", targets=[0])
    assert s.read("k", targets=[0]) == "v1"
    assert s.read("k", targets=[2]) is None  # replica 2 never saw it


def test_non_overlapping_quorums_are_exactly_the_stale_case():
    s = QuorumStore(4, 2, 2)  # W+R == N: overlap not guaranteed
    s.write("k", "v1", targets=[0, 1])
    assert s.read("k", targets=[2, 3]) is None
    assert s.read("k", targets=[1, 2]) == "v1"


def test_divergent_replicas_resolve_by_highest_version():
    s = QuorumStore(3, 1, 3)
    s.write("k", "a", targets=[0])
    s.write("k", "b", targets=[1])
    s.write("k", "c", targets=[2])
    assert s.read("k") == "c"
    assert s.read("k", targets=[0, 1, 2]) == "c"


def test_read_repair_fixes_stale_replicas_among_those_contacted():
    s = QuorumStore(3, 1, 3)
    s.write("k", "v", targets=[0])
    assert s.replicas[1].get("k") is None
    s.read("k", repair=True)
    assert s.replicas[1]["k"][1] == "v" and s.replicas[2]["k"][1] == "v"


def test_sync_replicas_converges_everyone():
    s = QuorumStore(3, 1, 1)
    s.write("k", "v1", targets=[0])
    s.write("j", "w1", targets=[2])
    s.sync_replicas()
    for i in range(3):
        assert s.read("k", targets=[i]) == "v1"
        assert s.read("j", targets=[i]) == "w1"


def test_partition_below_write_quorum_refuses():
    s = QuorumStore(3, 2, 2)
    s.partition([1, 2])  # only replica 0 reachable
    with pytest.raises(QuorumError):
        s.write("k", "v")
    assert s.replicas[0] == {}  # nothing partially written


def test_partition_below_read_quorum_refuses_but_minority_loss_is_fine():
    s = QuorumStore(3, 2, 2)
    s.write("k", "v")
    s.partition([2])
    assert s.read("k") == "v"  # 2 of 3 still reachable
    s.partition([1, 2])
    with pytest.raises(QuorumError):
        s.read("k")


def test_heal_restores_service():
    s = QuorumStore(3, 2, 2)
    s.partition([0, 1])
    with pytest.raises(QuorumError):
        s.write("k", "v")
    s.heal()
    s.write("k", "v")
    assert s.read("k") == "v"


def test_explicit_targets_on_partitioned_replica_refused_and_missing_key():
    s = QuorumStore(3, 1, 1)
    s.partition([0])
    with pytest.raises(QuorumError):
        s.write("k", "v", targets=[0])
    assert s.read("absent") is None


def test_invalid_configuration():
    with pytest.raises(ValueError):
        QuorumStore(3, 4, 1)
    with pytest.raises(ValueError):
        QuorumStore(3, 1, 0)
    with pytest.raises(ValueError):
        QuorumStore(0, 1, 1)


def test_one_replica_named_twice_is_not_a_quorum():
    s = QuorumStore(3, 2, 2)
    with pytest.raises(QuorumError):
        s.write("k", "v", targets=[0, 0])
    with pytest.raises(QuorumError):
        s.read("k", targets=[1, 1])
