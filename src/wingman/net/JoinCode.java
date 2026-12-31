package wingman.net;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.List;

/**
 * Join codes: connecting without a virtual LAN, a tunnel or a port forward.
 *
 * A code holds where a PC can be reached: its IPv6 address (every PC with IPv6 has one of its own, no router
 * sharing it) and its public IPv4 address and port as the router shows them to the internet (asked of a public STUN
 * server, from the very socket the game plays on), and the port. The host's code is shown in its lobby; a joiner
 * pastes it where an address goes.
 *
 * Home routers let no one in unasked, IPv6 or not. But a router lets in the answer to what went out: so when both
 * PCs send to each other at once, each router takes the other's datagrams for answers, and the two are talking
 * ("hole punching"). For that the host must know where the joiner is: if the host doesn't answer within a few
 * seconds, the joiner's game shows the joiner's own code, the joiner sends it to the host (by Discord or the like),
 * and the host pastes it into its lobby. From then on both games send to each other until they meet; the whole
 * connection then runs by UDP alone (ReliableUdp), on the very sockets the holes were opened for. A router that
 * lets in what it is sent (many do for IPv6) needs no second code at all.
 *
 * Text form: "WM" then the bytes in base58 (letters and digits, case matters, without 0, O, I and l, which are
 * easily mixed up; no punctuation, so a chat app leaves it alone): about 43 characters. Bytes: kind (bits 5-7:
 * version 2, or 3 with a secret in it, as every host's code has; bit 0: IPv6 in it, bit 1: IPv4 in it, bit 2: a joiner's code, bit 3: a port of its own follows (else
 * 24816), bit 4: an IPv4 port of its own follows (else the same port)), the port (2, if so), the IPv6 address (16),
 * the IPv4 address (4) and its port (2, if so), the secret (6, if so), then a check (2) that catches a mistyped or cut-off code.
 * (Version 1, the first test build's: base32 in dashed groups of five, every port written out: about 55.)
 */
public final class JoinCode {
    public byte[] v6;       // 16 bytes, or null
    public int port;        // the IPv6 port (the game's own)
    public byte[] v4;       // 4 bytes as the internet sees them, or null
    public int v4port;      // the port the router shows for it
    public boolean joiner;  // a joiner's code (for the host to paste), not a host's

    /**
     * A host's code: a secret that only those who were given the code know. Both games prove they know it when they
     * connect (see SecureIO), so nobody on the way can pose as the host. Null in a joiner's code, and in codes from
     * builds before encryption.
     */
    public byte[] secret;
    static final int SECRET = 6; // (48 bits: plenty, since it can only be guessed one connection at a time)

    static final int VERSION = 2, WITH_SECRET = 3, USUAL_PORT = 24816;
    private static final String ALPHABET = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz";

    /** Where to send to reach this PC: IPv6 first, then IPv4. */
    public List<InetSocketAddress> places() {
        List<InetSocketAddress> l = new ArrayList<InetSocketAddress>();
        try { if (v6 != null) l.add(new InetSocketAddress(InetAddress.getByAddress(v6), port)); } catch (Exception e) { /* none */ }
        try { if (v4 != null) l.add(new InetSocketAddress(InetAddress.getByAddress(v4), v4port)); } catch (Exception e) { /* none */ }
        return l;
    }

    public boolean empty() { return v6 == null && v4 == null; }

    /** What a code holds, for the log (no addresses): e.g. "a joiner's code: IPv6 and IPv4". */
    public static String kinds(String text) {
        JoinCode c = decode(text);
        if (c == null) return "not a code";
        return (c.joiner ? "a joiner's" : "a host's") + " code: " + (c.v6 != null ? (c.v4 != null ? "IPv6 and IPv4" : "IPv6 only") : c.v4 != null ? "IPv4 only" : "no address");
    }

