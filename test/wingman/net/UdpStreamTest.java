package wingman.net;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/** The UDP-only connection (ReliableUdp): every byte arrives, in order, both ways, on a clean and on a lossy road. */
public class UdpStreamTest {
    static int checks, failed;
    static void check(String what, boolean ok) { checks++; if (!ok) { failed++; System.out.println("FAIL " + what); } else System.out.println("ok   " + what); }

    /** A host end on its own socket (as Udp.Host does it), for the test. */
    static final class Host {
        final DatagramSocket socket;
        final ReliableUdp.Listener listener;
        Host(int port) throws Exception {
            socket = new DatagramSocket(port);
            listener = new ReliableUdp.Listener(new ReliableUdp.Wire() {
                public void send(byte[] d, SocketAddress to) { try { socket.send(new DatagramPacket(d, d.length, to)); } catch (Exception e) { /* lost */ } }
            });
            Thread t = new Thread(new Runnable() { public void run() {
                byte[] buf = new byte[2048];
                DatagramPacket d = new DatagramPacket(buf, buf.length);
                while (!socket.isClosed()) {
                    try { d.setLength(buf.length); socket.receive(d); if (ReliableUdp.ours(buf, d.getLength())) listener.received(buf, d.getLength(), d.getSocketAddress()); }
                    catch (Exception e) { /* closed */ }
                }
            } });
            t.setDaemon(true);
            t.start();
        }
        void close() { listener.close(); socket.close(); }
    }

    static byte[] readAll(final RawIO io, int n, long timeoutMs) throws Exception {
        final byte[] got = new byte[n];
        final int[] at = { 0 };
        Thread t = new Thread(new Runnable() { public void run() {
            try { while (at[0] < got.length) { int r = io.read(got, at[0], got.length - at[0]); if (r < 0) return; at[0] += r; } } catch (Exception e) { /* short */ }
        } });
        t.setDaemon(true);
        t.start();
        t.join(timeoutMs);
        return at[0] == n ? got : Arrays.copyOf(got, at[0]);
    }

    static void both(String what, Host host, int port, int size, double loss, long timeoutMs) throws Exception {
        ReliableUdp.testLoss = loss;
        long t0 = System.currentTimeMillis();
        final RawIO joiner = ReliableUdp.connect("127.0.0.1", port);
        RawIO hostEnd = host.listener.accept();
        Random r = new Random(size);
        final byte[] up = new byte[size], down = new byte[size];
        r.nextBytes(up);
        r.nextBytes(down);
        final RawIO h = hostEnd;
        Thread w1 = new Thread(new Runnable() { public void run() { try { for (int i = 0; i < up.length; i += 7000) joiner.write(up, i, Math.min(7000, up.length - i)); } catch (Exception e) { /* seen below */ } } });
        Thread w2 = new Thread(new Runnable() { public void run() { try { for (int i = 0; i < down.length; i += 5000) h.write(down, i, Math.min(5000, down.length - i)); } catch (Exception e) { /* seen below */ } } });
        w1.setDaemon(true); w2.setDaemon(true);
        w1.start(); w2.start();
        byte[] atHost = readAll(hostEnd, size, timeoutMs);
        byte[] atJoiner = readAll(joiner, size, timeoutMs);
        long ms = System.currentTimeMillis() - t0;
        ReliableUdp.Stream js = (ReliableUdp.Stream) joiner;
        check(what + ": " + size / 1024 + " KB each way arrive whole and in order (" + ms + " ms, " + js.retransmits + " sent again)",
                Arrays.equals(atHost, up) && Arrays.equals(atJoiner, down));
        joiner.close();
        long until = System.currentTimeMillis() + 2000;
        byte[] one = new byte[1];
        int end = 0;
        while (System.currentTimeMillis() < until && (end = hostEnd.read(one, 0, 1)) >= 0) { /* until the close arrives */ }
        check(what + ": closing at one end is seen at the other", end < 0);
        ReliableUdp.testLoss = 0;
    }

