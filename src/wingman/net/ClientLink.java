package wingman.net;

import java.io.IOException;

/**
 * The joining player's connection to the host. Like HostSession it outlives a single battle,
 * so restarting the join mission reuses the same connection.
 */
public final class ClientLink {
    public enum State { IDLE, CONNECTING, CONNECTED, FAILED }

    private static final ClientLink INSTANCE = new ClientLink();
    public static ClientLink get() { return INSTANCE; }

    private volatile State state = State.IDLE;
    private volatile Conn conn;
    private volatile String error = "";

    private ClientLink() {}

    /**
     * Connect by UDP alone, without trying TCP first (WingmanConfig.connectUdpOnly). Either way, when TCP can't
     * reach the host, UDP alone is tried next: a host behind a tunnel that passes only UDP (playit.gg's free tier).
     */
    public static volatile boolean udpOnly;
    /** How the connection was made, for the form and the log: "TCP" or "UDP only". */
    public volatile String how = "";
    /**
     * Joining by a host's code (see JoinCode) whose router doesn't let us in unasked: our own code, for the host to
     * paste into its lobby; null when not needed (or not known yet). Shown on the join form while it waits.
     */
    public volatile String ownCode;
    /** Why no code of our own could be made, if so (shown instead of the code). */
    public volatile String ownCodeProblem;
    /** How long a connection by code waits for the host to paste our code (ms). */
    static final long CODE_WAIT_MS = 180000;
    private volatile Thread connecting;

    public State getState() {
        Conn c = conn;
        if (state == State.CONNECTED && c != null && !c.isClosed() && c.idleMillis() > HostSession.LINK_TIMEOUT_MS) {
            c.close("the host stopped responding");
        }
        if (state == State.CONNECTED && (c == null || c.isClosed())) {
            state = State.FAILED;
            error = c == null ? "connection lost" : c.getCloseReason();
        }
        return state;
    }

    public String getError() { return error; }

    /** The host's Wingman build, as it said (empty: not said, an older host). */
    public volatile String hostBuild = "";

    /** For the log: the host's build against ours. */
    public String describeBuilds() {
        String h = hostBuild, o = Msg.ownBuild;
        if (h.isEmpty()) return "the host's Wingman build: not said (older than Dec 5 afternoon)";
        return "the host's Wingman build: " + h + (h.equals(o) ? " (the same as this one)" : h.compareTo(o) < 0 ? " (OLDER than this one, " + o + ")" : " (newer than this one, " + o + ")");
    }

    /** What the last connecting tried, step by step, for the log (no addresses: what kind, and how it went). */
    private final StringBuilder trail = new StringBuilder();
    private synchronized void step(String what) { if (trail.length() < 2000) trail.append(trail.length() == 0 ? "" : "; ").append(what); }
    /** The steps of the last connecting (and clears them). */
    public synchronized String takeTrail() { String t = trail.toString(); trail.setLength(0); return t; }

    /** Why the host refused or removed us, if it said so on this connection (a full game, a password, a kick); else null. */
    public volatile String refused;

    /** Our own round trip to the host (ms), or -1. */
    public int rttMs() { Conn c = conn; return c == null || c.isClosed() ? -1 : c.rttMs(); }

    /** The worst round trip of the last ten seconds (ms), or -1. */
    public int worstRecentMs() { Conn c = conn; return c == null || c.isClosed() ? -1 : c.worstRecentMs(); }

    /** Say something in the co-op chat. False if not connected. */
    public boolean chat(String text) {
        Conn c = conn;
        text = ChatLog.clean(text);
        if (c == null || c.isClosed() || text.isEmpty()) return false;
        c.send(Msg.CHAT, Msg.utf(text));
        return true;
    }

    /** The host's player name, once welcomed. */
    public volatile String hostName = "Host";
    public Conn getConn() { return conn; }

    /**
     * True if the host proved it knows our password or join code, so it is the host we meant and nobody sits in
     * between. False with neither: the traffic is encrypted, but whoever answered at that address is taken at its word.
     */
    public boolean verified() { Conn c = conn; return c != null && !c.isClosed() && c.verified(); }

    /** Connect in the background and say hello. Safe to call from the game thread. */
    public synchronized void connect(final String address, final int port, final String playerName,
            final ModList mods) {
        connect(address, port, playerName, mods, "", "");
    }

