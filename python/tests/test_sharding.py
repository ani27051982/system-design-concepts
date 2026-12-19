import pytest

from sharding import BucketDirectory, ModNRouter, ShardedStore, moved_fraction, stable_hash

KEYS = ["user:%d" % i for i in range(20000)]


def test_stable_hash_is_deterministic():
    assert stable_hash("abc") == stable_hash("abc")
    assert stable_hash("abc") != stable_hash("abd")


def test_mod_n_moves_about_80_percent_going_4_to_5():
    frac = moved_fraction(KEYS, ModNRouter(4), ModNRouter(5))
    assert 0.75 < frac < 0.85


def test_bucket_directory_moves_about_20_percent_going_4_to_5():
    before = BucketDirectory([0, 1, 2, 3])
    after = BucketDirectory([0, 1, 2, 3])
    after.add_shard(4)
    frac = moved_fraction(KEYS, before, after)
    assert 0.16 < frac < 0.24


def test_moved_keys_go_only_to_the_new_shard():
    before = BucketDirectory([0, 1, 2, 3])
    after = BucketDirectory([0, 1, 2, 3])
    after.add_shard(4)
    for k in KEYS:
        if before.shard_for(k) != after.shard_for(k):
            assert after.shard_for(k) == 4


def test_new_shard_gets_fair_share_of_buckets():
    d = BucketDirectory([0, 1, 2, 3])
    moved = d.add_shard(4)
    assert len(moved) == 1024 // 5
    counts = [len(d.buckets_of(s)) for s in range(5)]
    assert max(counts) - min(counts) <= 2
    assert sum(counts) == 1024


def test_no_key_lost_on_rebalance():
    store = ShardedStore([0, 1, 2, 3])
    for k in KEYS[:5000]:
        store.put(k, "v-" + k)
    moved = store.add_shard(4)
    assert 0 < moved < 5000 * 0.3
    assert store.size() == 5000
    for k in KEYS[:5000]:
        assert store.get(k) == "v-" + k
    assert len(store.data[4]) == moved


def test_keys_live_on_the_shard_the_directory_says():
    store = ShardedStore([0, 1, 2])
    for k in KEYS[:500]:
        store.put(k, "x")
    store.add_shard(3)
    for sid, items in store.data.items():
        for k in items:
            assert store.directory.shard_for(k) == sid


def test_missing_key_returns_none_and_overwrite_works():
    store = ShardedStore([0, 1])
    assert store.get("nope") is None
    store.put("a", "1")
    store.put("a", "2")
    assert store.get("a") == "2"
    assert store.size() == 1


def test_error_paths():
    with pytest.raises(ValueError):
        ModNRouter(0)
    with pytest.raises(ValueError):
        BucketDirectory([])
    with pytest.raises(ValueError):
        BucketDirectory([0, 1, 2], num_buckets=2)
    d = BucketDirectory([0, 1])
    with pytest.raises(ValueError):
        d.add_shard(1)


def test_mod_n_spreads_keys_evenly():
    r = ModNRouter(4)
    counts = [0] * 4
    for k in KEYS:
        counts[r.shard_for(k)] += 1
    assert all(abs(c - len(KEYS) / 4) < len(KEYS) * 0.03 for c in counts)
