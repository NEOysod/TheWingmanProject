package wingman.net;

import java.io.IOException;
import java.security.GeneralSecurityException;

/**
 * An encrypted connection, over any other (TCP, or UDP alone). Conn runs on this as it would on a bare socket.
 *
 * Opening, before anything else is said (J: joiner, H: host):
 *   J: MAGIC (8), protocol (4), flags (1: 1 = a password is typed in, 2 = came by a join code), number (32), public value (384)
 *   H: 0, number (32), public value (384)          or a refusal: why (1), a figure (4)
 *   J: proof (32)
 *   H: 0, proof (32)                               or a refusal
 * The public values are CPace's (see Crypt): both sides reach the same key only if both know the same password and
 * code. The proofs show that they did, the joiner's first, so a stranger learns nothing before the host has counted
 * the guess. The password itself is never sent. The keys also depend on everything said above, so changing any of
 * it on the way (the flags, say) makes the proofs fail.
 *
 * After that, records: length (2), then that many sealed bytes. Each direction has its own key and counts its
 * records, so one changed, repeated, dropped or moved doesn't open and the connection ends.
 *
 * What it proves: with a password or a join code, that the other side knows it too, so nobody sits in between
 * (verified). With neither, nobody can listen in or change things unnoticed, but someone in control of the road
 * could pose as the host from the start: there is nothing the two could know each other by.
 */
final class SecureIO implements RawIO {
    /** Starts every connection. The first byte is never an older build's (a small frame's length starts with 0). */
    static final long MAGIC = 0x5747_5345_4355_3031L; // "WGSECU01"
    private static final int NUMBER = 32, PROOF = 32;
    private static final int HAS_PASSWORD = 1, BY_CODE = 2;
    private static final int OK = 0, NEEDS_PASSWORD = 1, WAIT = 2, HAS_NONE = 3, WRONG = 4, OTHER_VERSION = 5;
    /** The most data in one record. */
    static final int RECORD = 16 * 1024;
    /** What a record adds. */
    static final int EXTRA = 2 + Crypt.TAG;
    /** How long a joiner waits for the host's side of the opening. */
    static final long OPEN_MS = 10000;

    /** The host said no, or couldn't prove who it is: trying again by itself won't help. */
    static final class Refused extends IOException {
        Refused(String why) { super(why); }
    }
    /** Something answered, but not as this version of Wingman does. */
    static final class NoOpening extends IOException {
        NoOpening(String why) { super(why); }
    }
    /** A record that doesn't open. */
    static final class Damaged extends IOException {
        Damaged() { super("the connection was damaged or tampered with"); }
    }

    /** What the host asks of whoever connects. Called on the connection's own thread. */
    interface Gate {
        /** The join password, or "". */
        String password();
        /** The secret in this host's join codes. */
        byte[] codeSecret();
        /** Seconds this PC must still wait after wrong passwords, or 0. */
        int mustWait(String remote);
        /** This PC tried to come in and couldn't: a wrong password (or code), or none given. */
        void wrong(String remote, boolean noneGiven);
        void right(String remote);
    }

    private final RawIO raw;
    private final Gate gate;     // the host's end only
    private final boolean countWire;

    private volatile Crypt.Sealer sealer, opener;
    private volatile boolean open, dead;
    private long sent, got;
    /** For this connection's UDP side road, and the number its datagrams are known by. */
    private volatile Crypt.Datagrams datagrams;
    private volatile long token;
    /** Both sides proved they know the same password or code. */
    private volatile boolean verified;

    private SecureIO(RawIO raw, Gate gate) {
        this.raw = raw;
        this.gate = gate;
        this.countWire = !(raw instanceof ReliableUdp.Stream); // (that one counts its own datagrams)
    }

    /** The host's end. The opening is done by whoever reads first (Conn's reader thread), never by the caller. */
    static SecureIO host(RawIO raw, Gate gate) { return new SecureIO(raw, gate); }

