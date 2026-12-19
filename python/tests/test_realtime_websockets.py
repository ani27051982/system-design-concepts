import pytest

from realtime_websockets import Backplane, GatewayNode, compare_transports


def cluster(n=3):
    bp = Backplane()
    return bp, [GatewayNode("n%d" % i, bp) for i in range(n)]


def texts(msgs):
    return [m[3] for m in msgs]


def test_messages_cross_nodes_in_order():
    bp, (n0, n1, n2) = cluster()
    n0.connect("alice"); n1.connect("bob"); n2.connect("carol")
    for node, user in ((n0, "alice"), (n1, "bob"), (n2, "carol")):
        node.join(user, "general")
    for i in range(5):
        n0.send("alice", "general", "m%d" % i)
    expected = ["m0", "m1", "m2", "m3", "m4"]
    assert texts(n1.inbox("bob")) == expected
    assert texts(n2.inbox("carol")) == expected
    assert [m[1] for m in n1.inbox("bob")] == [1, 2, 3, 4, 5]


def test_interleaved_senders_seen_in_same_order_everywhere():
    bp, (n0, n1) = cluster(2)
    n0.connect("a"); n1.connect("b")
    n0.join("a", "r"); n1.join("b", "r")
    n0.send("a", "r", "1"); n1.send("b", "r", "2"); n0.send("a", "r", "3")
    assert texts(n0.inbox("a")) == texts(n1.inbox("b")) == ["1", "2", "3"]


def test_sender_receives_own_message():
    bp, (n0,) = cluster(1)
    n0.connect("a")
    n0.join("a", "r")
    n0.send("a", "r", "echo")
    assert texts(n0.inbox("a")) == ["echo"]


def test_rooms_are_isolated():
    bp, (n0, n1) = cluster(2)
    n0.connect("alice"); n1.connect("bob"); n1.connect("dave")
    n0.join("alice", "red"); n1.join("bob", "red"); n1.join("dave", "blue")
    n0.send("alice", "red", "secret")
    assert texts(n1.inbox("bob")) == ["secret"]
    assert n1.inbox("dave") == []


def test_disconnected_user_gets_nothing_and_no_replay_on_reconnect():
    bp, (n0, n1) = cluster(2)
    n0.connect("alice"); n1.connect("bob")
    n0.join("alice", "r"); n1.join("bob", "r")
    n0.send("alice", "r", "before")
    n1.disconnect("bob")
    n0.send("alice", "r", "while-away")
    with pytest.raises(KeyError):
        n1.inbox("bob")
    n1.connect("bob")
    n1.join("bob", "r")
    assert n1.inbox("bob") == []
    n0.send("alice", "r", "after")
    assert texts(n1.inbox("bob")) == ["after"]


def test_backplane_only_fans_out_to_nodes_with_members():
    bp, (n0, n1, n2) = cluster()
    n0.connect("a"); n1.connect("b")
    n0.join("a", "r"); n1.join("b", "r")
    n0.send("a", "r", "x")
    assert bp.deliveries == 2  # n2 has no member in r
    n1.disconnect("b")
    n0.send("a", "r", "y")
    assert bp.deliveries == 3  # n1 unsubscribed after its last member left


def test_cannot_send_without_joining_or_connecting():
    bp, (n0, n1) = cluster(2)
    n0.connect("a")
    with pytest.raises(PermissionError):
        n0.send("a", "r", "nope")
    with pytest.raises(KeyError):
        n1.send("ghost", "r", "nope")


def test_duplicate_connect_rejected_and_leave_stops_delivery():
    bp, (n0,) = cluster(1)
    n0.connect("a"); n0.connect("b")
    with pytest.raises(ValueError):
        n0.connect("a")
    n0.join("a", "r"); n0.join("b", "r")
    n0.leave("b", "r")
    n0.send("a", "r", "x")
    assert texts(n0.inbox("a")) == ["x"] and n0.inbox("b") == []


def test_transport_comparison_counts_requests():
    events = [1500, 4200, 9100]
    r = compare_transports(events, duration_ms=10000, poll_interval_ms=1000)
    assert r["polling"]["requests"] == 10
    assert r["sse"]["requests"] == 1
    assert r["websocket"]["requests"] == 1
    # waits until next tick: 500, 800, 900 ms
    assert r["polling"]["avg_latency_ms"] == pytest.approx((500 + 800 + 900) / 3)
    assert r["sse"]["avg_latency_ms"] == 0 and r["websocket"]["avg_latency_ms"] == 0
    assert r["websocket"]["bidirectional"] == 1 and r["sse"]["bidirectional"] == 0


def test_polling_cost_is_independent_of_traffic():
    quiet = compare_transports([], 60000, 2000)
    busy = compare_transports(list(range(100, 60000, 100)), 60000, 2000)
    assert quiet["polling"]["requests"] == busy["polling"]["requests"] == 30
    with pytest.raises(ValueError):
        compare_transports([], 1000, 0)
