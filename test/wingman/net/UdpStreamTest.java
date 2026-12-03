package wingman.net;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.SocketAddress;
import java.util.Arrays;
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

    public static void main(String[] a) throws Exception {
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
