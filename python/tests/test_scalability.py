import pytest

import scalability as sc


def test_shared_cart_survives_killing_the_serving_instance():
    c = sc.Cluster(shared=True)
    first = c.add_instance()
    c.add_instance()
    served_by = c.add_to_cart("s1", "book")
    assert served_by == first
    c.kill_instance(first)
    assert c.get_cart("s1") == ["book"]


def test_sticky_cart_is_lost_when_pinned_instance_dies():
    c = sc.Cluster(shared=False)
    first = c.add_instance()
    c.add_instance()
    assert c.add_to_cart("s1", "book") == first
    c.kill_instance(first)
    assert c.get_cart("s1") == []


def test_sticky_session_stays_on_same_instance():
    c = sc.Cluster(shared=False)
    c.add_instance()
    c.add_instance()
    names = {c.add_to_cart("s1", "i%d" % i) for i in range(5)}
    assert len(names) == 1
    assert c.get_cart("s1") == ["i0", "i1", "i2", "i3", "i4"]


def test_shared_mode_spreads_requests_across_instances():
    c = sc.Cluster(shared=True)
    c.add_instance()
    c.add_instance()
    names = [c.add_to_cart("s1", "x") for _ in range(4)]
    assert names == ["app-1", "app-2", "app-1", "app-2"]
    assert len(c.get_cart("s1")) == 4


def test_scale_out_new_instance_sees_existing_cart_when_shared():
    c = sc.Cluster(shared=True)
    c.add_instance()
    c.add_to_cart("s1", "pen")
    c.add_instance()
    # Next request goes to the new instance (round robin position 1).
    assert c.add_to_cart("s1", "ink") == "app-2"
    assert c.get_cart("s1") == ["pen", "ink"]


def test_sessions_are_isolated():
    c = sc.Cluster(shared=True)
    c.add_instance()
    c.add_to_cart("a", "x")
    c.add_to_cart("b", "y")
    assert c.get_cart("a") == ["x"]
    assert c.get_cart("b") == ["y"]


def test_no_instances_raises():
    c = sc.Cluster(shared=True)
    with pytest.raises(sc.NoInstancesError):
        c.add_to_cart("s", "x")
    c.add_instance()
    c.kill_instance("app-1")
    with pytest.raises(sc.NoInstancesError):
        c.get_cart("s")


def test_kill_unknown_instance_raises():
    c = sc.Cluster()
    with pytest.raises(KeyError):
        c.kill_instance("nope")


def test_sticky_session_repins_after_kill_and_keeps_new_items():
    c = sc.Cluster(shared=False)
    first = c.add_instance()
    second = c.add_instance()
    c.add_to_cart("s1", "a")
    c.kill_instance(first)
    assert c.add_to_cart("s1", "b") == second
    assert c.get_cart("s1") == ["b"]


def test_get_cart_returns_copy():
    c = sc.Cluster(shared=True)
    c.add_instance()
    c.add_to_cart("s", "x")
    c.get_cart("s").append("evil")
    assert c.get_cart("s") == ["x"]


def test_instances_listed_in_creation_order_and_shrink_on_kill():
    c = sc.Cluster(shared=False)
    assert c.add_instance() == "app-1"
    assert c.add_instance() == "app-2"
    assert c.instances() == ["app-1", "app-2"]
    c.kill_instance("app-1")
    assert c.instances() == ["app-2"]
