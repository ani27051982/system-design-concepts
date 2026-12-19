import pytest

import consistent_hashing as chm

KEYS = ["key-%d" % i for i in range(10000)]


def build(names, vnodes=200):
    ring = chm.HashRing(vnodes=vnodes)
    for n in names:
        ring.add_node(n)
    return ring


def test_stable_hash_is_deterministic_reference_value():
    assert chm.stable_hash("hello") == chm.stable_hash("hello")
    # md5("hello") = 5d41402abc4b2a76... -> first 8 bytes big-endian
    assert chm.stable_hash("hello") == 0x5D41402ABC4B2A76


def test_same_key_maps_to_same_node():
    ring = build(["a", "b", "c"])
    assert all(ring.get_node(k) == ring.get_node(k) for k in KEYS[:100])
    assert build(["a", "b", "c"]).get_node("x") == ring.get_node("x")


def test_adding_node_moves_under_35_percent_and_only_to_new_node():
    ring = build(["n1", "n2", "n3", "n4"])
    before = {k: ring.get_node(k) for k in KEYS}
    ring.add_node("n5")
    moved = [k for k in KEYS if ring.get_node(k) != before[k]]
    assert 0 < len(moved) / len(KEYS) < 0.35
    assert all(ring.get_node(k) == "n5" for k in moved)


def test_modulo_hashing_moves_far_more_keys_than_ring():
    mod4 = {k: chm.stable_hash(k) % 4 for k in KEYS}
    moved = sum(1 for k in KEYS if chm.stable_hash(k) % 5 != mod4[k])
    assert moved / len(KEYS) > 0.7


def test_removing_node_moves_only_its_keys():
    ring = build(["n1", "n2", "n3", "n4", "n5"])
    before = {k: ring.get_node(k) for k in KEYS}
    ring.remove_node("n3")
    for k in KEYS:
        after = ring.get_node(k)
        if before[k] == "n3":
            assert after != "n3"
        else:
            assert after == before[k]


def test_virtual_nodes_keep_load_within_1_5x_of_mean():
    ring = build(["n%d" % i for i in range(5)], vnodes=200)
    counts = {}
    for k in KEYS:
        n = ring.get_node(k)
        counts[n] = counts.get(n, 0) + 1
    mean = len(KEYS) / 5
    assert len(counts) == 5
    assert max(counts.values()) <= 1.5 * mean
    assert min(counts.values()) >= mean / 1.5


def test_more_vnodes_balance_better_than_one():
    def spread(vnodes):
        ring = build(["n%d" % i for i in range(5)], vnodes=vnodes)
        counts = {}
        for k in KEYS:
            n = ring.get_node(k)
            counts[n] = counts.get(n, 0) + 1
        return max(counts.values()) - min(counts.values())

    assert spread(200) < spread(1)


def test_empty_ring_raises():
    ring = chm.HashRing()
    with pytest.raises(chm.EmptyRingError):
        ring.get_node("k")
    with pytest.raises(chm.EmptyRingError):
        ring.get_nodes("k", 2)


def test_duplicate_add_and_unknown_remove_rejected():
    ring = build(["a"])
    with pytest.raises(ValueError):
        ring.add_node("a")
    with pytest.raises(KeyError):
        ring.remove_node("zzz")
    with pytest.raises(ValueError):
        chm.HashRing(vnodes=0)


def test_get_nodes_returns_distinct_replicas_starting_with_owner():
    ring = build(["a", "b", "c", "d"])
    for k in KEYS[:50]:
        reps = ring.get_nodes(k, 3)
        assert len(reps) == 3 and len(set(reps)) == 3
        assert reps[0] == ring.get_node(k)
    assert len(ring.get_nodes("k", 10)) == 4


def test_removing_last_node_empties_ring():
    ring = build(["a"])
    ring.remove_node("a")
    with pytest.raises(chm.EmptyRingError):
        ring.get_node("k")


def test_nodes_listed_in_insertion_order():
    ring = build(["b", "a", "c"], vnodes=5)
    assert ring.nodes() == ["b", "a", "c"]
    ring.remove_node("a")
    assert ring.nodes() == ["b", "c"]


def test_get_nodes_with_non_positive_count_is_empty():
    ring = build(["a", "b", "c"], vnodes=20)
    assert ring.get_nodes("k", 0) == []
    assert ring.get_nodes("k", -1) == []
    assert ring.get_nodes("k", 1) == [ring.get_node("k")]
