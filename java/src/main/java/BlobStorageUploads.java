import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.util.*;
import java.util.function.LongSupplier;

/**
 * Object store with HMAC signed URLs and resumable multipart uploads.
 * Production note: secret in a KMS with rotation, sign more fields (content
 * type, size), durable parts/metadata, expire abandoned uploads.
 */
public class BlobStorageUploads {
    private BlobStorageUploads() {}

    public static class AccessDenied extends RuntimeException {
        public AccessDenied(String m) { super(m); }
    }

    public static class ChecksumMismatch extends RuntimeException {
        public ChecksumMismatch(String m) { super(m); }
    }

    public static class IncompleteUpload extends RuntimeException {
        public IncompleteUpload(String m) { super(m); }
    }

    public static class SignedUrl {
        public final String key; public final long expires; public final String sig;
        public SignedUrl(String key, long expires, String sig) { this.key = key; this.expires = expires; this.sig = sig; }
    }

    static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    public static String sha256Hex(byte[] data) {
        try {
            return hex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    static class Upload {
        String key; int total; Map<Integer, byte[]> parts = new TreeMap<>();
    }

    public static class ObjectStore {
        private final byte[] secret; private final LongSupplier clockSeconds;
        public final Map<String, byte[]> objects = new HashMap<>();
        private final Map<String, Upload> uploads = new HashMap<>();
        private int nextUpload = 1;

        public ObjectStore(byte[] secret, LongSupplier clockSeconds) {
            this.secret = secret; this.clockSeconds = clockSeconds;
        }

        private String sig(String method, String key, long expires) {
            try {
                Mac mac = Mac.getInstance("HmacSHA256");
                mac.init(new SecretKeySpec(secret, "HmacSHA256"));
                return hex(mac.doFinal((method + "\n" + key + "\n" + expires).getBytes(StandardCharsets.UTF_8)));
            } catch (Exception e) { throw new IllegalStateException(e); }
        }

        public SignedUrl signUrl(String method, String key, long ttlSeconds) {
            long exp = clockSeconds.getAsLong() + ttlSeconds;
            return new SignedUrl(key, exp, sig(method, key, exp));
        }

        private String verify(String method, SignedUrl u) {
            boolean ok = MessageDigest.isEqual(u.sig.getBytes(StandardCharsets.UTF_8),
                    sig(method, u.key, u.expires).getBytes(StandardCharsets.UTF_8));
            if (!ok) throw new AccessDenied("bad signature");
            if (clockSeconds.getAsLong() >= u.expires) throw new AccessDenied("url expired");
            return u.key;
        }

        public void put(SignedUrl u, byte[] data) { objects.put(verify("PUT", u), data); }

        public byte[] get(SignedUrl u) {
            String k = verify("GET", u);
            byte[] d = objects.get(k);
            if (d == null) throw new NoSuchElementException(k);
            return d;
        }

        public String initiate(String key, int totalParts) {
            if (totalParts < 1) throw new IllegalArgumentException("totalParts must be >= 1");
            String id = "up-" + nextUpload++;
            Upload up = new Upload();
            up.key = key; up.total = totalParts;
            uploads.put(id, up);
            return id;
        }

        public void uploadPart(String id, int number, byte[] data, String checksum) {
            Upload up = uploads.get(id);
            if (number < 1 || number > up.total) throw new IllegalArgumentException("part number out of range");
            if (!sha256Hex(data).equals(checksum)) throw new ChecksumMismatch("part " + number + " corrupted");
            up.parts.put(number, data);
        }

        public List<Integer> missingParts(String id) {
            Upload up = uploads.get(id);
            List<Integer> r = new ArrayList<>();
            for (int n = 1; n <= up.total; n++) if (!up.parts.containsKey(n)) r.add(n);
            return r;
        }

        public String complete(String id) {
            Upload up = uploads.get(id);
            List<Integer> missing = missingParts(id);
            if (!missing.isEmpty()) throw new IncompleteUpload("missing parts " + missing);
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            for (byte[] p : up.parts.values()) out.write(p, 0, p.length);
            byte[] body = out.toByteArray();
            objects.put(up.key, body);
            uploads.remove(id);
            return sha256Hex(body);
        }
    }

    public static List<byte[]> splitChunks(byte[] data, int size) {
        List<byte[]> r = new ArrayList<>();
        for (int i = 0; i < data.length; i += size) r.add(Arrays.copyOfRange(data, i, Math.min(data.length, i + size)));
        if (r.isEmpty()) r.add(new byte[0]);
        return r;
    }

    /** Client side: ask what is missing and send only that. Returns part numbers sent. */
    public static List<Integer> uploadResumable(ObjectStore store, String id, List<byte[]> chunks) {
        List<Integer> sent = new ArrayList<>();
        for (int n : store.missingParts(id)) {
            byte[] c = chunks.get(n - 1);
            store.uploadPart(id, n, c, sha256Hex(c));
            sent.add(n);
        }
        return sent;
    }

    static void check(boolean ok) {
        if (!ok) throw new AssertionError("self-check failed");
    }

    public static void main(String[] a) {
        ObjectStore s = new ObjectStore("secret".getBytes(StandardCharsets.UTF_8), () -> 1000L);
        s.put(s.signUrl("PUT", "a.txt", 60), "hello".getBytes(StandardCharsets.UTF_8));
        check(new String(s.get(s.signUrl("GET", "a.txt", 60)), StandardCharsets.UTF_8).equals("hello"));
        System.out.println("BlobStorageUploads ok");
    }
}
