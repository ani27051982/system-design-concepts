import threading

import pytest

import idempotency as idem


class Clock:
    def __init__(self) -> None:
        self.t = 0.0

    def __call__(self) -> float:
        return self.t


class Counter:
    def __init__(self) -> None:
        self.n = 0
        self.lock = threading.Lock()

    def __call__(self) -> str:
        with self.lock:
            self.n += 1
            return "result-%d" % self.n


def test_first_call_executes():
    s = idem.IdempotencyStore(Clock())
    c = Counter()
    assert s.execute("k1", "body", c) == "result-1"
    assert c.n == 1


def test_replay_returns_stored_result():
    s = idem.IdempotencyStore(Clock())
    c = Counter()
    first = s.execute("k1", "body", c)
    for _ in range(5):
        assert s.execute("k1", "body", c) == first
    assert c.n == 1


def test_different_keys_run_separately():
    s = idem.IdempotencyStore(Clock())
    c = Counter()
    assert s.execute("a", "b", c) == "result-1"
    assert s.execute("b", "b", c) == "result-2"


def test_same_key_different_body_is_conflict():
    s = idem.IdempotencyStore(Clock())
    c = Counter()
    s.execute("k1", "amount=5", c)
    with pytest.raises(idem.IdempotencyConflict):
        s.execute("k1", "amount=500", c)
    assert c.n == 1


def test_expiry_allows_reexecution():
    clock = Clock()
    s = idem.IdempotencyStore(clock, ttl=100)
    c = Counter()
    s.execute("k", "b", c)
    clock.t = 99.9
    assert s.execute("k", "b", c) == "result-1"
    clock.t = 100.0
    assert s.execute("k", "b", c) == "result-2"
    assert c.n == 2


def test_expired_key_accepts_new_body():
    clock = Clock()
    s = idem.IdempotencyStore(clock, ttl=10)
    c = Counter()
    s.execute("k", "one", c)
    clock.t = 10
    assert s.execute("k", "two", c) == "result-2"


def test_failed_operation_not_cached():
    s = idem.IdempotencyStore(Clock())
    attempts = []

    def op():
        attempts.append(1)
        if len(attempts) == 1:
            raise RuntimeError("boom")
        return "fine"

    with pytest.raises(RuntimeError):
        s.execute("k", "b", op)
    assert s.size() == 0
    assert s.execute("k", "b", op) == "fine"
    assert len(attempts) == 2


def test_30_concurrent_duplicates_execute_once():
    s = idem.IdempotencyStore(Clock())
    started = threading.Event()
    release = threading.Event()
    calls = []
    lock = threading.Lock()

    def slow_op():
        with lock:
            calls.append(1)
        started.set()
        release.wait(5)
        return "paid"

    results = []
    rlock = threading.Lock()

    def worker():
        r = s.execute("pay-1", "amount=10", slow_op)
        with rlock:
            results.append(r)

    threads = [threading.Thread(target=worker) for _ in range(30)]
    for t in threads:
        t.start()
    assert started.wait(5)
    release.set()
    for t in threads:
        t.join(10)
    assert len(calls) == 1
    assert results == ["paid"] * 30


def test_in_flight_duplicate_with_different_body_conflicts():
    s = idem.IdempotencyStore(Clock())
    errors = []

    def op():
        try:
            s.execute("k", "other", lambda: "x")
        except idem.IdempotencyConflict as e:
            errors.append(e)
        return "done"

    assert s.execute("k", "mine", op) == "done"
    assert len(errors) == 1


def test_invalid_ttl():
    with pytest.raises(ValueError):
        idem.IdempotencyStore(Clock(), ttl=0)


def _wait_until(pred):
    import time
    deadline = time.monotonic() + 5
    while not pred():
        assert time.monotonic() < deadline
        time.sleep(0.001)


def _is_blocked_in_wait(thread):
    import sys
    frame = sys._current_frames().get(thread.ident)
    names = []
    while frame is not None:
        names.append(frame.f_code.co_name)
        frame = frame.f_back
    return "wait" in names and "execute" in names


def test_waiter_shares_owners_failure():
    store = idem.IdempotencyStore(Clock(), ttl=1000)
    in_op = threading.Event()
    release = threading.Event()
    boom = RuntimeError("boom")
    errors = []

    def op():
        in_op.set()
        release.wait(5)
        raise boom

    def run(operation):
        try:
            store.execute("k", "b", operation)
        except RuntimeError as exc:
            errors.append(exc)

    owner = threading.Thread(target=run, args=(op,))
    owner.start()
    assert in_op.wait(5)
    waiter = threading.Thread(target=run, args=(lambda: "never",))
    waiter.start()
    # the waiter has found the in-flight record and is blocked inside Event.wait
    _wait_until(lambda: _is_blocked_in_wait(waiter))
    release.set()
    owner.join(5)
    waiter.join(5)
    assert len(errors) == 2
    assert errors[0] is boom and errors[1] is boom
    assert store.size() == 0
