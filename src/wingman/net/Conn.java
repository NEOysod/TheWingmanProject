package wingman.net;

import java.io.IOException;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * One TCP connection. A reader thread fills the inbox and a writer thread drains the outbox,
 * so the game thread never blocks on the network: it only calls send() and poll().
 */
public final class Conn {
    public static final class Packet {
        public final byte type;
        public final byte[] data;
        /** When it was queued (ms). */
        final long at = System.currentTimeMillis();
        Packet(byte type, byte[] data) { this.type = type; this.data = data; }
    }

    /** A message that did not come over this connection (an update that arrived by UDP), in the same wrapping. */
    public static Packet packet(byte type, byte[] data) { return new Packet(type, data); }

    /** Sees chosen messages as they arrive, on the network thread, before the game does. Returns true to keep one from the game. */
    public interface Tap { boolean take(byte type, byte[] data); }
    private volatile Tap tap;
    public void tap(Tap t) { tap = t; }

    private static final int MAX_FRAME = 4 * 1024 * 1024;
    /** Reliable messages waiting to go out. A link this far behind is not coming back; cut it rather than fill memory. */
    private static final int MAX_OUTBOX = 20000;
    private volatile int maxFrame = MAX_FRAME;
    /** 0 = no limit. Otherwise more messages than this in one second closes the link (a joiner sends about 30). */
    private volatile int maxPerSecond;
    private volatile long lastHeardAt = System.currentTimeMillis();
    private static final int MAX_INBOX = 4000;
    /** A link counts as backed up when the oldest message waiting to go out has waited this long (ms). */
    private static final long BACKED_UP_MS = 150;
    private volatile long writeStartedAt;

    private final RawIO io;
    /** What io runs on: the bare connection under the encryption, or io itself (tests). */
    private final RawIO under;
    private final ConcurrentLinkedQueue<Packet> inbox = new ConcurrentLinkedQueue<Packet>();
    private final AtomicInteger inboxSize = new AtomicInteger();
    private final LinkedBlockingQueue<Packet> outbox = new LinkedBlockingQueue<Packet>();
    private volatile boolean closed;
    private volatile String closeReason = "";
    public final long openedAt = System.currentTimeMillis();

    // reader-thread buffer
    private final byte[] rbuf = new byte[65536];
    private int rpos, rlim;

    /** Connect to a host that has no password, encrypted. Blocks; call from a background thread. */
    public static Conn open(String address, int port) throws IOException { return open(address, port, "", null); }

    /**
     * Connect to a host, encrypted (see SecureIO). Blocks; call from a background thread.
     * @param password the host's join password, or ""; @param code the secret in its join code, or null.
     */
    public static Conn open(String address, int port, String password, byte[] code) throws IOException {
        return secure(Transport.connect(address, port), password, code);
    }

    /** Connect to a host by UDP alone (see ReliableUdp), for tunnels that pass nothing else. Blocks. */
    public static Conn openUdp(String address, int port, String password, byte[] code) throws IOException {
        if (!Udp.available()) throw new IOException("the game does not allow UDP sockets");
        return secure(ReliableUdp.connect(address, port), password, code);
    }

    /** The joiner's end of an encrypted connection over a bare one. */
    static Conn secure(RawIO bare, String password, byte[] code) throws IOException { return new Conn(SecureIO.join(bare, password, code)); }

    /** Both sides proved they know the same password or join code: nobody sits in between. */
    public boolean verified() { return io instanceof SecureIO && ((SecureIO) io).verified(); }

    /** Seals and opens this connection's UDP datagrams (null before it is set up, or in tests without encryption). */
    Crypt.Datagrams datagramSeal() { return io instanceof SecureIO ? ((SecureIO) io).datagrams() : null; }

    /** The number its datagrams start with. */
    long datagramToken() { return io instanceof SecureIO ? ((SecureIO) io).token() : 0L; }

    /** True if this connection runs on UDP alone. */
    /** Bytes sent so far on a UDP-only connection's stream (0 on TCP, which goes its own way). */
    public long streamBytesOut() { return under instanceof ReliableUdp.Stream ? ((ReliableUdp.Stream) under).bytesOut : 0L; }

