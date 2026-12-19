
import pytest

from bloom_filter import BloomFilter, optimal_size


def test_no_false_negatives_thousands_of_items():
    bf = BloomFilter(5000, 0.01)
    items = ["user-%d" % i for i in range(5000)]
    for it in items:
        bf.add(it)
    assert all(bf.might_contain(it) for it in items)


def test_false_positive_rate_near_target():
    n = 5000
    bf = BloomFilter(n, 0.01)
    for i in range(n):
        bf.add("in-%d" % i)
    trials = 20000
    fps = sum(bf.might_contain("out-%d" % i) for i in range(trials))
    rate = fps / trials
    assert rate < 0.02  # generous bound around the 1% target
    assert rate > 0.001  # and it is not a degenerate filter


def test_empty_filter_contains_nothing():
    bf = BloomFilter(100, 0.01)
    assert not bf.might_contain("anything")
    assert "x" not in bf


def test_lower_error_rate_needs_more_bits_and_hashes():
    m1, k1 = optimal_size(1000, 0.1)
    m2, k2 = optimal_size(1000, 0.01)
    m3, k3 = optimal_size(1000, 0.001)
    assert m1 < m2 < m3
    assert k1 < k2 < k3


def test_known_sizing_for_one_percent():
    m, k = optimal_size(1000, 0.01)
    assert abs(m / 1000 - 9.585) < 0.01  # ~9.6 bits per item
    assert k == 7


def test_more_items_need_more_bits():
    assert optimal_size(10000, 0.01)[0] > optimal_size(1000, 0.01)[0]


def test_membership_is_deterministic_across_instances():
    a, b = BloomFilter(100, 0.01), BloomFilter(100, 0.01)
    a.add("k")
    b.add("k")
    assert bytes(a._bits) == bytes(b._bits)


def test_fill_ratio_near_half_at_capacity():
    bf = BloomFilter(2000, 0.01)
    for i in range(2000):
        bf.add(str(i))
    assert 0.4 < bf.fill_ratio() < 0.6
    assert bf.estimated_fp_rate() < 0.02
    assert bf.count == 2000


def test_overfilling_raises_error_rate():
    bf = BloomFilter(1000, 0.01)
    for i in range(10000):
        bf.add("x%d" % i)
    fps = sum(bf.might_contain("y%d" % i) for i in range(2000))
    assert fps / 2000 > 0.2


def test_invalid_arguments():
    with pytest.raises(ValueError):
        optimal_size(0, 0.01)
    with pytest.raises(ValueError):
        optimal_size(10, 0.0)
    with pytest.raises(ValueError):
        optimal_size(10, 1.0)