    public String encode() {
        boolean ownPort = port != USUAL_PORT, ownV4Port = v4 != null && v4port != port;
        int n = 1 + (ownPort ? 2 : 0) + (v6 != null ? 16 : 0) + (v4 != null ? 4 : 0) + (ownV4Port ? 2 : 0) + (secret != null ? SECRET : 0) + 2;
        byte[] b = new byte[n];
        int at = 0;
        b[at++] = (byte) (((secret != null ? WITH_SECRET : VERSION) << 5) | (v6 != null ? 1 : 0) | (v4 != null ? 2 : 0) | (joiner ? 4 : 0) | (ownPort ? 8 : 0) | (ownV4Port ? 16 : 0));
        if (ownPort) { b[at++] = (byte) (port >>> 8); b[at++] = (byte) port; }
        if (v6 != null) { System.arraycopy(v6, 0, b, at, 16); at += 16; }
        if (v4 != null) { System.arraycopy(v4, 0, b, at, 4); at += 4; }
        if (ownV4Port) { b[at++] = (byte) (v4port >>> 8); b[at++] = (byte) v4port; }
        if (secret != null) { System.arraycopy(secret, 0, b, at, SECRET); at += SECRET; }
        int c = crc16(b, at);
        b[at++] = (byte) (c >>> 8); b[at++] = (byte) c;
        return "WM" + base58(b);
    }

    /** True if the text is meant as a code (it may still be mistyped: decode says). */
    public static boolean looksLikeCode(String s) {
        String t = s == null ? "" : s.trim();
        // (The shortest code, IPv4 only on the usual port, is 12 long: "WM" and 10. Until Dec 4 this asked for 14, so
        // such a code was taken for a host name.)
        return t.length() >= 10 && (t.startsWith("WM") || t.startsWith("wm")) && t.indexOf('.') < 0 && t.indexOf(':') < 0;
    }

    /** The code in the text, or null if it isn't one or doesn't check out. */
    public static JoinCode decode(String text) {
        if (!looksLikeCode(text)) return null;
        String t = text.trim().substring(2);
        StringBuilder clean = new StringBuilder();
        for (int i = 0; i < t.length(); i++) {
            char ch = t.charAt(i);
            if (ch == '-' || ch == ' ') continue; // (spaces a chat app may have put in)
            if (ALPHABET.indexOf(ch) < 0) return null;
            clean.append(ch);
        }
        byte[] b = unbase58(clean.toString());
        if (b == null || b.length < 5) return null;
        int kind = b[0] & 0xFF;
        if ((kind >>> 5) != VERSION && (kind >>> 5) != WITH_SECRET) return null;
        boolean hasSecret = (kind >>> 5) == WITH_SECRET;
        boolean has6 = (kind & 1) != 0, has4 = (kind & 2) != 0, ownPort = (kind & 8) != 0, ownV4Port = (kind & 16) != 0;
        int need = 1 + (ownPort ? 2 : 0) + (has6 ? 16 : 0) + (has4 ? 4 : 0) + (ownV4Port ? 2 : 0) + (hasSecret ? SECRET : 0) + 2;
        if (b.length != need || (ownV4Port && !has4)) return null;
        int c = crc16(b, need - 2);
        if (((b[need - 2] & 0xFF) << 8 | (b[need - 1] & 0xFF)) != c) return null;
        JoinCode j = new JoinCode();
        j.joiner = (kind & 4) != 0;
        int at = 1;
        j.port = USUAL_PORT;
        if (ownPort) { j.port = (b[at] & 0xFF) << 8 | (b[at + 1] & 0xFF); at += 2; }
        if (has6) { j.v6 = new byte[16]; System.arraycopy(b, at, j.v6, 0, 16); at += 16; }
        if (has4) { j.v4 = new byte[4]; System.arraycopy(b, at, j.v4, 0, 4); at += 4; j.v4port = j.port; }
        if (ownV4Port) { j.v4port = (b[at] & 0xFF) << 8 | (b[at + 1] & 0xFF); at += 2; }
        if (hasSecret) { j.secret = new byte[SECRET]; System.arraycopy(b, at, j.secret, 0, SECRET); }
        if (j.empty() || (j.v6 != null && j.port <= 0)) return null;
        return j;
    }

