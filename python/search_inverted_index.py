"""Full-text search in miniature: analyzer, inverted index and BM25 ranking.

What it is: the analyzer lowercases text, splits it into word tokens, drops stop
words and applies a tiny suffix-stripping stemmer so "searching" and "searched"
meet at the same term. (It is crude: "searches" becomes "searche", "string" "str".) The inverted index maps term -> {doc id: term frequency}.
Queries are analyzed the same way and documents are ranked with BM25, which
rewards frequent terms (with diminishing returns), rare terms (idf) and shorter
documents (length normalization).

Production note: use Lucene/Elasticsearch/OpenSearch: a real stemmer (Porter or
Snowball), positional postings for phrases, compressed on-disk segments, sharding
and per-field boosts. Here everything is in memory and single-process.
"""
import math
import re
from collections import Counter
from typing import Dict, List, Tuple

STOP_WORDS = frozenset(
    "a an the and or of to in is are was were it for on with as at by be this that".split())
_TOKEN = re.compile(r"[a-z0-9]+")


def _undouble(w: str) -> str:
    if w[-1] == w[-2] and w[-1] not in "lsz":
        return w[:-1]
    return w


def stem(word: str) -> str:
    """Tiny suffix stripper: sses, ies, ing, ed, plural s."""
    if len(word) <= 3:
        return word
    if word.endswith("sses"):
        return word[:-2]
    if word.endswith("ies") and len(word) > 4:
        return word[:-3] + "y"
    if word.endswith("ing") and len(word) > 5:
        return _undouble(word[:-3])
    if word.endswith("ed") and len(word) > 4:
        return _undouble(word[:-2])
    if word.endswith("s") and not word.endswith("ss") and not word.endswith("us"):
        return word[:-1]
    return word


def analyze(text: str) -> List[str]:
    tokens = _TOKEN.findall(text.lower())
    return [stem(t) for t in tokens if t not in STOP_WORDS]


class InvertedIndex:
    def __init__(self, k1: float = 1.5, b: float = 0.75) -> None:
        self.k1 = k1
        self.b = b
        self._postings: Dict[str, Dict[str, int]] = {}
        self._lengths: Dict[str, int] = {}

    def add(self, doc_id: str, text: str) -> None:
        if doc_id in self._lengths:
            raise ValueError("duplicate doc id: %s" % doc_id)
        terms = analyze(text)
        self._lengths[doc_id] = len(terms)
        for term, tf in Counter(terms).items():
            self._postings.setdefault(term, {})[doc_id] = tf

    def _idf(self, term: str) -> float:
        n = len(self._postings[term])
        total = len(self._lengths)
        return math.log(1 + (total - n + 0.5) / (n + 0.5))

    def search(self, query: str, top_k: int = 10) -> List[Tuple[str, float]]:
        if not self._lengths:
            return []
        avg_len = sum(self._lengths.values()) / len(self._lengths)
        scores: Dict[str, float] = {}
        for term in set(analyze(query)):
            if term not in self._postings:
                continue
            idf = self._idf(term)
            for doc_id, tf in self._postings[term].items():
                norm = 1 - self.b + self.b * self._lengths[doc_id] / avg_len
                scores[doc_id] = scores.get(doc_id, 0.0) + idf * tf * (self.k1 + 1) / (tf + self.k1 * norm)
        ranked = sorted(scores.items(), key=lambda kv: (-kv[1], kv[0]))
        return ranked[:top_k]


if __name__ == "__main__":
    idx = InvertedIndex()
    idx.add("d1", "Searching the logs for errors")
    idx.add("d2", "Cooking pasta at home")
    hits = idx.search("search error")
    assert [d for d, _ in hits] == ["d1"]
    print("search_inverted_index ok")
