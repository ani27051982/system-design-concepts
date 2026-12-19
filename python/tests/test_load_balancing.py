import pytest

import load_balancing as lbm


def test_round_robin_order():
    lb = lbm.LoadBalancer(["a", "b", "c"])
    assert [lb.acquire() for _ in range(7)] == ["a", "b", "c", "a", "b", "c", "a"]


def test_unhealthy_node_is_skipped():
    lb = lbm.LoadBalancer(["a", "b", "c"])
    lb.mark_down("b")
    assert [lb.acquire() for _ in range(4)] == ["a", "c", "a", "c"]


def test_restored_node_rejoins_rotation():
    lb = lbm.LoadBalancer(["a", "b", "c"])
    lb.mark_down("b")
    assert lb.acquire() == "a"
    assert lb.acquire() == "c"
    lb.mark_up("b")
    assert [lb.acquire() for _ in range(3)] == ["a", "b", "c"]


def test_all_down_raises():
    lb = lbm.LoadBalancer(["a", "b"])
    lb.mark_down("a")
    lb.mark_down("b")
    with pytest.raises(lbm.NoHealthyNodesError):
        lb.acquire()


def test_empty_pool_raises():
    with pytest.raises(lbm.NoHealthyNodesError):
        lbm.LoadBalancer([]).acquire()


def test_least_connections_picks_idle_node():
    lb = lbm.LoadBalancer(["a", "b", "c"], strategy="least_connections")
    assert lb.acquire() == "a"
    assert lb.acquire() == "b"
    assert lb.acquire() == "c"
    lb.release("b")
    assert lb.acquire() == "b"  # the only node with no in-flight work


def test_least_connections_prefers_lighter_node_over_order():
    lb = lbm.LoadBalancer(["a", "b"], strategy="least_connections")
    for _ in range(3):
        lb.active["a"] += 1
    lb.active["b"] += 1
    assert lb.acquire() == "b"
    assert lb.active == {"a": 3, "b": 2}


def test_least_connections_skips_unhealthy_idle_node():
    lb = lbm.LoadBalancer(["a", "b"], strategy="least_connections")
    lb.active["a"] = 5
    lb.mark_down("b")
    assert lb.acquire() == "a"


def test_health_check_probe_updates_flags():
    lb = lbm.LoadBalancer(["a", "b", "c"])
    lb.health_check(lambda n: n != "c")
    assert lb.healthy_nodes() == ["a", "b"]
    lb.health_check(lambda n: True)
    assert lb.healthy_nodes() == ["a", "b", "c"]


def test_release_without_acquire_errors():
    lb = lbm.LoadBalancer(["a"])
    with pytest.raises(ValueError):
        lb.release("a")


def test_unknown_strategy_rejected():
    with pytest.raises(ValueError):
        lbm.LoadBalancer(["a"], strategy="random")
