package wingman.net;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.SocketTimeoutException;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * The second road between host and joiner, beside the TCP connection: UDP, for the two things that are sent
 * constantly and are worthless once late: position updates (host to joiner) and controls (joiner to host).
 *
 * TCP delivers everything, in order; when one packet is lost on the way, everything behind it waits until it
 * has been sent again, which on a real connection is a freeze and then a jump. UDP delivers each packet by
 * itself or not at all, so a lost update is simply skipped and the next one is on time. That only works for
 * messages that can stand being lost, and updates were made so (see SnapshotCodec); everything that must
 * arrive (ships appearing, hits, orders) stays on TCP.
 *
 * Nothing depends on UDP getting through. The joiner says hello by UDP with a number the host gave it over
 * TCP; if the host's answer comes back, the joiner reports that over TCP and the host starts using UDP for
 * that player. If the answers stop, the host goes back to TCP by itself.
 *
 * Every datagram is encrypted with the connection's own keys (Crypt.Datagrams): the token goes plain, the rest
 * sealed. Below is what is inside.
 *
 * Joiner to host: token (8), kind (1), then HELLO: nothing; ACK: epoch (4), tick (4); INPUT: epoch, tick, controls.
 * Host to joiner: token (8), kind (1), then PONG: nothing; UPDATE: tick (4), piece (1), pieces (1), data.
 */
public final class Udp {
    private Udp() {}

    static final int HELLO = 1, ACK = 2, INPUT = 3, INPUTS = 4, PONG = 1, UPDATE = 2;
    /**
     * Joiner to host, four times a second while updates come (protocol 68): how much later than at their promptest
     * this connection the update pieces now arrive (ms: a queue filling on the way), and how many bytes of them
     * arrived a second. The host's Pacer sizes this player's updates from it.
     */
    static final int REPORT = 5;
    /** Bytes after HEAD in an update piece: tick (4), piece, pieces, and when the host sent it (4: its clock, ms). */
    static final int PIECE_HEAD = 10;
    /**
     * An update compressed (raw deflate, each on its own), to a joiner that said it reads them (UDP_READY carries a
     * 1). Updates by TCP were always compressed with the connection; by UDP they went as they were, about a seventh
     * bigger in a big battle.
     */
    static final int UPDATE_Z = 3;
    /**
     * Host to joiner (protocol 69): one of the messages that may be lost (shot fates, hits seen, effects,
     * asteroids), whole in one datagram, after the header its type byte, then the message (compressed if EXTRA_Z).
     * They came on the connection until now, and a battle's hundred-plus a second backed it up for what must
     * arrive (hits, launches, the ping); a lost one is just lost, as when the connection skipped it.
     */
    static final int EXTRA = 6, EXTRA_Z = 7;
    /**
     * Host to joiner (protocol 69): a burst of filler, sent during the ready check, before the battle starts. As it
     * crosses the narrowest part of the road it is spread out to that part's speed; the joiner measures it like the
     * update pieces (Road: the host's send time after the header) and reports it, and the host's Pacer starts the
     * battle with updates already sized to the road, instead of finding out from a queue in the first seconds.
     */
    static final int PROBE = 8;
    /** The largest message sent so (bytes); a bigger one goes on the connection as before. */
    static final int EXTRA_MAX = 1150;
    /** Messages sent so, for tests and the log. */
    public static volatile long extrasSent;
    /** The most data in one datagram. Kept well under what any ordinary link (or a VPN on top of one) passes whole. */
    static final int PIECE = 1100;
    private static final int HEAD = 9;

    /**
     * The joiner's view of the road from the host, from when each update piece was sent (the host's clock) and when
     * it arrived (this one's). The two clocks are not set alike, so the difference means nothing by itself; but its
     * least over the connection is the road's own delay, and how far the latest pieces stand over it is how long
     * they waited in some queue on the way: the host's upload, a router, a VPN. Unlike the jitter buffer's measure
     * (game clocks), a host whose battle runs slow doesn't show here: its pieces are stamped when they go.
     */
    public static final class Road {
        static final long WINDOW_MS = 250;
        private long floor = Long.MAX_VALUE, floorAt, windowStart;
        private long windowLeast = Long.MAX_VALUE;
        private int windowBytes;
        private long bigNotedAt;
        /** The latest window that came seconds late, for the log (then cleared). */
        public volatile String bigNote;
        /** The latest window's queue (ms) and arrival rate (bytes a second), for the log. */
        public volatile int queuedMs, bytesPerSecond, worstQueuedMs;

