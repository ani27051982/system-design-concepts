import pytest

import rate_limiting as rl


class Clock:
    def __init__(self) -> None:
        self.t = 0.0

    def __call__(self) -> float:
        return self.t


def test_bucket_burst_then_reject():
    c = Clock()
    b = rl.TokenBucket(5, 1, c)
    assert [b.allow() for _ in range(5)] == [True] * 5
    assert b.allow() is False


def test_bucket_refills_over_time():
    c = Clock()
    b = rl.TokenBucket(5, 2, c)
    for _ in range(5):
        b.allow()
    c.t = 1.0  # 2 tokens
    assert b.allow() and b.allow()
    assert not b.allow()


def test_bucket_partial_refill_not_enough():
    c = Clock()
    b = rl.TokenBucket(1, 1, c)
    assert b.allow()
    c.t = 0.5
    assert not b.allow()
    c.t = 1.0
    assert b.allow()


def test_bucket_never_exceeds_capacity_after_idle():
    c = Clock()
    b = rl.TokenBucket(3, 10, c)
    b.allow()
    c.t = 1000.0
    assert b.tokens == 3.0
    assert [b.allow() for _ in range(4)] == [True, True, True, False]


def test_bucket_cost_and_invalid_args():
    c = Clock()
    b = rl.TokenBucket(10, 1, c)
    assert b.allow(cost=7)
    assert not b.allow(cost=4)
    with pytest.raises(ValueError):
        b.allow(cost=0)
    with pytest.raises(ValueError):
        rl.TokenBucket(0, 1, c)
    with pytest.raises(ValueError):
        rl.TokenBucket(1, -1, c)


def test_bucket_clock_going_backwards_does_not_mint_tokens():
    c = Clock()
    c.t = 10.0
    b = rl.TokenBucket(2, 1, c)
    b.allow(); b.allow()
    c.t = 5.0
    assert not b.allow()


def test_window_limits_and_slides():
    c = Clock()
    w = rl.SlidingWindowLog(3, 10, c)
    assert w.allow(); c.t = 1; assert w.allow(); c.t = 2; assert w.allow()
    c.t = 3
    assert not w.allow()
    c.t = 10.5  # first entry (t=0) expired, others not
    assert w.allow()
    assert not w.allow()


def test_window_edge_exactly_at_boundary():
    c = Clock()
    w = rl.SlidingWindowLog(1, 10, c)
    assert w.allow()
    c.t = 9.999
    assert not w.allow()
    c.t = 10.0
    assert w.allow()


def test_window_has_no_boundary_burst():
    # fixed windows would allow 2x limit around a boundary; the log must not.
    c = Clock()
    w = rl.SlidingWindowLog(2, 10, c)
    c.t = 9.0
    assert w.allow() and w.allow()
    c.t = 11.0
    assert not w.allow()


def test_window_retry_after():
    c = Clock()
    w = rl.SlidingWindowLog(1, 10, c)
    assert w.retry_after() == 0.0
    w.allow()
    c.t = 4.0
    assert w.retry_after() == pytest.approx(6.0)


def test_rejected_requests_do_not_extend_window():
    c = Clock()
    w = rl.SlidingWindowLog(1, 10, c)
    assert w.allow()
    for i in range(1, 10):
        c.t = float(i)
        assert not w.allow()
    c.t = 10.0
    assert w.allow()


def test_per_client_isolation():
    c = Clock()
    lim = rl.PerClientLimiter(lambda: rl.TokenBucket(2, 1, c))
    assert lim.allow("a") and lim.allow("a")
    assert not lim.allow("a")
    assert lim.allow("b") and lim.allow("b")
    assert lim.clients() == 2


def test_per_client_with_window():
    c = Clock()
    lim = rl.PerClientLimiter(lambda: rl.SlidingWindowLog(1, 5, c))
    assert lim.allow("x")
    assert not lim.allow("x")
    assert lim.allow("y")
    c.t = 5.0
    assert lim.allow("x")


@pytest.mark.parametrize("limit,window", [(0, 1000), (-1, 1000), (1, 0), (1, -5)])
def test_window_rejects_each_invalid_config_side(limit, window):
    with pytest.raises(ValueError):
        rl.SlidingWindowLog(limit, window, Clock())


def test_token_bucket_does_not_refill_the_same_second_twice():
    t = [100.0]
    bucket = rl.TokenBucket(1, 1, lambda: t[0])
    allowed = 0
    for i in range(20):  # two servers whose clocks differ by one second take turns
        t[0] = 100.0 + i % 2
        allowed += bucket.allow()
    assert allowed == 2
