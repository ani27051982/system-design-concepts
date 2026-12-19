"""Bloom filter sized from expected items and a target false-positive rate.

What it is: a bit array plus k hash functions. Adding an item sets k bits;
a lookup says "definitely not present" if any bit is 0, otherwise "probably
present". There are no false negatives. Sizing: m = -n ln(p) / (ln 2)^2 bits
and k = (m / n) ln 2 hashes. The k indexes come from double hashing,
h1 + i * h2 (mod m), derived from one stable md5 digest.

Production note: use a vetted library (or RedisBloom), plan for growth with a
scalable/stacked filter since exceeding n raises the error rate, use a faster
non-cryptographic hash (murmur, xxhash), and note plain Bloom filters cannot
delete (use a counting Bloom or cuckoo filter).
"""
import hashlib
import math
from typing import Iterator, Tuple


def optimal_size(expected_items: int, fp_rate: float) -> Tuple[int, int]:
    """Return (bits m, hash count k)."""
    if expected_items < 1:
        raise ValueError("expected_items must be >= 1")
    if not 0.0 < fp_rate < 1.0:
        raise ValueError("fp_rate must be in (0, 1)")
    m = math.ceil(-expected_items * math.log(fp_rate) / (math.log(2) ** 2))
    k = max(1, round(m / expected_items * math.log(2)))
    return m, k


class BloomFilter:
    def __init__(self, expected_items: int, fp_rate: float = 0.01) -> None:
        self.num_bits, self.num_hashes = optimal_size(expected_items, fp_rate)
        self._bits = bytearray((self.num_bits + 7) // 8)
        self.count = 0

    def _indexes(self, item: str) -> Iterator[int]:
        digest = hashlib.md5(item.encode("utf-8")).digest()
        h1 = int.from_bytes(digest[:8], "big")
        h2 = int.from_bytes(digest[8:], "big") | 1  # odd, so strides vary
        for i in range(self.num_hashes):
            yield (h1 + i * h2) % self.num_bits

    def add(self, item: str) -> None:
        for idx in self._indexes(item):
            self._bits[idx >> 3] |= 1 << (idx & 7)
        self.count += 1

    def might_contain(self, item: str) -> bool:
        return all(self._bits[idx >> 3] & (1 << (idx & 7)) for idx in self._indexes(item))

    __contains__ = might_contain

    def fill_ratio(self) -> float:
        ones = sum(bin(b).count("1") for b in self._bits)
        return ones / self.num_bits

    def estimated_fp_rate(self) -> float:
        return self.fill_ratio() ** self.num_hashes


if __name__ == "__main__":
    bf = BloomFilter(1000, 0.01)
    for i in range(1000):
        bf.add("item-%d" % i)
    assert all(("item-%d" % i) in bf for i in range(1000))
    print("bloom_filter ok")