        /** A piece of len bytes arrived at now (this clock), sent at sentAt (the host's, ms, wrapped to an int). */
        /** A line test's piece (see PROBE): its window's rate is taken over the span the train took to arrive. */
        public void probeArrived(long now, int sentAt, int len) {
            if (trainLast == 0 || now - trainLast > 1000) { trainFirst = now; trainBytes = 0; } // (a new train: the whole of it is measured, across windows)
            windowProbe = true;
            trainLast = now; trainBytes += len;
            arrived(now, sentAt, len);
        }
        private boolean windowProbe;
        private long trainFirst, trainLast;
        private int trainBytes;

        public void arrived(long now, int sentAt, int len) {
            long d = (int) now - sentAt; // (wraps alike on both: the difference holds)
            if (floor != Long.MAX_VALUE && now - floorAt >= 5000) { floor += (now - floorAt) / 5000; floorAt = now; } // (the clocks drift apart a little: let the least come up, 1 ms in 5 s)
            if (d < floor) { floor = d; floorAt = now; }
            if (d < windowLeast) windowLeast = d;
            windowBytes += len;
            if (windowStart == 0) windowStart = now;
        }

        public boolean due(long now) { return windowStart != 0 && now - windowStart >= WINDOW_MS; }

        /** The window's queue (ms: its promptest piece over the road's own delay) and rate; starts the next. */
        public int[] take(long now) {
            long span = Math.max(1, now - windowStart);
            int q = windowLeast == Long.MAX_VALUE || floor == Long.MAX_VALUE ? 0 : (int) Math.max(0, Math.min(60000, windowLeast - floor));
            int rate = (int) Math.min(Integer.MAX_VALUE, windowBytes * 1000L / span);
            if (windowProbe) { // the train's own rate: over the time it took to arrive, not the window's (a quick one fits in a fraction)
                long train = Math.max(20, trainLast - trainFirst);
                rate = (int) Math.min(Integer.MAX_VALUE, (long) trainBytes * 1000L / train);
                windowProbe = false;
                queuedMs = q; bytesPerSecond = rate;
                windowStart = now; windowLeast = Long.MAX_VALUE; windowBytes = 0;
                return new int[] { q, -Math.max(1, rate) }; // (negative: a line test's rate, told apart from the windows around it)
            }
            queuedMs = q; bytesPerSecond = rate;
            if (q > worstQueuedMs) worstQueuedMs = q;
            if (q > 2000 && now - bigNotedAt > 10000) { bigNotedAt = now; bigNote = "a window of " + windowBytes + " bytes came in " + q + " ms over the promptest pieces ever (the host's send times against this PC's clock)"; }
            windowStart = now; windowLeast = Long.MAX_VALUE; windowBytes = 0;
            return new int[] { q, rate };
        }
    }

    private static void putLong(byte[] b, int at, long v) { for (int i = 0; i < 8; i++) b[at + i] = (byte) (v >>> (56 - 8 * i)); }
    private static long getLong(byte[] b, int at) { long v = 0; for (int i = 0; i < 8; i++) v = (v << 8) | (b[at + i] & 0xFF); return v; }
    private static void putInt(byte[] b, int at, int v) { b[at] = (byte) (v >>> 24); b[at + 1] = (byte) (v >>> 16); b[at + 2] = (byte) (v >>> 8); b[at + 3] = (byte) v; }
    private static int getInt(byte[] b, int at) { return ((b[at] & 0xFF) << 24) | ((b[at + 1] & 0xFF) << 16) | ((b[at + 2] & 0xFF) << 8) | (b[at + 3] & 0xFF); }