    // ---- this PC's addresses ----

    /**
     * The IPv6 address this PC sends from to the internet, or null if it has none. (The one the system picks for
     * going out, found by aiming a socket at a public address without sending anything: Windows sends from a
     * temporary address, and an answer must come from the address the other side's router saw go out.)
     */
    public static byte[] ownV6() {
        DatagramSocket s = null;
        try {
            s = new DatagramSocket();
            s.connect(new InetSocketAddress(InetAddress.getByName("2001:4860:4860::8888"), 53));
            InetAddress a = s.getLocalAddress();
            if (a instanceof Inet6Address && global(a.getAddress())) return a.getAddress();
        } catch (Throwable t) {
            // no IPv6 route out
        } finally {
            if (s != null) try { s.close(); } catch (Throwable t) { /* gone */ }
        }
        return null;
    }

    /** A global unicast IPv6 address (2000::/3), not Teredo (2001::/32) or 6to4 (2002::/16): reachable for real. */
    static boolean global(byte[] a) {
        if (a == null || a.length != 16 || (a[0] & 0xE0) != 0x20) return false;
        if ((a[0] & 0xFF) == 0x20 && (a[1] & 0xFF) == 0x01 && a[2] == 0 && a[3] == 0) return false;
        if ((a[0] & 0xFF) == 0x20 && (a[1] & 0xFF) == 0x02) return false;
        return true;
    }

    // ---- asking a STUN server how the internet sees our UDP socket (RFC 5389, a binding request) ----

    static final int STUN_COOKIE = 0x2112A442;
    /** Public STUN servers, tried in turn. */
    static final String[][] STUN = { { "stun.l.google.com", "19302" }, { "stun.cloudflare.com", "3478" }, { "stun1.l.google.com", "19302" } };

    /** A binding request with this transaction id (12 bytes). */
    static byte[] stunRequest(byte[] tx) {
        byte[] b = new byte[20];
        b[0] = 0; b[1] = 1; // binding request, no attributes
        ReliableUdp.putInt(b, 4, STUN_COOKIE);
        System.arraycopy(tx, 0, b, 8, 12);
        return b;
    }

    /** True if a datagram is a STUN binding answer (they share the game's sockets). */
    static boolean isStunAnswer(byte[] b, int len) {
        return len >= 20 && b[0] == 1 && b[1] == 1 && ReliableUdp.getInt(b, 4) == STUN_COOKIE;
    }

    /** The IPv4 address and port in a binding answer, as {a, b, c, d, portHi, portLo}, or null. */
    static byte[] stunMapped(byte[] b, int len) {
        if (!isStunAnswer(b, len)) return null;
        int at = 20;
        byte[] plain = null;
        while (at + 4 <= len) {
            int type = (b[at] & 0xFF) << 8 | (b[at + 1] & 0xFF), alen = (b[at + 2] & 0xFF) << 8 | (b[at + 3] & 0xFF);
            int v = at + 4;
            if (v + alen > len) break;
            if ((type == 0x0020 || type == 0x0001) && alen >= 8 && b[v + 1] == 1) { // IPv4
                int port = (b[v + 2] & 0xFF) << 8 | (b[v + 3] & 0xFF);
                byte[] ip = { b[v + 4], b[v + 5], b[v + 6], b[v + 7] };
                if (type == 0x0020) {
                    port ^= STUN_COOKIE >>> 16;
                    for (int i = 0; i < 4; i++) ip[i] ^= (byte) (STUN_COOKIE >>> (24 - 8 * i));
                    return new byte[] { ip[0], ip[1], ip[2], ip[3], (byte) (port >>> 8), (byte) port };
                }
                plain = new byte[] { ip[0], ip[1], ip[2], ip[3], (byte) (port >>> 8), (byte) port };
            }
            at = v + ((alen + 3) & ~3);
        }
        return plain;
    }