    /** A received message to the tap, else the game's inbox (the reader thread, or the UDP side road's). */
    private void hand(byte type, byte[] data) {
        Tap t = tap;
        if (t != null) {
            boolean taken = false;
            try { taken = t.take(type, data); } catch (Throwable ignored) { /* the game gets it instead */ }
            if (taken) return;
        }
        if (inboxSize.get() >= MAX_INBOX) { // nobody is reading: drop the oldest
            if (inbox.poll() != null) { inboxSize.decrementAndGet(); dropped.incrementAndGet(); }
        }
        inbox.add(new Packet(type, data));
        inboxSize.incrementAndGet();
    }

    /** A message that came by the UDP side road (Udp EXTRA): read as if it had come on this connection. */
    void deliver(byte type, byte[] data) {
        if (closed) return;
        NetStats.received(type, data.length);
        hand(type, data);
    }

    /** How long the oldest message has waited to get out (ms): in our queue, in a write, or in the UDP stream. */
    public int waitingMs() {
        long now = System.currentTimeMillis(), w = 0;
        Packet head = outbox.peek();
        if (head != null) w = Math.max(w, now - head.at);
        long stuck = writeStartedAt;
        if (stuck != 0) w = Math.max(w, now - stuck);
        if (datagrams) w = Math.max(w, ((ReliableUdp.Stream) under).waitingMs(now));
        return (int) Math.min(Integer.MAX_VALUE, w);
    }

    /** On a connection by UDP alone, how its stream is faring (see ReliableUdp.Stream.describe); else null. */
    public String describeStream() { return under instanceof ReliableUdp.Stream ? ((ReliableUdp.Stream) under).describe() : null; }

    public boolean udpOnly() { return under instanceof ReliableUdp.Stream; }

    /** For tests: the connection by UDP alone this runs on, or null. */
    public Object udpStreamForTest() { return udpStream(); }

    /** The connection by UDP alone this runs on, or null. */
    ReliableUdp.Stream udpStream() { return under instanceof ReliableUdp.Stream ? (ReliableUdp.Stream) under : null; }

    /**
     * Runs on UDP alone: its datagrams are counted on the wire where they go out and come in (with their heads and
     * any sent again), so not here as well. (Until Dec 4 counted twice: a joiner's log showed twice the real traffic.)
     */
    private final boolean datagrams;

    Conn(RawIO rawIo) { this(rawIo, MAX_FRAME, 0); }

