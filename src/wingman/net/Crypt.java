package wingman.net;

import java.io.IOException;
import java.math.BigInteger;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * The arithmetic under Wingman's encrypted connection (see SecureIO for how it is used). Everything here is Java's
 * own, or a published recipe put together from Java's own parts:
 *
 * - Sealing: AES-128-GCM. Hides the data and also proves it wasn't changed: one flipped bit and it won't open.
 * - Agreeing on a key by password: CPace (a "balanced PAKE"), over the 3072-bit group ffdhe3072 of RFC 7919. Both
 *   sides turn the password into a number, each mixes in a secret of its own, and they swap the results. With the
 *   same password both end up with the same key; with another password, not. What is sent says nothing about the
 *   password: someone listening, or sitting in between, can't try passwords on it at home, only one guess for each
 *   connection they make.
 * - Making several keys out of one: HKDF with SHA-256 (RFC 5869).
 */
final class Crypt {
    private Crypt() {}

    /** Bytes of a public value on the wire. */
    static final int PUBLIC = 384;
    static final int TAG = 16;
    /** ffdhe3072 (RFC 7919): p = 2^3072 - 2^3008 + ([2^2942 e] + 2625351) 2^64 - 1; p and (p - 1) / 2 are both prime. */
    static final BigInteger P = new BigInteger(
            "FFFFFFFFFFFFFFFFADF85458A2BB4A9AAFDC5620273D3CF1D8B9C583CE2D3695A9E13641146433FBCC939DCE249B3EF9" +
            "7D2FE363630C75D8F681B202AEC4617AD3DF1ED5D5FD65612433F51F5F066ED0856365553DED1AF3B557135E7F57C935" +
            "984F0C70E0E68B77E2A689DAF3EFE8721DF158A136ADE73530ACCA4F483A797ABC0AB182B324FB61D108A94BB2C8E3FB" +
            "B96ADAB760D7F4681D4F42A3DE394DF4AE56EDE76372BB190B07A7C8EE0A6D709E02FCE1CDF7E2ECC03404CD28342F61" +
            "9172FE9CE98583FF8E4F1232EEF28183C3FE3B1B4C6FAD733BB5FCBC2EC22005C58EF1837D1683B2C6F34A26C1B2EFFA" +
            "886B4238611FCFDCDE355B3B6519035BBC34F4DEF99C023861B46FC9D6E6C9077AD91D2691F7F7EE598CB0FAC186D91C" +
            "AEFE130985139270B4130C93BC437944F4FD4452E2D74DD364F2E21E71F54BFF5CAE82AB9C9DF69EE86D2BC522363A0D" +
            "ABC521979B0DEADA1DBF9A42D5C4484E0ABCD06BFA53DDEF3C1B20EE3FD59D7C25E41D2B66C62E37FFFFFFFFFFFFFFFF", 16);

    private static final SecureRandom RANDOM = new SecureRandom();

    static byte[] random(int n) { byte[] b = new byte[n]; RANDOM.nextBytes(b); return b; }

    // ---- hashing ----

    static byte[] hmac(byte[] key, byte[]... parts) throws GeneralSecurityException {
        Mac m = Mac.getInstance("HmacSHA256");
        m.init(new SecretKeySpec(key, "HmacSHA256"));
        for (byte[] p : parts) m.update(p);
        return m.doFinal();
    }

    /** Hash of the parts, each with its length before it, so no two lists of parts give the same input. */
    static byte[] hash(byte[]... parts) throws GeneralSecurityException {
        MessageDigest d = MessageDigest.getInstance("SHA-256");
        byte[] n = new byte[4];
        for (byte[] p : parts) { ReliableUdp.putInt(n, 0, p.length); d.update(n); d.update(p); }
        return d.digest();
    }

    /** HKDF's second half: as many bytes as wanted out of one key, a different lot for each label. */
    static byte[] expand(byte[] key, String label, int n) throws GeneralSecurityException {
        byte[] out = new byte[n], t = new byte[0], info = ascii(label);
        for (int at = 0, i = 1; at < n; i++) {
            t = hmac(key, t, info, new byte[] { (byte) i });
            int take = Math.min(t.length, n - at);
            System.arraycopy(t, 0, out, at, take);
            at += take;
        }
        return out;
    }

    static byte[] ascii(String s) {
        byte[] b = new byte[s.length()];
        for (int i = 0; i < b.length; i++) b[i] = (byte) s.charAt(i);
        return b;
    }

    /** Compares without giving away, by how long it takes, where the first difference is. */
    static boolean same(byte[] a, byte[] b) { return MessageDigest.isEqual(a, b); }

    // ---- CPace ----

    /** One side of the key agreement: its secret, and the public value to send. */
    static final class Agree {
        private final BigInteger secret;
        final byte[] mine;

        /** @param known what both sides must know (password, code); @param session this connection's own number. */
        Agree(byte[] known, byte[] session) throws GeneralSecurityException {
            // The password as a number of the group: hashed to 128 bits more than the group is wide (so it is evenly
            // spread), then squared (so it lies in the group's large part, whatever the hash gave).
            byte[] wide = expand(hash(ascii("Wingman CPace ffdhe3072 generator"), known, session), "generator", PUBLIC + 16);
            BigInteger g = new BigInteger(1, wide).mod(P);
            g = g.multiply(g).mod(P);
            if (g.compareTo(BigInteger.ONE) <= 0) throw new GeneralSecurityException("no generator"); // (never, in practice)
            secret = new BigInteger(1, random(32)).setBit(255);
            mine = fixed(g.modPow(secret, P));
        }