    static void codes() throws Exception {
        JoinCode c = new JoinCode();
        c.v6 = java.net.InetAddress.getByName("2403:6200:1:2:3:4:5:6").getAddress();
        c.port = 24816;
        c.v4 = new byte[] { (byte) 183, 88, 1, 2 };
        c.v4port = 50123;
        String text = c.encode();
        JoinCode d = JoinCode.decode(text);
        check("a host's code reads back the same (" + text.length() + " characters, fits the 64 of the address box)", d != null && !d.joiner && Arrays.equals(d.v6, c.v6) && d.port == 24816
                && Arrays.equals(d.v4, c.v4) && d.v4port == 50123 && text.length() <= 40);
        check("a host's code on the usual port, its router keeping the port: short (" + text.length() + " characters)", text.length() <= 36);
        c.v4port = 24816;
        check("(" + c.encode() + ")", JoinCode.decode(c.encode()) != null && JoinCode.decode(c.encode()).v4port == 24816);
        c.v4port = 50123;
        check("spaces a chat app puts in are ignored", JoinCode.decode(text.substring(0, 12) + " " + text.substring(12)) != null);
        String typo = text.substring(0, 10) + (text.charAt(10) == 'A' ? 'B' : 'A') + text.substring(11);
        String swapped = text.substring(0, 8) + text.charAt(9) + text.charAt(8) + text.substring(10);
        check("one character wrong: caught, not misread", JoinCode.decode(typo) == null);
        check("two characters swapped: caught", text.charAt(8) == text.charAt(9) || JoinCode.decode(swapped) == null);
        check("cut short: caught", JoinCode.decode(text.substring(0, text.length() - 4)) == null);
        JoinCode only6 = new JoinCode(); only6.v6 = c.v6; only6.port = 24816; only6.joiner = true;
        JoinCode r = JoinCode.decode(only6.encode());
        check("a joiner's code with IPv6 alone reads back as a joiner's", r != null && r.joiner && r.v4 == null && r.places().size() == 1);
        {   // the shortest code there is: IPv4 only, the usual port
            JoinCode only4 = new JoinCode(); only4.v4 = new byte[] { (byte) 203, 0, 113, 7 }; only4.port = 24816; only4.v4port = 24816;
            String shortest = only4.encode();
            JoinCode back = JoinCode.decode(shortest);
            check("the shortest code (IPv4 only, usual port: " + shortest.length() + " letters) is read as a code", JoinCode.looksLikeCode(shortest) && back != null
                    && back.v4 != null && back.v4[3] == 7 && back.v4port == 24816 && back.v6 == null);
        }
        check("an address is not taken for a code", JoinCode.decode("26.12.34.56:24816") == null && !JoinCode.looksLikeCode("[2001:db8::1]:24816") && !JoinCode.looksLikeCode("wmhost.example.com"));
        // a STUN answer as a server sends it (XOR-MAPPED-ADDRESS for 183.88.1.2:50123)
        byte[] tx = new byte[12];
        byte[] ans = new byte[32];
        ans[0] = 1; ans[1] = 1; ans[3] = 12;
        ReliableUdp.putInt(ans, 4, JoinCode.STUN_COOKIE);
        System.arraycopy(tx, 0, ans, 8, 12);
        ans[20] = 0; ans[21] = 0x20; ans[23] = 8; ans[25] = 1;
        int xport = 50123 ^ (JoinCode.STUN_COOKIE >>> 16);
        ans[26] = (byte) (xport >>> 8); ans[27] = (byte) xport;
        byte[] ip = { (byte) 183, 88, 1, 2 };
        for (int i = 0; i < 4; i++) ans[28 + i] = (byte) (ip[i] ^ (JoinCode.STUN_COOKIE >>> (24 - 8 * i)));
        byte[] m = JoinCode.stunMapped(ans, ans.length);
        check("a STUN server's answer gives the address and port the internet sees", m != null && (m[0] & 0xFF) == 183 && m[1] == 88 && m[2] == 1 && m[3] == 2 && ((m[4] & 0xFF) << 8 | (m[5] & 0xFF)) == 50123);
        check("a global IPv6 address counts; local, Teredo and 6to4 ones don't", JoinCode.global(c.v6) && !JoinCode.global(java.net.InetAddress.getByName("fe80::1").getAddress())
                && !JoinCode.global(java.net.InetAddress.getByName("2001:0:1::1").getAddress()) && !JoinCode.global(java.net.InetAddress.getByName("2002:1::1").getAddress())
                && !JoinCode.global(java.net.InetAddress.getByName("fd00::1").getAddress()));
    }

    /**
     * A road narrower than what is sent, with a deep queue before it (a router's or VPN's buffer): host to joiner
     * carries 'rate' bytes a second and holds up to 'depth' bytes waiting; more is dropped.
     */
    static final class NarrowRoad {
        final DatagramSocket outside;
        volatile SocketAddress joiner;
        final java.util.concurrent.LinkedBlockingQueue<byte[]> queue = new java.util.concurrent.LinkedBlockingQueue<byte[]>();
        final java.util.concurrent.atomic.AtomicInteger queued = new java.util.concurrent.atomic.AtomicInteger();
        NarrowRoad(int port, final int hostPort, final int rate, final int depth) throws Exception {
            outside = new DatagramSocket(port);
            final DatagramSocket toHost = new DatagramSocket();
            final java.net.InetSocketAddress host = new java.net.InetSocketAddress("127.0.0.1", hostPort);
            daemon(new Runnable() { public void run() { // joiner -> host: as it comes
                byte[] b = new byte[4096];
                while (!outside.isClosed()) try { DatagramPacket d = new DatagramPacket(b, b.length); outside.receive(d); joiner = d.getSocketAddress(); toHost.send(new DatagramPacket(b, d.getLength(), host)); } catch (Exception e) { return; }
            } });
            daemon(new Runnable() { public void run() { // host -> the queue
                byte[] b = new byte[4096];
                while (!toHost.isClosed()) try {
                    DatagramPacket d = new DatagramPacket(b, b.length); toHost.receive(d);
                    if (queued.get() + d.getLength() > depth) continue; // full: dropped
                    queue.add(Arrays.copyOf(b, d.getLength())); queued.addAndGet(d.getLength());
                } catch (Exception e) { return; }
            } });
            daemon(new Runnable() { public void run() { // the queue -> joiner, 'rate' bytes a second
                while (!outside.isClosed()) try {
                    byte[] d = queue.take(); queued.addAndGet(-d.length);
                    Thread.sleep(Math.max(1, d.length * 1000L / rate));
                    if (joiner != null) outside.send(new DatagramPacket(d, d.length, joiner));
                } catch (Exception e) { return; }
            } });
        }
        static void daemon(Runnable r) { Thread t = new Thread(r); t.setDaemon(true); t.start(); }
    }

