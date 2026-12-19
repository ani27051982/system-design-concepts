import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Bloom filter sized from expected items and a target false-positive rate.
 * m = -n ln p / (ln 2)^2 bits, k = (m / n) ln 2 hashes, double hashing
 * h1 + i*h2 over a stable md5 digest. No false negatives.
 *
 * Production note: use a vetted library or RedisBloom, a scalable filter for
 * growth, a faster non-cryptographic hash (murmur/xxhash); plain filters
 * cannot delete (use counting Bloom or cuckoo filters).
 */
public class BloomFilter {
    public static final class Size {
        public final long bits;
        public final int hashes;

        Size(long bits, int hashes) {
            this.bits = bits;
            this.hashes = hashes;
        }
    }

    public static Size optimalSize(int expectedItems, double fpRate) {
        if (expectedItems < 1) throw new IllegalArgumentException("expectedItems must be >= 1");
        if (!(fpRate > 0.0 && fpRate < 1.0)) throw new IllegalArgumentException("fpRate must be in (0, 1)");
        long m = (long) Math.ceil(-expectedItems * Math.log(fpRate) / (Math.log(2) * Math.log(2)));
        int k = Math.max(1, (int) Math.round((double) m / expectedItems * Math.log(2)));
        return new Size(m, k);
    }

    private final long numBits;
    private final int numHashes;
    private final byte[] bits;
    private int count = 0;

    public BloomFilter(int expectedItems, double fpRate) {
        Size s = optimalSize(expectedItems, fpRate);
        this.numBits = s.bits;
        this.numHashes = s.hashes;
        this.bits = new byte[(int) ((numBits + 7) / 8)];
    }

    public long numBits() { return numBits; }

    public int numHashes() { return numHashes; }

    public int count() { return count; }

    static byte[] digest(String algorithm, String item) {
        try {
            return MessageDigest.getInstance(algorithm).digest(item.getBytes(StandardCharsets.UTF_8));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static void check(boolean ok) {
        if (!ok) {
            throw new IllegalStateException("self-check failed");
        }
    }

    private long[] indexes(String item) {
        byte[] d = digest("MD5", item);
        BigInteger h1 = new BigInteger(1, java.util.Arrays.copyOfRange(d, 0, 8));
        BigInteger h2 = new BigInteger(1, java.util.Arrays.copyOfRange(d, 8, 16)).or(BigInteger.ONE);
        BigInteger m = BigInteger.valueOf(numBits);
        long[] out = new long[numHashes];
        for (int i = 0; i < numHashes; i++) {
            out[i] = h1.add(h2.multiply(BigInteger.valueOf(i))).mod(m).longValue();
        }
        return out;
    }

    public void add(String item) {
        for (long idx : indexes(item)) bits[(int) (idx >> 3)] |= (byte) (1 << (idx & 7));
        count++;
    }

    public boolean mightContain(String item) {
        for (long idx : indexes(item)) {
            if ((bits[(int) (idx >> 3)] & (1 << (idx & 7))) == 0) return false;
        }
        return true;
    }

    public double fillRatio() {
        long ones = 0;
        for (byte b : bits) ones += Integer.bitCount(b & 0xff);
        return (double) ones / numBits;
    }

    public double estimatedFpRate() { return Math.pow(fillRatio(), numHashes); }

    public static void main(String[] a) {
        BloomFilter bf = new BloomFilter(1000, 0.01);
        for (int i = 0; i < 1000; i++) bf.add("item-" + i);
        boolean all = true;
        for (int i = 0; i < 1000; i++) {
            all &= bf.mightContain("item-" + i);
        }
        check(all);
        System.out.println("BloomFilter ok");
    }
}
