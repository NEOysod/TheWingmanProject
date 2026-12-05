package wingman.net;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.SocketTimeoutException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * A connection that needs only UDP: the reliable, in-order byte stream TCP gives, built on datagrams, so a host
 * can be reached through tunnels that pass UDP alone (playit.gg's free tier). Everything else is as on TCP: the
 * same messages in the same framing (Conn runs on top of this as on a socket), and position updates and controls
 * still go by the UDP side road beside it (see Udp), through the same port.
 *
 * Each datagram: MAGIC (8 bytes; never a player's UDP token, so the host's one UDP socket tells the two apart),
 * the connection's id (8, picked by the joiner), kind (1), sequence number (4), cumulative ack (4: every segment
 * below it has arrived), selective acks (4: bit i set = segment ack + 1 + i has arrived too), then the data (up
 * to SEGMENT bytes, DATA only).
 *
 * Sending: data is cut into segments; up to 'cwnd' of them are in flight. One not acknowledged within the
 * retransmission timeout (from the measured round trip, as TCP's) is sent again, and so is one that three later
 * segments overtook; either halves cwnd (at most once a round trip), which otherwise grows by one per round trip
 * (from 16, faster at first): the link is filled as far as it takes, not past it. A writer blocks while more than
 * BUFFER bytes wait, as a socket's write does, so the Conn above sees a backed-up link the same way.
 * Receiving: segments that came early wait until the gap before them is filled; every DATA is acknowledged.
 * Opening: SYN until SYN_ACK (4 a second, up to OPEN_MS). Closing: FIN. Silence for IDLE_MS closes it.
 */
public final class ReliableUdp {
    private ReliableUdp() {}

    /** Starts every datagram of these connections: "WGSTRM01". */
    static final long MAGIC = 0x5747_5354_524D_3031L;
    static final int SYN = 1, SYN_ACK = 2, DATA = 3, ACK = 4, FIN = 5;
    /** From the host to a joiner's code (see JoinCode): opens the host's router for that joiner; answered by nothing. */
    static final int PUNCH = 6;
    static final int HEAD = 8 + 8 + 1 + 4 + 4 + 4;
    /** Data in one datagram (with the head, well under what any link or VPN passes whole). */
    static final int SEGMENT = 1100;
    /** Bytes a writer may have waiting before write() blocks. */
    // (Was 512 KB: on a link that carried less than a big battle sent, that much waiting was ten seconds of
    // backlog, the round trip went to 10 s and everything sent by this connection came that late. Now it is little
    // more than a socket's send buffer, and position updates aren't queued behind a backlog at all: see waitingMs.)
    // (96 KB in protocols 65-66; now 64 KB, a Windows TCP socket's send buffer, so both roads back up alike.)
    static final int BUFFER = 64 * 1024;
    static final long OPEN_MS = 6000, IDLE_MS = 20000, KEEPALIVE_MS = 1000;
    static final int CWND_START = 16, CWND_MAX = 2048, CWND_MIN = 12, MAX_EARLY = 4096;
    static final long RTO_MIN = 200, RTO_MAX = 1500;

    /** For tests: the share of datagrams dropped on the way out, on purpose. */
    static volatile double testLoss;

    static void putLong(byte[] b, int at, long v) { for (int i = 0; i < 8; i++) b[at + i] = (byte) (v >>> (56 - 8 * i)); }
    static long getLong(byte[] b, int at) { long v = 0; for (int i = 0; i < 8; i++) v = (v << 8) | (b[at + i] & 0xFF); return v; }
    static void putInt(byte[] b, int at, int v) { b[at] = (byte) (v >>> 24); b[at + 1] = (byte) (v >>> 16); b[at + 2] = (byte) (v >>> 8); b[at + 3] = (byte) v; }
    static int getInt(byte[] b, int at) { return ((b[at] & 0xFF) << 24) | ((b[at + 1] & 0xFF) << 16) | ((b[at + 2] & 0xFF) << 8) | (b[at + 3] & 0xFF); }

    /** True if a datagram is the host opening its router for a joiner (see JoinCode). For tests. */
    public static boolean isPunch(byte[] b, int len) { return ours(b, len) && b[16] == PUNCH; }

    /** True if a datagram is one of these connections' (checked first by the host's UDP socket). */
    static boolean ours(byte[] b, int len) { return len >= HEAD && getLong(b, 0) == MAGIC; }

    /** Where a connection's datagrams go out: the joiner's own socket, or the host's shared one. */
    interface Wire { void send(byte[] datagram, SocketAddress to); }

    /** One connection, either end. */
    static class Stream implements RawIO {
        final long id;
        private volatile SocketAddress peer;
        private final Wire wire;
        private final boolean joinerEnd;

        // sending (under 'this')
        private static final class Seg { final int seq; final byte[] data; long sentAt; int sends; long rto; boolean sacked; Seg(int s, byte[] d) { seq = s; data = d; } }
        private final ArrayDeque<byte[]> unsent = new ArrayDeque<byte[]>();
        /** When each waiting segment's first bytes were written (merged ones keep the oldest). */
        private final ArrayDeque<Long> unsentAt = new ArrayDeque<Long>();
        private int unsentBytes;
        private final TreeMap<Integer, Seg> inFlight = new TreeMap<Integer, Seg>();
        private int nextSeq, inFlightBytes;
        private double cwnd = CWND_START;
        private int ssthresh = 512;
        private long lastCutAt;
        private double srtt = -1, rttvar;
        private long lastSentAt;

        // receiving (under 'this')
        private int rcvNext;
        private final TreeMap<Integer, byte[]> early = new TreeMap<Integer, byte[]>();
        private final LinkedBlockingQueue<byte[]> readable = new LinkedBlockingQueue<byte[]>();
        private byte[] reading;
        private int readingAt;
        private volatile long heardAt = System.currentTimeMillis();
        private boolean ackOwed;

        volatile boolean open, closed;
        private volatile String closeReason = "";
        public volatile long retransmits, segmentsOut, segmentsIn;

        Stream(long id, SocketAddress peer, Wire wire, boolean joinerEnd) { this.id = id; this.peer = peer; this.wire = wire; this.joinerEnd = joinerEnd; }

        private byte[] head(int kind, int seq, int extra) {
            byte[] b = new byte[HEAD + extra];
            putLong(b, 0, MAGIC);
            putLong(b, 8, id);
            b[16] = (byte) kind;
            putInt(b, 17, seq);
            putInt(b, 21, rcvNext);
            int sack = 0;
            for (int i = 0; i < 32; i++) if (early.containsKey(rcvNext + 1 + i)) sack |= 1 << i;
            putInt(b, 25, sack);
            return b;
        }

        /** Bytes this stream has sent (data, resends, acks): the share of the road it takes beside the updates. */
        public volatile long bytesOut;

        private void out(byte[] b) {
            lastSentAt = System.currentTimeMillis();
            bytesOut += b.length;
            if (testLoss > 0 && Math.random() < testLoss) return;
            wire.send(b, peer);
        }

        void sendControl(int kind) { synchronized (this) { out(head(kind, nextSeq, 0)); ackOwed = false; } }

        /** A control datagram to one place in particular (a SYN to each place a host might be). */
        void sendControlTo(int kind, SocketAddress to) {
            synchronized (this) {
                byte[] b = head(kind, nextSeq, 0);
                lastSentAt = System.currentTimeMillis();
                if (testLoss > 0 && Math.random() < testLoss) return;
                wire.send(b, to);
            }
        }

        /** The UDP side road's datagrams, when it shares this connection's socket (see Udp.Client): sent as they are. */
        void sendRaw(byte[] d) { wire.send(d, peer); }

        /** Where the other side is now. */
        SocketAddress peer() { return peer; }

        /**
         * The side road on this connection's socket, on a joiner: its datagrams (any not this connection's) are
         * handed to it, and it is ticked as often as this socket is read.
         */
        volatile SideRoad side;

        // ---- the game's side (Conn's reader and writer threads) ----

        public int read(byte[] b, int off, int len) throws IOException {
            while (reading == null || readingAt >= reading.length) {
                if (closed && readable.isEmpty()) return -1;
                try { reading = readable.poll(250, TimeUnit.MILLISECONDS); } catch (InterruptedException e) { throw new IOException("interrupted"); }
                readingAt = 0;
                if (reading != null && reading.length == 0) { reading = null; if (closed) return -1; } // (the wake-up after closing)
            }
            int n = Math.min(len, reading.length - readingAt);
            System.arraycopy(reading, readingAt, b, off, n);
            readingAt += n;
            return n;
        }

        /** Since when data has been waiting to go out for want of room in the window (0: none waiting). */
        private volatile long unsentSince;

        /**
         * How long data has been waiting for room to go out (ms; 0 if none is): the road is full. Conn skips
         * position updates while it is (as it does when a socket's send buffer is full), rather than queue them
         * behind what can't go yet.
         */
        long waitingMs(long now) { long t = unsentSince; return t == 0 ? 0 : now - t; }

        public void write(byte[] b, int off, int len) throws IOException {
            synchronized (this) {
                while (!closed && unsentBytes + inFlightBytes > BUFFER) {
                    try { wait(100); } catch (InterruptedException e) { throw new IOException("interrupted"); }
                }
                if (closed) throw new IOException("closed: " + closeReason);
                // Small writes are packed together while they wait (as TCP does): the window counts packets, and the
                // game writes a few dozen bytes at a time, 100+ times a second in a battle (hits, launches, shot
                // fates). One packet each, a window of 20 carried 1-2 KB a round trip, and everything backed up
                // for tens of seconds (Dec 5, Zyrith: 19 KB waiting 32 s with almost nothing in flight).
                int at = 0;
                byte[] last = unsent.peekLast();
                if (last != null && last.length < SEGMENT) {
                    int n = Math.min(SEGMENT - last.length, len);
                    byte[] merged = new byte[last.length + n];
                    System.arraycopy(last, 0, merged, 0, last.length);
                    System.arraycopy(b, off, merged, last.length, n);
                    unsent.pollLast();
                    unsent.addLast(merged);
                    unsentBytes += n;
                    at = n;
                }
                for (; at < len; at += SEGMENT) {
                    int n = Math.min(SEGMENT, len - at);
                    byte[] seg = new byte[n];
                    System.arraycopy(b, off + at, seg, 0, n);
                    long t = System.currentTimeMillis();
                    if (unsent.isEmpty()) unsentSince = t;
                    unsent.add(seg);
                    unsentAt.add(t);
                    unsentBytes += n;
                }
                pump(System.currentTimeMillis());
            }
        }

        public void close() { close("closed here", true); }

        void close(String why, boolean tell) {
            synchronized (this) {
                if (closed) return;
                if (tell && open) for (int i = 0; i < 3; i++) out(head(FIN, nextSeq, 0));
                closed = true;
                closeReason = why;
                notifyAll();
            }
            readable.add(new byte[0]); // wakes a waiting reader
        }

        public String remote() { return String.valueOf(peer) + " (UDP only)"; }

        /** The joiner's own code, once known (for the host to paste when its router won't let us in): see JoinCode. */
        public volatile JoinCode ownCode;

        // ---- the network's side ----

        /** A datagram for this connection. */
        void received(byte[] b, int len, SocketAddress from) {
            long was = heardAt;
            heardAt = System.currentTimeMillis();
            // Heard from again after a silence (the road was down a moment): what is still unacknowledged goes again
            // now, rather than when its backed-off timer runs out (up to RTO_MAX later, everything behind it waiting).
            if (heardAt - was > 300) synchronized (this) { for (Seg s : inFlight.values()) if (!s.sacked) s.rto = 0; }
            if (from != null) peer = from; // (a tunnel may move the joiner's address; the id is what counts)
            int kind = b[16];
            int seq = getInt(b, 17), ack = getInt(b, 21), sack = getInt(b, 25);
            synchronized (this) {
                if (closed) return;
                if (kind == FIN) { close("the other side closed the connection", false); return; }
                if (kind == SYN) { if (!joinerEnd) out(head(SYN_ACK, nextSeq, 0)); return; }
                if (kind == SYN_ACK) { if (joinerEnd && !open) { open = true; notifyAll(); } return; }
                open = true;
                acked(ack, sack, heardAt);
                if (kind == DATA && len > HEAD) {
                    segmentsIn++;
                    if (seq - rcvNext >= 0 && seq - rcvNext < MAX_EARLY && !early.containsKey(seq)) {
                        byte[] d = new byte[len - HEAD];
                        System.arraycopy(b, HEAD, d, 0, d.length);
                        early.put(seq, d);
                        byte[] next;
                        while ((next = early.remove(rcvNext)) != null) { readable.add(next); rcvNext++; }
                    }
                    ackOwed = true; // (a segment already had is acknowledged again: our last ack may have been lost)
                }
                pump(heardAt);
            }
        }

        /** The other side has everything below 'ack', and the segments 'sack' names. Under 'this'. */
        private void acked(int ack, int sack, long now) {
            boolean any = false;
            for (Iterator<Seg> it = inFlight.values().iterator(); it.hasNext();) {
                Seg s = it.next();
                boolean got = s.seq - ack < 0;
                if (!got) { int bit = s.seq - ack - 1; got = bit >= 0 && bit < 32 && (sack & (1 << bit)) != 0; if (got && !s.sacked) { s.sacked = true; } }
                if (!got) continue;
                if (s.seq - ack < 0 || s.sacked) {
                    if (s.sends == 1) sampleRtt(now - s.sentAt);
                    inFlightBytes -= s.data.length;
                    it.remove();
                    any = true;
                    // grows only while it is being used (half full or more): with losses no longer cutting it, a
                    // connection that sends little would otherwise grow a window it has never tried
                    if (inFlight.size() + 1 >= cwnd * 0.5) cwnd += cwnd < ssthresh ? 1.0 : 1.0 / cwnd;
                    if (cwnd > CWND_MAX) cwnd = CWND_MAX;
                }
            }
            // Overtaken three times: lost on the way, most likely; sent again at once (once a round trip).
            if (!inFlight.isEmpty()) {
                int highest = ack + 32;
                for (int i = 31; i >= 0; i--) if ((sack & (1 << i)) != 0) { highest = ack + 1 + i; break; }
                if ((sack != 0) && highest - ack >= 3) {
                    for (Seg s : inFlight.values()) {
                        if (highest - s.seq < 3) break;
                        if (now - s.sentAt > Math.max(50, (long) (srtt < 0 ? 100 : srtt))) { resend(s, now, false); cut(now); }
                    }
                }
            }
            if (any) notifyAll();
        }

        /** The lowest round trip of late (ms; slowly forgotten, so a changed route is learned): the road empty. */
        private double minRtt = -1, bucketMin = -1, prevBucketMin = -1;
        private long minRttAt, queueCutAt;
        public volatile long queueCuts;

        private void sampleRtt(long r) {
            if (r < 0) return;
            long now = System.currentTimeMillis();
            if (srtt < 0) { srtt = r; rttvar = r / 2.0; }
            else { rttvar = 0.75 * rttvar + 0.25 * Math.abs(srtt - r); srtt = 0.875 * srtt + 0.125 * r; }
            // The road's own round trip: the least over the last 30-60 s (two buckets), so a queue that stands for
            // a while is still seen as a queue. (Until Dec 5 the least was simply replaced every 10 s, and a queue
            // standing that long became "the road's own": no more shrinking for it, losses taken for bad luck.)
            if (minRttAt == 0 || now - minRttAt > 30000) { prevBucketMin = bucketMin; bucketMin = r; minRttAt = now; }
            else if (r < bucketMin) bucketMin = r;
            minRtt = prevBucketMin < 0 ? bucketMin : Math.min(bucketMin, prevBucketMin);
            // Filling a queue on the way (a router's, a VPN's), not the road: the round trip climbs while nothing is
            // lost yet, and waiting for a loss to back off (as TCP does) means seconds of backlog first. So the window
            // shrinks a little each round trip while the round trip stands well over the road's own, and grows again
            // (as ever) once it is back. Never below CWND_MIN, as after a loss: in protocols 65-66 it went down to 4,
            // and the UDP side road (which shares the road and fills any queue on it) kept it there, the connection
            // starved to a few KB/s and its pings, hits and orders waiting seconds behind each other.
            if (r > minRtt + Math.max(80, minRtt * 0.5) && now - queueCutAt > Math.max(100, (long) srtt)) {
                queueCutAt = now;
                queueCuts++;
                cwnd = Math.max(CWND_MIN, cwnd * 0.85);
                ssthresh = Math.max(CWND_MIN, (int) cwnd);
            }
        }

        // The round trip plus at least 200 ms (as Linux's TCP: srtt + max(4 x variation, 200 ms)). Until Dec 5 the
        // 200 ms was a floor for the whole, under a 300 ms round trip already: on a steady link the variation is
        // small, and any wobble (a burst of updates ahead in a router) set off timeouts for packets that were only
        // late, sent again by the hundred (Zyrith's log: 31,000 sent again) on a road already busy.
        private long rto() { return srtt < 0 ? 1000 : Math.min(RTO_MAX + (long) srtt, (long) (srtt + Math.max(4 * rttvar, RTO_MIN))); }

        private void cut(long now) {
            if (now - lastCutAt < Math.max(100, (long) (srtt < 0 ? 200 : srtt))) return;
            // A loss with no queue on the way (the round trip at the road's own) is bad luck on a long road, not a
            // full one: sent again, the window kept. Cutting for each (to 70%, floored at 12 segments) held a
            // connection to ~50 KB/s at a 300 ms round trip with 2% loss, and a battle's hits, launches and
            // descriptions backed up behind it for seconds (Dec 5: the round trip to 10 s, missiles that wouldn't
            // fire). A full road shows as a queue first (see the delay cut in acked), and the updates by UDP,
            // the bulk, are paced by the joiner's reports of that queue.
            if (minRtt > 0 && srtt > 0 && srtt < minRtt + Math.max(40, minRtt * 0.25)) { lossesKept++; return; }
            lastCutAt = now;
            lossCuts++;
            // To 70% (as CUBIC, Windows' own TCP), not half: on a long link a lost datagram is more often bad luck
            // than a full road, and halving over and over left a far-away player a trickle.
            ssthresh = Math.max(CWND_MIN, (int) (cwnd * 0.7));
            cwnd = Math.max(CWND_MIN, cwnd * 0.7);
        }

        /** Sends a segment again; 'backOff' (after a timeout): it waits twice as long for its ack next time. */
        private void resend(Seg s, long now, boolean backOff) {
            s.sends++;
            s.sentAt = now;
            s.rto = backOff ? Math.min(Math.max(RTO_MAX, rto()), Math.max(rto(), s.rto * 2)) : rto();
            retransmits++;
            byte[] d = head(DATA, s.seq, s.data.length);
            System.arraycopy(s.data, 0, d, HEAD, s.data.length);
            out(d);
            ackOwed = false;
        }

        /** Sends what may go now: timed-out segments again, new ones while the window allows, an ack owed. Under 'this'. */
        void pump(long now) {
            if (closed) return;
            if (!open) return;
            boolean timedOut = false;
            for (Seg s : inFlight.values()) {
                if (!s.sacked && now - s.sentAt > s.rto) { resend(s, now, true); timedOut = true; }
            }
            if (timedOut) { timeouts++; cut(now); }
            while (!unsent.isEmpty() && inFlight.size() < (int) cwnd) {
                byte[] data = unsent.poll();
                unsentBytes -= data.length;
                unsentAt.poll();
                // (the oldest still waiting; until Dec 5 when the queue last went from empty, so a queue that never
                // emptied read as "waiting 32 s" and every droppable message was skipped as backed up)
                Long next = unsentAt.peek();
                unsentSince = next == null ? 0 : next;
                Seg s = new Seg(nextSeq++, data);
                s.sends = 1;
                s.sentAt = now;
                s.rto = rto();
                inFlight.put(s.seq, s);
                inFlightBytes += data.length;
                byte[] d = head(DATA, s.seq, data.length);
                System.arraycopy(data, 0, d, HEAD, data.length);
                out(d);
                segmentsOut++;
                ackOwed = false;
                notifyAll();
            }
            if (ackOwed || now - lastSentAt > KEEPALIVE_MS) { out(head(ACK, nextSeq, 0)); ackOwed = false; }
            if (now - heardAt > IDLE_MS) { close("nothing heard by UDP for " + (IDLE_MS / 1000) + " s", true); }
        }

        /** Round trip as measured (ms), or -1. */
        int rttMs() { return srtt < 0 ? -1 : (int) srtt; }

        public volatile long timeouts, lossCuts, lossesKept;

        /** For the traffic lines: how this connection is faring. */
        synchronized String describe() {
            return String.format("round trip %d ms (least %d), window %d, %d KB in flight, %d KB waiting%s, %d sent again (%d timed out), %d cuts for loss (%d losses with no queue: window kept), %d for delay",
                    (int) srtt, (int) minRtt, (int) cwnd, inFlightBytes / 1024, unsentBytes / 1024,
                    unsentSince == 0 ? "" : " (" + (System.currentTimeMillis() - unsentSince) + " ms)", retransmits, timeouts, lossCuts, lossesKept, queueCuts);
        }
    }

    // ---- the joiner's end ----

    /** What shares a joiner's connection socket: the UDP side road (see Udp.Client). */
    interface SideRoad {
        void datagram(byte[] b, int len);
        void tick();
    }

    /** Opens a connection to the host by UDP alone. Blocks until it answers (or OPEN_MS passes). */
    static Stream connect(String address, int port) throws IOException {
        InetSocketAddress host = new InetSocketAddress(address, port);
        if (host.isUnresolved()) throw new IOException("unknown host " + address);
        List<InetSocketAddress> one = new ArrayList<InetSocketAddress>();
        one.add(host);
        return connect(one, OPEN_MS, null);
    }

    /** Someone waiting on a connection being opened: told the joiner's own code when known (null: none can be made). */
    public interface Opening { void ownCode(JoinCode code); }

    /**
     * Opens a connection to the host by UDP alone, trying every place it might be at once (a join code's IPv6 and
     * IPv4); the first to answer is the host. Meanwhile asks a STUN server how the internet sees this socket, and
     * tells 'opening' the joiner's own code, for the host to paste if its router won't let us in unasked (see
     * JoinCode). Blocks until the host answers or 'openMs' passes.
     */
    static Stream connect(final List<InetSocketAddress> places, long openMs, final Opening opening) throws IOException {
        if (places.isEmpty()) throw new IOException("nowhere to connect to");
        final DatagramSocket socket = new DatagramSocket();
        socket.setSoTimeout(10);
        long id = Double.doubleToLongBits(Math.random()) ^ (System.nanoTime() * 0x9E3779B97F4A7C15L);
        if (id == MAGIC) id++;
        final Wire wire = new Wire() {
            public void send(byte[] d, SocketAddress to) {
                try { socket.send(new DatagramPacket(d, d.length, to)); NetStats.wireOut(d.length); } catch (IOException e) { /* lost like any datagram */ } catch (RuntimeException e) { /* an address this PC can't send to (IPv6 without IPv6) */ }
            }
        };
        final Stream st = new Stream(id, places.get(0), wire, true) {
            @Override public void close() { super.close(); socket.close(); }
        };
        final JoinCode.Asker stun = opening != null ? new JoinCode.Asker() : null;
        Thread t = new Thread(new Runnable() {
            public void run() {
                byte[] buf = new byte[2048];
                DatagramPacket d = new DatagramPacket(buf, buf.length);
                long lastSyn = 0;
                boolean told = false;
                while (!st.closed) {
                    long now = System.currentTimeMillis();
                    if (!st.open && now - lastSyn >= 250) { lastSyn = now; for (InetSocketAddress p : places) st.sendControlTo(SYN, p); }
                    if (stun != null && !told) {
                        stun.tick(wire);
                        if (stun.done()) {
                            told = true;
                            JoinCode mine = new JoinCode();
                            mine.joiner = true;
                            mine.v6 = JoinCode.ownV6();
                            mine.port = socket.getLocalPort();
                            if (stun.mapped != null) {
                                mine.v4 = new byte[] { stun.mapped[0], stun.mapped[1], stun.mapped[2], stun.mapped[3] };
                                mine.v4port = (stun.mapped[4] & 0xFF) << 8 | (stun.mapped[5] & 0xFF);
                            }
                            if (!mine.empty()) st.ownCode = mine;
                            try { opening.ownCode(mine.empty() ? null : mine); } catch (RuntimeException e) { /* theirs */ }
                        }
                    }
                    try {
                        d.setLength(buf.length);
                        socket.receive(d);
                        int len = d.getLength();
                        NetStats.wireIn(len);
                        if (JoinCode.isStunAnswer(buf, len)) { if (stun != null) stun.answer(buf, len); }
                        else if (ours(buf, len)) { if (getLong(buf, 8) == st.id) st.received(buf, len, d.getSocketAddress()); }
                        else { SideRoad side = st.side; if (side != null) side.datagram(buf, len); }
                    } catch (SocketTimeoutException e) {
                        // time to look at what is due
                    } catch (IOException e) {
                        if (st.closed) return;
                    } catch (RuntimeException e) {
                        // one bad datagram is nothing
                    }
                    synchronized (st) { st.pump(System.currentTimeMillis()); }
                    SideRoad side = st.side;
                    if (side != null) try { side.tick(); } catch (RuntimeException e) { /* its own trouble */ }
                }
                socket.close();
            }
        }, "Wingman-udp-stream");
        t.setDaemon(true);
        t.start();
        long until = System.currentTimeMillis() + openMs;
        synchronized (st) {
            while (!st.open && !st.closed && System.currentTimeMillis() < until) {
                try { st.wait(50); } catch (InterruptedException e) { break; }
            }
            if (!st.open) {
                st.closed = true;
                socket.close();
                throw new IOException("no answer by UDP within " + (openMs / 1000) + " s");
            }
        }
        return st;
    }

    /** Stops a connection being opened (the player gave up waiting): connect() then fails at once. */
    static void giveUp(Stream st) { if (st != null) st.close("given up", false); }

    // ---- the host's end ----

    /** Connections arriving on the host's UDP socket (see Udp.Host), handed out by accept() like a server socket's. */
    static final class Listener implements RawIO.Listener {
        private final Wire wire;
        private final ConcurrentHashMap<Long, Stream> streams = new ConcurrentHashMap<Long, Stream>();
        private final LinkedBlockingQueue<Stream> arrived = new LinkedBlockingQueue<Stream>();
        private volatile boolean closed;
        /** Connections at once, open or opening: more SYNs than this are ignored. */
        static final int MAX_STREAMS = 64;

        /** Asks how the internet sees the host's UDP socket (for its join code). */
        final JoinCode.Asker stun = new JoinCode.Asker();
        /** Joiners' places the host is sending to, so its router lets them in (see JoinCode), and until when. */
        private final ConcurrentHashMap<SocketAddress, Long> punching = new ConcurrentHashMap<SocketAddress, Long>();
        private long punchedAt;

        /** Sends to a joiner's places for 'ms', four times a second, until it is connected. */
        void punch(List<InetSocketAddress> places, long ms) {
            long until = System.currentTimeMillis() + ms;
            for (InetSocketAddress p : places) punching.put(p, until);
        }

        /** True while sending to some joiner's code. */
        boolean punching() { return !punching.isEmpty(); }

        Listener(Wire wire) {
            this.wire = wire;
            Thread t = new Thread(new Runnable() {
                public void run() {
                    while (!closed) {
                        try { Thread.sleep(10); } catch (InterruptedException e) { return; }
                        long now = System.currentTimeMillis();
                        try { stun.tick(Listener.this.wire); } catch (RuntimeException e) { /* no STUN then */ }
                        if (!punching.isEmpty() && now - punchedAt >= 250) {
                            punchedAt = now;
                            byte[] b = new byte[HEAD];
                            putLong(b, 0, MAGIC);
                            b[16] = (byte) PUNCH;
                            for (Iterator<java.util.Map.Entry<SocketAddress, Long>> it = punching.entrySet().iterator(); it.hasNext();) {
                                java.util.Map.Entry<SocketAddress, Long> e = it.next();
                                boolean met = false;
                                for (Stream s : streams.values()) if (e.getKey().equals(s.peer())) met = true;
                                if (met || now > e.getValue()) { it.remove(); continue; }
                                Listener.this.wire.send(b, e.getKey());
                            }
                        }
                        for (Iterator<Stream> it = streams.values().iterator(); it.hasNext();) {
                            Stream s = it.next();
                            synchronized (s) { s.pump(now); }
                            if (s.closed) it.remove();
                        }
                    }
                }
            }, "Wingman-udp-streams");
            t.setDaemon(true);
            t.start();
        }

        /** A datagram that starts with MAGIC. On the UDP socket's thread. */
        void received(byte[] b, int len, SocketAddress from) {
            if (closed) return;
            long id = getLong(b, 8);
            Stream s = streams.get(id);
            if (s == null) {
                if (b[16] != SYN || streams.size() >= MAX_STREAMS) return; // not one of ours: no answer, no work
                s = new Stream(id, from, wire, false);
                s.open = true;
                streams.put(id, s);
                arrived.add(s);
            }
            s.received(b, len, from);
        }

        public RawIO accept() throws IOException {
            while (!closed) {
                try {
                    Stream s = arrived.poll(500, TimeUnit.MILLISECONDS);
                    if (s != null) return s;
                } catch (InterruptedException e) { throw new IOException("interrupted"); }
            }
            throw new IOException("closed");
        }

        public void close() {
            closed = true;
            List<Stream> all = new ArrayList<Stream>(streams.values());
            for (Stream s : all) s.close("the host stopped", true);
            streams.clear();
        }

        public boolean isClosed() { return closed; }
    }
}
