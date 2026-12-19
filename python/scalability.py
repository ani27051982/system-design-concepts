"""Scalability: stateless app servers vs sticky sessions with local state.

What it is: a router in front of app servers that keep a shopping cart per
session. In shared mode the servers are stateless and the cart lives in a shared
session store, so any instance can serve any request and instances can be added
or killed freely. In sticky mode each session is pinned to one instance that
keeps the cart in local memory; if that instance dies, the cart is lost.

Production note: use an external store (Redis, DynamoDB) with TTLs and
replication for the shared state, a real load balancer with health checks, and
graceful draining instead of an abrupt kill.
"""
from typing import Dict, List, Optional


class NoInstancesError(Exception):
    """Raised when a request arrives and no app server is alive."""


class SharedStore:
    """The external session/cart store shared by all stateless servers."""

    def __init__(self) -> None:
        self._carts: Dict[str, List[str]] = {}

    def get(self, session: str) -> List[str]:
        return list(self._carts.get(session, []))

    def append(self, session: str, item: str) -> None:
        self._carts.setdefault(session, []).append(item)


class AppServer:
    """An app server; uses the shared store if given, else local memory."""

    def __init__(self, name: str, store: Optional[SharedStore] = None) -> None:
        self.name = name
        self._store = store
        self._local: Dict[str, List[str]] = {}
        self.requests = 0

    def add_to_cart(self, session: str, item: str) -> None:
        self.requests += 1
        if self._store is not None:
            self._store.append(session, item)
        else:
            self._local.setdefault(session, []).append(item)

    def get_cart(self, session: str) -> List[str]:
        self.requests += 1
        if self._store is not None:
            return self._store.get(session)
        return list(self._local.get(session, []))


class Cluster:
    """Router plus instances. shared=True is stateless, False is sticky."""

    def __init__(self, shared: bool = True) -> None:
        self.shared = shared
        self.store: Optional[SharedStore] = SharedStore() if shared else None
        self._servers: Dict[str, AppServer] = {}
        self._pins: Dict[str, str] = {}
        self._rr = 0
        self._counter = 0

    def add_instance(self) -> str:
        self._counter += 1
        name = "app-%d" % self._counter
        self._servers[name] = AppServer(name, self.store)
        return name

    def kill_instance(self, name: str) -> None:
        if name not in self._servers:
            raise KeyError(name)
        del self._servers[name]
        for session in [s for s, n in self._pins.items() if n == name]:
            del self._pins[session]

    def instances(self) -> List[str]:
        return list(self._servers)

    def _route(self, session: str) -> AppServer:
        if not self._servers:
            raise NoInstancesError("no app servers alive")
        if not self.shared:
            pinned = self._pins.get(session)
            if pinned in self._servers:
                return self._servers[pinned]
        names = list(self._servers)
        name = names[self._rr % len(names)]
        self._rr += 1
        if not self.shared:
            self._pins[session] = name
        return self._servers[name]

    def add_to_cart(self, session: str, item: str) -> str:
        server = self._route(session)
        server.add_to_cart(session, item)
        return server.name

    def get_cart(self, session: str) -> List[str]:
        return self._route(session).get_cart(session)


if __name__ == "__main__":
    c = Cluster(shared=True)
    a = c.add_instance()
    c.add_to_cart("s1", "book")
    c.add_instance()
    c.kill_instance(a)
    assert c.get_cart("s1") == ["book"]
    print("scalability ok")