    /** The host's end: one socket for every player. */
    public static final class Host {
        private final DatagramSocket socket;
        private final ConcurrentHashMap<Long, HostSession.Player> byToken = new ConcurrentHashMap<Long, HostSession.Player>();
        /** Position updates waiting to go out, and when each was queued. */
        private final LinkedBlockingQueue<Waiting> out = new LinkedBlockingQueue<Waiting>();
        /** Everything else (the UDP-only connections' streams, answers to hellos): goes before any update. */
        private final java.util.concurrent.ConcurrentLinkedQueue<Waiting> first = new java.util.concurrent.ConcurrentLinkedQueue<Waiting>();
        /** A datagram to go out; seal: encrypts it as it goes (null: it goes as it is). */
        private static final class Waiting {
            final byte[] b; final SocketAddress to; final Crypt.Datagrams seal; final long at = System.currentTimeMillis();
            Waiting(byte[] b, SocketAddress to, Crypt.Datagrams seal) { this.b = b; this.to = to; this.seal = seal; }
        }
        private static final Waiting WAKE = new Waiting(null, null, null);
        /**
         * An update that has waited this long here is not sent: the upload isn't keeping up (the game hands the
         * socket more than the line takes), and sending it anyway would only make every later one as late. (Until
         * now up to 4000 waited: on a host whose upload a big battle filled, many seconds' worth, everything the
         * joiner saw that late and its round trip 10 s, the connection's own datagrams waiting in the same queue.)
         */
        static final long STALE_MS = 250;
        /** For the log: the longest an update waited here, and how many were too old to send, since last asked. */
        public volatile long longestWaitMs, stale;
        private volatile boolean closed;
        public volatile long datagramsIn, datagramsOut, dropped;
        /** Joiners connected by UDP alone (see ReliableUdp): their connections, on this same socket. */
        final ReliableUdp.Listener streams = new ReliableUdp.Listener(new ReliableUdp.Wire() {
            public void send(byte[] d, SocketAddress to) { queueFirst(new Waiting(d, to, null)); }
        });

        Host(int port) throws IOException {
            socket = new DatagramSocket(port);
            Thread r = new Thread(new Runnable() { public void run() { receive(); } }, "Wingman-udp-in");
            r.setDaemon(true);
            r.start();
            Thread w = new Thread(new Runnable() { public void run() { send(); } }, "Wingman-udp-out");
            w.setDaemon(true);
            w.start();
        }

        void add(HostSession.Player p) { byToken.put(p.token, p); }
        void remove(HostSession.Player p) { byToken.remove(p.token); }

        private void receive() {
            byte[] wire = new byte[2048];
            DatagramPacket d = new DatagramPacket(wire, wire.length);
            while (!closed) {
                try {
                    d.setLength(wire.length);
                    socket.receive(d);
                    byte[] buf = wire;
                    int len = d.getLength();
                    if (JoinCode.isStunAnswer(buf, len)) { streams.stun.answer(buf, len); continue; }
                    if (len < HEAD) continue;
                    if (ReliableUdp.ours(buf, len)) { NetStats.wireIn(len); streams.received(buf, len, d.getSocketAddress()); continue; }
                    HostSession.Player p = byToken.get(getLong(buf, 0));
                    Crypt.Datagrams seal = p == null ? null : p.conn.datagramSeal();
                    if (seal == null) continue; // not one of ours: no answer, no work
                    NetStats.wireIn(len);
                    buf = seal.open(buf, len);
                    if (buf == null || buf.length < HEAD) continue; // not from this player, or a copy of an earlier one
                    len = buf.length;
                    datagramsIn++;
                    p.udpAddress = d.getSocketAddress();
                    p.udpHeardAt = System.currentTimeMillis();
                    int kind = buf[8];
                    if (kind == HELLO) {
                        byte[] pong = new byte[HEAD];
                        putLong(pong, 0, p.token);
                        pong[8] = PONG;
                        queueFirst(new Waiting(pong, d.getSocketAddress(), seal));
                    } else if (kind == REPORT && len >= HEAD + 8) {
                        p.pacer.reported(getInt(buf, HEAD), getInt(buf, HEAD + 4));
                    } else if ((kind == ACK || kind == INPUT || kind == INPUTS) && len >= HEAD + 8) {
                        p.ack(getInt(buf, HEAD), getInt(buf, HEAD + 4));
                        if (kind == INPUT && len > HEAD + 8 && len < HEAD + 8 + 256) {
                            byte[] controls = new byte[len - HEAD - 8];
                            System.arraycopy(buf, HEAD + 8, controls, 0, controls.length);
                            p.udpInput = controls; // the game thread takes the latest
                            NetStats.received(Msg.INPUT, len);
                        }
                        if (kind == INPUTS && len > HEAD + 8 && len < HEAD + 8 + 1024 && p.udpBundles.size() < 64) {
                            byte[] bundle = new byte[len - HEAD - 8];
                            System.arraycopy(buf, HEAD + 8, bundle, 0, bundle.length);
                            p.udpBundles.add(bundle); // each one is played in turn (see InputBuffer)
                            NetStats.received(Msg.INPUT, len);
                        }
                    }
                } catch (IOException e) {
                    if (closed) return;
                } catch (RuntimeException e) {
                    // one bad datagram is nothing
                }
            }
        }

