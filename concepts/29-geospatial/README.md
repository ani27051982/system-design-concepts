# 29. Geospatial Indexing

Proximity search ("restaurants within 2 km") needs an index that turns two dimensions into something a database can range-scan. A geohash interleaves latitude and longitude bits into a base32 string where shared prefixes mean nearby cells. A quadtree splits crowded regions recursively. Because a point just across a cell edge lives in a different cell, a radius search scans the cell plus its 8 neighbors and then filters by true haversine distance.

```mermaid
flowchart TD
    Q["Query: lat, lon, radius"] --> E["Encode to geohash cell"]
    E --> N["Add 8 neighbor cells"]
    N --> C["Collect candidate points"]
    C --> F{"Haversine distance <= radius?"}
    F -->|yes| R["Return, sorted by distance"]
    F -->|no| D["Discard"]
```

## Tradeoffs
- Geohash cells are rectangles whose size varies with latitude; precision must match the radius.
- The circle's widest point lies nearer to the pole than its center, so "radius smaller than the cell" has to be checked there; larger circles are refused here.
- Neighbor scanning fixes edge misses but multiplies candidates by about 9.
- Quadtrees adapt to dense areas but are harder to store in a plain key-value index.
- The final distance filter is required: cells over-cover the circle.
- Poles and the antimeridian are special cases.

## Interview angle
- Explain how geohash prefixes give locality and why edges break it.
- Choose precision from the search radius.
- Compare geohash, quadtree, S2 and H3.
- Describe how to shard and update moving objects such as drivers.

## In the wild
Redis geo commands use geohash-style encoding, and Google S2 and Uber H3 are well-known cell-based spatial indexes.

## Code
- [python/geospatial.py](../../python/geospatial.py)
- [python/tests/test_geospatial.py](../../python/tests/test_geospatial.py)
- [java/src/main/java/Geospatial.java](../../java/src/main/java/Geospatial.java)
- [java/src/test/java/GeospatialTest.java](../../java/src/test/java/GeospatialTest.java)

## Run

```bash
# Python tests (from the repo root)
cd python && python3 -m pytest -q tests/test_geospatial.py && python3 geospatial.py && cd ..

# Java tests (needs Java 17+ and Maven)
cd java && mvn -q test -Dtest=GeospatialTest && cd ..

# Java demo without Maven
mkdir -p out && javac -d out java/src/main/java/Geospatial.java && java -cp out Geospatial
```
