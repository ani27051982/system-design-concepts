"""API gateway with auth, routing, and a service registry with heartbeats.

What it is: the gateway authenticates a request (401 on a bad token), matches
the path prefix against a routing table (404 if none), then asks the service
registry for a live instance of the target service and picks one round-robin
(503 if none are alive). Instances register with a TTL and must heartbeat to
stay in the registry; silent instances expire.

Production note: use a real registry (Consul, etcd, Eureka, Kubernetes
endpoints), validate signed tokens (JWT) instead of a static set, add timeouts,
retries and circuit breakers toward upstreams, and TLS.
"""
from typing import Callable, Dict, List, NamedTuple, Optional, Set, Tuple


class Response(NamedTuple):
    status: int
    body: str


class ServiceRegistry:
    def __init__(self, ttl: float, clock: Callable[[], float]) -> None:
        self.ttl = ttl
        self.clock = clock
        self._last_seen = {}  # type: Dict[str, Dict[str, float]]
        self._cursor = {}  # type: Dict[str, int]

    def register(self, service: str, instance: str) -> None:
        self._last_seen.setdefault(service, {})[instance] = self.clock()

    heartbeat = register  # a heartbeat refreshes (or re-creates) the lease

    def deregister(self, service: str, instance: str) -> None:
        self._last_seen.get(service, {}).pop(instance, None)

    def live_instances(self, service: str) -> List[str]:
        now = self.clock()
        seen = self._last_seen.get(service, {})
        for inst in [i for i, t in seen.items() if now - t >= self.ttl]:
            del seen[inst]  # expired
        return sorted(seen)

    def pick(self, service: str) -> Optional[str]:
        live = self.live_instances(service)
        if not live:
            return None
        i = self._cursor.get(service, 0)
        self._cursor[service] = i + 1
        return live[i % len(live)]


class Gateway:
    def __init__(self, registry: ServiceRegistry, valid_tokens: Set[str],
                 routes: Dict[str, str],
                 upstream: Optional[Callable[[str, str, str], str]] = None) -> None:
        self.registry = registry
        self.valid_tokens = valid_tokens
        self.routes = routes  # path prefix -> service name
        self.upstream = upstream or (lambda inst, path, body: "%s handled %s" % (inst, path))

    def _match(self, path: str) -> Optional[str]:
        best = None  # type: Optional[Tuple[int, str]]
        for prefix, service in self.routes.items():
            # whole path segments only: /users must not catch /users-admin
            base = prefix.rstrip("/")
            hit = path == base or path.startswith(base + "/")
            if hit and (best is None or len(base) > best[0]):
                best = (len(base), service)
        return best[1] if best else None

    def handle(self, token: Optional[str], path: str, body: str = "") -> Response:
        if token is None or token not in self.valid_tokens:
            return Response(401, "unauthorized")
        service = self._match(path)
        if service is None:
            return Response(404, "no route")
        instance = self.registry.pick(service)
        if instance is None:
            return Response(503, "no healthy instance of " + service)
        return Response(200, self.upstream(instance, path, body))


if __name__ == "__main__":
    t = [0.0]
    reg = ServiceRegistry(10.0, lambda: t[0])
    reg.register("users", "u1")
    gw = Gateway(reg, {"tok"}, {"/users": "users"})
    assert gw.handle("tok", "/users/1").status == 200
    assert gw.handle("bad", "/users/1").status == 401
    print("api_gateway_discovery ok")