        private void queue(Waiting d) {
            if (out.size() > 4000) { dropped++; return; } // the network is not taking them: these are the kind that may be lost
            out.add(d);
        }

        private void queueFirst(Waiting d) {
            if (first.size() > 4000) { dropped++; return; }
            first.add(d);
            out.add(WAKE);
        }

        /** The host's own sending, for the log (null if nothing to say). */
        public String describeSending() {
            long w = longestWaitMs, st = stale;
            longestWaitMs = 0; stale = 0;
            if (w < 50 && st == 0) return null;
            return "updates waited up to " + w + " ms to leave this PC" + (st > 0 ? ", " + st + " pieces were " + STALE_MS + " ms old by then and not sent (the upload is full)" : "");
        }

        private void send() {
            while (!closed) {
                try {
                    Waiting w = first.poll();
                    if (w == null) {
                        w = out.poll(500, TimeUnit.MILLISECONDS);
                        if (w == null || w == WAKE) continue;
                        long waited = System.currentTimeMillis() - w.at;
                        if (waited > longestWaitMs) longestWaitMs = waited;
                        if (waited > STALE_MS) { stale++; continue; }
                    }
                    byte[] b = w.seal == null ? w.b : w.seal.seal(w.b); // (encrypted here, not on the game's thread)
                    socket.send(new DatagramPacket(b, b.length, w.to));
                    datagramsOut++;
                    NetStats.wireOut(b.length);
                } catch (IOException e) {
                    if (closed) return;
                } catch (InterruptedException e) {
                    return;
                } catch (RuntimeException e) {
                    // carry on with the next
                }
            }
        }

        private final java.util.zip.Deflater zip = new java.util.zip.Deflater(java.util.zip.Deflater.BEST_SPEED, true);
        private byte[] zipOut = new byte[65536];
        public volatile long zipIn, zipOutBytes;

        /** The update compressed, or null if that doesn't make it smaller. */
        private synchronized byte[] zipped(byte[] data) {
            try {
                zip.reset();
                zip.setInput(data);
                zip.finish();
                if (zipOut.length < data.length + 64) zipOut = new byte[data.length + 64];
                int n = 0;
                while (!zip.finished() && n < zipOut.length) n += zip.deflate(zipOut, n, zipOut.length - n);
                if (!zip.finished() || n >= data.length) return null;
                zipIn += data.length;
                zipOutBytes += n;
                return java.util.Arrays.copyOf(zipOut, n);
            } catch (RuntimeException e) {
                return null;
            }
        }

        /** Send one update to one player, in as many pieces as it needs. Never blocks. */
        /** Sends a burst of filler of about this many bytes (see PROBE). False if it can't go. */
        boolean probe(HostSession.Player p, int bytes) {
            Object where = p.udpAddress;
            if (!(where instanceof SocketAddress) || closed) return false;
            int now = (int) System.currentTimeMillis();
            for (int sent = 0; sent < bytes; sent += 1100) {
                byte[] b = new byte[1100];
                putLong(b, 0, p.token);
                b[8] = (byte) PROBE;
                putInt(b, HEAD, now);
                queueFirst(new Waiting(b, (SocketAddress) where, p.conn.datagramSeal()));
            }
            return true;
        }

