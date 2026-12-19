import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class DistributedLocksTest {
    long now;
    DistributedLocks.LockService svc;

    @BeforeEach
    void setUp() {
        now = 0;
        svc = new DistributedLocks.LockService(() -> now, 10);
    }

    @Test
    void leasesAreExclusive() {
        assertNotNull(svc.acquire("L", "A"));
        assertNull(svc.acquire("L", "B"));
        assertEquals("A", svc.holder("L"));
    }

    @Test
    void differentNamesAreIndependent() {
        assertNotNull(svc.acquire("L1", "A"));
        assertNotNull(svc.acquire("L2", "B"));
    }

    @Test
    void tokensStrictlyIncrease() {
        long[] tokens = new long[3];
        String[] owners = {"A", "B", "C"};
        for (int i = 0; i < 3; i++) {
            DistributedLocks.Lease l = svc.acquire("L", owners[i]);
            tokens[i] = l.token;
            assertTrue(svc.release(l));
        }
        assertEquals(1, tokens[0]);
        assertEquals(2, tokens[1]);
        assertEquals(3, tokens[2]);
    }

    @Test
    void leaseExpiresExactlyAtTtl() {
        svc.acquire("L", "A");
        now = 9;
        assertNull(svc.acquire("L", "B"));
        now = 10;
        DistributedLocks.Lease b = svc.acquire("L", "B");
        assertNotNull(b);
        assertEquals(2, b.token);
    }

    @Test
    void resourceRejectsStaleHolderAfterExpiryAndRegrant() {
        DistributedLocks.FencedResource res = new DistributedLocks.FencedResource();
        DistributedLocks.Lease a = svc.acquire("L", "A");
        res.write(a.token, "a1");
        now = 11;
        DistributedLocks.Lease b = svc.acquire("L", "B");
        res.write(b.token, "b1");
        assertThrows(DistributedLocks.StaleTokenException.class, () -> res.write(a.token, "a2"));
        assertEquals("b1", res.value());
        assertEquals(Arrays.asList("1:a1", "2:b1"), res.log());
    }

    @Test
    void sameTokenMayWriteRepeatedly() {
        DistributedLocks.FencedResource res = new DistributedLocks.FencedResource();
        res.write(5, "x");
        res.write(5, "y");
        assertEquals("y", res.value());
    }

    @Test
    void staleReleaseDoesNotFreeNewLease() {
        DistributedLocks.Lease a = svc.acquire("L", "A");
        now = 11;
        DistributedLocks.Lease b = svc.acquire("L", "B");
        assertFalse(svc.release(a));
        assertEquals("B", svc.holder("L"));
        assertTrue(svc.release(b));
        assertNull(svc.holder("L"));
    }

    @Test
    void renewExtendsLiveLeaseOnly() {
        DistributedLocks.Lease a = svc.acquire("L", "A");
        now = 8;
        DistributedLocks.Lease a2 = svc.renew(a);
        assertNotNull(a2);
        assertEquals(18, a2.expiresAt);
        now = 15;
        assertNull(svc.acquire("L", "B"));
        now = 19;
        assertNull(svc.renew(a2));
    }

    @Test
    void invalidTtlRejected() {
        assertThrows(IllegalArgumentException.class, () -> svc.acquire("L", "A", 0));
    }

    @Test
    void renewRefusedWhenNoLiveLeaseOrDifferentToken() {
        DistributedLocks.Lease a = svc.acquire("L", "A");
        assertTrue(svc.release(a));
        assertNull(svc.renew(a));
        now = 1;
        DistributedLocks.Lease b = svc.acquire("L", "B");
        DistributedLocks.Lease forged = new DistributedLocks.Lease("L", "A", a.token, 100);
        assertNull(svc.renew(forged));
        assertNotNull(svc.renew(b));
    }

    @Test
    void releaseOfUnknownLeaseReturnsFalse() {
        DistributedLocks.Lease a = svc.acquire("L", "A");
        assertTrue(svc.release(a));
        assertFalse(svc.release(a));
        assertNull(svc.holder("L"));
    }

    @Test
    void acquireWithExplicitTtlAndRenewUsesDefaultTtl() {
        DistributedLocks.Lease a = svc.acquire("L", "A", 3);
        assertEquals(3L, a.expiresAt);
        assertEquals("L", a.name);
        assertEquals("A", a.owner);
        now = 2;
        assertEquals(12L, svc.renew(a).expiresAt);
    }

    @Test
    void holderOfUnknownNameIsNull() {
        assertNull(svc.holder("nobody"));
        assertNotNull(new DistributedLocks());
    }

    @Test
    void expectFencedAcceptsStaleAndRejectsAcceptedWrite() {
        DistributedLocks.FencedResource res = new DistributedLocks.FencedResource();
        res.write(5, "x");
        DistributedLocks.expectFenced(res, 4);
        assertEquals("x", res.value());
        AssertionError e = assertThrows(AssertionError.class, () -> DistributedLocks.expectFenced(res, 6));
        assertTrue(e.getMessage().contains("stale write accepted"));
    }

    @Test
    void mainPrintsOk() {
        java.io.PrintStream old = System.out;
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        System.setOut(new java.io.PrintStream(bos));
        try {
            DistributedLocks.main(new String[0]);
        } finally {
            System.setOut(old);
        }
        assertTrue(bos.toString().contains("DistributedLocks ok"));
    }
}