    /** @param gameVersion this player's Starsector build; @param password the host's join password, or "". */
    public synchronized void connect(final String address, final int port, final String playerName,
            final ModList mods, final String gameVersion, final String password) {
        if (state == State.CONNECTING) return;
        Redact.alsoHide(address); // a host name typed in stays out of the log too
        disconnect();
        final String typed = password == null ? "" : password.trim();
        steady = false;
        sentSets.clear();
        sentTimes.clear();
        state = State.CONNECTING;
        synchronized (this) { trail.setLength(0); }
        hostBuild = "";
        refused = null;
        Pings.forget();
        ownCode = null;
        ownCodeProblem = null;
        Thread t = new Thread(new Runnable() {
            public void run() {
                try {
                    Conn opened = null;
                    String tcpWhy = null;
                    String target = address;
                    JoinCode code = JoinCode.decode(address);
                    if (JoinCode.looksLikeCode(address) && code == null) throw new IOException("that join code is mistyped or cut off: copy it again");
                    if (code != null && code.joiner) throw new IOException("that is a joiner's code: it goes into the host's lobby, under \"Let a friend in by code\"");
                    if (code != null && code.secret == null) throw new IOException("that join code is from an older Wingman. The host needs this version too; then ask for a new code");
                    final byte[] secret = code == null ? null : code.secret;
                    if (code != null) {
                        step("a host's code with " + (code.v6 != null ? "IPv6" : "no IPv6") + " and " + (code.v4 != null ? "IPv4" : "no IPv4")
                                + (code.port != JoinCode.USUAL_PORT ? ", port " + code.port : "") + "; this PC " + (JoinCode.ownV6() != null ? "has" : "has no") + " IPv6 of its own" + (udpOnly ? "; UDP only is on" : ""));
                        // A router that lets in what it is sent (many do for IPv6): straight in, by TCP as ever.
                        if (code.v6 != null && !udpOnly && JoinCode.ownV6() != null) {
                            String v6 = java.net.InetAddress.getByAddress(code.v6).getHostAddress();
                            try { opened = Conn.open(v6, code.port, typed, secret); target = v6; step("TCP to its IPv6: connected"); }
                            catch (SecureIO.Refused e) { throw e; }
                            catch (IOException e) { tcpWhy = String.valueOf(e.getMessage()); step("TCP to its IPv6: " + Redact.scrub(tcpWhy) + " (its router or firewall turned it away, or the host isn't up)"); }
                        }
                        // Otherwise by UDP to every place in the code at once, showing our own code for the host
                        // to paste: once it does, both send to each other and the routers let both in.
                        if (opened == null) {
                            try {
                                opened = Conn.secure(ReliableUdp.connect(code.places(), CODE_WAIT_MS, new ReliableUdp.Opening() {
                                    public void ownCode(JoinCode mine) {
                                        step(mine == null ? "no code of our own (no IPv6, no STUN answer)" : "showed our own code (" + (mine.v6 != null ? "IPv6" : "no IPv6") + ", " + (mine.v4 != null ? "IPv4" : "no IPv4") + ") for the host to paste");
                                        if (mine != null) ownCode = mine.encode();
                                        else ownCodeProblem = "this PC has no IPv6, and no STUN server answered, so it has no code of its own: the host's router must let it in by itself";
                                    }
                                }), typed, secret);
                            } catch (SecureIO.Refused e) {
                                throw e;
                            } catch (SecureIO.NoOpening e) {
                                throw e;
                            } catch (IOException e) {
                                step("UDP to its " + code.places().size() + " address(es): " + (Thread.currentThread().isInterrupted() ? "stopped" : Redact.scrub(String.valueOf(e.getMessage()))));
                                throw new IOException(Thread.currentThread().isInterrupted() ? "stopped"
                                        : "the host's PC could not be reached by its code (" + e.getMessage() + "). If it showed your code, did the host paste it?");
                            }
                        }
                        ownCode = null;
                    } else if (!udpOnly) {
                        try { opened = Conn.open(address, port, typed, null); }
                        catch (SecureIO.Refused e) { throw e; }
                        catch (SecureIO.NoOpening e) { throw e; } // (reached it: by UDP it would say the same)
                        catch (IOException e) { tcpWhy = String.valueOf(e.getMessage()); }
                    }
                    if (opened == null && code == null) {
                        try { opened = Conn.openUdp(address, port, typed, null); }
                        catch (SecureIO.Refused e) { throw e; }
                        catch (IOException e) {
                            throw new IOException((tcpWhy == null ? "" : "TCP: " + tcpWhy + "; ") + "UDP: " + e.getMessage());
                        }
                    }
                    final Conn c = opened;
                    final String fTarget = target;
                    final int fPort = code != null ? code.port : port;
                    how = (c.udpOnly() ? "UDP only" : "TCP") + (code != null ? ", by code" : "");
                    if (code != null && c.udpOnly()) step("UDP: connected");
                    step("encrypted, " + (c.verified() ? "host verified by " + (code != null ? "code" : "password") : "host not verified (no password or code)"));
                    // The host may offer UDP for updates and controls; that is settled here, out of the game's sight.
                    c.tap(new Conn.Tap() {
                        public boolean take(byte type, byte[] data) {
                            if (type == Msg.UDP_OFFER) {
                                startUdp(c, fTarget, fPort, data);
                                return true;
                            }
                            if (type == Msg.MOD) { // another mod's message: waits for the game thread (WingmanAPI.deliver)
                                ModChannel.received(hostName, ModChannel.HOST_ID, data);
                                return true;
                            }
                            if (type == Msg.WELCOME) { // read here too, for other mods: who the host is (the game reads it as well)
                                try { In in = Msg.reader(data); in.readInt(); in.readInt(); in.readInt(); hostName = in.readUTF(); }
                                catch (IOException e) { /* the game's own reading reports it */ }
                                return false;
                            }
                            if (type == Msg.BUILD) { hostBuild = Msg.readUtf(data); return true; }
                            if (type == Msg.PINGS) { Pings.onMessage(data); return true; }   // read wherever the joiner is
                            // The host's map comes in wherever the joiner is: on the title screen, on that map, in a battle.
                            if (type == Msg.MAP_OFFER || type == Msg.MAP_PIECE || type == Msg.MAP_STATE) { MapShare.incoming.take(type, data); return true; }
                            if (type == Msg.MAP_FLEETS || type == Msg.MAP_FLEET || type == Msg.MAP_THINGS) { MapLive.inbox.take(type, data); return true; }
                            if (type == Msg.CHAT) { ChatLog.onMessage(data); return true; }
                            if (type == Msg.REJECT) { refused = Msg.readUtf(data); return false; } // (the game reads it too)
                            if (type == Msg.INPUT_MODE) {
                                steady = data.length > 0 && data[0] == 1;
                                return true;
                            }
                            if (type == Msg.UDP_MODE) {
                                Udp.Client u = udp;
                                if (u != null) u.sendControlsHere = data.length > 0 && data[0] == 1;
                                return true;
                            }
                            return false;
                        }
                    });
                    Msg.W w = new Msg.W();
                    w.out.writeInt(Msg.PROTOCOL_VERSION);
                    w.out.writeUTF(playerName == null ? "" : playerName);
                    (mods == null ? new ModList() : mods).write(w.out);
                    w.out.writeUTF(gameVersion == null ? "" : gameVersion);
                    c.send(Msg.HELLO, w.done());
                    c.offerCompression();
                    c.measureLatency();
                    if (connecting != Thread.currentThread()) { c.close("stopped"); return; } // given up meanwhile
                    conn = c;
                    state = State.CONNECTED;
                } catch (SecureIO.Refused e) {
                    if (connecting != Thread.currentThread()) return;
                    refused = e.getMessage();
                    error = "The host refused the connection: " + refused;
                    state = State.FAILED;
                } catch (IOException e) {
                    if (connecting != Thread.currentThread()) return; // stopped by the player: already back to idle
                    error = "Could not reach the host (" + Redact.scrub(String.valueOf(e.getMessage())) + ")";
                    state = State.FAILED;
                } catch (Throwable e) { // anything else, such as the game's sandbox refusing a class
                    if (connecting != Thread.currentThread()) return;
                    error = "Could not connect: " + Redact.scrub(String.valueOf(e));
                    state = State.FAILED;
                } finally {
                    ownCode = null;
                    if (connecting == Thread.currentThread()) connecting = null;
                }
            }
        }, "Wingman-connect");
        t.setDaemon(true);
        connecting = t;
        t.start();
    }