        /** Sends a message that may be lost by UDP; false if it can't go so (too big, no address), to go as before. */
        boolean extra(HostSession.Player p, byte type, byte[] data) {
            Object where = p.udpAddress;
            if (!(where instanceof SocketAddress) || closed || data.length > EXTRA_MAX) return false;
            int kind = EXTRA;
            byte[] body = data;
            if (p.udpZip && data.length > 64) {
                byte[] z = zipped(data);
                if (z != null && z.length < data.length) { body = z; kind = EXTRA_Z; }
            }
            byte[] b = new byte[HEAD + 1 + body.length];
            putLong(b, 0, p.token);
            b[8] = (byte) kind;
            b[HEAD] = type;
            System.arraycopy(body, 0, b, HEAD + 1, body.length);
            queue(new Waiting(b, (SocketAddress) where, p.conn.datagramSeal()));
            NetStats.sent(type, b.length);
            extrasSent++;
            p.extraBytesOut += b.length + Crypt.DATAGRAM_EXTRA;
            return true;
        }

        void update(HostSession.Player p, int tick, byte[] data) {
            Object where = p.udpAddress;
            if (!(where instanceof SocketAddress) || closed) return;
            SocketAddress to = (SocketAddress) where;
            int kind = UPDATE;
            long now = System.currentTimeMillis();
            int raw = data.length;
            if (p.udpZip) {
                byte[] z = zipped(data);
                if (z != null) { data = z; kind = UPDATE_Z; }
            }
            p.pacer.sent(raw, data.length);
            int pieces = Math.max(1, (data.length + PIECE - 1) / PIECE);
            if (pieces > 255) return; // (a quarter of a megabyte: never)
            for (int i = 0; i < pieces; i++) {
                int from = i * PIECE, n = Math.min(PIECE, data.length - from);
                byte[] b = new byte[HEAD + PIECE_HEAD + n];
                putLong(b, 0, p.token);
                b[8] = (byte) kind;
                putInt(b, HEAD, tick);
                b[HEAD + 4] = (byte) i;
                b[HEAD + 5] = (byte) pieces;
                putInt(b, HEAD + 6, (int) now);
                System.arraycopy(data, from, b, HEAD + PIECE_HEAD, n);
                queue(new Waiting(b, to, p.conn.datagramSeal()));
            }
            NetStats.sent(Msg.SNAPSHOT_D, data.length + pieces * (HEAD + PIECE_HEAD + Crypt.DATAGRAM_EXTRA));
        }

        void close() { closed = true; streams.close(); try { socket.close(); } catch (RuntimeException ignored) {} }
    }

    /** The joiner's end. */
    public static final class Client {
        private final DatagramSocket socket;
        private final SocketAddress host;
        private final long token;
        private final Conn conn;
        private volatile boolean closed;
        /** The host's answer has come back by UDP at least once. */
        public volatile boolean up;
        /** The host has said to send controls this way. */
        public volatile boolean sendControlsHere;
        private final ConcurrentLinkedQueue<byte[]> updates = new ConcurrentLinkedQueue<byte[]>();
        private volatile int waiting;
        private volatile long lastSentAt;
        public volatile long updatesIn, piecesIn, incomplete;

        /** On a connection by UDP alone: the side road shares its socket (see ReliableUdp.SideRoad), null otherwise. */
        private final ReliableUdp.Stream shared;

        Client(String address, int port, long token, Conn conn) throws IOException {
            this.host = new InetSocketAddress(address, port);
            this.token = token;
            this.conn = conn;
            this.shared = null;
            socket = new DatagramSocket();
            socket.setSoTimeout(250);
            Thread t = new Thread(new Runnable() { public void run() { run0(); } }, "Wingman-udp");
            t.setDaemon(true);
            t.start();
        }

        /**
         * The side road on the socket of a connection by UDP alone: its datagrams go out to wherever the connection
         * reached the host, and come in through the connection's reader. One socket means one way through each
         * router: a tunnel's, or the holes a join code opened (a second socket would find them shut).
         */
        Client(ReliableUdp.Stream st, long token, Conn conn) {
            this.host = st.peer();
            this.token = token;
            this.conn = conn;
            this.shared = st;
            this.socket = null;
            st.side = new ReliableUdp.SideRoad() {
                public void datagram(byte[] b, int len) { if (!closed) handle(b, len); }
                public void tick() { if (!closed && !Client.this.conn.isClosed()) { hello(); report(); } }
            };
        }