    /** The joiner's end: goes through the opening now. Blocks; closes the connection if it fails. */
    static SecureIO join(final RawIO raw, String password, byte[] code) throws IOException {
        final SecureIO s = new SecureIO(raw, null);
        final boolean[] late = new boolean[1];
        Thread limit = new Thread(new Runnable() {
            public void run() {
                try { Thread.sleep(OPEN_MS); } catch (InterruptedException e) { return; }
                synchronized (late) { if (s.open) return; late[0] = true; }
                raw.close();
            }
        }, "Wingman-secure-limit");
        limit.setDaemon(true);
        limit.start();
        boolean done = false;
        try {
            s.openAsJoiner(password == null ? "" : password.trim(), code);
            synchronized (late) { if (late[0]) throw new IOException("closed"); s.open = true; }
            done = true;
            return s;
        } catch (Refused e) {
            throw e;
        } catch (GeneralSecurityException e) {
            throw new NoOpening("the encrypted connection could not be set up (" + e.getMessage() + ")");
        } catch (IOException e) {
            if (late[0]) throw new NoOpening("it did not answer within " + OPEN_MS / 1000 + " seconds");
            throw new NoOpening("it hung up before the connection was set up. If this keeps happening, check that you both have the same version of Wingman");
        } finally {
            limit.interrupt();
            if (!done) s.close();
        }
    }

    // ---- the opening ----

    private static byte[] known(String password, byte[] code) throws GeneralSecurityException {
        byte[] utf = password.getBytes(java.nio.charset.Charset.forName("UTF-8"));
        return Crypt.hash(utf, code == null ? new byte[0] : code);
    }

    private void openAsJoiner(String password, byte[] code) throws IOException, GeneralSecurityException {
        byte[] number = Crypt.random(NUMBER);
        Crypt.Agree mine = new Crypt.Agree(known(password, code), number);
        byte[] first = new byte[8 + 4 + 1 + NUMBER + Crypt.PUBLIC];
        ReliableUdp.putLong(first, 0, MAGIC);
        ReliableUdp.putInt(first, 8, Msg.PROTOCOL_VERSION);
        first[12] = (byte) ((password.isEmpty() ? 0 : HAS_PASSWORD) | (code == null ? 0 : BY_CODE));
        System.arraycopy(number, 0, first, 13, NUMBER);
        System.arraycopy(mine.mine, 0, first, 13 + NUMBER, Crypt.PUBLIC);
        put(first);

        answer(password, code);
        byte[] second = take(NUMBER + Crypt.PUBLIC);
        byte[] master = master(mine.with(java.util.Arrays.copyOfRange(second, NUMBER, second.length)), first, second);
        put(Crypt.expand(master, "joiner's proof", PROOF));

        answer(password, code);
        if (!Crypt.same(take(PROOF), Crypt.expand(master, "host's proof", PROOF)))
            throw new Refused("it could not prove that it is your host, so nothing was sent to it. Someone may be in between.");
        keys(master, "joiner to host", "host to joiner");
        verified = !password.isEmpty() || code != null;
    }

    /** Reads the host's yes, or throws its no in plain words. */
    private void answer(String password, byte[] code) throws IOException {
        int a = take(1)[0];
        if (a == OK) return;
        int figure = ReliableUdp.getInt(take(4), 0);
        switch (a) {
            case NEEDS_PASSWORD: throw new Refused("This game needs a password. Type it into the password box and connect again.");
            case WAIT: throw new Refused("Too many wrong passwords. Wait " + Math.max(1, Math.min(3600, figure)) + " seconds and try again.");
            case HAS_NONE: throw new Refused("This game has no password, but you typed one. If your host says that's right, empty the password box and connect again.");
            case WRONG: throw new Refused(code == null && password.isEmpty() ? "what was sent changed on the way. Someone may be in between."
                    : code == null ? "Wrong password." : password.isEmpty() ? "That join code isn't this host's any more. Ask for a new one."
                    : "Wrong password, or an old join code. Check both with the host.");
            case OTHER_VERSION: throw new Refused(versions(figure, Msg.PROTOCOL_VERSION));
            default: throw new NoOpening("unknown answer " + a);
        }
    }

    static String versions(int host, int joiner) {
        return "Version mismatch: host has protocol " + host + ", you have " + joiner + ". Both players need the same mod version.";
    }