        /** The number both sides share, from the other side's public value. */
        byte[] with(byte[] theirs) throws GeneralSecurityException {
            BigInteger y = new BigInteger(1, theirs);
            // 0, 1 and p - 1 would make the "shared secret" something anyone can guess.
            if (y.compareTo(BigInteger.ONE) <= 0 || y.compareTo(P.subtract(BigInteger.ONE)) >= 0) throw new GeneralSecurityException("bad public value");
            BigInteger k = y.modPow(secret.shiftLeft(1), P); // (twice the secret: nothing of it leaks through the group's small part)
            if (k.equals(BigInteger.ONE)) throw new GeneralSecurityException("bad public value");
            return fixed(k);
        }

        private static byte[] fixed(BigInteger v) {
            byte[] b = v.toByteArray(), out = new byte[PUBLIC];
            int from = Math.max(0, b.length - PUBLIC), n = b.length - from;
            System.arraycopy(b, from, out, PUBLIC - n, n);
            return out;
        }
    }

    // ---- sealing ----

    /**
     * Seals or opens with one key, for one direction. Every sealed piece has a number of its own (never used twice
     * with a key: GCM's one hard rule), so pieces can't be swapped, repeated or left out unnoticed.
     */
    static final class Sealer {
        private final SecretKeySpec key;
        private final byte[] nonce = new byte[12];
        private final Cipher cipher;
        private final int mode;

        private Sealer(byte[] keyAndSalt, int mode) throws GeneralSecurityException {
            key = new SecretKeySpec(keyAndSalt, 0, 16, "AES");
            System.arraycopy(keyAndSalt, 16, nonce, 0, 4);
            cipher = Cipher.getInstance("AES/GCM/NoPadding");
            this.mode = mode;
        }

        static Sealer sealing(byte[] master, String label) throws GeneralSecurityException { return new Sealer(expand(master, label, 20), Cipher.ENCRYPT_MODE); }
        static Sealer opening(byte[] master, String label) throws GeneralSecurityException { return new Sealer(expand(master, label, 20), Cipher.DECRYPT_MODE); }

        /** Seals (or opens) len bytes into out; returns how many came out. Throws if what is opened was changed. */
        synchronized int run(long number, byte[] in, int at, int len, byte[] out, int outAt) throws GeneralSecurityException {
            ReliableUdp.putLong(nonce, 4, number);
            cipher.init(mode, key, new GCMParameterSpec(8 * TAG, nonce));
            return cipher.doFinal(in, at, len, out, outAt);
        }
    }

    // ---- datagrams ----

    /** Added to each datagram: its number and the seal. */
    static final int DATAGRAM_EXTRA = 8 + TAG;

    /**
     * Seals and opens one player's UDP datagrams. They may be lost or come out of order, so each carries its number;
     * one that was already read, or is far older than the newest, is dropped (someone sending a copy again).
     * On the wire: token (8, plain: whose it is), number (8), then the rest, sealed.
     */
    static final class Datagrams {
        static final int WINDOW = 1024;
        private final Sealer out, in;
        private final java.util.concurrent.atomic.AtomicLong next = new java.util.concurrent.atomic.AtomicLong();
        private long newest = -1;
        private final long[] seen = new long[WINDOW];

        Datagrams(byte[] master, String sends, String reads) throws GeneralSecurityException {
            out = Sealer.sealing(master, sends);
            in = Sealer.opening(master, reads);
            java.util.Arrays.fill(seen, -1);
        }

        byte[] seal(byte[] plain) {
            long n = next.getAndIncrement();
            byte[] b = new byte[plain.length + DATAGRAM_EXTRA];
            System.arraycopy(plain, 0, b, 0, 8);
            ReliableUdp.putLong(b, 8, n);
            try { out.run(n, plain, 8, plain.length - 8, b, 16); } catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
            return b;
        }

        /** The datagram as it was before sealing, or null if it isn't the other side's, was changed or came before. */
        synchronized byte[] open(byte[] b, int len) {
            if (len < 8 + DATAGRAM_EXTRA) return null;
            long n = ReliableUdp.getLong(b, 8);
            if (n < 0 || n <= newest - WINDOW || seen[(int) (n % WINDOW)] == n) return null;
            byte[] plain = new byte[len - DATAGRAM_EXTRA];
            System.arraycopy(b, 0, plain, 0, 8);
            try { in.run(n, b, 16, len - 16, plain, 8); } catch (GeneralSecurityException e) { return null; }
            seen[(int) (n % WINDOW)] = n; // (only now: a forged one must not use up a number)
            if (n > newest) newest = n;
            return plain;
        }
    }

    /** Makes sure the game lets us use all this; throws what it said if not. */
    static void check() throws IOException {
        try {
            Sealer s = Sealer.sealing(new byte[32], "check"), o = Sealer.opening(new byte[32], "check");
            byte[] a = new byte[TAG + 4], b = new byte[4];
            s.run(0, new byte[] { 1, 2, 3, 4 }, 0, 4, a, 0);
            if (o.run(0, a, 0, a.length, b, 0) != 4 || b[3] != 4) throw new IOException("encryption doesn't work here");
        } catch (IOException e) {
            throw e;
        } catch (Throwable t) {
            throw new IOException("the game doesn't allow the encryption Wingman needs (" + t + ")");
        }
    }
}
