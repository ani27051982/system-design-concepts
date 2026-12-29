import math
import random

import pytest

import geospatial as g


def test_geohash_reference_values():
    assert g.geohash_encode(57.64911, 10.40744, 11) == "u4pruydqqvj"
    assert g.geohash_encode(42.6, -5.6, 5) == "ezs42"


def test_decode_is_within_cell_and_roundtrips():
    lat, lon = g.geohash_decode("ezs42")
    assert abs(lat - 42.6) < 0.03 and abs(lon + 5.6) < 0.03
    assert g.geohash_encode(lat, lon, 5) == "ezs42"
    lo, hi, lo2, hi2 = g.geohash_bounds("ezs42")
    assert lo < 42.6 < hi and lo2 < -5.6 < hi2


def test_longer_geohash_is_prefix_extension():
    long = g.geohash_encode(57.64911, 10.40744, 11)
    assert g.geohash_encode(57.64911, 10.40744, 6) == long[:6]


def test_neighbors_are_eight_distinct_adjacent_cells():
    ns = g.geohash_neighbors("ezs42")
    assert len(ns) == 8 and len(set(ns)) == 8 and "ezs42" not in ns
    assert "ezs48" in ns  # directly north in the standard geohash grid
    la0, la1, lo0, lo1 = g.geohash_bounds("ezs42")
    for n in ns:
        a0, a1, b0, b1 = g.geohash_bounds(n)
        eps = 1e-9
        assert a0 <= la1 + eps and a1 >= la0 - eps   # latitude ranges touch
        assert b0 <= lo1 + eps and b1 >= lo0 - eps   # longitude ranges touch


def test_neighbors_wrap_longitude_and_skip_beyond_pole():
    east = g.geohash_encode(10.0, 179.99, 4)
    assert any(g.geohash_bounds(n)[2] < -179 for n in g.geohash_neighbors(east))
    polar = g.geohash_encode(89.99, 0.0, 3)
    assert len(g.geohash_neighbors(polar)) == 5


def test_haversine_known_distance_and_symmetry():
    d = g.haversine_km(51.5074, -0.1278, 48.8566, 2.3522)  # London - Paris
    assert 340 < d < 347
    assert g.haversine_km(0, 0, 0, 0) == 0
    assert g.haversine_km(51.5, -0.1, 48.8, 2.3) == pytest.approx(g.haversine_km(48.8, 2.3, 51.5, -0.1))


def test_point_near_cell_edge_found_via_neighbors():
    lat_lo, lat_hi, lon_lo, lon_hi = g.geohash_bounds("ezs42")
    mid_lat = (lat_lo + lat_hi) / 2
    a = (mid_lat, lon_hi - 0.0002)  # just inside the east edge
    b = (mid_lat, lon_hi + 0.0002)  # just across it
    assert g.geohash_encode(*a, 5) != g.geohash_encode(*b, 5)
    idx = g.GeohashIndex(5)
    idx.add("b", *b)
    assert [pid for pid, _ in idx.radius_search(a[0], a[1], 1.0)] == ["b"]


def test_radius_uses_true_distance_not_bounding_square():
    idx = g.GeohashIndex(5)
    idx.add("axis", 0.0, 0.008)       # ~0.89 km east: inside
    idx.add("corner", 0.0085, 0.0085)  # inside the 1km square, ~1.34 km away: outside
    res = idx.radius_search(0.0, 0.0, 1.0)
    assert [pid for pid, _ in res] == ["axis"]
    assert res[0][1] == pytest.approx(0.89, abs=0.02)


def test_radius_results_sorted_by_distance():
    idx = g.GeohashIndex(5)
    for pid, lon in (("far", 0.009), ("near", 0.001), ("mid", 0.005)):
        idx.add(pid, 0.0, lon)
    assert [p for p, _ in idx.radius_search(0.0, 0.0, 2.0)] == ["near", "mid", "far"]


def test_radius_larger_than_cell_rejected():
    with pytest.raises(ValueError):
        g.GeohashIndex(5).radius_search(0.0, 0.0, 50.0)


