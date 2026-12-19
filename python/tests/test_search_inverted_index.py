import pytest

from search_inverted_index import InvertedIndex, analyze, stem


def test_stemming_rules():
    assert stem("classes") == "class"
    assert stem("queries") == "query"
    assert stem("searching") == "search"
    assert stem("running") == "run"
    assert stem("jumped") == "jump"
    assert stem("stopped") == "stop"
    assert stem("cats") == "cat"
    assert stem("glass") == "glass"      # double s is kept
    assert stem("status") == "status"    # us is kept
    assert stem("sing") == "sing"        # too short to strip ing
    assert stem("bed") == "bed"


def test_stop_words_and_lowercasing_and_punctuation():
    assert analyze("The Quick, BROWN fox!") == ["quick", "brown", "fox"]
    assert analyze("a an the of to") == []


def test_query_and_document_meet_after_stemming():
    idx = InvertedIndex()
    idx.add("d1", "Searching logs")
    assert [d for d, _ in idx.search("searched")] == ["d1"]


def test_unknown_term_returns_empty():
    idx = InvertedIndex()
    idx.add("d1", "hello world")
    assert idx.search("zebra") == []
    assert idx.search("the of") == []  # only stop words
    assert InvertedIndex().search("anything") == []


def test_higher_term_frequency_ranks_higher():
    idx = InvertedIndex()
    idx.add("once", "python tutorial basics guide")
    idx.add("thrice", "python python python guide")
    idx.add("filler", "unrelated cooking recipe notes")
    hits = idx.search("python")
    assert [d for d, _ in hits] == ["thrice", "once"]
    assert hits[0][1] > hits[1][1]


def test_rare_term_outweighs_common_term():
    idx = InvertedIndex()
    idx.add("a", "system alpha")
    idx.add("b", "system beta")
    idx.add("c", "system gamma")
    idx.add("d", "system delta")
    idx.add("rare", "zookeeper omega")
    # query for one common and one rare term, each matched by a single doc of equal length
    idx.add("only_common", "system omicron")
    hits = dict(idx.search("system zookeeper"))
    assert hits["rare"] > hits["only_common"]


def test_matching_more_query_terms_wins():
    idx = InvertedIndex()
    idx.add("both", "redis cache eviction")
    idx.add("one", "redis cluster setup")
    idx.add("none", "pasta recipe")
    hits = idx.search("redis cache")
    assert [d for d, _ in hits] == ["both", "one"]


def test_shorter_document_preferred_for_same_tf():
    idx = InvertedIndex()
    idx.add("short", "kafka basics")
    idx.add("long", "kafka basics plus many other unrelated words filling this document up")
    hits = idx.search("kafka")
    assert hits[0][0] == "short"


def test_top_k_and_deterministic_ties():
    idx = InvertedIndex()
    for name in ["c", "a", "b"]:
        idx.add(name, "same text")
    hits = idx.search("same", top_k=2)
    assert [d for d, _ in hits] == ["a", "b"]


def test_duplicate_doc_id_rejected():
    idx = InvertedIndex()
    idx.add("d", "x y")
    with pytest.raises(ValueError):
        idx.add("d", "other")


def test_stemming_edge_cases_and_stopword_only_document():
    from search_inverted_index import InvertedIndex, stem
    assert [stem(w) for w in ("falling", "buzzing", "passed", "dies", "seed", "stopping")] == \
        ["fall", "buzz", "pass", "die", "seed", "stop"]
    idx = InvertedIndex()
    idx.add("empty", "the of and")
    idx.add("real", "kafka")
    assert [d for d, _ in idx.search("kafka")] == ["real"]
