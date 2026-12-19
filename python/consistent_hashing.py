"""Consistent hashing: a hash ring with virtual nodes.

What it is: nodes and keys are hashed onto the same circle; a key belongs to the
first node clockwise from its position. Adding or removing a node only moves the
keys in the arc it gains or loses (about 1/N of them), unlike hash(key) % N which
reshuffles most keys. Each physical node is placed on the ring many times
(virtual nodes) so the arcs average out and load stays balanced.

The hash is MD5-based so it is stable across processes and runs (Python's built-in
hash() is randomised per process and must not be used for placement).

Production note: use a faster non-cryptographic hash (e.g. xxHash/Murmur3),
weight vnode counts by node capacity, replicate to the next distinct nodes, and
move data in the background while both owners serve reads.
"""
import bisect
import hashlib
from typing import Dict, List, Tuple


def stable_hash(value: str) -> int:
    """64-bit position on the ring, identical in every process."""
    return int.from_bytes(hashlib.md5(value.encode("utf-8")).digest()[:8], "big")


class EmptyRingError(Exception):
    """Raised when a lookup is made on a ring with no nodes."""


class HashRing:
    def __init__(self, vnodes: int = 100) -> None:
        if vnodes <= 0:
            raise ValueError("vnodes must be positive")
        self.vnodes = vnodes
        self._ring: List[Tuple[int, str]] = []  # sorted (position, node)
        self._positions: List[int] = []
        self._nodes: Dict[str, bool] = {}

    def nodes(self) -> List[str]:
        return list(self._nodes)

    def add_node(self, node: str) -> None:
        if node in self._nodes:
            raise ValueError("node already present: %s" % node)
        self._nodes[node] = True
        for i in range(self.vnodes):
            bisect.insort(self._ring, (stable_hash("%s#%d" % (node, i)), node))
        self._positions = [p for p, _ in self._ring]

    def remove_node(self, node: str) -> None:
        if node not in self._nodes:
            raise KeyError(node)
        del self._nodes[node]
        self._ring = [(p, n) for p, n in self._ring if n != node]
        self._positions = [p for p, _ in self._ring]

    def get_node(self, key: str) -> str:
        if not self._ring:
            raise EmptyRingError("ring has no nodes")
        idx = bisect.bisect_right(self._positions, stable_hash(key))
        return self._ring[idx % len(self._ring)][1]

    def get_nodes(self, key: str, count: int) -> List[str]:
        """The first `count` distinct nodes clockwise (e.g. replica set)."""
        if not self._ring:
            raise EmptyRingError("ring has no nodes")
        count = min(count, len(self._nodes))
        start = bisect.bisect_right(self._positions, stable_hash(key))
        found: List[str] = []
        step = 0
        # every node owns at least one vnode, so `count` distinct nodes are reachable
        while len(found) < count:
            node = self._ring[(start + step) % len(self._ring)][1]
            step += 1
            if node not in found:
                found.append(node)
        return found


if __name__ == "__main__":
    ring = HashRing()
    for n in ("a", "b", "c"):
        ring.add_node(n)
    assert ring.get_node("user:1") == ring.get_node("user:1")
    print("consistent_hashing ok")