def test_quadtree_splits_and_box_query_exact():
    qt = g.QuadTree(capacity=2)
    pts = [("p%d" % i, i * 1.0, i * 2.0) for i in range(10)]
    for p in pts:
        assert qt.insert(*p)
    assert qt.node_count() > 1
    got = {p[0] for p in qt.query_box(2.0, 4.0, 5.0, 10.0)}
    assert got == {"p2", "p3", "p4", "p5"}
    assert len(qt.query_box(-90, -180, 90, 180)) == 10


def test_quadtree_rejects_out_of_bounds_and_survives_duplicates():
    qt = g.QuadTree(bounds=(0.0, 0.0, 10.0, 10.0), capacity=1, max_depth=5)
    assert qt.insert("x", 11.0, 1.0) is False
    for i in range(20):
        assert qt.insert("d%d" % i, 5.0, 5.0)
    assert len(qt.query_box(5.0, 5.0, 5.0, 5.0)) == 20


def test_neighbors_at_south_pole_and_empty_geohash():
    assert len(g.geohash_neighbors(g.geohash_encode(-89.99, 0.0, 3))) == 5
    assert g.geohash_neighbors("") == []


def test_quadtree_rejects_each_side_and_nan_even_after_split():
    qt = g.QuadTree(bounds=(0.0, 0.0, 10.0, 10.0), capacity=1, max_depth=5)
    for pid, lat, lon in (("a", -1.0, 5.0), ("b", 11.0, 5.0), ("c", 5.0, -1.0),
                          ("d", 5.0, 11.0), ("e", float("nan"), 5.0)):
        assert qt.insert(pid, lat, lon) is False
    assert qt.insert("p", 1.0, 1.0) and qt.insert("q", 9.0, 9.0)
    assert qt.node_count() > 1
    assert qt.insert("n", float("nan"), float("nan")) is False
    assert len(qt.query_box(0, 0, 10, 10)) == 2


def test_quadtree_inserts_land_in_every_quadrant():
    qt = g.QuadTree(bounds=(0.0, 0.0, 10.0, 10.0), capacity=1, max_depth=5)
    for pid, lat, lon in (("sw", 1.0, 1.0), ("se", 1.0, 9.0), ("nw", 9.0, 1.0), ("ne", 9.0, 9.0)):
        assert qt.insert(pid, lat, lon)
    assert len(qt.query_box(6, 6, 10, 10)) == 1
    assert len(qt.query_box(0, 0, 10, 10)) == 4


def test_radius_search_misses_nothing_near_the_limit_at_high_latitudes():
    rng = random.Random(7)
    for lat in (0.0, 45.0, 66.5, 78.0, 85.0):
        lon = rng.uniform(-179, 179)
        idx = g.GeohashIndex(4)
        cell = g.geohash_bounds(g.geohash_encode(lat, lon, 4))
        radius = (cell[3] - cell[2]) * 111.195 * math.cos(math.radians(lat)) * 0.97
        radius = min(radius, (cell[1] - cell[0]) * 111.0)
        for i in range(500):
            angle = rng.uniform(0, 2 * math.pi)
            d = radius * 0.999 / g.EARTH_RADIUS_KM
            p1 = math.radians(lat)
            p2 = math.asin(math.sin(p1) * math.cos(d) + math.cos(p1) * math.sin(d) * math.cos(angle))
            dl = math.atan2(math.sin(angle) * math.sin(d) * math.cos(p1),
                            math.cos(d) - math.sin(p1) * math.sin(p2))
            idx.add(str(i), math.degrees(p2), math.degrees(dl) + lon)
        assert len(idx.radius_search(lat, lon, radius)) == 500


def test_radius_that_reaches_past_the_neighbor_cells_is_rejected():
    # 45 degree cells: near 44.57 north this circle reaches 45.4 degrees east and west
    with pytest.raises(ValueError):
        g.GeohashIndex(1).radius_search(44.57, -45.18, 3531.6)


def test_radius_that_contains_a_pole_is_rejected():
    with pytest.raises(ValueError):
        g.GeohashIndex(3).radius_search(89.9, 10.0, 50.0)
