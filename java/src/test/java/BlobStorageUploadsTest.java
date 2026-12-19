import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BlobStorageUploadsTest {
    long now;
    BlobStorageUploads.ObjectStore s;

    static byte[] b(String x) { return x.getBytes(StandardCharsets.UTF_8); }

    @BeforeEach
    void setUp() {
        now = 1000;
        s = new BlobStorageUploads.ObjectStore(b("secret"), () -> now);
    }

    @Test
    void signedPutThenGetRoundTrip() {
        s.put(s.signUrl("PUT", "a.txt", 60), b("hello"));
        assertEquals("hello", new String(s.get(s.signUrl("GET", "a.txt", 60)), StandardCharsets.UTF_8));
    }

    @Test
    void urlExpiresExactlyAtDeadline() {
        BlobStorageUploads.SignedUrl u = s.signUrl("PUT", "a.txt", 60);
        now = 1059;
        s.put(u, b("x"));
        now = 1060;
        assertThrows(BlobStorageUploads.AccessDenied.class, () -> s.put(u, b("y")));
        assertEquals("x", new String(s.objects.get("a.txt"), StandardCharsets.UTF_8));
    }

    @Test
    void tamperedKeyRejected() {
        BlobStorageUploads.SignedUrl u = s.signUrl("GET", "mine.txt", 60);
        s.objects.put("other.txt", b("secret data"));
        assertThrows(BlobStorageUploads.AccessDenied.class,
                () -> s.get(new BlobStorageUploads.SignedUrl("other.txt", u.expires, u.sig)));
    }

    @Test
    void tamperedExpiryRejected() {
        BlobStorageUploads.SignedUrl u = s.signUrl("GET", "a.txt", 60);
        s.objects.put("a.txt", b("x"));
        assertThrows(BlobStorageUploads.AccessDenied.class,
                () -> s.get(new BlobStorageUploads.SignedUrl(u.key, u.expires + 3600, u.sig)));
    }

    @Test
    void getUrlCannotBeUsedForPut() {
        assertThrows(BlobStorageUploads.AccessDenied.class, () -> s.put(s.signUrl("GET", "a.txt", 60), b("x")));
    }

    @Test
    void multipartAssemblesInPartOrder() {
        byte[] data = new byte[1000];
        for (int i = 0; i < data.length; i++) data[i] = (byte) i;
        List<byte[]> chunks = BlobStorageUploads.splitChunks(data, 300);
        assertEquals(4, chunks.size());
        String id = s.initiate("big.bin", chunks.size());
        for (int n = chunks.size(); n >= 1; n--)
            s.uploadPart(id, n, chunks.get(n - 1), BlobStorageUploads.sha256Hex(chunks.get(n - 1)));
        assertEquals(BlobStorageUploads.sha256Hex(data), s.complete(id));
        assertTrue(Arrays.equals(data, s.objects.get("big.bin")));
    }

    @Test
    void resumeSendsOnlyMissingChunks() {
        List<byte[]> chunks = BlobStorageUploads.splitChunks(b("abcdefghij"), 2);
        String id = s.initiate("f", 5);
        for (int n : new int[] {1, 2, 4})
            s.uploadPart(id, n, chunks.get(n - 1), BlobStorageUploads.sha256Hex(chunks.get(n - 1)));
        assertEquals(List.of(3, 5), s.missingParts(id));
        assertEquals(List.of(3, 5), BlobStorageUploads.uploadResumable(s, id, chunks));
        s.complete(id);
        assertEquals("abcdefghij", new String(s.objects.get("f"), StandardCharsets.UTF_8));
    }

    @Test
    void checksumCatchesCorruptionAndPartNotStored() {
        String id = s.initiate("f", 1);
        String good = BlobStorageUploads.sha256Hex(b("payload"));
        assertThrows(BlobStorageUploads.ChecksumMismatch.class, () -> s.uploadPart(id, 1, b("paylaod"), good));
        assertEquals(List.of(1), s.missingParts(id));
    }

    @Test
    void completeWithMissingPartsFails() {
        String id = s.initiate("f", 2);
        s.uploadPart(id, 1, b("a"), BlobStorageUploads.sha256Hex(b("a")));
        assertThrows(BlobStorageUploads.IncompleteUpload.class, () -> s.complete(id));
        assertFalse(s.objects.containsKey("f"));
    }

    @Test
    void partNumberOutOfRange() {
        String id = s.initiate("f", 2);
        assertThrows(IllegalArgumentException.class, () -> s.uploadPart(id, 3, b("a"), BlobStorageUploads.sha256Hex(b("a"))));
    }

    @Test
    void getOfMissingObjectWithValidUrlThrows() {
        assertThrows(java.util.NoSuchElementException.class, () -> s.get(s.signUrl("GET", "nope.txt", 60)));
    }

    @Test
    void initiateRequiresAtLeastOnePart() {
        assertThrows(IllegalArgumentException.class, () -> s.initiate("f", 0));
        assertEquals("up-1", s.initiate("f", 1));
        assertEquals("up-2", s.initiate("g", 1));
    }

    @Test
    void partNumberZeroAndNegativeRejected() {
        String id = s.initiate("f", 2);
        String ck = BlobStorageUploads.sha256Hex(b("a"));
        assertThrows(IllegalArgumentException.class, () -> s.uploadPart(id, 0, b("a"), ck));
        assertThrows(IllegalArgumentException.class, () -> s.uploadPart(id, -1, b("a"), ck));
        assertEquals(List.of(1, 2), s.missingParts(id));
    }

    @Test
    void splitChunksEmptyAndExactAndRemainder() {
        List<byte[]> empty = BlobStorageUploads.splitChunks(new byte[0], 4);
        assertEquals(1, empty.size());
        assertEquals(0, empty.get(0).length);
        assertEquals(2, BlobStorageUploads.splitChunks(b("abcd"), 2).size());
        List<byte[]> r = BlobStorageUploads.splitChunks(b("abcde"), 2);
        assertEquals(3, r.size());
        assertEquals("e", new String(r.get(2), StandardCharsets.UTF_8));
    }

    @Test
    void sha256KnownVectorAndNullFailure() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                BlobStorageUploads.sha256Hex(b("abc")));
        assertThrows(IllegalStateException.class, () -> BlobStorageUploads.sha256Hex(null));
    }

    @Test
    void emptySecretCannotSign() {
        BlobStorageUploads.ObjectStore bad = new BlobStorageUploads.ObjectStore(new byte[0], () -> now);
        assertThrows(IllegalStateException.class, () -> bad.signUrl("GET", "a", 60));
    }

    @Test
    void signatureDependsOnSecret() {
        BlobStorageUploads.ObjectStore other = new BlobStorageUploads.ObjectStore(b("other"), () -> now);
        assertNotEquals(s.signUrl("GET", "a", 60).sig, other.signUrl("GET", "a", 60).sig);
        assertEquals(s.signUrl("GET", "a", 60).sig, s.signUrl("GET", "a", 60).sig);
    }

    @Test
    void mainPrintsOk() {
        java.io.PrintStream old = System.out;
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        System.setOut(new java.io.PrintStream(buf));
        try {
            BlobStorageUploads.main(new String[0]);
        } finally {
            System.setOut(old);
        }
        assertTrue(buf.toString().contains("BlobStorageUploads ok"));
    }

    @Test
    void selfCheckHelperThrowsOnlyOnFalse() {
        BlobStorageUploads.check(true);
        assertThrows(AssertionError.class, () -> BlobStorageUploads.check(false));
    }
}