        private int hellos;
        private long lastHello;

        /** Say hello until answered: four times a second for the first ten seconds, then every five seconds for as long as the connection lasts (a firewall may be opened meanwhile). */
        private void hello() {
            long now = System.currentTimeMillis();
            if (up || now - lastHello < (hellos < 40 ? 250 : 5000)) return;
            lastHello = now;
            hellos++;
            byte[] b = new byte[HEAD];
            putLong(b, 0, token);
            b[8] = HELLO;
            out(b);
        }

        private void out(byte[] plain) {
            Crypt.Datagrams seal = conn.datagramSeal();
            if (seal == null) return; // (never bare)
            byte[] b = seal.seal(plain);
            try {
                if (shared != null) shared.sendRaw(b); // (counted where the connection's socket sends it)
                else { socket.send(new DatagramPacket(b, b.length, host)); NetStats.wireOut(b.length); }
            } catch (IOException e) {
                // lost like any other datagram
            } catch (RuntimeException e) {
                // an address this PC can't send to
            }
        }

        /** How the road from the host is doing: what is queued on it, what arrives (see Road). */
        public final Road road = new Road();

        /** Tells the host how the road is doing, four times a second while updates come. */
        private void report() {
            long now = System.currentTimeMillis();
            if (!road.due(now)) return;
            int[] r = road.take(now);
            send(REPORT, r[0], r[1], null);
        }

        /** Updates being put together from their pieces: tick -> the pieces so far. Only the newest few are kept. */
        private final Map<Integer, byte[][]> partial = new HashMap<Integer, byte[][]>();

        private void run0() {
            byte[] buf = new byte[2048];
            DatagramPacket d = new DatagramPacket(buf, buf.length);
            while (!closed && !conn.isClosed()) {
                try {
                    hello();
                    d.setLength(buf.length);
                    try { socket.receive(d); } catch (SocketTimeoutException e) { report(); continue; } // (a window closes when no more come: a short line test)
                    handle(buf, d.getLength());
                } catch (IOException e) {
                    if (closed) return;
                } catch (RuntimeException e) {
                    // one bad datagram is nothing
                }
            }
            close();
        }

        /** One datagram from the host. */
        private void handle(byte[] sealed, int wire) {
            Crypt.Datagrams seal = conn.datagramSeal();
            if (wire < HEAD || seal == null || getLong(sealed, 0) != token) return;
            if (shared == null) NetStats.wireIn(wire); // (on a shared socket its reader counted it already)
            byte[] buf = seal.open(sealed, wire);
            if (buf == null || buf.length < HEAD) return; // not from the host, or a copy of an earlier one
            int len = buf.length;
            int kind = buf[8];
            if (kind == PONG) {
                if (!up) { up = true; conn.send(Msg.UDP_READY, new byte[] { 1 }); } // (1: compressed updates are read here)
            } else if (kind == PROBE && len >= HEAD + 4) {
                road.probeArrived(System.currentTimeMillis(), getInt(buf, HEAD), wire);
                report();
            } else if ((kind == EXTRA || kind == EXTRA_Z) && len > HEAD) {
                byte type = buf[HEAD];
                byte[] body = new byte[len - HEAD - 1];
                System.arraycopy(buf, HEAD + 1, body, 0, body.length);
                if (kind == EXTRA_Z) { body = unzip(body); if (body == null) return; }
                conn.deliver(type, body);
            } else if ((kind == UPDATE || kind == UPDATE_Z) && len >= HEAD + PIECE_HEAD) {
                boolean z = kind == UPDATE_Z;
                piecesIn++;
                int tick = getInt(buf, HEAD), i = buf[HEAD + 4] & 0xFF, pieces = buf[HEAD + 5] & 0xFF;
                if (pieces == 0 || i >= pieces) return;
                road.arrived(System.currentTimeMillis(), getInt(buf, HEAD + 6), wire);
                report();
                byte[] piece = new byte[len - HEAD - PIECE_HEAD];
                System.arraycopy(buf, HEAD + PIECE_HEAD, piece, 0, piece.length);
                if (pieces == 1) { deliver(z ? unzip(piece) : piece); return; }
                byte[][] got = partial.get(tick);
                if (got == null || got.length != pieces) {
                    if (partial.size() >= 8) { // forget the oldest: its missing piece is not coming
                        Iterator<Integer> it = partial.keySet().iterator();
                        int oldest = it.next();
                        while (it.hasNext()) { int t = it.next(); if (t < oldest) oldest = t; }
                        partial.remove(oldest);
                        incomplete++;
                    }
                    got = new byte[pieces][];
                    partial.put(tick, got);
                }
                got[i] = piece;
                int total = 0;
                for (byte[] g : got) { if (g == null) return; total += g.length; }
                partial.remove(tick);
                byte[] whole = new byte[total];
                int at = 0;
                for (byte[] g : got) { System.arraycopy(g, 0, whole, at, g.length); at += g.length; }
                deliver(z ? unzip(whole) : whole);
            }
        }

