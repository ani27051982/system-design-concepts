"""Pub/Sub topic with partitions and consumer groups.

What it is: a topic is split into partitions; a message's key is hashed to pick
the partition, so all messages for one key stay in one partition, in order.
Each consumer group keeps its own committed offset per partition, so groups
read the same log independently.

Production note: use a durable replicated log (Kafka, Pulsar), persist offsets,
add rebalancing of partitions among group members, retention and compaction,
and batching. This version is in-memory and single-process.
"""
import hashlib
from typing import Dict, List, NamedTuple, Optional


class Message(NamedTuple):
    partition: int
    offset: int
    key: str
    value: str


def stable_hash(key: str) -> int:
    return int.from_bytes(hashlib.md5(key.encode("utf-8")).digest()[:8], "big")


class Topic:
    def __init__(self, name: str, partitions: int) -> None:
        if partitions < 1:
            raise ValueError("partitions must be >= 1")
        self.name = name
        self._logs = [[] for _ in range(partitions)]  # type: List[List[Message]]
        self._offsets = {}  # type: Dict[str, List[int]]

    @property
    def num_partitions(self) -> int:
        return len(self._logs)

    def partition_for(self, key: str) -> int:
        return stable_hash(key) % len(self._logs)

    def publish(self, key: str, value: str) -> Message:
        p = self.partition_for(key)
        msg = Message(p, len(self._logs[p]), key, value)
        self._logs[p].append(msg)
        return msg

    def log(self, partition: int) -> List[Message]:
        return list(self._logs[partition])

    def _group(self, group: str) -> List[int]:
        if group not in self._offsets:
            self._offsets[group] = [0] * len(self._logs)
        return self._offsets[group]

    def poll(self, group: str, partition: int, max_messages: int = 10) -> List[Message]:
        """Read from the group's position without committing."""
        if not 0 <= partition < len(self._logs):
            raise IndexError("no such partition")
        start = self._group(group)[partition]
        return self._logs[partition][start:start + max_messages]

    def commit(self, group: str, partition: int, next_offset: int) -> None:
        if not 0 <= next_offset <= len(self._logs[partition]):
            raise ValueError("offset out of range")
        self._group(group)[partition] = next_offset

    def consume(self, group: str, partition: int, max_messages: int = 10) -> List[Message]:
        """Poll and commit in one step (auto-commit)."""
        msgs = self.poll(group, partition, max_messages)
        if msgs:
            self.commit(group, partition, msgs[-1].offset + 1)
        return msgs

    def committed(self, group: str, partition: int) -> int:
        return self._group(group)[partition]

    def lag(self, group: str) -> int:
        offs = self._group(group)
        return sum(len(log) - o for log, o in zip(self._logs, offs))

    def seek(self, group: str, partition: int, offset: Optional[int]) -> None:
        self.commit(group, partition, 0 if offset is None else offset)


if __name__ == "__main__":
    t = Topic("orders", 3)
    for i in range(6):
        t.publish("user-1", "e%d" % i)
    p = t.partition_for("user-1")
    assert [m.value for m in t.consume("a", p)] == ["e%d" % i for i in range(6)]
    assert t.lag("b") == 6
    print("pub_sub ok")
