import pytest

import capstone_url_shortener as cu

T0 = 1_700_000_100_000


def make(**kw):
    now = [T0]
    return cu.UrlShortener(lambda: now[0], **kw), now


def test_base62_roundtrip_and_known_values():
    for n in (0, 1, 61, 62, 63, 3844, 10 ** 12, 2 ** 63 - 1):
        assert cu.base62_decode(cu.base62_encode(n)) == n
    assert cu.base62_encode(61) == "z" and cu.base62_encode(62) == "10"
    with pytest.raises(ValueError):
        cu.base62_encode(-1)


def test_generated_codes_unique_even_in_same_millisecond():
    svc, _ = make(rate_capacity=10 ** 6, rate_per_sec=1e9)
    codes = {svc.shorten("c", "https://example.com/%d" % i) for i in range(3000)}
    assert len(codes) == 3000


def test_ids_strictly_increase_and_embed_machine():
    g = cu.IdGenerator(7, lambda: T0)
    a, b = g.next_id(), g.next_id()
    assert b > a
    assert (a >> 12) & 0x3FF == 7


def test_clock_backwards_refused():
    now = [T0]
    g = cu.IdGenerator(1, lambda: now[0])
    g.next_id()
    now[0] -= 1
    with pytest.raises(RuntimeError):
        g.next_id()


def test_302_default_and_301_permanent():
    svc, _ = make()
    temp = svc.shorten("c", "https://example.com/t")
    perm = svc.shorten("c", "https://example.com/p", permanent=True)
    assert svc.resolve(temp) == (302, "https://example.com/t")
    assert svc.resolve(perm) == (301, "https://example.com/p")


def test_unknown_code_is_404_and_not_cached_or_counted():
    svc, _ = make()
    assert svc.resolve("missing") == (404, None)
    assert "missing" not in svc.cache
    assert svc.drain_analytics() == {}


def test_custom_alias_works_and_collision_rejected():
    svc, _ = make()
    assert svc.shorten("c", "https://example.com/1", alias="promo") == "promo"
    with pytest.raises(cu.AliasTaken):
        svc.shorten("c", "https://example.com/2", alias="promo")
    assert svc.resolve("promo") == (302, "https://example.com/1")


def test_invalid_alias_and_url_rejected():
    svc, _ = make()
    with pytest.raises(ValueError):
        svc.shorten("c", "https://example.com", alias="a/b")
    with pytest.raises(ValueError):
        svc.shorten("c", "https://example.com", alias="ab")
    with pytest.raises(ValueError):
        svc.shorten("c", "ftp://example.com")


def test_lru_cache_eviction_order_and_shard_reads():
    svc, _ = make(cache_size=2)
    a, b, c = (svc.shorten("c", "https://example.com/" + s) for s in "abc")
    svc.resolve(a)
    svc.resolve(b)
    assert svc.store.reads == 2
    svc.resolve(a)                       # hit, a becomes most recent
    assert svc.store.reads == 2 and svc.cache.hits == 1
    svc.resolve(c)                       # evicts b (least recent)
    assert a in svc.cache and c in svc.cache and b not in svc.cache
    svc.resolve(b)                       # miss again -> shard read
    assert svc.store.reads == 4


def test_rate_limit_per_client_and_refill():
    svc, now = make(rate_capacity=2, rate_per_sec=1.0)
    svc.shorten("a", "https://example.com/1")
    svc.shorten("a", "https://example.com/2")
    with pytest.raises(cu.RateLimited):
        svc.shorten("a", "https://example.com/3")
    svc.shorten("b", "https://example.com/4")      # other client unaffected
    now[0] += 1000                                  # one second refills one token
    svc.shorten("a", "https://example.com/5")
    with pytest.raises(cu.RateLimited):
        svc.shorten("a", "https://example.com/6")


def test_click_events_queued_then_aggregated_asynchronously():
    svc, _ = make()
    x = svc.shorten("c", "https://example.com/x")
    y = svc.shorten("c", "https://example.com/y")
    for code in (x, x, y):
        svc.resolve(code)
    assert len(svc.click_queue) == 3
    assert svc.drain_analytics() == {x: 2, y: 1}
    assert len(svc.click_queue) == 0


def test_codes_spread_across_shards():
    svc, _ = make(num_shards=4, rate_capacity=10 ** 6, rate_per_sec=1e9)
    for i in range(400):
        svc.shorten("c", "https://example.com/%d" % i)
    sizes = [len(s) for s in svc.store.shards]
    assert sum(sizes) == 400 and min(sizes) > 50


def test_sequence_exhausted_within_one_millisecond():
    now = [T0]
    gen = cu.IdGenerator(1, lambda: now[0])
    prev = -1
    for _ in range(4096):
        nid = gen.next_id()
        assert nid > prev
        prev = nid
    with pytest.raises(RuntimeError):
        gen.next_id()
    now[0] += 1
    assert gen.next_id() > prev


def test_generated_code_collision_with_alias_is_skipped():
    svc, _ = make()
    probe = cu.IdGenerator(1, lambda: T0)
    first, second = cu.base62_encode(probe.next_id()), cu.base62_encode(probe.next_id())
    svc.shorten("c", "https://example.com/alias", alias=first)
    code = svc.shorten("c", "https://example.com/gen")
    assert code == second != first
    assert svc.resolve(first) == (302, "https://example.com/alias")


def test_exhausted_sequence_never_hands_out_an_id_twice():
    gen = cu.IdGenerator(1, lambda: T0)
    ids = set()
    for _ in range(4096):
        ids.add(gen.next_id())
    for _ in range(3):  # still the same millisecond
        with pytest.raises(RuntimeError):
            gen.next_id()
    assert len(ids) == 4096