        private final java.util.zip.Inflater unzip = new java.util.zip.Inflater(true);

        /** A compressed update as it was, or null if it doesn't read (then it is as good as lost). */
        private byte[] unzip(byte[] z) {
            try {
                unzip.reset();
                unzip.setInput(z);
                byte[] out = new byte[Math.max(4096, z.length * 6)];
                int n = 0;
                while (!unzip.finished()) {
                    if (n == out.length) {
                        if (out.length >= 4 * 1024 * 1024) return null; // (no update is this big: not one of ours)
                        out = java.util.Arrays.copyOf(out, out.length * 2);
                    }
                    int got = unzip.inflate(out, n, out.length - n);
                    if (got == 0 && (unzip.needsInput() || unzip.needsDictionary())) break;
                    n += got;
                }
                return unzip.finished() ? java.util.Arrays.copyOf(out, n) : null;
            } catch (Exception e) {
                return null;
            }
        }

        private void deliver(byte[] update) {
            if (update == null) { incomplete++; return; }
            if (waiting > 300) { updates.poll(); waiting--; } // nobody is reading (the game is loading): keep the newest
            updates.add(update);
            waiting++;
            updatesIn++;
            NetStats.received(Msg.SNAPSHOT_D, update.length);
        }

        /** Next whole update that came by UDP, or null. Game thread. */
        public byte[] poll() {
            byte[] u = updates.poll();
            if (u != null) waiting--;
            return u;
        }

        private void send(int kind, int epoch, int tick, byte[] more) {
            if (closed || !up) return;
            try {
                byte[] b = new byte[HEAD + 8 + (more == null ? 0 : more.length)];
                putLong(b, 0, token);
                b[8] = (byte) kind;
                putInt(b, HEAD, epoch);
                putInt(b, HEAD + 4, tick);
                if (more != null) System.arraycopy(more, 0, b, HEAD + 8, more.length);
                out(b);
                lastSentAt = System.currentTimeMillis();
                if (kind == INPUT || kind == INPUTS) NetStats.sent(Msg.INPUT, b.length);
            } catch (RuntimeException e) {
                // lost like any other datagram
            }
        }

        /** Our controls, with word of the last update read. */
        public void controls(int ackEpoch, int ackTick, byte[] controls) { send(INPUT, ackEpoch, ackTick, controls); }

        /** Our controls as a bundle (see InputBuffer). */
        public void bundle(int ackEpoch, int ackTick, byte[] bundle) { send(INPUTS, ackEpoch, ackTick, bundle); }

        /** Word of the last update read, if nothing else has carried it in the last 30 ms. */
        public void ack(int ackEpoch, int ackTick) {
            if (ackTick < 0 || System.currentTimeMillis() - lastSentAt < 30) return;
            send(ACK, ackEpoch, ackTick, null);
        }

        void close() {
            closed = true;
            if (shared != null) { shared.side = null; return; } // the socket is the connection's
            try { socket.close(); } catch (RuntimeException ignored) {}
        }
    }

    private static volatile int state; // 0 not tried, 1 available, 2 refused by the game

    /** The game decides class by class what a mod may load; find out once whether it allows these. */
    static boolean available() {
        if (state == 0) {
            try {
                DatagramSocket s = new DatagramSocket();
                s.close();
                state = 1;
            } catch (Throwable t) {
                state = 2;
            }
        }
        return state == 1;
    }

    public static boolean refused() { return state == 2; }
}