    private void openAsHost() throws IOException, GeneralSecurityException {
        byte[] start = take(8);
        if (start[0] == 0 && start[4] == Msg.HELLO) { olderBuild(start); throw new IOException("an older build"); }
        if (ReliableUdp.getLong(start, 0) != MAGIC) throw new IOException("not a Wingman connection");
        byte[] rest = take(4 + 1 + NUMBER + Crypt.PUBLIC), first = new byte[8 + rest.length];
        System.arraycopy(start, 0, first, 0, 8);
        System.arraycopy(rest, 0, first, 8, rest.length);
        if (ReliableUdp.getInt(first, 8) != Msg.PROTOCOL_VERSION) no(OTHER_VERSION, Msg.PROTOCOL_VERSION);
        String remote = raw.remote(), password = gate.password();
        boolean typed = (first[12] & HAS_PASSWORD) != 0, byCode = (first[12] & BY_CODE) != 0;
        if (!password.isEmpty() && !typed) { gate.wrong(remote, true); no(NEEDS_PASSWORD, 0); }
        if (password.isEmpty() && typed) no(HAS_NONE, 0);
        boolean asks = !password.isEmpty() || byCode;
        int waits = asks ? gate.mustWait(remote) : 0;
        if (waits > 0) no(WAIT, waits);

        byte[] number = java.util.Arrays.copyOfRange(first, 13, 13 + NUMBER);
        Crypt.Agree mine = new Crypt.Agree(known(password, byCode ? gate.codeSecret() : null), number);
        byte[] shared = mine.with(java.util.Arrays.copyOfRange(first, 13 + NUMBER, first.length));
        byte[] second = new byte[NUMBER + Crypt.PUBLIC];
        System.arraycopy(Crypt.random(NUMBER), 0, second, 0, NUMBER);
        System.arraycopy(mine.mine, 0, second, NUMBER, Crypt.PUBLIC);
        put(join(new byte[] { OK }, second));

        byte[] master = master(shared, first, second), proof = take(PROOF);
        int wait = 0;
        boolean right = false;
        synchronized (gate) { // one guess at a time: several at once must not all slip in before the first is counted
            if (asks) wait = gate.mustWait(remote);
            if (wait <= 0) {
                right = Crypt.same(proof, Crypt.expand(master, "joiner's proof", PROOF));
                if (asks && right) gate.right(remote);
                else if (asks) gate.wrong(remote, false);
            }
        }
        if (wait > 0) no(WAIT, wait);
        if (!right) no(WRONG, 0);
        put(join(new byte[] { OK }, Crypt.expand(master, "host's proof", PROOF)));
        keys(master, "host to joiner", "joiner to host");
        verified = asks;
        synchronized (this) { open = true; notifyAll(); }
    }

    /** Turns the other side away with a reason it can show. Always throws. */
    private void no(int why, int figure) throws IOException {
        byte[] b = new byte[5];
        b[0] = (byte) why;
        ReliableUdp.putInt(b, 1, figure);
        put(b);
        linger();
        throw new IOException("refused");
    }

    /**
     * Waits for the other side to read the last word and hang up, as closing first could lose it. One that doesn't is
     * cut off like any silent stranger (HostSession's 5 s), and can't keep us here by talking.
     */
    private void linger() {
        try { for (int n = 0, r; n < 64 * 1024 && (r = raw.read(in, 0, in.length)) >= 0; n += Math.max(r, 1)) { /* not of interest */ } }
        catch (IOException e) { /* gone */ }
    }

    /** A joiner on a build from before encryption: told so in the way it understands. */
    private void olderBuild(byte[] start) throws IOException {
        int len = ReliableUdp.getInt(start, 0);
        if (len < 5 || len > HostSession.STRANGER_MAX_FRAME) return;
        byte[] rest = take(len + 4 - 8); // (the whole hello: closing with some of it unread would lose our answer)
        int theirs = (start[5] & 0xFF) << 24 | (start[6] & 0xFF) << 16 | (start[7] & 0xFF) << 8 | (rest[0] & 0xFF);
        byte[] why = Msg.utf(versions(Msg.PROTOCOL_VERSION, theirs)), b = new byte[5 + why.length];
        ReliableUdp.putInt(b, 0, why.length + 1);
        b[4] = Msg.REJECT;
        System.arraycopy(why, 0, b, 5, why.length);
        put(b);
        linger();
    }

