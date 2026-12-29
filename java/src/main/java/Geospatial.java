import java.util.*;

/**
 * Geohash, quadtree and radius search with haversine distance.
 * Production note: use S2/H3/PostGIS or a real R-tree, handle poles and the
 * antimeridian, pick precision from the query radius, balance clustered data.
 */
public class Geospatial {
    private Geospatial() {}

    static final String BASE32 = "0123456789bcdefghjkmnpqrstuvwxyz";
    static final double EARTH_RADIUS_KM = 6371.0088;

    public static class Point {
        public final String id; public final double lat, lon;
        public Point(String id, double lat, double lon) { this.id = id; this.lat = lat; this.lon = lon; }
    }

    public static class Hit {
        public final String id; public final double km;
        Hit(String id, double km) { this.id = id; this.km = km; }
    }

    public static double haversineKm(double lat1, double lon1, double lat2, double lon2) {
        double p1 = Math.toRadians(lat1), p2 = Math.toRadians(lat2);
        double dphi = p2 - p1, dl = Math.toRadians(lon2 - lon1);
        double h = Math.pow(Math.sin(dphi / 2), 2) + Math.cos(p1) * Math.cos(p2) * Math.pow(Math.sin(dl / 2), 2);
        return 2 * EARTH_RADIUS_KM * Math.asin(Math.sqrt(h));
    }

    /**
     * How many degrees of latitude and longitude the circle reaches from its center. Its widest
     * point lies nearer to the pole than the center, where a degree of longitude is shorter, so
     * dividing by cos(lat) alone is too little.
     */
    static double[] circleReach(double lat, double radiusKm) {
        double angle = radiusKm / EARTH_RADIUS_KM;
        if (Math.abs(Math.toRadians(lat)) + angle >= Math.PI / 2) {
            return new double[] {Math.toDegrees(angle), 360.0}; // the circle contains a pole
        }
        return new double[] {Math.toDegrees(angle),
            Math.toDegrees(Math.asin(Math.sin(angle) / Math.cos(Math.toRadians(lat))))};
    }

    public static String encode(double lat, double lon, int precision) {
        double latLo = -90, latHi = 90, lonLo = -180, lonHi = 180;
        StringBuilder out = new StringBuilder();
        int bits = 0, ch = 0; boolean even = true;
        while (out.length() < precision) {
            if (even) {
                double mid = (lonLo + lonHi) / 2;
                if (lon >= mid) { ch = (ch << 1) | 1; lonLo = mid; } else { ch <<= 1; lonHi = mid; }
            } else {
                double mid = (latLo + latHi) / 2;
                if (lat >= mid) { ch = (ch << 1) | 1; latLo = mid; } else { ch <<= 1; latHi = mid; }
            }
            even = !even;
            if (++bits == 5) { out.append(BASE32.charAt(ch)); bits = 0; ch = 0; }
        }
        return out.toString();
    }

    /** Returns {latLo, latHi, lonLo, lonHi}. */
    public static double[] bounds(String gh) {
        double latLo = -90, latHi = 90, lonLo = -180, lonHi = 180;
        boolean even = true;
        for (char c : gh.toCharArray()) {
            int v = BASE32.indexOf(c);
            for (int shift = 4; shift >= 0; shift--) {
                int bit = (v >> shift) & 1;
                if (even) {
                    double mid = (lonLo + lonHi) / 2;
                    if (bit == 1) lonLo = mid; else lonHi = mid;
                } else {
                    double mid = (latLo + latHi) / 2;
                    if (bit == 1) latLo = mid; else latHi = mid;
                }
                even = !even;
            }
        }
        return new double[] {latLo, latHi, lonLo, lonHi};
    }

    public static double[] decode(String gh) {
        double[] b = bounds(gh);
        return new double[] {(b[0] + b[1]) / 2, (b[2] + b[3]) / 2};
    }

    public static List<String> neighbors(String gh) {
        double[] b = bounds(gh);
        double dlat = b[1] - b[0], dlon = b[3] - b[2];
        double clat = (b[0] + b[1]) / 2, clon = (b[2] + b[3]) / 2;
        List<String> res = new ArrayList<>();
        for (int di = -1; di <= 1; di++) {
            for (int dj = -1; dj <= 1; dj++) {
                if (di == 0 && dj == 0) continue;
                double lat = clat + di * dlat;
                if (lat < -90 || lat > 90) continue;
                double lon = ((clon + dj * dlon + 180.0) % 360.0 + 360.0) % 360.0 - 180.0;
                String n = encode(lat, lon, gh.length());
                if (!n.equals(gh)) res.add(n);
            }
        }
        return res;
    }