    /**
     * A link whose limits hold from its very first byte (for connections from players the host doesn't know
     * yet: limits set later would leave a moment in which a stranger could announce a 4 MB message).
     */
    Conn(RawIO rawIo, int maxFrameBytes, int maxMessagesPerSecond) {
        this.io = rawIo;
        this.under = rawIo instanceof SecureIO ? ((SecureIO) rawIo).under() : rawIo;
        this.datagrams = under instanceof ReliableUdp.Stream;
        this.maxFrame = maxFrameBytes;
        this.maxPerSecond = maxMessagesPerSecond;

        Thread reader = new Thread(new Runnable() {
            public void run() {
                try {
                    byte[] head = new byte[5];
                    while (!closed) {
                        readFully(head, 5);
                        int len = ((head[0] & 0xFF) << 24) | ((head[1] & 0xFF) << 16) | ((head[2] & 0xFF) << 8) | (head[3] & 0xFF);
                        if (len < 1 || len > maxFrame) throw new IOException("bad frame length " + len);
                        byte[] data = new byte[len - 1];
                        readFully(data, data.length);
                        long now = System.currentTimeMillis();
                        lastHeardAt = now;
                        heardFrames = true;
                        if (head[4] == Msg.PING) continue; // only proves the other side is alive
                        if (head[4] == Msg.ECHO) { // answered here, at once, so the round trip is the link's alone
                            if (data.length == 8 && !closed) outbox.add(new Packet(Msg.ECHO_BACK, data));
                            continue;
                        }
                        if (head[4] == Msg.ECHO_BACK) {
                            if (data.length == 8) heardEcho(now, data);
                            continue;
                        }
                        if (head[4] == Msg.ZIP_OK) { // the other side can read a compressed stream: send it one
                            if (compression && Zip.available() && !zipOffered) { zipOffered = true; outbox.add(new Packet(Msg.ZIP_ON, Msg.EMPTY)); }
                            continue;
                        }
                        if (head[4] == Msg.ZIP_ON) { // everything after this message is compressed
                            if (inflater != null) throw new IOException("compression switched on twice");
                            // Guard rail: only once this side has offered it. A stranger can't make the host
                            // unpack anything before it has said hello and been let in.
                            if (!zipInvited) throw new IOException("sent a compressed stream without being asked");
                            if (!Zip.available()) throw new IOException("sent a compressed stream without being asked");
                            Zip.Unpacker u = new Zip.Unpacker();
                            byte[] rest = new byte[rlim - rpos];
                            System.arraycopy(rbuf, rpos, rest, 0, rest.length);
                            u.input(rest, rest.length);
                            inflater = u;
                            rpos = rlim = 0;
                            continue;
                        }
                        if (maxPerSecond > 0) {
                            if (now - windowStart >= 1000) { windowStart = now; windowCount = 0; }
                            if (++windowCount > maxPerSecond) throw new IOException("too many messages");
                        }
                        NetStats.received(head[4], 5 + data.length);
                        hand(head[4], data);
                    }
                } catch (SecureIO.Damaged e) {
                    close(e.getMessage());
                } catch (IOException e) {
                    close("connection lost");
                } catch (RuntimeException e) {
                    close("connection error: " + e);
                }
            }
        }, "Wingman-reader");
        reader.setDaemon(true);
        reader.start();

        Thread writer = new Thread(new Runnable() {
            public void run() {
                try {
                    while (!closed) {
                        Packet p = outbox.poll(250, TimeUnit.MILLISECONDS);
                        if (p == null) {
                            // Nothing to say for a second: say so, so the other side can tell a quiet link from
                            // a dead one. Done here, on the network thread, because the game thread stops
                            // running our code while the game is loading.
                            if (System.currentTimeMillis() - lastWroteAt < 1000 && !echoDue()) continue;
                            p = echoDue() ? echo() : new Packet(Msg.PING, Msg.EMPTY);
                        }
                        Packet then = null;
                        if (p.type != Msg.ECHO && echoDue()) { then = p; p = echo(); } // the echo goes first; nothing is reordered
                        lastWroteAt = System.currentTimeMillis();
                        writeStartedAt = lastWroteAt;
                        // Everything that is waiting goes out in one write. A burst of small messages (a salvo
                        // of missile launches, say) then travels as a few full packets instead of one tiny
                        // packet each, which is less overhead and less for a slow link to choke on.
                        int used = 0;
                        while (p != null) {
                            int size = 5 + p.data.length;
                            if (size > wbuf.length) { // too big to share a write: send what is gathered, then this alone
                                if (used > 0) { emit(wbuf, used); used = 0; }
                                byte[] big = new byte[size];
                                frame(big, 0, p);
                                emit(big, size);
                            } else {
                                if (used + size > wbuf.length) { emit(wbuf, used); used = 0; }
                                frame(wbuf, used, p);
                                used += size;
                            }
                            NetStats.sent(p.type, size);
                            if (p.type == Msg.ZIP_ON) { // this message itself goes plain; everything after it is compressed
                                emit(wbuf, used);
                                used = 0;
                                deflater = new Zip.Packer();
                            }
                            if (then != null) { p = then; then = null; }
                            else p = outbox.poll();
                        }
                        if (used > 0) emit(wbuf, used);
                        writeStartedAt = 0;
                    }
                } catch (IOException e) {
                    close("connection lost");
                } catch (InterruptedException e) {
                    close("interrupted");
                } catch (RuntimeException e) {
                    close("connection error: " + e);
                }
            }
        }, "Wingman-writer");
        writer.setDaemon(true);
        writer.start();
    }

