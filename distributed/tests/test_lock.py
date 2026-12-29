import time

import fakeredis
import pytest

from lock import FencedResource, RedisLockService, StaleTokenError


@pytest.fixture
def svc():
    return RedisLockService(fakeredis.FakeRedis(), default_ttl_ms=5000)


def test_mutual_exclusion_and_holder(svc):
    a = svc.acquire("job", "A")
    assert a is not None and a.token == 1
    assert svc.acquire("job", "B") is None
    assert svc.holder("job") == "A"


def test_tokens_strictly_increase_across_grants(svc):
    tokens = []
    for owner in ("A", "B", "C"):
        lease = svc.acquire("job", owner)
        tokens.append(lease.token)
        assert svc.release(lease)
    assert tokens == [1, 2, 3]


def test_failed_acquire_does_not_burn_a_token(svc):
    svc.acquire("job", "A")
    for _ in range(5):
        assert svc.acquire("job", "B") is None
    assert svc._r.get("lock:job:token") == b"1"


def test_expiry_lets_next_owner_in_with_higher_token(svc):
    a = svc.acquire("job", "A", ttl_ms=20)
    time.sleep(0.06)
    assert svc.holder("job") is None
    b = svc.acquire("job", "B")
    assert b.token > a.token


def test_release_is_compare_and_delete(svc):
    a = svc.acquire("job", "A", ttl_ms=20)
    time.sleep(0.06)
    b = svc.acquire("job", "B")
    assert svc.release(a) is False          # stale holder cannot delete B's lease
    assert svc.holder("job") == "B"
    assert svc.release(b) is True
    assert svc.holder("job") is None
    assert svc.release(b) is False


def test_renew_only_by_current_holder(svc):
    a = svc.acquire("job", "A", ttl_ms=100)
    assert svc.renew(a, ttl_ms=5000)
    assert svc._r.pttl("lock:job") > 1000
    svc.release(a)
    assert svc.renew(a) is False


def test_stale_renew_after_takeover_fails(svc):
    a = svc.acquire("job", "A", ttl_ms=20)
    time.sleep(0.06)
    svc.acquire("job", "B")
    assert svc.renew(a) is False


def test_same_owner_new_lease_not_confused_with_old(svc):
    a1 = svc.acquire("job", "A", ttl_ms=20)
    time.sleep(0.06)
    a2 = svc.acquire("job", "A")
    assert svc.release(a1) is False
    assert svc.release(a2) is True


def test_locks_are_per_name(svc):
    assert svc.acquire("x", "A").token == 1
    assert svc.acquire("y", "B").token == 1


def test_invalid_ttl(svc):
    with pytest.raises(ValueError):
        svc.acquire("job", "A", ttl_ms=0)


def test_fenced_resource_rejects_stale_token(svc):
    res = FencedResource()
    a = svc.acquire("job", "A", ttl_ms=20)
    time.sleep(0.06)
    b = svc.acquire("job", "B")
    res.write(b.token, "B")
    with pytest.raises(StaleTokenError):
        res.write(a.token, "A")
    assert res.value == "B" and res.log == [(b.token, "B")]


def test_fenced_resource_accepts_equal_and_higher():
    res = FencedResource()
    res.write(2, "x")
    res.write(2, "y")
    res.write(3, "z")
    assert res.value == "z" and res.max_token == 3


def test_renew_rejects_a_lease_time_that_is_not_positive(svc):
    lease = svc.acquire("job", "A")
    with pytest.raises(ValueError):
        svc.renew(lease, ttl_ms=0)
    assert svc.holder("job") == "A"
