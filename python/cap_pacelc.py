"""CAP / PACELC: a quorum-replicated key-value store with N, W, R.

What it is: N replicas hold (version, value) per key. A write must reach W
replicas, a read consults R replicas and returns the highest version seen.
  * W + R > N  -> every read set overlaps every write set, so a read always
                  sees the latest acknowledged write (strong-ish reads).
  * W + R <= N -> a read may hit only replicas that missed the write and
                  return stale data, in exchange for lower latency (the "E L C"
                  half of PACELC: else latency vs consistency).
  * Partition  -> if fewer than W (or R) replicas are reachable the store
                  refuses with QuorumError instead of answering (choosing
                  consistency over availability, the "P C" half).
Replicas that missed a write catch up through sync_replicas() (anti-entropy)
or read repair; divergent copies are resolved by highest version.

Production note: versions come from vector clocks or hybrid logical clocks
(not a single global counter), writes go to all replicas with W acks awaited,
coordinators handle timeouts, hinted handoff and sloppy quorums, and
conflicting concurrent versions need a merge policy, not "highest wins".
"""
from typing import Dict, Iterable, List, Optional, Set, Tuple

Versioned = Tuple[int, Optional[str]]  # (version, value)


class QuorumError(Exception):
    """Not enough reachable replicas to meet W or R."""


class QuorumStore:
    def __init__(self, n: int, w: int, r: int) -> None:
        if n < 1 or not (1 <= w <= n) or not (1 <= r <= n):
            raise ValueError("need 1 <= W,R <= N")
        self.n, self.w, self.r = n, w, r
        self.replicas: List[Dict[str, Versioned]] = [{} for _ in range(n)]
        self.partitioned: Set[int] = set()  # replicas the coordinator cannot reach
        self._version = 0

    def partition(self, replica_ids: Iterable[int]) -> None:
        self.partitioned = set(replica_ids)

    def heal(self) -> None:
        self.partitioned = set()

    def _reachable(self) -> List[int]:
        return [i for i in range(self.n) if i not in self.partitioned]

    def write(self, key: str, value: str, targets: Optional[List[int]] = None) -> int:
        """Write to W replicas (the first W reachable, or `targets`). Returns the version."""
        chosen = list(targets) if targets is not None else self._reachable()[: self.w]
        reachable = set(self._reachable())
        if len(set(chosen)) < self.w or any(t not in reachable for t in chosen):
            raise QuorumError("cannot reach %d replicas for write" % self.w)
        self._version += 1
        for i in chosen:
            self.replicas[i][key] = (self._version, value)
        return self._version

    def read(self, key: str, targets: Optional[List[int]] = None, repair: bool = False) -> Optional[str]:
        """Read from R replicas (the first R reachable, or `targets`); highest version wins."""
        chosen = list(targets) if targets is not None else self._reachable()[: self.r]
        reachable = set(self._reachable())
        if len(set(chosen)) < self.r or any(t not in reachable for t in chosen):
            raise QuorumError("cannot reach %d replicas for read" % self.r)
        best: Versioned = (0, None)
        for i in chosen:
            best = max(best, self.replicas[i].get(key, (0, None)), key=lambda vv: vv[0])
        if repair and best[0] > 0:
            for i in chosen:
                if self.replicas[i].get(key, (0, None))[0] < best[0]:
                    self.replicas[i][key] = best
        return best[1]

    def sync_replicas(self) -> None:
        """Anti-entropy among reachable replicas: everyone converges to the highest version."""
        ids = self._reachable()
        keys = {k for i in ids for k in self.replicas[i]}
        for k in keys:
            best = max((self.replicas[i].get(k, (0, None)) for i in ids), key=lambda vv: vv[0])
            for i in ids:
                self.replicas[i][k] = best


if __name__ == "__main__":
    s = QuorumStore(3, 1, 1)
    s.write("k", "v1", targets=[0])
    assert s.read("k", targets=[2]) is None  # stale
    q = QuorumStore(3, 2, 2)
    q.write("k", "v1", targets=[0, 1])
    assert q.read("k", targets=[1, 2]) == "v1"
    print("cap_pacelc ok")