    /** Position updates sent faster than the road carries, with a message that must arrive among them: how late it comes. */
    static void narrowRoad() throws Exception {
        int hostPort = 24951, roadPort = 24952;
        Host host = new Host(hostPort);
        NarrowRoad road = new NarrowRoad(roadPort, hostPort, 40 * 1024, 400 * 1024); // 40 KB/s, a 10 s deep queue
        Conn joiner = new Conn(ReliableUdp.connect("127.0.0.1", roadPort));
        Conn hostEnd = new Conn(host.listener.accept());
        byte[] update = new byte[2000];
        new Random(3).nextBytes(update); // (not compressible)
        long start = System.currentTimeMillis(), lastPing = 0, nextUpdate = start;
        List<Long> late = new ArrayList<Long>();
        int updatesIn = 0, sent = 0, skipped = 0;
        while (System.currentTimeMillis() - start < 20000) {
            long now = System.currentTimeMillis();
            if (now >= nextUpdate) { nextUpdate += 33; if (hostEnd.sendDroppable((byte) 98, update)) sent++; else skipped++; } // 60 KB/s offered
            if (now - lastPing >= 500) { lastPing = now; byte[] t = new byte[8]; ReliableUdp.putLong(t, 0, now); hostEnd.send((byte) 97, t); }
            Conn.Packet p;
            while ((p = joiner.poll()) != null) {
                if (p.type == 97) late.add(System.currentTimeMillis() - ReliableUdp.getLong(p.data, 0));
                else if (p.type == 98) updatesIn++;
            }
            Thread.sleep(2);
        }
        Collections.sort(late);
        long p90 = late.isEmpty() ? 99999 : late.get(late.size() * 9 / 10), worst = late.isEmpty() ? 99999 : late.get(late.size() - 1);
        ReliableUdp.Stream st = (ReliableUdp.Stream) hostEndIo(hostEnd);
        check("a road narrower than the updates: what must arrive stays prompt (90% within " + p90 + " ms, worst " + worst + " ms; "
                + updatesIn + " of " + (sent + skipped) + " updates arrived, " + skipped + " skipped as the road was full; window shrunk for a queue " + (st == null ? "?" : st.queueCuts) + " times)",
                p90 < 1000 && updatesIn > 300);
        joiner.close("done");
        host.close();
        road.outside.close();
    }

    static Object hostEndIo(Conn c) { try { return c.udpStreamForTest(); } catch (Throwable t) { return null; } }

    public static void main(String[] a) throws Exception {
        codes();
        narrowRoad();
        int port = 24931;
        Host host = new Host(port);
        both("clean road", host, port, 2 * 1024 * 1024, 0, 20000);
        both("10% of datagrams lost", host, port, 512 * 1024, 0.10, 30000);
        both("30% lost", host, port, 128 * 1024, 0.30, 40000);

        // a whole Conn (framing, messages) on top of it
        Conn c = new Conn(ReliableUdp.connect("127.0.0.1", port));
        Conn hc = new Conn(host.listener.accept());
        byte[] big = new byte[300000];
        new Random(5).nextBytes(big);
        c.send(Msg.CHAT, Msg.utf("hello over UDP"));
        c.send((byte) 99, big);
        Conn.Packet p1 = null, p2 = null;
        long until = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < until && p2 == null) {
            Conn.Packet p = hc.poll();
            if (p == null) { Thread.sleep(5); continue; }
            if (p1 == null) p1 = p; else p2 = p;
        }
        check("messages travel whole and in order over a UDP-only Conn", p1 != null && p1.type == Msg.CHAT && "hello over UDP".equals(Msg.readUtf(p1.data))
                && p2 != null && p2.type == 99 && Arrays.equals(p2.data, big));
        check("the Conn knows it runs on UDP alone", c.udpOnly() && hc.udpOnly());
        c.close("done");

        // no host there: an answer is waited for, then a clear failure
        long t0 = System.currentTimeMillis();
        String why = "";
        try { ReliableUdp.connect("127.0.0.1", port + 1); } catch (java.io.IOException e) { why = e.getMessage(); }
        check("no host: gives up after a few seconds with a reason (" + why + ", " + (System.currentTimeMillis() - t0) + " ms)", why.contains("no answer") && System.currentTimeMillis() - t0 < 9000);

        host.close();
        System.out.println(failed == 0 ? "UDP STREAM PASSED (" + checks + " checks)" : "UDP STREAM FAILED " + failed + " of " + checks);
        System.exit(failed == 0 ? 0 : 1);
    }
}
