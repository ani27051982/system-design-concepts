"""Load balancing: round robin, least connections and health checks.

What it is: a balancer that picks a backend node per request. Round robin cycles
through nodes in order; least connections picks the node with the fewest
in-flight requests. Nodes marked unhealthy (manually or by a health-check probe)
are skipped and rejoin when they recover. If every node is down the balancer
raises an error instead of guessing.

Production note: run health checks on a timer with thresholds (N failures to
mark down, M successes to mark up), add weights and connection draining, and
make the balancer itself redundant (it is a single point of failure here).
"""
from typing import Callable, Dict, List


class NoHealthyNodesError(Exception):
    """Raised when every backend is unhealthy (or there are none)."""


class LoadBalancer:
    def __init__(self, nodes: List[str], strategy: str = "round_robin") -> None:
        if strategy not in ("round_robin", "least_connections"):
            raise ValueError("unknown strategy: %s" % strategy)
        self.strategy = strategy
        self.nodes = list(nodes)
        self.healthy: Dict[str, bool] = {n: True for n in self.nodes}
        self.active: Dict[str, int] = {n: 0 for n in self.nodes}
        self._next = 0  # index of the node round robin tries first

    def mark_down(self, node: str) -> None:
        self.healthy[node] = False

    def mark_up(self, node: str) -> None:
        self.healthy[node] = True

    def health_check(self, probe: Callable[[str], bool]) -> None:
        """Run a probe against every node and update its health flag."""
        for node in self.nodes:
            self.healthy[node] = bool(probe(node))

    def healthy_nodes(self) -> List[str]:
        return [n for n in self.nodes if self.healthy[n]]

    def acquire(self) -> str:
        """Pick a node and count one more in-flight request on it."""
        if not self.healthy_nodes():
            raise NoHealthyNodesError("all backends are down")
        if self.strategy == "round_robin":
            node = self._pick_round_robin()
        else:
            node = min(self.healthy_nodes(), key=lambda n: self.active[n])
        self.active[node] += 1
        return node

    def release(self, node: str) -> None:
        if self.active[node] <= 0:
            raise ValueError("no in-flight request on %s" % node)
        self.active[node] -= 1

    def _pick_round_robin(self) -> str:
        for _ in range(len(self.nodes)):
            node = self.nodes[self._next % len(self.nodes)]
            self._next = (self._next + 1) % len(self.nodes)
            if self.healthy[node]:
                return node
        raise NoHealthyNodesError("all backends are down")  # pragma: no cover


if __name__ == "__main__":
    lb = LoadBalancer(["a", "b", "c"])
    lb.mark_down("b")
    assert [lb.acquire() for _ in range(4)] == ["a", "c", "a", "c"]
    print("load_balancing ok")
