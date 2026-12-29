import pytest

from distributed_locks import FencedResource, LockService, StaleTokenError


class Clock:
    def __init__(self):
        self.t = 0.0

    def __call__(self):
        return self.t


def make(ttl=10.0):
    c = Clock()
    return c, LockService(clock=c, default_ttl=ttl)


def test_leases_are_exclusive():
    c, svc = make()
    a = svc.acquire("L", "A")
    assert a is not None
    assert svc.acquire("L", "B") is None
    assert svc.holder("L") == "A"


def test_different_names_independent():
    c, svc = make()
    assert svc.acquire("L1", "A") is not None
    assert svc.acquire("L2", "B") is not None


def test_tokens_strictly_increase_across_grants():
    c, svc = make()
    tokens = []
    for owner in "ABC":
        lease = svc.acquire("L", owner)
        tokens.append(lease.token)
        assert svc.release(lease)
    assert tokens == [1, 2, 3]


def test_lease_expires_exactly_at_ttl():
    c, svc = make(ttl=10)
    svc.acquire("L", "A")
    c.t = 9.999
    assert svc.acquire("L", "B") is None
    c.t = 10.0
    b = svc.acquire("L", "B")
    assert b is not None and b.token == 2


def test_resource_rejects_stale_holder_after_expiry_and_regrant():
    c, svc = make(ttl=10)
    res = FencedResource()
    a = svc.acquire("L", "A")
    res.write(a.token, "a1")
    c.t = 11  # A is paused, lease expires
    b = svc.acquire("L", "B")
    res.write(b.token, "b1")
    with pytest.raises(StaleTokenError):
        res.write(a.token, "a2")  # A wakes up and still believes it owns the lock
    assert res.value == "b1"
    assert res.log == [(1, "a1"), (2, "b1")]


def test_same_holder_may_write_repeatedly_with_same_token():
    res = FencedResource()
    res.write(5, "x")
    res.write(5, "y")
    assert res.value == "y"


def test_release_by_stale_holder_does_not_free_new_lease():
    c, svc = make(ttl=5)
    a = svc.acquire("L", "A")
    c.t = 6
    b = svc.acquire("L", "B")
    assert svc.release(a) is False
    assert svc.holder("L") == "B"
    assert svc.release(b) is True
    assert svc.holder("L") is None


def test_renew_extends_live_lease_only():
    c, svc = make(ttl=10)
    a = svc.acquire("L", "A")
    c.t = 8
    a2 = svc.renew(a)
    assert a2 is not None and a2.expires_at == 18
    c.t = 15
    assert svc.acquire("L", "B") is None  # renewal kept it alive
    c.t = 19
    assert svc.renew(a2) is None  # expired, cannot be renewed


def test_acquire_after_release_is_immediate():
    c, svc = make()
    a = svc.acquire("L", "A")
    svc.release(a)
    assert svc.acquire("L", "B") is not None


def test_invalid_ttl_rejected():
    c, svc = make()
    with pytest.raises(ValueError):
        svc.acquire("L", "A", ttl=0)


def test_renew_rejects_a_lease_time_that_is_not_positive():
    svc = LockService(clock=lambda: 0.0)
    lease = svc.acquire("job", "A")
    with pytest.raises(ValueError):
        svc.renew(lease, ttl=0)
