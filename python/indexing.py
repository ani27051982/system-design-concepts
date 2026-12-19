"""Indexing: a sorted (B-tree-like) index versus a mini LSM tree.

What it is: two ways to keep keys findable.
  * SortedIndex - one sorted array searched by binary search. Reads cost
    O(log n) probes and range scans are a contiguous slice; every insert
    shifts data (a stand-in for in-place B-tree page updates).
  * MiniLsm - writes go to an in-memory memtable; when it is full it is
    flushed as an immutable sorted run. Reads check the memtable, then runs
    newest to oldest, so the NEWEST value wins and a tombstone (delete
    marker) masks older data. Reads touch more runs as they pile up;
    compact() merges all runs into one, dropping shadowed values and
    tombstones, so reads touch a single run again.

Production note: real LSMs add a write-ahead log, bloom filters and sparse
indexes per run, leveled/tiered compaction running in the background and
careful tombstone retention (only drop them at the bottom level); real
B-trees use fixed-size disk pages with splits and a buffer pool.
"""
from bisect import bisect_left
from typing import Dict, List, Optional, Tuple

TOMBSTONE = object()


class SortedIndex:
    def __init__(self) -> None:
        self.keys: List[str] = []
        self.values: List[str] = []
        self.probes = 0  # comparisons made by the last search

    def _find(self, key: str) -> Tuple[int, bool]:
        lo, hi, self.probes = 0, len(self.keys), 0
        while lo < hi:
            mid = (lo + hi) // 2
            self.probes += 1
            if self.keys[mid] < key:
                lo = mid + 1
            else:
                hi = mid
        return lo, lo < len(self.keys) and self.keys[lo] == key

    def put(self, key: str, value: str) -> None:
        i, found = self._find(key)
        if found:
            self.values[i] = value
        else:
            self.keys.insert(i, key)
            self.values.insert(i, value)

    def get(self, key: str) -> Optional[str]:
        i, found = self._find(key)
        return self.values[i] if found else None

    def delete(self, key: str) -> bool:
        i, found = self._find(key)
        if found:
            del self.keys[i]
            del self.values[i]
        return found

    def range(self, lo: str, hi: str) -> List[Tuple[str, str]]:
        """All (key, value) with lo <= key < hi, in key order."""
        a, b = bisect_left(self.keys, lo), bisect_left(self.keys, hi)
        return list(zip(self.keys[a:b], self.values[a:b]))


class MiniLsm:
    def __init__(self, memtable_limit: int = 4) -> None:
        if memtable_limit < 1:
            raise ValueError("memtable_limit must be >= 1")
        self.limit = memtable_limit
        self.memtable: Dict[str, object] = {}
        self.runs: List[List[Tuple[str, object]]] = []  # newest first, each sorted by key
        self.runs_read = 0  # runs consulted by the last get()

    def put(self, key: str, value: str) -> None:
        self.memtable[key] = value
        self._maybe_flush()

    def delete(self, key: str) -> None:
        self.memtable[key] = TOMBSTONE
        self._maybe_flush()

    def _maybe_flush(self) -> None:
        if len(self.memtable) >= self.limit:
            self.flush()

    def flush(self) -> None:
        if self.memtable:
            self.runs.insert(0, sorted(self.memtable.items()))
            self.memtable = {}

    def get(self, key: str) -> Optional[str]:
        self.runs_read = 0
        if key in self.memtable:
            v = self.memtable[key]
            return None if v is TOMBSTONE else v  # type: ignore[return-value]
        for run in self.runs:
            self.runs_read += 1
            i = bisect_left(run, (key,))
            if i < len(run) and run[i][0] == key:
                v = run[i][1]
                return None if v is TOMBSTONE else v  # type: ignore[return-value]
        return None

    def range(self, lo: str, hi: str) -> List[Tuple[str, str]]:
        merged: Dict[str, object] = {}
        for run in reversed(self.runs):  # oldest first so newer overwrite
            merged.update((k, v) for k, v in run if lo <= k < hi)
        merged.update((k, v) for k, v in self.memtable.items() if lo <= k < hi)
        return sorted((k, v) for k, v in merged.items() if v is not TOMBSTONE)  # type: ignore[misc]

    def compact(self) -> None:
        """Merge everything into one run; newest wins, tombstones are dropped."""
        self.flush()
        merged: Dict[str, object] = {}
        for run in reversed(self.runs):
            merged.update(run)
        live = sorted((k, v) for k, v in merged.items() if v is not TOMBSTONE)
        self.runs = [live] if live else []


if __name__ == "__main__":
    idx = SortedIndex()
    for k in ["b", "a", "c"]:
        idx.put(k, k.upper())
    assert idx.range("a", "c") == [("a", "A"), ("b", "B")]
    lsm = MiniLsm(2)
    lsm.put("a", "1")
    lsm.put("b", "2")
    lsm.put("a", "3")
    lsm.delete("b")
    assert lsm.get("a") == "3" and lsm.get("b") is None
    print("indexing ok")
