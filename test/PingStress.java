import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import wingman.net.*;

/**
 * A big battle sent to a joiner connected by UDP alone, through a road with a delay, a narrow pipe, a queue and
 * some loss (as an ocean crossing): prints the round trip the joiner sees, second by second.
 * Args: oneWayMs rateKBps queueKB lossPct ships missiles seconds
 */
public class PingStress {
    static final class Held implements Comparable<Held> { long at; long n; DatagramPacket d; DatagramSocket via;
        public int compareTo(Held o) { return at != o.at ? Long.compare(at, o.at) : Long.compare(n, o.n); } }

    /** One direction of the road. */
    static final class Pipe {
        final long delay; final double bytesPerMs; final int queueBytes; final double loss;
        final PriorityBlockingQueue<Held> q = new PriorityBlockingQueue<Held>();
        long freeAt; int queued; long n; volatile long dropped, passed, maxWait;
        final Random r = new Random(7);
        Pipe(long delay, double kbps, int queueKB, double loss) { this.delay = delay; this.bytesPerMs = kbps * 1.024; this.queueBytes = queueKB * 1024; this.loss = loss; }
        synchronized void put(byte[] b, int len, SocketAddress to, DatagramSocket via) {
            if (r.nextDouble() < loss) { dropped++; return; }
            long now = System.currentTimeMillis();
            long start = Math.max(now, freeAt);
            int backlog = (int) ((start - now) * bytesPerMs);
            if (backlog + len > queueBytes) { dropped++; return; }
            freeAt = start + (long) Math.ceil(len / bytesPerMs);
            maxWait = Math.max(maxWait, freeAt - now);
            Held h = new Held(); h.at = freeAt + delay; h.n = n++; h.d = new DatagramPacket(Arrays.copyOf(b, len), len, to); h.via = via;
            q.add(h);
        }
        void run() {
            Thread t = new Thread(new Runnable() { public void run() {
                while (true) {
                    try {
                        Held h = q.take();
                        long w = h.at - System.currentTimeMillis();
                        if (w > 0) { q.add(h); Thread.sleep(Math.min(w, 2)); continue; }
                        h.via.send(h.d); passed++;
                    } catch (Exception e) { }
                }
            } });
            t.setDaemon(true); t.start();
        }
    }

