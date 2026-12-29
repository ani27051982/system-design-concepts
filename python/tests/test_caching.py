import pytest

import caching as ch


class Clock:
    def __init__(self):
        self.t = 0.0

    def __call__(self):
        return self.t


def test_lru_evicts_least_recently_used_first():
    c = ch.LRUCache(2)
    c.put("a", 1)
    c.put("b", 2)
    c.put("c", 3)
    assert c.get("a") is ch.MISS
    assert c.get("b") == 2
    assert c.get("c") == 3


def test_read_refreshes_recency():
    c = ch.LRUCache(2)
    c.put("a", 1)
    c.put("b", 2)
    assert c.get("a") == 1  # a is now most recent
    c.put("c", 3)           # evicts b, not a
    assert c.get("b") is ch.MISS
    assert c.get("a") == 1
    assert c.keys() == ["c", "a"]


def test_put_existing_key_refreshes_and_updates():
    c = ch.LRUCache(2)
    c.put("a", 1)
    c.put("b", 2)
    c.put("a", 10)
    c.put("c", 3)
    assert c.get("b") is ch.MISS
    assert c.get("a") == 10


def test_ttl_boundary_is_exact():
    clk = Clock()
    c = ch.LRUCache(5, ttl=10, clock=clk)
    c.put("k", "v")
    clk.t = 9.999
    assert c.get("k") == "v"
    clk.t = 10.0  # now == stored_at + ttl -> expired
    assert c.get("k") is ch.MISS
    assert len(c) == 0


def test_rewriting_resets_ttl():
    clk = Clock()
    c = ch.LRUCache(5, ttl=10, clock=clk)
    c.put("k", 1)
    clk.t = 8
    c.put("k", 2)
    clk.t = 15
    assert c.get("k") == 2


def test_default_for_missing_key_and_none_values_cached():
    c = ch.LRUCache(2)
    assert c.get("x", default="d") == "d"
    c.put("n", None)
    assert c.get("n") is None


def test_invalid_capacity_rejected():
    import pytest
    with pytest.raises(ValueError):
        ch.LRUCache(0)


def test_cache_aside_hits_source_once():
    calls = []

    def source(k):
        calls.append(k)
        return k.upper()

    ca = ch.CacheAside(ch.LRUCache(10), source)
    assert [ca.get("a") for _ in range(5)] == ["A"] * 5
    assert ca.source_calls == 1
    assert calls == ["a"]


def test_cache_aside_refetches_after_ttl_expiry():
    clk = Clock()
    ca = ch.CacheAside(ch.LRUCache(10, ttl=5, clock=clk), lambda k: k * 2)
    ca.get("x")
    clk.t = 5
    ca.get("x")
    assert ca.source_calls == 2


def test_write_through_updates_store_and_cache():
    store = {}
    wt = ch.WriteThrough(ch.LRUCache(2), store)
    wt.put("a", 1)
    assert store == {"a": 1}
    assert wt.cache.get("a") == 1
    wt.put("a", 2)
    assert store["a"] == 2 and wt.get("a") == 2


def test_write_through_read_miss_loads_from_store():
    store = {"z": 26}
    wt = ch.WriteThrough(ch.LRUCache(2), store)
    assert wt.get("z") == 26
    assert wt.cache.get("z") == 26


def test_write_back_defers_store_until_flush():
    store = {}
    wb = ch.WriteBack(5, store)
    wb.put("a", 1)
    wb.put("a", 2)
    assert store == {}
    assert wb.flush() == 1
    assert store == {"a": 2}
    assert wb.store_writes == 1
    assert wb.flush() == 0


def test_write_back_flushes_dirty_entry_on_eviction():
    store = {}
    wb = ch.WriteBack(2, store)
    wb.put("a", 1)
    wb.put("b", 2)
    wb.put("c", 3)  # evicts a, which is dirty
    assert store == {"a": 1}
    assert "a" not in wb.dirty


def test_delete_removes_key_and_ignores_absent_key():
    c = ch.LRUCache(3)
    c.put("a", 1)
    c.put("b", 2)
    c.delete("a")
    c.delete("never-there")
    assert c.keys() == ["b"]
    assert c.get("a") is ch.MISS


def test_write_back_read_miss_loads_from_store_and_caches_clean():
    store = {"s": 9}
    wb = ch.WriteBack(2, store)
    assert wb.get("s") == 9
    assert wb.cache.keys() == ["s"]
    assert "s" not in wb.dirty
    assert wb.get("s") == 9
    with pytest.raises(KeyError):
        wb.get("missing")
    assert wb.store_writes == 0


def test_write_back_evicting_clean_entry_does_not_write_store():
    store = {"s": 9}
    wb = ch.WriteBack(1, store)
    wb.get("s")
    wb.put("d", 1)  # evicts clean "s"
    assert wb.store_writes == 0
    assert store == {"s": 9}
    assert wb.dirty == {"d"}


def test_write_back_flush_writes_and_counts_an_expired_entry():
    clk = Clock()
    store = {}
    wb = ch.WriteBack(5, store, clock=clk, ttl=10)
    wb.put("a", 1)
    clk.t = 10.0
    assert wb.flush() == 1  # expired, but still the newest write
    assert store == {"a": 1}
    assert wb.store_writes == 1
    assert wb.dirty == set()


def test_write_back_flush_does_not_change_what_is_evicted_next():
    store = {}
    wb = ch.WriteBack(2, store)
    wb.put("old", 1)
    wb.cache.put("new", 2)  # clean, and used later than "old"
    wb.flush()
    assert wb.cache.keys() == ["old", "new"]


def test_write_back_flush_leaves_out_a_key_deleted_from_the_cache():
    store = {}
    wb = ch.WriteBack(2, store)
    wb.put("a", 1)
    wb.cache.delete("a")
    assert wb.flush() == 0 and store == {} and wb.dirty == set()
