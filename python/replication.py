"""Replication: leader-follower with synchronous and asynchronous modes.

What it is: a leader appends every write to a log and ships it to followers.
  * sync mode  - the write returns only after every follower applied it, so
                 followers are never behind and failover loses nothing.
  * async mode - the write returns immediately; entries sit in a per-follower
                 queue until deliver() runs, so followers lag, reads from
                 them can be stale, and failover loses the unreplicated tail.
Reads can go to a follower (cheap, maybe stale) or to the leader
(read-your-writes). A Session remembers the sequence number of its last
write and only reads from a follower that has caught up to it.

Production note: real systems ship a durable log over the network with
acknowledgements, retries and heartbeats, elect a new leader with consensus
(not "most caught-up in-process node"), fence the old leader, and often use
semi-sync (wait for one follower) as a middle ground.
"""
from typing import Dict, List, Optional, Tuple

Entry = Tuple[int, str, str]  # (sequence, key, value)


class Node:
    def __init__(self, name: str) -> None:
        self.name = name
        self.data: Dict[str, str] = {}
        self.applied = 0  # highest sequence applied

    def apply(self, entry: Entry) -> None:
        seq, key, value = entry
        self.data[key] = value
        self.applied = seq


class Cluster:
    def __init__(self, follower_names: List[str], mode: str = "async") -> None:
        if mode not in ("sync", "async"):
            raise ValueError("mode must be 'sync' or 'async'")
        self.mode = mode
        self.leader = Node("leader")
        self.followers: Dict[str, Node] = {n: Node(n) for n in follower_names}
        self.log: List[Entry] = []
        self.pending: Dict[str, List[Entry]] = {n: [] for n in follower_names}

    def write(self, key: str, value: str) -> int:
        """Write via the leader; returns the entry's sequence number."""
        entry = (len(self.log) + 1, key, value)
        self.log.append(entry)
        self.leader.apply(entry)
        for name in self.followers:
            self.pending[name].append(entry)
        if self.mode == "sync":
            for name in self.followers:
                self.deliver(name)
        return entry[0]

    def deliver(self, name: str, count: Optional[int] = None) -> int:
        """Ship up to `count` queued entries (all if None) to a follower."""
        queue = self.pending[name]
        n = len(queue) if count is None else min(count, len(queue))
        for entry in queue[:n]:
            self.followers[name].apply(entry)
        del queue[:n]
        return n

    def deliver_all(self) -> None:
        for name in self.followers:
            self.deliver(name)

    def lag(self, name: str) -> int:
        return self.leader.applied - self.followers[name].applied

    def read_follower(self, name: str, key: str) -> Optional[str]:
        return self.followers[name].data.get(key)

    def read_leader(self, key: str) -> Optional[str]:
        return self.leader.data.get(key)

    def failover(self) -> int:
        """Leader crashes; promote the most caught-up follower.

        Returns how many acknowledged writes were lost (never replicated).
        """
        if not self.followers:
            raise RuntimeError("no follower to promote")
        best = max(self.followers.values(), key=lambda f: f.applied)
        lost = self.leader.applied - best.applied
        del self.followers[best.name]
        del self.pending[best.name]
        best.name = "leader"
        self.leader = best
        self.log = self.log[: best.applied]
        for name in self.followers:  # drop queued entries from the dead leader's lost tail
            self.pending[name] = [e for e in self.pending[name] if e[0] <= best.applied]
        return lost


class Session:
    """Client session giving read-your-writes over a Cluster."""

    def __init__(self, cluster: Cluster) -> None:
        self.cluster = cluster
        self.last_write = 0

    def write(self, key: str, value: str) -> None:
        self.last_write = self.cluster.write(key, value)

    def read(self, key: str, follower: str) -> Optional[str]:
        node = self.cluster.followers[follower]
        if node.applied >= self.last_write:
            return node.data.get(key)
        return self.cluster.read_leader(key)  # follower too far behind for this client


if __name__ == "__main__":
    c = Cluster(["f1", "f2"], mode="async")
    c.write("x", "1")
    assert c.read_follower("f1", "x") is None and c.lag("f1") == 1
    c.deliver_all()
    assert c.read_follower("f1", "x") == "1"
    print("replication ok")