    public static void main(String[] a) throws Exception {
        long oneWay = Long.parseLong(a[0]); double rate = Double.parseDouble(a[1]); int queueKB = Integer.parseInt(a[2]);
        double loss = Double.parseDouble(a[3]) / 100; int ships = Integer.parseInt(a[4]), missiles = Integer.parseInt(a[5]); int secs = Integer.parseInt(a[6]); int keyEvery = a.length > 7 ? Integer.parseInt(a[7]) : 0;
        final int reliableKB = Integer.getInteger("reliableKB", 1); // reliable messages a second (KB, incompressible), as armor, launches, descriptions
        boolean controlling = a.length > 8 && a[8].equals("fly"); boolean viaTcp = a.length > 9 && a[9].equals("tcp");
        int port = 25311;
        HostSession host = HostSession.getOrStart(port, 4, 30, "Host", NetTest.MODS, HostSession.MOD_CHECK_CONTENT);
        final int tunnel = port + 7;
        final DatagramSocket outside = new DatagramSocket(tunnel);
        final DatagramSocket inner = new DatagramSocket();
        final InetSocketAddress inside = new InetSocketAddress("127.0.0.1", port);
        final Pipe down = new Pipe(oneWay, rate, queueKB, loss), up = new Pipe(oneWay, Math.max(rate / 4, 50), queueKB, loss);
        down.run(); up.run();
        final SocketAddress[] joiner = new SocketAddress[1];
        Thread inT = new Thread(new Runnable() { public void run() {
            byte[] buf = new byte[4096];
            while (true) try { DatagramPacket d = new DatagramPacket(buf, buf.length); outside.receive(d); joiner[0] = d.getSocketAddress(); up.put(buf, d.getLength(), inside, inner); } catch (Exception e) { return; }
        } });
        Thread outT = new Thread(new Runnable() { public void run() {
            byte[] buf = new byte[4096];
            while (true) try { DatagramPacket d = new DatagramPacket(buf, buf.length); inner.receive(d); if (joiner[0] != null) down.put(buf, d.getLength(), joiner[0], outside); } catch (Exception e) { return; }
        } });
        inT.setDaemon(true); outT.setDaemon(true); inT.start(); outT.start();

        ClientLink.udpOnly = !viaTcp;
        ClientLink link = ClientLink.get();
        link.connect("127.0.0.1", viaTcp ? port : tunnel, "Far", NetTest.MODS, "", "");
        long end = System.currentTimeMillis() + 15000;
        while (System.currentTimeMillis() < end && !link.describeUdp().contains("UDP open")) {
            host.pump(); Conn lc = link.getConn(); if (lc != null) while (lc.poll() != null) {} Thread.sleep(10);
        }
        System.out.println("connected: " + link.how + "; " + link.describeUdp());
        for (HostSession.Player p : host.getPlayers()) p.needsSync = false;
        if (Boolean.getBoolean("ready")) { // the ready check: wait for the road test (and anything waiting) before the battle
            long rs = System.currentTimeMillis();
            host.pump();
            while (host.settling() && System.currentTimeMillis() - rs < 20000) {
                host.pump(); Conn lc = link.getConn(); if (lc != null) while (lc.poll() != null) {}
                while (link.pollUpdate() != null) {}
                for (HostSession.Player p : host.getPlayers()) p.pacer.step(System.currentTimeMillis(), 0f, p.conn.rttMs(), p.conn.streamBytesOut());
                Thread.sleep(20);
            }
            for (HostSession.Player p : host.getPlayers()) System.out.println("ready check took " + (System.currentTimeMillis() - rs) + " ms; road tested at " + p.pacer.tested() / 1024 + " KB/s");
        }
        Snapshot cs = NetTest.battle(ships, missiles, 3);
        Random noise = new Random(11);
        InputState ctl = new InputState(); long nextCtl = System.currentTimeMillis();
        SnapshotCodec.Decoder wd = new SnapshotCodec.Decoder();
        long start = System.currentTimeMillis(), nextFrame = start, nextPrint = start + 1000, nextChat = start;
        int tick = cs.tick, got = 0, byConn = 0; long gotBytes = 0;
        int worst = 0, settledWorst = 0, settledSecs = 0, fewSecs = 0, pacedSecs = 0;
        while (System.currentTimeMillis() - start < secs * 1000L) {
            long now = System.currentTimeMillis();
            if (now >= nextFrame) {
                nextFrame += 33;
                NetTest.advance(cs, ++tick, 1 / 30f);
                for (Snapshot.ShipState st : cs.ships) { st.vx += noise.nextFloat() * 20 - 10; st.vy += noise.nextFloat() * 20 - 10; st.angVel = noise.nextFloat() * 60 - 30; st.flux += noise.nextFloat() * 50; }
                for (Snapshot.MissileState m : cs.missiles) { m.vx += noise.nextFloat() * 40 - 20; m.vy += noise.nextFloat() * 40 - 20; m.angVel = noise.nextFloat() * 80 - 40; }
                host.pump();
                host.broadcastUpdate(cs);
            }
            if (controlling && now >= nextCtl) {
                nextCtl += 16; ctl.seq++; ctl.flags = (ctl.seq / 30) % 2 == 0 ? InputState.ACCEL : InputState.ACCEL | InputState.FIRE; ctl.facing = (ctl.seq * 3) % 360; ctl.mouseX = ctl.seq; 
                link.sendControls(ctl.encode(), wd.ackEpoch(), wd.ackTick());
            }
            if (now >= nextChat) { // reliable messages: reliableKB a second, in messages of msgBytes (hits, launches: ~100-300 bytes)
                int every = Integer.getInteger("msgEveryMs", 50); // (the game sends a few each frame: 16 ms)
                nextChat += every;
                int total = reliableKB * 1024 * every / 1000, size = Math.max(8, Integer.getInteger("msgBytes", total));
                for (int sent = 0; sent < total; sent += size) { byte[] junk = new byte[size]; noise.nextBytes(junk); for (HostSession.Player p : host.getPlayers()) p.conn.send(Msg.CHAT, junk); }
            }
            Conn lc = link.getConn();
            if (lc == null) break;
            Conn.Packet tp;
            while ((tp = lc.poll()) != null) if (tp.type == Msg.SNAPSHOT_D) { byConn++; Snapshot s = wd.decode(tp.data); if (s != null) link.ack(wd.ackEpoch(), wd.ackTick()); }
            byte[] u;
            while ((u = link.pollUpdate()) != null) { got++; gotBytes += u.length; Snapshot s = wd.decode(u); if (s != null) link.ack(wd.ackEpoch(), wd.ackTick()); }
            if (now >= nextPrint) {
                nextPrint += 1000;
                if (keyEvery > 0 && ((now - start) / 1000) % keyEvery == 0) lc.send(Msg.NEED_KEY, Msg.EMPTY);
                int r = link.rttMs(); worst = Math.max(worst, r);
                if (now - start >= 12000) { settledWorst = Math.max(settledWorst, r); settledSecs++; if (got < 24) fewSecs++; for (HostSession.Player p : host.getPlayers()) if (p.pacer.limit > 0) pacedSecs++; }
                System.out.println(String.format("%3ds" + (controlling ? " [by UDP " + link.controlsByUdp() + ", steady " + link.steady + "]" : "") + " rtt %5d  updates %3d/s (%4.0f KB/s) by conn %d  down: passed %d dropped %d maxQ %d ms  up: dropped %d  | %s",
                        (now - start) / 1000, r, got, gotBytes / 1024.0, byConn, down.passed, down.dropped, down.maxWait, up.dropped, lc.describeStream()));
                for (HostSession.Player p : host.getPlayers()) System.out.println("      host end: limit " + p.pacer.limit / 1024 + " KB/s, queued " + p.pacer.queuedMs + " ms, arriving " + p.pacer.arriving / 1024 + " KB/s, need " + (int) (p.budget.need() / 1024) + " KB/s, keys " + p.keysSent + " | " + p.conn.describeStream());
                got = 0; gotBytes = 0; byConn = 0; down.maxWait = 0;
            }
            Thread.sleep(1);
        }
        for (HostSession.Player p : host.getPlayers()) System.out.println("host end: " + p.conn.describeStream());
        System.out.println("worst rtt " + worst + "  host: " + host.describeUpdates());
        String check = System.getProperty("check", "");
        if (!check.isEmpty()) {
            // narrow: once settled (after 12 s) the round trip stays within 600 ms of the road's own (2 x oneWay), and
            // nearly every second still brings 24+ updates; ample: never paced, the round trip the road's own
            boolean ok = check.equals("narrow") ? settledWorst < 2 * oneWay + 600 && fewSecs <= settledSecs / 10 && pacedSecs > 0
                    : settledWorst < 2 * oneWay + 100 && pacedSecs == 0 && fewSecs == 0;
            System.out.println("PACE " + check + ": settled worst round trip " + settledWorst + " ms, " + fewSecs + " of " + settledSecs
                    + " seconds under 24 updates, paced " + pacedSecs + " s: " + (ok ? "PASSED" : "FAILED"));
            System.exit(ok ? 0 : 1);
        }
        System.exit(0);
    }
}
