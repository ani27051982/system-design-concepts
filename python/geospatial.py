"""Geospatial indexing: geohash, quadtree and radius search.

What it is: a geohash turns (lat, lon) into a short base32 string by
interleaving bits of repeated halvings, so nearby points share prefixes and
can be bucketed in an ordinary key-value index. A quadtree recursively splits a
bounding box when a node holds too many points. Radius search picks cells,
gathers candidates from the cell plus its 8 neighbors (a point near a cell edge
may live in the next cell) and then filters by true haversine distance.

Production note: use a library/DB with spatial indexes (S2, H3, PostGIS, R-tree),
handle the poles and antimeridian properly, choose precision from the query
radius, and use a balanced/adaptive structure for heavily clustered data.
"""
import math
from typing import Dict, List, Optional, Tuple

BASE32 = "0123456789bcdefghjkmnpqrstuvwxyz"
EARTH_RADIUS_KM = 6371.0088
Point = Tuple[str, float, float]  # (id, lat, lon)


def haversine_km(lat1: float, lon1: float, lat2: float, lon2: float) -> float:
    p1, p2 = math.radians(lat1), math.radians(lat2)
    dphi = p2 - p1
    dlmb = math.radians(lon2 - lon1)
    h = math.sin(dphi / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(dlmb / 2) ** 2
    return 2 * EARTH_RADIUS_KM * math.asin(math.sqrt(h))


def _circle_reach(lat: float, radius_km: float) -> Tuple[float, float]:
    """How many degrees of latitude and longitude the circle reaches from its center.

    The widest point of the circle lies nearer to the pole than the center, where
    a degree of longitude is shorter, so dividing by cos(lat) alone is too little.
    """
    angle = radius_km / EARTH_RADIUS_KM
    if abs(math.radians(lat)) + angle >= math.pi / 2:
        return math.degrees(angle), 360.0  # the circle contains a pole
    return math.degrees(angle), math.degrees(math.asin(math.sin(angle) / math.cos(math.radians(lat))))


def geohash_encode(lat: float, lon: float, precision: int = 9) -> str:
    lat_lo, lat_hi, lon_lo, lon_hi = -90.0, 90.0, -180.0, 180.0
    out, bits, ch, even = [], 0, 0, True
    while len(out) < precision:
        if even:
            mid = (lon_lo + lon_hi) / 2
            if lon >= mid:
                ch = (ch << 1) | 1
                lon_lo = mid
            else:
                ch <<= 1
                lon_hi = mid
        else:
            mid = (lat_lo + lat_hi) / 2
            if lat >= mid:
                ch = (ch << 1) | 1
                lat_lo = mid
            else:
                ch <<= 1
                lat_hi = mid
        even = not even
        bits += 1
        if bits == 5:
            out.append(BASE32[ch])
            bits, ch = 0, 0
    return "".join(out)


def geohash_bounds(gh: str) -> Tuple[float, float, float, float]:
    """Returns (lat_lo, lat_hi, lon_lo, lon_hi)."""
    lat_lo, lat_hi, lon_lo, lon_hi = -90.0, 90.0, -180.0, 180.0
    even = True
    for c in gh:
        v = BASE32.index(c)
        for shift in range(4, -1, -1):
            bit = (v >> shift) & 1
            if even:
                mid = (lon_lo + lon_hi) / 2
                if bit:
                    lon_lo = mid
                else:
                    lon_hi = mid
            else:
                mid = (lat_lo + lat_hi) / 2
                if bit:
                    lat_lo = mid
                else:
                    lat_hi = mid
            even = not even
    return lat_lo, lat_hi, lon_lo, lon_hi


def geohash_decode(gh: str) -> Tuple[float, float]:
    lat_lo, lat_hi, lon_lo, lon_hi = geohash_bounds(gh)
    return (lat_lo + lat_hi) / 2, (lon_lo + lon_hi) / 2


def geohash_neighbors(gh: str) -> List[str]:
    """Up to 8 adjacent cells (fewer at the poles); longitude wraps around."""
    lat_lo, lat_hi, lon_lo, lon_hi = geohash_bounds(gh)
    dlat, dlon = lat_hi - lat_lo, lon_hi - lon_lo
    clat, clon = (lat_lo + lat_hi) / 2, (lon_lo + lon_hi) / 2
    result = []
    for di in (-1, 0, 1):
        for dj in (-1, 0, 1):
            if di == 0 and dj == 0:
                continue
            lat = clat + di * dlat
            if lat < -90 or lat > 90:
                continue
            lon = (clon + dj * dlon + 180.0) % 360.0 - 180.0
            n = geohash_encode(lat, lon, len(gh))
            if n != gh:
                result.append(n)
    return result


class GeohashIndex:
    def __init__(self, precision: int = 5) -> None:
        self.precision = precision
        self.cells: Dict[str, List[Point]] = {}

    def add(self, pid: str, lat: float, lon: float) -> None:
        self.cells.setdefault(geohash_encode(lat, lon, self.precision), []).append((pid, lat, lon))

    def radius_search(self, lat: float, lon: float, radius_km: float) -> List[Tuple[str, float]]:
        """Candidates from the cell + 8 neighbors, filtered by true distance.
        Valid while the circle reaches at most one cell further in each direction (checked)."""
        center = geohash_encode(lat, lon, self.precision)
        lat_lo, lat_hi, lon_lo, lon_hi = geohash_bounds(center)
        dlat, dlon = _circle_reach(lat, radius_km)
        if dlat > lat_hi - lat_lo or dlon > lon_hi - lon_lo:
            raise ValueError("radius larger than a cell; use a lower precision index")
        found = []
        for cell in [center] + geohash_neighbors(center):
            for pid, plat, plon in self.cells.get(cell, []):
                d = haversine_km(lat, lon, plat, plon)
                if d <= radius_km:
                    found.append((pid, d))
        return sorted(found, key=lambda x: x[1])


class QuadTree:
    def __init__(self, bounds: Tuple[float, float, float, float] = (-90.0, -180.0, 90.0, 180.0),
                 capacity: int = 4, depth: int = 0, max_depth: int = 12) -> None:
        self.bounds = bounds  # (lat_lo, lon_lo, lat_hi, lon_hi)
        self.capacity, self.depth, self.max_depth = capacity, depth, max_depth
        self.points: List[Point] = []
        self.children: Optional[List["QuadTree"]] = None

    def _contains(self, lat: float, lon: float) -> bool:
        a, b, c, d = self.bounds
        return a <= lat <= c and b <= lon <= d

    def insert(self, pid: str, lat: float, lon: float) -> bool:
        if not self._contains(lat, lon):
            return False
        if self.children is None:
            if len(self.points) < self.capacity or self.depth >= self.max_depth:
                self.points.append((pid, lat, lon))
                return True
            self._split()
        # the four children tile this node, so an in-bounds point always lands in one of them
        for ch in self.children[:3]:  # type: ignore[index]
            if ch.insert(pid, lat, lon):
                return True
        return self.children[3].insert(pid, lat, lon)  # type: ignore[index]

    def _split(self) -> None:
        a, b, c, d = self.bounds
        ma, mb = (a + c) / 2, (b + d) / 2
        boxes = [(a, b, ma, mb), (a, mb, ma, d), (ma, b, c, mb), (ma, mb, c, d)]
        self.children = [QuadTree(bx, self.capacity, self.depth + 1, self.max_depth) for bx in boxes]
        old, self.points = self.points, []
        for p in old:
            self.insert(*p)

    def query_box(self, lat_lo: float, lon_lo: float, lat_hi: float, lon_hi: float) -> List[Point]:
        a, b, c, d = self.bounds
        if lat_hi < a or lat_lo > c or lon_hi < b or lon_lo > d:
            return []
        found = [p for p in self.points if lat_lo <= p[1] <= lat_hi and lon_lo <= p[2] <= lon_hi]
        for ch in self.children or []:
            found.extend(ch.query_box(lat_lo, lon_lo, lat_hi, lon_hi))
        return found

    def node_count(self) -> int:
        return 1 + sum(ch.node_count() for ch in self.children or [])


if __name__ == "__main__":
    assert geohash_encode(57.64911, 10.40744, 11) == "u4pruydqqvj"
    assert geohash_encode(42.6, -5.6, 5) == "ezs42"
    print("geospatial ok")