    private static byte[] join(byte[] a, byte[] b) {
        byte[] c = java.util.Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, c, a.length, b.length);
        return c;
    }

    /** The one key everything else comes from: the shared number, tied to every byte both sides said. */
    private static byte[] master(byte[] shared, byte[] first, byte[] second) throws GeneralSecurityException {
        return Crypt.hmac(Crypt.hash(Crypt.ascii("Wingman connection"), first, second), shared);
    }

    private void keys(byte[] master, String sends, String reads) throws GeneralSecurityException {
        sealer = Crypt.Sealer.sealing(master, sends);
        opener = Crypt.Sealer.opening(master, reads);
        datagrams = new Crypt.Datagrams(master, sends + " by UDP", reads + " by UDP");
        token = ReliableUdp.getLong(Crypt.expand(master, "UDP token", 8), 0);
    }

    private void put(byte[] b) throws IOException { raw.write(b, 0, b.length); if (countWire) NetStats.wireOut(b.length); }

    // ---- reading (Conn's reader thread) ----

    private final byte[] in = new byte[RECORD + EXTRA];
    private int inAt, inEnd;
    private final byte[] plain = new byte[RECORD];
    private int plainAt, plainEnd;

    /** Makes sure at least n unread bytes are in 'in'. */
    private void need(int n) throws IOException {
        if (inEnd - inAt >= n) return;
        if (inAt > 0) { System.arraycopy(in, inAt, in, 0, inEnd - inAt); inEnd -= inAt; inAt = 0; }
        while (inEnd < n) {
            int r = raw.read(in, inEnd, in.length - inEnd);
            if (r < 0) throw new IOException("closed");
            inEnd += r;
        }
    }

    private byte[] take(int n) throws IOException {
        byte[] b = new byte[n];
        for (int at = 0; at < n; ) {
            int part = Math.min(n - at, in.length);
            need(part);
            System.arraycopy(in, inAt, b, at, part);
            inAt += part;
            at += part;
        }
        return b;
    }

    public int read(byte[] b, int off, int len) throws IOException {
        if (!open) {
            try {
                if (gate == null || dead) throw new IOException("closed");
                openAsHost();
            } catch (IOException e) {
                close();
                throw e;
            } catch (Throwable t) { // bad numbers from a stranger, or the game refusing a class
                close();
                throw new IOException("the encrypted connection could not be set up (" + t + ")");
            }
        }
        while (plainAt == plainEnd) {
            need(2);
            int n = (in[inAt] & 0xFF) << 8 | (in[inAt + 1] & 0xFF);
            if (n <= Crypt.TAG || n > RECORD + Crypt.TAG) throw new Damaged();
            need(2 + n);
            try { plainEnd = opener.run(got++, in, inAt + 2, n, plain, 0); } catch (GeneralSecurityException e) { throw new Damaged(); }
            inAt += 2 + n;
            plainAt = 0;
            if (countWire) NetStats.wireIn(EXTRA);
        }
        int n = Math.min(len, plainEnd - plainAt);
        System.arraycopy(plain, plainAt, b, off, n);
        plainAt += n;
        return n;
    }

    // ---- writing (Conn's writer thread) ----

    private final byte[] out = new byte[RECORD + EXTRA];

    public void write(byte[] b, int off, int len) throws IOException {
        if (!open) synchronized (this) {
            while (!open && !dead) {
                try { wait(1000); } catch (InterruptedException e) { throw new IOException("interrupted"); }
            }
            if (!open) throw new IOException("closed");
        }
        for (int at = 0; at < len; at += RECORD) {
            int n = Math.min(RECORD, len - at), s;
            try { s = sealer.run(sent++, b, off + at, n, out, 2); } catch (GeneralSecurityException e) { throw new IOException("could not encrypt: " + e); }
            out[0] = (byte) (s >>> 8);
            out[1] = (byte) s;
            raw.write(out, 0, 2 + s); // (one write, so a small message stays one packet)
            if (countWire) NetStats.wireOut(EXTRA);
        }
    }

    public void close() {
        synchronized (this) { dead = true; notifyAll(); }
        raw.close();
    }

    public String remote() { return raw.remote(); }

    // ---- for Conn ----

    RawIO under() { return raw; }
    boolean verified() { return open && verified; }
    Crypt.Datagrams datagrams() { return datagrams; }
    long token() { return token; }
}
