"""Sharding: hash-mod-N routing versus a bucket directory with rebalancing.

What it is: two ways to decide which shard owns a key.
  * ModNRouter    - shard = hash(key) % N. Trivial, but changing N remaps
                    almost every key (about 1 - 1/N' of them going 4 -> 5).
  * BucketDirectory - keys hash into a fixed number of buckets (1024) and a
                    directory maps bucket -> shard. Adding a shard only
                    reassigns the buckets it takes over (~1/N' of them).
ShardedStore keeps the data in per-shard dicts and migrates only the keys
whose bucket moved when a shard is added.

Production note: persist the directory (e.g. in a config store) with a
version, make migration online and resumable (dual reads/writes while a
bucket moves), use real network clients per shard, and handle shard
failure with replication. Choose the bucket count once, far above any
shard count you will ever need.
"""
import hashlib
from typing import Dict, Iterable, List, Optional


def stable_hash(key: str) -> int:
    """Process-independent hash (Python's hash() is salted per process)."""
    return int.from_bytes(hashlib.md5(key.encode("utf-8")).digest()[:8], "big")


class ModNRouter:
    def __init__(self, num_shards: int) -> None:
        if num_shards < 1:
            raise ValueError("need at least one shard")
        self.num_shards = num_shards

    def shard_for(self, key: str) -> int:
        return stable_hash(key) % self.num_shards


class BucketDirectory:
    """Fixed buckets, mutable bucket -> shard assignment."""

    def __init__(self, shard_ids: List[int], num_buckets: int = 1024) -> None:
        if not shard_ids:
            raise ValueError("need at least one shard")
        if num_buckets < len(shard_ids):
            raise ValueError("fewer buckets than shards")
        self.num_buckets = num_buckets
        self.shards = list(shard_ids)
        self.directory = [self.shards[b % len(self.shards)] for b in range(num_buckets)]

    def bucket_for(self, key: str) -> int:
        return stable_hash(key) % self.num_buckets

    def shard_for(self, key: str) -> int:
        return self.directory[self.bucket_for(key)]

    def buckets_of(self, shard_id: int) -> List[int]:
        return [b for b, s in enumerate(self.directory) if s == shard_id]

    def add_shard(self, shard_id: int) -> List[int]:
        """Give the new shard its fair share, taken from the fullest shards.

        Returns the list of buckets that moved.
        """
        if shard_id in self.shards:
            raise ValueError("shard already exists")
        self.shards.append(shard_id)
        target = self.num_buckets // len(self.shards)
        moved: List[int] = []
        while len(moved) < target:
            donor = max(self.shards[:-1], key=lambda s: len(self.buckets_of(s)))
            bucket = self.buckets_of(donor)[-1]
            self.directory[bucket] = shard_id
            moved.append(bucket)
        return moved


class ShardedStore:
    """Key-value store over per-shard dicts, routed by a BucketDirectory."""

    def __init__(self, shard_ids: List[int], num_buckets: int = 1024) -> None:
        self.directory = BucketDirectory(shard_ids, num_buckets)
        self.data: Dict[int, Dict[str, str]] = {s: {} for s in shard_ids}

    def put(self, key: str, value: str) -> None:
        self.data[self.directory.shard_for(key)][key] = value

    def get(self, key: str) -> Optional[str]:
        return self.data[self.directory.shard_for(key)].get(key)

    def size(self) -> int:
        return sum(len(d) for d in self.data.values())

    def add_shard(self, shard_id: int) -> int:
        """Add a shard and migrate the keys of moved buckets. Returns keys moved."""
        self.directory.add_shard(shard_id)
        self.data[shard_id] = {}
        moved = 0
        for sid, items in self.data.items():
            if sid == shard_id:
                continue
            for key in [k for k in items if self.directory.shard_for(k) != sid]:
                self.data[self.directory.shard_for(key)][key] = items.pop(key)
                moved += 1
        return moved


def moved_fraction(keys: Iterable[str], before, after) -> float:
    """Fraction of keys whose shard differs between two routers."""
    keys = list(keys)
    changed = sum(1 for k in keys if before.shard_for(k) != after.shard_for(k))
    return changed / len(keys)


if __name__ == "__main__":
    ks = ["user:%d" % i for i in range(10000)]
    mod = moved_fraction(ks, ModNRouter(4), ModNRouter(5))
    d = BucketDirectory([0, 1, 2, 3])
    snap = BucketDirectory([0, 1, 2, 3])
    d.add_shard(4)
    bucket = moved_fraction(ks, snap, d)
    assert mod > 0.7 and bucket < 0.3
    print("sharding ok")