    /** The STUN servers' IPv4 addresses (looked up now; a server not found is left out). */
    static List<SocketAddress> stunServers() {
        List<SocketAddress> l = new ArrayList<SocketAddress>();
        for (String[] s : STUN) {
            try {
                for (InetAddress a : InetAddress.getAllByName(s[0])) {
                    if (a instanceof Inet4Address) { l.add(new InetSocketAddress(a, Integer.parseInt(s[1]))); break; }
                }
            } catch (Throwable t) { /* not found */ }
        }
        return l;
    }

    /**
     * Sends binding requests from a socket the caller reads (the game's own), so the answer names that socket's
     * mapping; the caller hands answers to {@link #answer}. Several servers, a few times each.
     */
    public static final class Asker {
        private final byte[] tx = new byte[12];
        public volatile byte[] mapped; // {a,b,c,d,portHi,portLo} once answered
        private volatile List<SocketAddress> servers;
        private boolean looking;
        private int sent;
        private long lastAt, startedAt;

        public Asker() { for (int i = 0; i < 12; i++) tx[i] = (byte) (Math.random() * 256); }

        /** Call often (every few ms is fine) until answered or given up; 'send' puts a datagram out on the socket. */
        public void tick(ReliableUdp.Wire send) {
            if (mapped != null || sent >= 12) return;
            long now = System.currentTimeMillis();
            if (!looking) {
                // The servers' names are looked up apart: a slow name lookup must not hold up the socket's reader.
                looking = true;
                startedAt = now;
                Thread t = new Thread(new Runnable() { public void run() { servers = stunServers(); } }, "Wingman-stun");
                t.setDaemon(true);
                t.start();
            }
            List<SocketAddress> list = servers;
            if (list == null) { if (now - startedAt > 5000) sent = 12; return; } // no names found in 5 s: no STUN
            if (now - lastAt < 300) return;
            lastAt = now;
            if (list.isEmpty()) { sent = 12; return; }
            send.send(stunRequest(tx), list.get(sent % list.size()));
            sent++;
        }

        public boolean done() { return mapped != null || sent >= 12; }

        /** A STUN answer that came in on the socket. */
        public void answer(byte[] b, int len) {
            if (len < 20) return;
            for (int i = 0; i < 12; i++) if (b[8 + i] != tx[i]) return;
            byte[] m = stunMapped(b, len);
            if (m != null) mapped = m;
        }
    }

    // ---- text ----

    /** Bytes as base58 (the first byte is never 0: the kind holds the version). */
    static String base58(byte[] b) {
        java.math.BigInteger v = new java.math.BigInteger(1, b), base = java.math.BigInteger.valueOf(58);
        StringBuilder s = new StringBuilder();
        while (v.signum() > 0) {
            java.math.BigInteger[] qr = v.divideAndRemainder(base);
            s.append(ALPHABET.charAt(qr[1].intValue()));
            v = qr[0];
        }
        return s.reverse().toString();
    }

    static byte[] unbase58(String s) {
        if (s.isEmpty()) return null;
        java.math.BigInteger v = java.math.BigInteger.ZERO, base = java.math.BigInteger.valueOf(58);
        for (int i = 0; i < s.length(); i++) {
            int d = ALPHABET.indexOf(s.charAt(i));
            if (d < 0) return null;
            v = v.multiply(base).add(java.math.BigInteger.valueOf(d));
        }
        byte[] b = v.toByteArray();
        if (b.length > 1 && b[0] == 0) b = java.util.Arrays.copyOfRange(b, 1, b.length); // (the sign byte)
        return b;
    }

    static int crc16(byte[] b, int len) {
        int crc = 0xFFFF;
        for (int i = 0; i < len; i++) {
            crc ^= (b[i] & 0xFF) << 8;
            for (int k = 0; k < 8; k++) crc = (crc & 0x8000) != 0 ? ((crc << 1) ^ 0x1021) & 0xFFFF : (crc << 1) & 0xFFFF;
        }
        return crc;
    }
}