    public static class GeohashIndex {
        private final int precision;
        private final Map<String, List<Point>> cells = new HashMap<>();
        public GeohashIndex(int precision) { this.precision = precision; }

        public void add(String id, double lat, double lon) {
            cells.computeIfAbsent(encode(lat, lon, precision), k -> new ArrayList<>()).add(new Point(id, lat, lon));
        }

        public List<Hit> radiusSearch(double lat, double lon, double radiusKm) {
            String center = encode(lat, lon, precision);
            double[] b = bounds(center);
            double[] reach = circleReach(lat, radiusKm);
            if (reach[0] > b[1] - b[0] || reach[1] > b[3] - b[2]) {
                throw new IllegalArgumentException("radius larger than a cell");
            }
            List<String> cellsToScan = new ArrayList<>();
            cellsToScan.add(center);
            cellsToScan.addAll(neighbors(center));
            List<Hit> found = new ArrayList<>();
            for (String c : cellsToScan) {
                for (Point p : cells.getOrDefault(c, new ArrayList<>())) {
                    double d = haversineKm(lat, lon, p.lat, p.lon);
                    if (d <= radiusKm) found.add(new Hit(p.id, d));
                }
            }
            found.sort(Comparator.comparingDouble(h -> h.km));
            return found;
        }
    }

    public static class QuadTree {
        final double latLo, lonLo, latHi, lonHi;
        final int capacity, depth, maxDepth;
        final List<Point> points = new ArrayList<>();
        List<QuadTree> children;

        public QuadTree(double latLo, double lonLo, double latHi, double lonHi, int capacity, int maxDepth) {
            this(latLo, lonLo, latHi, lonHi, capacity, 0, maxDepth);
        }

        private QuadTree(double latLo, double lonLo, double latHi, double lonHi, int capacity, int depth, int maxDepth) {
            this.latLo = latLo; this.lonLo = lonLo; this.latHi = latHi; this.lonHi = lonHi;
            this.capacity = capacity; this.depth = depth; this.maxDepth = maxDepth;
        }

        public boolean insert(String id, double lat, double lon) {
            if (!(lat >= latLo && lat <= latHi && lon >= lonLo && lon <= lonHi)) return false;
            if (children == null) {
                if (points.size() < capacity || depth >= maxDepth) { points.add(new Point(id, lat, lon)); return true; }
                split();
            }
            // the four children tile this node, so an in-bounds point always lands in one of them
            for (int i = 0; i < 3; i++) if (children.get(i).insert(id, lat, lon)) return true;
            return children.get(3).insert(id, lat, lon);
        }

        private void split() {
            double ma = (latLo + latHi) / 2, mb = (lonLo + lonHi) / 2;
            children = new ArrayList<>();
            children.add(new QuadTree(latLo, lonLo, ma, mb, capacity, depth + 1, maxDepth));
            children.add(new QuadTree(latLo, mb, ma, lonHi, capacity, depth + 1, maxDepth));
            children.add(new QuadTree(ma, lonLo, latHi, mb, capacity, depth + 1, maxDepth));
            children.add(new QuadTree(ma, mb, latHi, lonHi, capacity, depth + 1, maxDepth));
            List<Point> old = new ArrayList<>(points);
            points.clear();
            for (Point p : old) insert(p.id, p.lat, p.lon);
        }

        public List<Point> queryBox(double qLatLo, double qLonLo, double qLatHi, double qLonHi) {
            List<Point> found = new ArrayList<>();
            if (qLatHi < latLo || qLatLo > latHi || qLonHi < lonLo || qLonLo > lonHi) return found;
            for (Point p : points)
                if (p.lat >= qLatLo && p.lat <= qLatHi && p.lon >= qLonLo && p.lon <= qLonHi) found.add(p);
            if (children != null) for (QuadTree c : children) found.addAll(c.queryBox(qLatLo, qLonLo, qLatHi, qLonHi));
            return found;
        }

        public int nodeCount() {
            int n = 1;
            if (children != null) for (QuadTree c : children) n += c.nodeCount();
            return n;
        }
    }

    static void check(boolean ok) {
        if (!ok) throw new AssertionError("self-check failed");
    }

    public static void main(String[] a) {
        check(encode(57.64911, 10.40744, 11).equals("u4pruydqqvj"));
        check(encode(42.6, -5.6, 5).equals("ezs42"));
        System.out.println("Geospatial ok");
    }
}
