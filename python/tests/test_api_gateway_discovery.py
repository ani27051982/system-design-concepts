from api_gateway_discovery import Gateway, ServiceRegistry


class Clock:
    def __init__(self):
        self.t = 0.0

    def __call__(self):
        return self.t


def setup(ttl=10.0):
    clock = Clock()
    reg = ServiceRegistry(ttl, clock)
    gw = Gateway(reg, {"good"}, {"/users": "users", "/orders": "orders", "/users/admin": "admin"})
    return clock, reg, gw


def test_missing_or_bad_token_is_401():
    _, reg, gw = setup()
    reg.register("users", "u1")
    assert gw.handle(None, "/users/1").status == 401
    assert gw.handle("nope", "/users/1").status == 401


def test_auth_checked_before_routing():
    _, _, gw = setup()
    assert gw.handle("nope", "/unknown").status == 401


def test_unknown_route_is_404():
    _, reg, gw = setup()
    reg.register("users", "u1")
    assert gw.handle("good", "/payments/1").status == 404


def test_no_instances_is_503():
    _, _, gw = setup()
    resp = gw.handle("good", "/users/1")
    assert resp.status == 503
    assert "users" in resp.body


def test_success_hits_instance():
    _, reg, gw = setup()
    reg.register("users", "u1")
    resp = gw.handle("good", "/users/7")
    assert resp.status == 200
    assert resp.body == "u1 handled /users/7"


def test_round_robin_across_instances():
    _, reg, gw = setup()
    for i in ("u1", "u2", "u3"):
        reg.register("users", i)
    picked = [gw.handle("good", "/users/1").body.split()[0] for _ in range(6)]
    assert picked == ["u1", "u2", "u3", "u1", "u2", "u3"]


def test_instances_expire_without_heartbeat():
    clock, reg, gw = setup(ttl=10.0)
    reg.register("users", "u1")
    clock.t = 9.9
    assert reg.live_instances("users") == ["u1"]
    clock.t = 10.0
    assert reg.live_instances("users") == []
    assert gw.handle("good", "/users/1").status == 503


def test_heartbeat_keeps_instance_alive_while_silent_one_expires():
    clock, reg, _ = setup(ttl=10.0)
    reg.register("users", "u1")
    reg.register("users", "u2")
    clock.t = 8
    reg.heartbeat("users", "u1")
    clock.t = 15
    assert reg.live_instances("users") == ["u1"]


def test_longest_prefix_wins():
    _, reg, gw = setup()
    reg.register("admin", "a1")
    reg.register("users", "u1")
    assert gw.handle("good", "/users/admin/x").body.startswith("a1")
    assert gw.handle("good", "/users/5").body.startswith("u1")


def test_deregister_removes_instance():
    _, reg, gw = setup()
    reg.register("users", "u1")
    reg.deregister("users", "u1")
    assert gw.handle("good", "/users/1").status == 503


def test_prefix_matches_whole_path_segments_only():
    reg = ServiceRegistry(10.0, lambda: 0.0)
    reg.register("users", "u1")
    gw = Gateway(reg, {"tok"}, {"/users": "users"})
    assert gw.handle("tok", "/users").status == 200
    assert gw.handle("tok", "/users/1").status == 200
    assert gw.handle("tok", "/users-admin/1").status == 404
    everything = Gateway(reg, {"tok"}, {"/": "users"})
    assert everything.handle("tok", "/anything").status == 200