    private volatile Udp.Client udp;
    /** The host wants our controls as bundles (steady controls, see InputBuffer). */
    public volatile boolean steady;
    private final java.util.List<byte[]> sentSets = new java.util.ArrayList<byte[]>();
    private final java.util.List<Integer> sentTimes = new java.util.ArrayList<Integer>();
    /** Why UDP is not in use, for the log; empty if it is or was never offered. */
    public volatile String udpProblem = "";

    /**
     * The UDP side road, to the address and port we connected to. (Until Dec 4 to the port the host named, its own
     * 24816: through a tunnel or a port forward whose outside port differs, such as playit.gg's, the hellos went
     * nowhere, and every update and control went by the connection, a lost datagram holding up all behind it.)
     */
    private void startUdp(Conn c, String address, int connectedPort, byte[] offer) {
        if (!Conn.udp) { udpProblem = "switched off in the settings"; return; }
        try {
            if (!Udp.available()) { udpProblem = "the game does not allow UDP sockets"; return; }
            In in = Msg.reader(offer);
            long token = in.readLong();
            in.readInt(); // the host's own port number: the one we reached it on is the one to use
            int port = connectedPort;
            Udp.Client old = udp;
            if (old != null) old.close();
            ReliableUdp.Stream st = c.udpStream();
            udp = st != null ? new Udp.Client(st, token, c) : new Udp.Client(address, port, token, c);
            udpProblem = "";
        } catch (Throwable t) {
            udpProblem = String.valueOf(t);
        }
    }

