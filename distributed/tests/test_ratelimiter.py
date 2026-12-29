import fakeredis
import pytest

from ratelimiter import RedisTokenBucket


@pytest.fixture
def setup():
    t = [0.0]
    r = fakeredis.FakeRedis()
    return r, t, RedisTokenBucket(r, capacity=3, refill_rate=1, clock=lambda: t[0])


def test_burst_then_reject_then_refill(setup):
    r, t, rl = setup
    assert [rl.allow("a") for _ in range(4)] == [True, True, True, False]
    t[0] = 2.0
    assert rl.allow("a") and rl.allow("a") and not rl.allow("a")


def test_refill_capped_at_capacity(setup):
    r, t, rl = setup
    rl.allow("a")
    t[0] = 1000.0
    allowed, left = rl.check("a")
    assert allowed and left == pytest.approx(2.0)


def test_clients_are_independent(setup):
    r, t, rl = setup
    for _ in range(3):
        rl.allow("a")
    assert not rl.allow("a")
    assert rl.allow("b")


def test_cost_and_fractional_refill(setup):
    r, t, rl = setup
    assert rl.allow("a", cost=3)
    assert not rl.allow("a", cost=1)
    t[0] = 0.5
    allowed, left = rl.check("a", cost=1)
    assert not allowed and left == pytest.approx(0.5)
    t[0] = 1.0
    assert rl.allow("a")


def test_clock_going_backwards_does_not_add_tokens(setup):
    r, t, rl = setup
    t[0] = 10.0
    rl.allow("a", 3)
    t[0] = 5.0
    assert not rl.allow("a")


def test_key_has_ttl_of_full_refill_time(setup):
    r, t, rl = setup
    rl.allow("a")
    assert 0 < r.pttl("rl:a") <= 3000


def test_recovers_from_flushed_script_cache(setup):
    r, t, rl = setup
    r.script_flush()
    assert rl.allow("a")


def test_state_is_shared_between_instances():
    t = [0.0]
    r = fakeredis.FakeRedis()
    one = RedisTokenBucket(r, 2, 1, lambda: t[0])
    two = RedisTokenBucket(r, 2, 1, lambda: t[0])
    assert one.allow("a") and two.allow("a") and not one.allow("a") and not two.allow("a")


def test_invalid_args(setup):
    r, t, rl = setup
    with pytest.raises(ValueError):
        RedisTokenBucket(r, 0, 1, lambda: 0.0)
    with pytest.raises(ValueError):
        RedisTokenBucket(r, 1, 0, lambda: 0.0)
    with pytest.raises(ValueError):
        rl.allow("a", cost=0)


def test_servers_with_different_clocks_do_not_refill_the_same_second_twice(setup):
    r, t, _ = setup
    rl = RedisTokenBucket(r, capacity=1, refill_rate=1, clock=lambda: t[0])
    allowed = 0
    for i in range(20):  # two servers whose clocks differ by one second take turns
        t[0] = 100.0 + i % 2
        allowed += rl.allow("a")
    assert allowed == 2
