import threading
import time

import pytest

import cdn


def make(max_age=10):
    t = [0.0]
    origin = cdn.Origin()
    origin.publish("/a", b"v1", max_age=max_age)
    edge = cdn.Edge(origin, lambda: t[0])
    return t, origin, edge


def test_miss_then_hit_without_second_origin_call():
    t, origin, edge = make()
    assert edge.get("/a") == cdn.EdgeResult(b"v1", "MISS")
    assert edge.get("/a") == cdn.EdgeResult(b"v1", "HIT")
    assert origin.calls == 1


def test_fresh_until_exact_max_age_then_refetched():
    t, origin, edge = make(max_age=10)
    edge.get("/a")
    t[0] = 9.99
    assert edge.get("/a").status == "HIT"
    t[0] = 10.0
    assert edge.get("/a").status == "REVALIDATED"
    assert origin.calls == 2


def test_expired_entry_with_changed_content_is_refetched():
    t, origin, edge = make()
    edge.get("/a")
    origin.publish("/a", b"v2", max_age=10)
    t[0] = 10
    assert edge.get("/a") == cdn.EdgeResult(b"v2", "MISS")
    assert edge.get("/a") == cdn.EdgeResult(b"v2", "HIT")


def test_etag_revalidation_returns_304_and_extends_freshness():
    t, origin, edge = make(max_age=10)
    edge.get("/a")
    t[0] = 10
    assert edge.get("/a").status == "REVALIDATED"
    assert origin.not_modified == 1
    t[0] = 19.9  # freshness restarted at t=10
    assert edge.get("/a").status == "HIT"
    assert origin.calls == 2


def test_unknown_path_raises_and_is_not_cached():
    t, origin, edge = make()
    with pytest.raises(cdn.NotFoundError):
        edge.get("/missing")
    with pytest.raises(cdn.NotFoundError):
        edge.get("/missing")
    assert origin.calls == 2


def test_hashed_name_changes_with_content_and_is_stable():
    n1 = cdn.hashed_name("app.js", b"one")
    assert n1 == cdn.hashed_name("app.js", b"one")
    assert n1 != cdn.hashed_name("app.js", b"two")
    assert n1.startswith("app.") and n1.endswith(".js") and len(n1) == len("app.js") + 9
    assert cdn.hashed_name("LICENSE", b"x").startswith("LICENSE.")


def test_hashed_asset_deploy_never_serves_stale_content():
    t, origin, edge = make()
    old = origin.publish_asset("app.js", b"old")
    assert edge.get(old).body == b"old"
    new = origin.publish_asset("app.js", b"new")
    assert new != old
    assert edge.get(new).body == b"new"
    t[0] = 1000  # still well inside the one-year max-age
    assert edge.get(old).status == "HIT"
    assert origin.calls == 2


def test_40_concurrent_misses_cause_exactly_one_origin_call():
    t, origin, edge = make()
    origin.gate = threading.Event()
    results = []
    lock = threading.Lock()

    def worker():
        r = edge.get("/a")
        with lock:
            results.append(r)

    threads = [threading.Thread(target=worker) for _ in range(40)]
    for th in threads:
        th.start()
    assert origin.entered.wait(timeout=10)
    deadline = time.monotonic() + 10
    while edge.collapsed < 39 and time.monotonic() < deadline:
        pass  # spin until all waiters have joined the in-flight fetch
    origin.gate.set()
    for th in threads:
        th.join(timeout=10)
    assert origin.calls == 1
    assert len(results) == 40
    assert all(r.body == b"v1" for r in results)
    assert sorted(r.status for r in results).count("MISS") == 1
    assert sorted(r.status for r in results).count("COLLAPSED") == 39


def test_collapsed_waiters_share_origin_error():
    t, origin, edge = make()
    origin.gate = threading.Event()
    errors = []
    lock = threading.Lock()

    def worker():
        try:
            edge.get("/nope")
        except cdn.NotFoundError as exc:
            with lock:
                errors.append(exc)

    threads = [threading.Thread(target=worker) for _ in range(5)]
    for th in threads:
        th.start()
    assert origin.entered.wait(timeout=10)
    deadline = time.monotonic() + 10
    while edge.collapsed < 4 and time.monotonic() < deadline:
        pass
    origin.gate.set()
    for th in threads:
        th.join(timeout=10)
    assert origin.calls == 1
    assert len(errors) == 5


def test_waiters_get_a_timeout_when_the_leading_fetch_takes_too_long():
    origin = cdn.Origin()
    origin.publish("/slow", b"x")
    origin.gate = threading.Event()
    edge = cdn.Edge(origin, lambda: 0.0, wait_seconds=0.05)
    leader = threading.Thread(target=edge.get, args=("/slow",))
    leader.start()
    assert origin.entered.wait(5)
    with pytest.raises(TimeoutError):
        edge.get("/slow")
    origin.gate.set()
    leader.join(5)
    assert edge.get("/slow").status == "HIT"