    /**
     * Send our controls: by UDP if the host has said so (with word of the last update read riding along),
     * otherwise by the connection. Returns false only if the connection was too backed up to take them.
     */
    public boolean sendControls(byte[] controls, int ackEpoch, int ackTick) {
        Conn c = conn;
        if (c == null) return false;
        Udp.Client u = udp;
        if (steady) { // with our clock and the sets before it (see InputBuffer)
            if (sentSets.isEmpty() || !java.util.Arrays.equals(sentSets.get(0), controls)) {
                sentSets.add(0, controls);
                sentTimes.add(0, (int) (System.nanoTime() / 1000000L));
                while (sentSets.size() > InputBuffer.COPIES + 1) { sentSets.remove(sentSets.size() - 1); sentTimes.remove(sentTimes.size() - 1); }
            }
            byte[] b = InputBuffer.bundle(sentSets, sentTimes);
            if (u != null && u.up && u.sendControlsHere) { u.bundle(ackEpoch, ackTick, b); return true; }
            return c.sendDroppable(Msg.INPUTS, b);
        }
        if (u != null && u.up && u.sendControlsHere) { u.controls(ackEpoch, ackTick, controls); return true; }
        return c.sendDroppable(Msg.INPUT, controls);
    }

    /** True if our controls are going by UDP, where one may be lost and is not sent again. */
    public boolean controlsByUdp() { Udp.Client u = udp; return u != null && u.up && u.sendControlsHere; }

    /** Tell the host (by UDP, if that road is open) which update was last read. */
    public void ack(int ackEpoch, int ackTick) { Udp.Client u = udp; if (u != null && u.up) u.ack(ackEpoch, ackTick); }

    /** Next position update that came by UDP, or null. */
    public byte[] pollUpdate() { Udp.Client u = udp; return u == null ? null : u.poll(); }

    /** How the UDP road stands, for the log. */
    public String describeUdp() {
        Udp.Client u = udp;
        Conn c = conn;
        String how = c != null && c.udpOnly() ? "connected by UDP only; " : "";
        if (!how.isEmpty()) return how + describeSideRoad(u) + "; the connection's own stream: " + c.describeStream() + "; " + describeBuilds();
        return describeSideRoad(u) + (c == null ? "" : "; " + describeBuilds());
    }

    private String describeSideRoad(Udp.Client u) {
        if (u == null) return udpProblem.isEmpty() ? "UDP not offered by the host" : "no UDP: " + udpProblem;
        return (u.up ? (u.sendControlsHere ? "UDP in use" : "UDP open, host is using TCP") : "UDP: no answer from the host yet")
                + ", " + u.updatesIn + " updates in " + u.piecesIn + " pieces by UDP so far, " + u.incomplete + " never completed"
                + (u.road.worstQueuedMs > 0 ? "; queued on the way: " + u.road.queuedMs + " ms now, at worst " + takeWorst(u.road) + " ms" : "")
                + takeBig(u.road);
    }

    private static String takeBig(Udp.Road r) { String b = r.bigNote; r.bigNote = null; return b == null ? "" : " (" + b + ")"; }

    private static int takeWorst(Udp.Road r) { int w = r.worstQueuedMs; r.worstQueuedMs = 0; return w; }

    public synchronized void disconnect() {
        Thread opening = connecting; // still connecting (waiting for the host to paste our code): stop it
        connecting = null;
        if (opening != null && opening != Thread.currentThread()) opening.interrupt();
        ownCode = null;
        Udp.Client u = udp;
        if (u != null) u.close();
        udp = null;
        Conn c = conn;
        if (c != null && !c.isClosed()) {
            c.send(Msg.BYE, Msg.EMPTY);
            c.close("left");
        }
        conn = null;
        state = State.IDLE;
    }
}