    private void readFully(byte[] dst, int len) throws IOException {
        int got = 0;
        while (got < len) {
            if (rpos == rlim) {
                int n;
                if (inflater == null) {
                    n = io.read(rbuf, 0, rbuf.length);
                    if (n < 0) throw new IOException("closed");
                    if (!datagrams) NetStats.wireIn(n);
                } else {
                    n = 0;
                    while (n == 0) {
                        if (inflater.needsInput()) {
                            int c = io.read(zin, 0, zin.length);
                            if (c < 0) throw new IOException("closed");
                            if (!datagrams) NetStats.wireIn(c);
                            inflater.input(zin, c);
                        }
                        n = inflater.output(rbuf);
                    }
                }
                rpos = 0;
                rlim = n;
                continue;
            }
            int take = Math.min(len - got, rlim - rpos);
            System.arraycopy(rbuf, rpos, dst, got, take);
            rpos += take;
            got += take;
        }
    }

    private long windowStart, windowCount, lastWroteAt;
    private final byte[] wbuf = new byte[32 * 1024]; // writer-thread buffer
    private final AtomicInteger dropped = new AtomicInteger();

    // Compression of the whole stream, each direction by itself. A side that can read a compressed stream says
    // so (ZIP_OK); the other then sends ZIP_ON and compresses everything after it. Because it is one continuous
    // stream, each message is compressed knowing all that went before, which is what makes it worthwhile for
    // messages as small and as alike as these.
    /** Off: this side neither offers nor uses compression (for comparing, or if it ever causes trouble). */
    public static volatile boolean compression = true;
    /** Off: UDP is neither offered nor used for updates and controls; everything travels by this connection. */
    public static volatile boolean udp = true;
    private volatile boolean zipOffered;
    /** This side has said it can read a compressed stream (ZIP_OK sent); before that, ZIP_ON is refused. */
    private volatile boolean zipInvited;
    private volatile Zip.Packer deflater;   // used by the writer thread only
    private volatile Zip.Unpacker inflater; // used by the reader thread only
    private final byte[] zout = new byte[16 * 1024], zin = new byte[16 * 1024];

    /** Tell the other side it may send us a compressed stream. Call once the hello has gone out. */
    public void offerCompression() {
        if (closed || !compression || !Zip.available()) return;
        zipInvited = true;
        outbox.add(new Packet(Msg.ZIP_OK, Msg.EMPTY));
    }

    /** What this link is doing about compression, for the log. */
    public String compressionState() {
        return Zip.refused() ? "not available (refused by the game)" : !compression ? "switched off"
                : (deflater != null ? "sending compressed" : "sending plain") + ", " + (inflater != null ? "receiving compressed" : "receiving plain");
    }

    private void emit(byte[] b, int len) throws IOException {
        if (len <= 0) return;
        if (deflater == null) { io.write(b, 0, len); if (!datagrams) NetStats.wireOut(len); return; }
        deflater.input(b, len);
        int n;
        do {
            n = deflater.output(zout);
            if (n > 0) { io.write(zout, 0, n); if (!datagrams) NetStats.wireOut(n); }
        } while (n == zout.length);
    }

    private static void frame(byte[] dst, int at, Packet p) {
        int len = p.data.length + 1;
        dst[at] = (byte) (len >>> 24);
        dst[at + 1] = (byte) (len >>> 16);
        dst[at + 2] = (byte) (len >>> 8);
        dst[at + 3] = (byte) len;
        dst[at + 4] = p.type;
        System.arraycopy(p.data, 0, dst, at + 5, p.data.length);
    }

    /**
     * How many received messages were thrown away since the last call because nobody was reading (a long
     * freeze on the game's side). Some of them may have been ones that mattered; the caller should ask for a
     * fresh picture.
     */
    public int takeDropped() { return dropped.getAndSet(0); }

    // ---- the round trip: an echo every 2 s once measuring is on, answered by the other side's network thread ----
    private volatile boolean measuring;
    private volatile long echoSentAt, echoBackAt;
    private volatile int rtt = -1, worst = -1;
    private final int[] recent = new int[10]; // the last few round trips (10 s), for spikes
    private int recentAt;

