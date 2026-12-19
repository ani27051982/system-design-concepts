import pytest

from indexing import MiniLsm, SortedIndex


def test_sorted_index_put_get_overwrite_delete():
    idx = SortedIndex()
    for k in ["m", "c", "x", "a"]:
        idx.put(k, k.upper())
    assert idx.keys == ["a", "c", "m", "x"]
    idx.put("c", "NEW")
    assert idx.get("c") == "NEW"
    assert idx.get("zzz") is None
    assert idx.delete("m") is True and idx.delete("m") is False
    assert idx.keys == ["a", "c", "x"]


def test_sorted_index_range_scan_is_ordered_and_half_open():
    idx = SortedIndex()
    for k in ["e", "b", "d", "a", "c", "f"]:
        idx.put(k, k * 2)
    assert idx.range("b", "e") == [("b", "bb"), ("c", "cc"), ("d", "dd")]
    assert idx.range("x", "z") == []
    assert idx.range("a", "a") == []


def test_sorted_index_lookup_is_logarithmic():
    idx = SortedIndex()
    for i in range(1024):
        idx.put("k%05d" % i, "v")
    idx.get("k00777")
    assert idx.probes <= 11  # log2(1024) + 1


def test_lsm_newest_value_wins_across_runs():
    lsm = MiniLsm(memtable_limit=2)
    lsm.put("a", "1")
    lsm.put("b", "x")  # flush
    lsm.put("a", "2")
    lsm.put("c", "y")  # flush
    assert len(lsm.runs) == 2
    assert lsm.get("a") == "2"


def test_lsm_memtable_shadows_runs():
    lsm = MiniLsm(memtable_limit=2)
    lsm.put("a", "old")
    lsm.put("b", "x")
    lsm.put("a", "fresh")
    assert lsm.get("a") == "fresh"
    assert lsm.runs_read == 0


def test_lsm_tombstone_masks_older_data():
    lsm = MiniLsm(memtable_limit=2)
    lsm.put("a", "1")
    lsm.put("b", "2")  # run holding a
    lsm.delete("a")
    lsm.put("c", "3")  # run holding tombstone
    assert lsm.get("a") is None
    assert lsm.get("b") == "2"
    assert ("a", "1") not in lsm.range("a", "z")


def test_compaction_preserves_results_and_reads_one_run():
    lsm = MiniLsm(memtable_limit=3)
    expected = {}
    for i in range(30):
        k = "k%02d" % (i % 10)
        lsm.put(k, "v%d" % i)
        expected[k] = "v%d" % i
    for k in ["k03", "k07"]:
        lsm.delete(k)
        del expected[k]
    lsm.flush()
    assert len(lsm.runs) > 3
    before = {"k%02d" % j: lsm.get("k%02d" % j) for j in range(10)}
    lsm.get("k00")
    reads_before = lsm.runs_read
    lsm.compact()
    assert len(lsm.runs) == 1
    after = {"k%02d" % j: lsm.get("k%02d" % j) for j in range(10)}
    assert after == before
    assert after == {"k%02d" % j: expected.get("k%02d" % j) for j in range(10)}
    lsm.get("k00")
    assert lsm.runs_read == 1 < reads_before


def test_compaction_drops_tombstones_and_shadowed_values():
    lsm = MiniLsm(memtable_limit=2)
    lsm.put("a", "1")
    lsm.put("b", "2")
    lsm.delete("a")
    lsm.put("c", "3")
    lsm.compact()
    assert lsm.runs == [[("b", "2"), ("c", "3")]]


def test_compaction_of_everything_deleted_leaves_no_runs():
    lsm = MiniLsm(memtable_limit=1)
    lsm.put("a", "1")
    lsm.delete("a")
    lsm.compact()
    assert lsm.runs == []
    assert lsm.get("a") is None


def test_lsm_range_scan_merges_newest_and_skips_deleted():
    lsm = MiniLsm(memtable_limit=2)
    for k, v in [("a", "1"), ("b", "2"), ("c", "3"), ("b", "2b")]:
        lsm.put(k, v)
    lsm.delete("c")
    assert lsm.range("a", "z") == [("a", "1"), ("b", "2b")]


def test_bad_memtable_limit():
    with pytest.raises(ValueError):
        MiniLsm(0)