    /** Start measuring the round trip to the other side (after the hello: a stranger is never echoed to). */
    public void measureLatency() { measuring = true; }

    private boolean echoDue() { return measuring && System.currentTimeMillis() - echoSentAt >= 1000; } // (once a second: how a filling link is seen, LinkWatch)

    private Packet echo() {
        long now = System.currentTimeMillis();
        echoSentAt = now;
        byte[] b = new byte[8];
        for (int i = 0; i < 8; i++) b[i] = (byte) (now >>> (56 - 8 * i));
        return new Packet(Msg.ECHO, b);
    }

    private void heardEcho(long now, byte[] b) {
        long sent = 0;
        for (int i = 0; i < 8; i++) sent = (sent << 8) | (b[i] & 0xFF);
        long ms = now - sent;
        if (ms < 0 || ms > 60000) return; // not ours
        int m = (int) ms;
        synchronized (recent) {
            recent[recentAt++ % recent.length] = m;
            int w = 0;
            for (int i = 0; i < Math.min(recentAt, recent.length); i++) w = Math.max(w, recent[i]);
            worst = w;
        }
        echoBackAt = now;
        rtt = rtt < 0 ? m : Math.round(rtt * 0.7f + m * 0.3f);
    }

    /** The round trip to the other side (ms, smoothed), or -1 before the first echo came back. */
    public int rttMs() {
        int r = rtt;
        // An echo long overdue counts as that long: a link that has stalled shows it before the next one is back.
        long since = measuring && r >= 0 ? System.currentTimeMillis() - echoBackAt : 0;
        return since > 4500 ? (int) Math.min(60000, Math.max(r, since - 2000)) : r;
    }

    /** The worst round trip of the last ten seconds (ms), or -1. */
    public int worstRecentMs() { return worst; }

    /** How long since anything at all (keep-alives included) arrived from the other side. */
    public long idleMillis() { return System.currentTimeMillis() - lastHeardAt; }

    /** True once at least one whole message (keep-alives included) has arrived. */
    public boolean heardAnything() { return heardFrames; }
    private volatile boolean heardFrames;

    /** For connections from players the host doesn't know yet: small messages only, and not many of them. */
    public void restrict(int maxFrameBytes, int maxMessagesPerSecond) {
        maxFrame = maxFrameBytes;
        maxPerSecond = maxMessagesPerSecond;
    }

    /** Queue a message that must arrive. */
    public void send(byte type, byte[] data) {
        if (closed) return;
        if (outbox.size() > MAX_OUTBOX) { close("too far behind"); return; }
        outbox.add(new Packet(type, data));
    }

    /** Queue a message that may be skipped if the link is backed up (snapshots, inputs). */
    public boolean sendDroppable(byte type, byte[] data) {
        if (closed) return false;
        // Backed up means messages are not getting out, not that many were queued at once: a salvo of forty
        // missile launches in one frame is forty messages waiting for a few milliseconds, and that is fine.
        long now = System.currentTimeMillis();
        Packet head = outbox.peek();
        long stuck = writeStartedAt;
        if ((head != null && now - head.at > BACKED_UP_MS) || (stuck != 0 && now - stuck > BACKED_UP_MS) || outbox.size() > 5000
                || (datagrams && ((ReliableUdp.Stream) under).waitingMs(now) > BACKED_UP_MS)) {
            NetStats.skipped();
            return false;
        }
        outbox.add(new Packet(type, data));
        return true;
    }

    /** Next received message, or null. Call from the game thread. */
    public Packet poll() {
        Packet p = inbox.poll();
        if (p != null) inboxSize.decrementAndGet();
        return p;
    }

    /** Messages waiting to go out: something big is fed in as this empties, so what matters more never waits long behind it. */
    public int queued() { return outbox.size(); }

    public boolean isClosed() { return closed; }
    public String getCloseReason() { return closeReason; }
    public String getRemote() { return io.remote(); }

    public void close(String why) {
        if (closed) return;
        closeReason = why;
        closed = true;
        io.close();
    }
}
