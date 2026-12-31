package wingman.net;

import java.io.IOException;
import java.util.Map;
import java.util.HashMap;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * The host's lobby: accepts connections, enforces the player cap, and keeps each player's latest input.
 * It lives for the whole game session (not one battle), so friends stay connected between fights.
 * Knows nothing about Starsector; the combat plugin drives it by calling pump() every frame.
 */
public final class HostSession {
    public static final class Player {
        public final int id;
        public final Conn conn;
        public String name = "Player";
        public final InputState input = new InputState();
        /** True until the current battle's full ship list has been sent to this player. */
        public boolean needsSync = true;
        public int shipNetId = -1;
        /** Game-side scratch space (the assigned ship and its original AI). */
        public Object ship, savedAI;
        /** The carrier held for this player while they fly one of its fighters (see CarrierHoldAI), or null. */
        public Object heldCarrier;
        public int prevFlags;
        /** The retreat requests seen in this player's controls last frame, to act on each one once. */
        public int retreatFlags;
        public int badMessages;
        /** Set when the player transferred command; the plugin decides whether the ship is free. */
        public boolean hasClaim;
        public int claim = -1, claimSeq;
        /** The claim was made by a mod's script on the host (Wingman's agent), not by the player. */
        public boolean claimByScript;
        /** MagicLib subsystems this player switched on, waiting for the game thread: ship net id, subsystem class. */
        public final java.util.List<Object[]> subsystemPresses = new java.util.ArrayList<Object[]>();
        long subsystemWindow;
        int subsystemsInWindow;
        /** Other mods' messages from this player in the current second (see ModChannel). */
        long modWindow;
        int modsInWindow;
        /** Chat lines from this player in the current 10 seconds. */
        long chatWindow;
        int chatsInWindow;
        /** Ready-check report from this player; watching: they chose to go without a ship. */
        public boolean ready, watching;
        /** A pick from the pre-battle lobby (Msg.PICK) waiting for the game thread: fleet member id, "" for none. */
        public String pick;
        /** Friend refit: the member whose refit screen this player opened (Msg.REFIT_ASK), waiting for the game thread; "" closed. */
        public String refitAsk;
        /** Friend refit: the latest refit request from this player (Msg.REFIT_REQUEST, undecoded), waiting for the game thread. */
        public byte[] refitRequest;
        /** Wish list changes from this player (WishMessage), oldest first; the game thread takes them. */
        public final java.util.List<byte[]> wishes = new java.util.ArrayList<byte[]>();
        /** What this player says about the map (Msg.MAP_JOIN), oldest first: { Integer word (MapShare.ASK...), String why }. */
        public final java.util.List<Object[]> mapWords = new java.util.ArrayList<Object[]>();
        /** Their mods as they told us when joining: the map needs every one to match, utility mods too. */
        public ModList mods = new ModList();
        public int built, skipped;
        /** This player came back on a new connection, and this is the old one being cleared away. */
        public boolean replaced;
        /** The player's number: the host is P1, joiners P2 onwards. Kept when they reconnect. */
        public int slot;
        /** This player's next position update must be one in full: they are new, or missed the last one. */
        public boolean needKey = true;
        /**
         * The host trusts this player's refits: they are done as they arrive, without the host's yes (every check
         * still runs, and a refit that fails one is refused as usual). For this connection only: a reconnect, or the
         * host's game restarting, asks again. After scardwell15's pull request #1.
         */
        public volatile boolean trustedRefits;
        /** The host set this player's refits to look only: they can plan them, but a refit sent is refused. This connection only. */
        public volatile boolean refitsLookOnly;
        /** The skill this player picked for their linked officer's level-up (game thread takes it), and what was last offered. */
        public volatile String officerPick;
        public String officerOffered = "";
        /** The player's own keys for mods' LunaLib settings ("mod/field" -> key code), as their game told us. */
        public volatile java.util.Map<String, Integer> lunaKeys;

        // ---- position updates: what this player holds, and how they are reached ----
        /** Packs this player's updates; a new one for each battle. */
        SnapshotCodec.Encoder encoder;
        /** The update the next one is to be built on when everything arrives in order (TCP). */
        int baseTick = -1;
        int sinceKey;
        /** Which battle's packer the acknowledgements below belong to. */
        volatile int encoderEpoch;
        /** The newest update this player has said (by UDP) that it has read. */
        volatile int ackTick = -1;
        /** A number only this player was told, which marks its UDP datagrams as its own. */
        final long token;
        /** The player proved they know the join password or a code of this host's: nobody sits in between. */
        public boolean verified() { return conn.verified(); }
        /** Where this player's UDP datagrams come from (a java.net.SocketAddress), once one has arrived. */
        volatile Object udpAddress;
        volatile long udpHeardAt, ackAt;
        /** The latest controls that came by UDP, waiting for the game thread. */
        volatile byte[] udpInput;
        /** Bundles of controls that came by UDP, each to be played in turn (see InputBuffer). */
        final java.util.concurrent.ConcurrentLinkedQueue<byte[]> udpBundles = new java.util.concurrent.ConcurrentLinkedQueue<byte[]>();
        /** This player's controls, played back at an even pace when steady controls are on. */
        public final InputBuffer buffer = new InputBuffer();
        /** This player's share of the bandwidth limit, if one is set (see Budget). */
        public final Budget budget = new Budget();
        /** Whether this player's link is filling up, from its round trip (see LinkWatch). */
        public final LinkWatch watch = new LinkWatch();
        /** The player has seen our answer come back by UDP. */
        boolean udpReady;
        /** Its game reads compressed updates by UDP (said in its UDP_READY). */
        volatile boolean udpZip;
        /** Updates go to this player by UDP right now, and it sends its controls the same way. */
        public boolean udp;
        long udpOffAt, lastUpdateAt;
        public int udpFallbacks, keysSent, updatesByUdp, updatesByTcp;
        /** Sizes this player's updates by UDP to what the road to them carries. */
        public final Pacer pacer = new Pacer();
        /** This battle's line test sent (see settling). */
        public boolean probed;
        /** Bytes of messages that may be lost sent to this player by UDP (Udp.extra): beside the updates on the road. */
        volatile long extraBytesOut;
        /** Connected by UDP alone: updates in full sent by UDP (when, which), how many frames waited on one, stalls ridden out. */
        long udpKeyAt;
        int udpKeyTick = -1, udpKeysHeld, udpStalls;

        /** Called from the UDP thread: the player has read this update. */
        /** Updates this player has said it read, by number (slot = tick mod 64; -1 = none): it holds each of them. */
        final int[] acked = newAcked();
        /** The update this one is to be built on (worked out each time, see broadcastUpdate). */
        int wantBase;

        private static int[] newAcked() { int[] a = new int[SnapshotCodec.HISTORY]; java.util.Arrays.fill(a, -1); return a; }

        /** True if this player has said it read update 'tick' (and so still holds it, as both ends remember 64). */
        boolean holds(int tick) { return tick >= 0 && acked[tick & (SnapshotCodec.HISTORY - 1)] == tick; }

        void ack(int epoch, int tick) {
            if (epoch != encoderEpoch) return; // about an earlier battle
            if (tick >= 0) acked[tick & (SnapshotCodec.HISTORY - 1)] = tick; // (written before the volatile below)
            if (tick > ackTick) ackTick = tick;
            ackAt = System.currentTimeMillis();
        }

        Player(int id, Conn conn) { this.id = id; this.conn = conn; this.token = conn.datagramToken(); }
    }

    private static HostSession active;
    /** Players an add-on's match needs room for (PvP: up to 8): the cap is at least this, whatever the settings say. */
    public static volatile int playersAtLeast;

    /** The player cap raised (or set back) for a running session, never below playersAtLeast. */
    public void raiseCap(int max) {
        this.maxPlayers = Math.max(2, Math.max(max, playersAtLeast));
    }

    /** Returns the running session, (re)starting it if the port changed or nothing is running. */
    public static synchronized HostSession getOrStart(int port, int maxPlayers, int snapshotRate, String hostName)
            throws IOException {
        return getOrStart(port, maxPlayers, snapshotRate, hostName, null, MOD_CHECK_OFF);
    }

    public static final int MOD_CHECK_OFF = 0, MOD_CHECK_CONTENT = 1, MOD_CHECK_ALL = 2;

    /**
     * @param hostMods the host's enabled mods; joiners whose list differs are refused.
     * @param modCheck MOD_CHECK_OFF, MOD_CHECK_CONTENT (ignore utility mods) or MOD_CHECK_ALL.
     */
    public static synchronized HostSession getOrStart(int port, int maxPlayers, int snapshotRate, String hostName,
            ModList hostMods, int modCheck) throws IOException {
        if (active != null && (active.port != port || active.server.isClosed())) {
            active.shutdown();
            active = null;
        }
        if (active == null) active = new HostSession(port);
        active.maxPlayers = Math.max(2, Math.max(maxPlayers, playersAtLeast));
        active.snapshotRate = snapshotRate;
        active.hostName = hostName;
        active.hostMods = hostMods;
        active.modCheck = hostMods == null ? MOD_CHECK_OFF : modCheck;
        return active;
    }

    private volatile boolean battleOpen;
    /** How many battles have been announced as over; for the log. */
    public volatile int battlesEnded;

    /**
     * The after-action report as it stood a moment ago (kept up to date by the host's battle plugin), and whether
     * this battle's report has gone out. A battle can end without the plugin seeing it end (the host leaves it from
     * the menu, or retreats everything): endBattle() then sends the last one kept, so joiners' reports still update.
     */
    public volatile byte[] latestReport;
    public volatile boolean reportSent;

    /** The host's battle is over: tell everyone to leave it. They stay connected for the next one. */
    public void endBattle() {
        if (!battleOpen) return;
        battleOpen = false;
        battlesEnded++;
        byte[] report = latestReport;
        if (!reportSent && report != null) for (Player p : players) p.conn.send(Msg.REPORT, report); // before BATTLE_END
        reportSent = true;
        latestReport = null;
        for (Player p : players) {
            p.conn.send(Msg.BATTLE_END, Msg.EMPTY);
            p.shipNetId = -1;
            p.ship = null;
            p.savedAI = null; // nothing of the finished battle is kept (an AI holds its ship, and the ship its battle)
            p.heldCarrier = null;
            p.subsystemPresses.clear();
            p.ready = false;
        }
    }

    /** For code outside a battle (the title screen): end the open battle, if there is one. */
    public static synchronized void endBattleIfOpen() {
        HostSession s = active;
        if (s == null || !s.battleOpen) return;
        s.pump(); // keeps handshakes and departures moving while nobody else is driving the session
        s.endBattle();
    }

    /** A link with nothing heard on it for this long (keep-alives are sent every second) is treated as dead. */
    public static final long LINK_TIMEOUT_MS = 12000;

    /**
     * Who may join. password: empty for an open game. gameVersion: the host's Starsector build; joiners on
     * another build are refused (null skips the check).
     */
    public void setAccess(String password, String gameVersion) {
        this.password = password == null ? "" : password.trim();
        this.gameVersion = gameVersion;
    }

    public void setHostName(String name) { if (name != null && !name.trim().isEmpty()) hostName = name.trim(); }

    /** Remove a player. They are told why, and are not let back in until the game is restarted. */
    public void kick(Player p, String reason) {
        banned.add(p.name.toLowerCase());
        reject(p.conn, reason);
    }

    private volatile boolean steadyControls;

    /** Steady controls (see InputBuffer): joiners are told to send bundles, which the host plays back evenly. */
    public void setSteadyControls(boolean on) {
        if (on == steadyControls) return;
        steadyControls = on;
        for (Player p : players) { p.conn.send(Msg.INPUT_MODE, new byte[] { (byte) (on ? 1 : 0) }); p.buffer.clear(); }
    }

    public boolean steadyControls() { return steadyControls; }

    /** The open session on this PC, or null (for other mods, through wingman.api.WingmanAPI). */
    public static synchronized HostSession active() { return active; }

    /** Send to one player whether or not they are in the battle yet. */
    public boolean sendTo(int playerId, byte type, byte[] data) {
        for (Player p : players) if (p.id == playerId) { p.conn.send(type, data); return true; }
        return false;
    }

    public static synchronized void stopActive() {
        if (active != null) { active.shutdown(); active = null; }
    }

    private final int port;
    private final RawIO.Listener server;
    private final ConcurrentLinkedQueue<Conn> accepted = new ConcurrentLinkedQueue<Conn>();
    private final List<Conn> handshaking = new ArrayList<Conn>();
    private final List<Player> players = new ArrayList<Player>();
    private final List<Player> departed = new ArrayList<Player>();
    private volatile int maxPlayers = 4;
    private volatile int snapshotRate = 20;
    private volatile String hostName = "Host";
    private volatile ModList hostMods;
    private volatile int modCheck = MOD_CHECK_OFF;
    private int nextPlayerId = 1;
    private volatile String password = "";
    private volatile String gameVersion;
    private final java.util.Set<String> banned = new java.util.HashSet<String>();
    /** Set if the thread that accepts connections died; the plugin reports it. */
    public volatile String acceptError;
    /** Set whenever something the ready-check panel shows has changed. */
    public boolean lobbyDirty = true;

    private HostSession(int port) throws IOException {
        this.port = port;
        this.server = Transport.listen(port);
        acceptFrom(server, "Wingman-accept");
        // Joiners who can reach this PC by UDP alone (a tunnel such as playit.gg's free tier): the same door, on the
        // UDP port of the same number (see ReliableUdp).
        Udp.Host u = udp();
        if (u != null) acceptFrom(u.streams, "Wingman-accept-udp");
    }

    /** Lets connections in from one listener, on a thread of its own. */
    private void acceptFrom(final RawIO.Listener server, String name) {
        Thread t = new Thread(new Runnable() {
            public void run() {
                try { Crypt.check(); } catch (IOException e) { cannotAccept(server, e.getMessage()); return; } // (never without encryption)
                while (!server.isClosed()) {
                    try {
                        RawIO io = server.accept();
                        if (!admit(io)) { io.close(); continue; } // turned away at the door: no threads, no memory
                        Conn c = new Conn(SecureIO.host(io, gate), STRANGER_MAX_FRAME, STRANGER_MAX_RATE);
                        synchronized (strangers) { strangers.add(c); }
                        accepted.add(c);
                    } catch (IOException e) {
                        if (server.isClosed()) return;
                    } catch (RuntimeException e) {
                        cannotAccept(server, String.valueOf(e)); // e.g. the game's sandbox refusing a class
                        return;
                    }
                }
            }
        }, name);
        t.setDaemon(true);
        t.start();
    }

    /**
     * Nobody can be let in (the game refuses the encryption, say): the listener closes, so joiners hear so at once
     * instead of waiting for an answer, and the host is told, on the campaign map too (pump), where nothing else
     * looks at acceptError.
     */
    void cannotAccept(RawIO.Listener server, String why) {
        acceptError = why;
        server.close();
        synchronized (doorEvents) {
            if (doorShut) return; // (TCP and UDP each have a listener: said once)
            doorShut = true;
        }
        doorEvents.add("Friends can't connect to you: " + why + ".");
    }
    private boolean doorShut;

    // ---- Guard rails at the door ----
    // Connections that haven't been let in yet are capped, in all and per PC, and checked when the next one
    // arrives, not only when the game drives pump() (which it doesn't on the campaign map). So a flood of
    // connections can't pile up threads and memory on the host.
    /** Largest message a stranger may send (a hello with a long mod list is well under this). */
    static final int STRANGER_MAX_FRAME = 256 * 1024;
    static final int STRANGER_MAX_RATE = 300;
    /** Connections not yet let in, in all and from one PC. */
    static final int MAX_STRANGERS = 16, MAX_STRANGERS_PER_PC = 4;
    /** The most players a game can have, host included: as many as the messages can number (a player's P number is one byte). */
    public static final int MAX_PLAYERS = 255;
    /** A connection that hasn't sent one whole message in this long is closed. */
    static final long SILENT_LIMIT_MS = 5000;
    private final List<Conn> strangers = new ArrayList<Conn>();

    /** On the accepting thread: may this new connection in? Also clears out stale ones. */
    private boolean admit(RawIO io) {
        String from = hostPart(String.valueOf(io.remote()));
        long now = System.currentTimeMillis();
        synchronized (strangers) {
            int fromThere = 0;
            for (Iterator<Conn> it = strangers.iterator(); it.hasNext();) {
                Conn c = it.next();
                if (!c.isClosed() && !c.heardAnything() && now - c.openedAt > SILENT_LIMIT_MS) c.close("said nothing");
                if (c.isClosed()) { it.remove(); continue; }
                if (hostPart(c.getRemote()).equals(from)) fromThere++;
            }
            return strangers.size() < MAX_STRANGERS && fromThere < MAX_STRANGERS_PER_PC;
        }
    }

    /** Its hello has been dealt with: it no longer counts against the caps. */
    private void settled(Conn c) { synchronized (strangers) { strangers.remove(c); } }

    private static String hostPart(String r) {
        int i = r.lastIndexOf(':');
        return i > 0 ? r.substring(0, i) : r;
    }

    /**
     * Whom a wrong password counts against. An IPv4 address, or for IPv6 the first 56 bits: a home gets at least that
     * many addresses to itself and a PC can take a new one for every try, so counting each apart would be no limit.
     * Virtual LANs (IPv4, or fd...) give each PC one address of its own, and Teredo's (2001:0:) first
     * bits are a server's that strangers share: those count whole.
     */
    static String guesser(String remote) {
        String h = hostPart(remote);
        h = h.substring(h.lastIndexOf('/') + 1).replace("[", "").replace("]", "");
        String[] g = h.split(":", -1); // (Java writes all eight groups out)
        if (g.length != 8) return h;
        try {
            int first = Integer.parseInt(g[0], 16), second = Integer.parseInt(g[1], 16);
            if ((first & 0xE000) != 0x2000 || (first == 0x2001 && second == 0)) return h;
            return g[0] + ":" + g[1] + ":" + g[2] + ":" + Integer.toHexString(Integer.parseInt(g[3], 16) >>> 8);
        } catch (NumberFormatException e) {
            return h;
        }
    }

    /** Wrong passwords per PC: after a few, that PC must wait before trying again. */
    static final int PASSWORD_TRIES = 3;
    static final long PASSWORD_WAIT_MS = 30000;
    private final Map<String, long[]> wrongPasswords = new HashMap<String, long[]>(); // address -> {count, last}, under 'gate'
    /** Who was turned away at the door since the last pump(), for the host to see. */
    private final ConcurrentLinkedQueue<String> doorEvents = new ConcurrentLinkedQueue<String>();
    /** The secret in this host's join codes (see JoinCode): a new one, unless setCodeSecret gives the one saved. */
    private volatile byte[] codeSecret = Crypt.random(JoinCode.SECRET);

    /** A new secret for join codes, for the caller to keep. */
    public static byte[] newCodeSecret() { return Crypt.random(JoinCode.SECRET); }

    /** Use this secret in join codes, so codes given out before still work after the game was restarted. */
    public void setCodeSecret(byte[] secret) { if (secret != null && secret.length == JoinCode.SECRET) codeSecret = secret.clone(); }

    /** The door: every connection proves here that it knows the password (or a code) before it can say anything. */
    private final SecureIO.Gate gate = new SecureIO.Gate() {
        public String password() { return password; }
        public byte[] codeSecret() { return codeSecret; }

        public synchronized int mustWait(String remote) {
            long[] w = wrongPasswords.get(guesser(remote));
            if (w == null || w[0] < PASSWORD_TRIES) return 0;
            long waited = System.currentTimeMillis() - w[1];
            if (waited < PASSWORD_WAIT_MS) return (int) ((PASSWORD_WAIT_MS - waited) / 1000 + 1);
            w[0] = PASSWORD_TRIES - 1; // one more try after the wait, then wait again
            return 0;
        }

        public synchronized void wrong(String remote, boolean noneGiven) {
            if (!noneGiven) { // (an empty box is a forgotten password, not a guess)
                long[] w = wrongPasswords.get(guesser(remote));
                if (w == null) { forgetOld(); w = new long[2]; wrongPasswords.put(guesser(remote), w); }
                w[0]++;
                w[1] = System.currentTimeMillis();
            }
            if (doorEvents.size() < 10) doorEvents.add("Someone trying to join was refused: " + (noneGiven ? "no password given." : "wrong password or join code."));
        }

        /** Tries from long ago are dropped, so that a flood of addresses can't pile up here. */
        private void forgetOld() {
            long now = System.currentTimeMillis();
            if (wrongPasswords.size() < 200 || now - forgotAt < 10000) return;
            forgotAt = now;
            for (Iterator<long[]> it = wrongPasswords.values().iterator(); it.hasNext();) if (now - it.next()[1] > 2 * PASSWORD_WAIT_MS) it.remove();
        }
        private long forgotAt;

        public synchronized void right(String remote) { wrongPasswords.remove(guesser(remote)); }
    };

    /**
     * A name fit to show: no line breaks or control characters (so nobody can fake a "Host:" line), no
     * invisible direction marks, spaces tidied, and not too long.
     */
    public static String cleanName(String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder();
        boolean space = false;
        for (int i = 0; i < raw.length() && sb.length() < MAX_NAME; i++) {
            char ch = raw.charAt(i);
            boolean bad = ch < 32 || (ch >= 127 && ch < 160) || (ch >= 0x200B && ch <= 0x200F) || (ch >= 0x2028 && ch <= 0x202E)
                    || (ch >= 0x2066 && ch <= 0x2069) || ch == 0xFEFF || Character.isSurrogate(ch);
            if (bad || Character.isWhitespace(ch)) { space = sb.length() > 0; continue; }
            if (space) { sb.append(' '); space = false; }
            sb.append(ch);
        }
        return sb.toString().trim();
    }
    public static final int MAX_NAME = 24;

    public int getPort() { return port; }
    public int getMaxPlayers() { return maxPlayers; }
    public List<Player> getPlayers() { return players; }

    /** Players who left since the last call; the plugin hands their ships back to the AI. */
    public List<Player> drainDeparted() {
        List<Player> out = new ArrayList<Player>(departed);
        departed.clear();
        return out;
    }

    /** A new battle started on the host: everyone must drop their ships and get a fresh list. */
    public void beginBattle() {
        battleOpen = true;
        reportSent = false;
        latestReport = null;
        for (Player p : players) {
            p.conn.send(Msg.RESET, Msg.EMPTY);
            p.needsSync = true;
            p.shipNetId = -1;
            p.ship = null;
            p.savedAI = null;
            p.prevFlags = 0;
            p.hasClaim = false;
            p.subsystemPresses.clear();
            p.ready = false;
            p.built = 0;
            p.skipped = 0;
            p.input.flags = 0;
            p.buffer.clear();
            p.encoder = null; // a new battle: nothing of the last one is to be built on
            p.needKey = true;
        }
    }

    /**
     * This host's join code (see JoinCode): its IPv6 address and the public IPv4 address and port its router shows,
     * once a STUN server has answered (a second or two after hosting starts). Null while there is nothing to put
     * in one (no IPv6, no answer yet, or UDP off).
     */
    public String joinCode() {
        Udp.Host u = udpHost;
        if (u == null) return null;
        long now = System.currentTimeMillis();
        if (now - ownV6At > 30000) { ownV6 = JoinCode.ownV6(); ownV6At = now; } // (a temporary address changes now and then)
        JoinCode c = new JoinCode();
        c.v6 = ownV6;
        c.port = port;
        c.secret = codeSecret;
        byte[] m = u.streams.stun.mapped;
        if (m != null) { c.v4 = new byte[] { m[0], m[1], m[2], m[3] }; c.v4port = (m[4] & 0xFF) << 8 | (m[5] & 0xFF); }
        if (c.v6 == null && !u.streams.stun.done()) return null; // a moment: the IPv4 part is on its way
        return c.empty() ? null : c.encode();
    }
    private volatile byte[] ownV6;
    private volatile long ownV6At = -60000;

    /**
     * A joiner's code pasted in: send to that joiner for a few minutes, so this PC's router lets it in (see JoinCode).
     * Returns null if all is well, otherwise what is wrong with it.
     */
    public String letIn(String text) {
        JoinCode c = JoinCode.decode(text);
        if (c == null) return JoinCode.looksLikeCode(text) ? "That code is mistyped or cut off. Ask for it again." : "That isn't a join code.";
        if (!c.joiner) return "That is a host's code (yours, maybe). Paste the code your friend's game shows.";
        Udp.Host u = udpHost;
        if (u == null) return "UDP is off or not open on this PC, so codes can't be used.";
        u.streams.punch(c.places(), 180000);
        return null;
    }

    /** True while this host is sending to some joiner's code (waiting for them to come in). */
    public boolean lettingIn() { Udp.Host u = udpHost; return u != null && u.streams.punching(); }

    private Udp.Host udpHost;
    private boolean udpTried;
    /** Why UDP is not in use, for the log; empty if it is. */
    public String udpProblem = "";

    /** The UDP side, opened the first time it is wanted. Null if switched off or not to be had. */
    private Udp.Host udp() {
        if (!Conn.udp) return null;
        if (udpTried) return udpHost;
        udpTried = true;
        try {
            if (!Udp.available()) { udpProblem = "the game does not allow UDP sockets"; return null; }
            udpHost = new Udp.Host(port);
        } catch (Throwable t) {
            udpProblem = "UDP port " + port + " could not be opened (" + t + ")";
        }
        return udpHost;
    }

    /** Each player whose updates are limited, or whose link filled up, since the last call (null: none). */
    public String describeLimitsNow() {
        StringBuilder sb = new StringBuilder();
        for (Player p : players) {
            if (!p.budget.limited() && p.watch.chokes == 0) continue;
            sb.append(sb.length() == 0 ? "" : "; ").append(p.name).append(": ");
            if (p.budget.limited()) sb.append(p.budget.limit() / 1024).append(" KB/s").append(Budget.bytesPerSecond > 0 ? " (host setting)" : " (own)")
                    .append(p.watch.bloated ? ", link filling" : "");
            else sb.append("no limit now");
            if (p.watch.chokes > 0) sb.append(", link filled up (round trip up to ").append(p.watch.worstMs).append(" ms, usually ").append(p.watch.usualMs).append(" ms)");
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    /** How updates are reaching each player, for the log. */
    public String describeUpdates() {
        StringBuilder sb = new StringBuilder();
        Udp.Host u = udpHost;
        String zipNote = "";
        if (u != null && u.zipIn > 0) {
            zipNote = " (UDP updates compressed to " + Math.round(100.0 * u.zipOutBytes / u.zipIn) + "% of their size)";
            u.zipIn = 0; u.zipOutBytes = 0;
        }
        String sending = u == null ? null : u.describeSending();
        if (sending != null) sb.append(sending);
        for (Player p : players) {
            sb.append(sb.length() == 0 ? "" : "; ").append(p.name).append(": ").append(p.udp ? "UDP" : p.udpReady ? "TCP (UDP works but is resting)" : "TCP")
              .append(", ").append(p.updatesByUdp).append(" by UDP, ").append(p.updatesByTcp).append(" by TCP, ").append(p.keysSent)
              .append(" in full, fell back ").append(p.udpFallbacks).append(" times");
            if (p.udp && !p.udpZip) sb.append(" (uncompressed: its Wingman is older)");
            String st = p.conn.describeStream();
            if (st != null) {
                sb.append("; connected by UDP alone: ").append(st);
                if (p.udpStalls > 0) sb.append(", ").append(p.udpStalls).append(" times no word back for 3 s (ridden out, not fallen back)");
                if (p.udpKeysHeld > 0) sb.append(", ").append(p.udpKeysHeld).append(" updates held while one in full was on its way");
                p.udpStalls = 0; p.udpKeysHeld = 0;
            }
            if (p.watch.chokes > 0) {
                sb.append("; link filled up (round trip up to ").append(p.watch.worstMs).append(" ms, usually ").append(p.watch.usualMs)
                  .append(" ms): updates limited ").append(p.watch.chokes).append(" times").append(p.watch.bloated ? ", still filling" : "");
                p.watch.chokes = 0; p.watch.worstMs = 0;
            }
            String paced = p.pacer.describe();
            if (paced != null) sb.append("; ").append(paced);
            if (p.budget.limited() || p.budget.cut > 0) {
                sb.append("; ").append(Budget.bytesPerSecond > 0 ? "limit " + p.budget.limit() / 1024 + " KB/s (host setting)" : "while paced").append(": ").append(p.budget.cut).append(" updates had what mattered least to this player wait, ")
                  .append(p.budget.leftOut).append(" states waited in all");
                p.budget.cut = 0; p.budget.leftOut = 0;
            }
            if (steadyControls) {
                InputBuffer b = p.buffer;
                sb.append("; steady controls: ").append(b.played).append(" played, ").append(b.delayMs).append(" ms added, ")
                  .append(b.recovered).append(" made good from copies, ").append(b.skipped).append(" skipped to catch up");
                b.played = 0; b.recovered = 0; b.skipped = 0;
            }
            p.updatesByUdp = 0; p.updatesByTcp = 0; p.keysSent = 0;
        }
        if (!udpProblem.isEmpty()) sb.append(" [").append(udpProblem).append("]");
        String described = sb.toString();
        return described == null ? null : described + zipNote;
    }

    /** Handle handshakes, inputs and disconnects. Returns lines worth showing to the host. */
    public List<String> pump() {
        List<String> events = new ArrayList<String>();
        for (String e; (e = doorEvents.poll()) != null; ) events.add(e);
        Conn c;
        while ((c = accepted.poll()) != null) handshaking.add(c); // limits were set when it arrived

        for (Iterator<Conn> it = handshaking.iterator(); it.hasNext();) {
            Conn h = it.next();
            if (h.isClosed()) { it.remove(); settled(h); continue; }
            Conn.Packet p = h.poll();
            if (p == null) {
                if (System.currentTimeMillis() - h.openedAt > SILENT_LIMIT_MS) { h.close("handshake timeout"); it.remove(); settled(h); }
                continue;
            }
            it.remove();
            settled(h);
            if (p.type != Msg.HELLO) { h.close("expected hello"); continue; }
            try {
                In in = Msg.reader(p.data);
                int version = in.readInt();
                String name = cleanName(in.readUTF());
                if (version != Msg.PROTOCOL_VERSION) {
                    reject(h, SecureIO.versions(Msg.PROTOCOL_VERSION, version));
                    continue;
                }
                ModList theirMods = ModList.read(in);
                String theirGame = in.readUTF();
                if (gameVersion != null && !gameVersion.equals(theirGame)) {
                    reject(h, "Different game version: the host runs " + gameVersion + ", you run " + theirGame + ".");
                    events.add(name + " was refused: different game version (" + theirGame + ").");
                    continue;
                }
                if (banned.contains(name.trim().toLowerCase())) {
                    reject(h, "The host removed you from this game.");
                    continue;
                }
                if (modCheck != MOD_CHECK_OFF) {
                    List<String> diff = ModList.differences(hostMods, theirMods, modCheck == MOD_CHECK_ALL);
                    if (!diff.isEmpty()) {
                        StringBuilder sb = new StringBuilder("Your enabled mods don't match the host's.");
                        int shown = Math.min(diff.size(), 10);
                        for (int i = 0; i < shown; i++) sb.append('\n').append(diff.get(i));
                        if (diff.size() > shown) sb.append("\n...and ").append(diff.size() - shown).append(" more.");
                        reject(h, sb.toString());
                        events.add(name + " was refused: " + diff.size() + " mod difference"
                                + (diff.size() == 1 ? "" : "s") + " (" + diff.get(0) + (diff.size() > 1 ? ", ..." : "") + ")");
                        continue;
                    }
                }
                // The same player coming back after their link dropped, before the old link has been given up
                // on here: the old one makes way. (Same name from the same PC, and the old link has gone quiet.)
                Player old = null;
                for (Player q : players) {
                    if (!q.name.equalsIgnoreCase(name.trim()) || !addressOf(q.conn).equals(addressOf(h))) continue;
                    if (q.conn.isClosed() || q.conn.idleMillis() > 1500) old = q;
                }
                if (old != null) {
                    old.replaced = true;
                    old.conn.close("replaced by a new connection");
                    players.remove(old);
                    departed.add(old);
                }
                if (players.size() + 1 >= maxPlayers) { // +1 is the host
                    reject(h, "Game is full (" + maxPlayers + " players).");
                    events.add(name + " tried to join but the game is full.");
                    continue;
                }
                Player pl = new Player(nextPlayerId++, h);
                if (old != null) pl.slot = old.slot;
                else { // the lowest number nobody has
                    pl.slot = 2;
                    for (boolean taken = true; taken && pl.slot < MAX_PLAYERS; ) {
                        taken = false;
                        for (Player q : players) if (q.slot == pl.slot) { taken = true; pl.slot++; break; }
                    }
                }
                pl.mods = theirMods;
                pl.name = name.trim().isEmpty() ? "Player " + pl.id : name.trim();
                players.add(pl);
                lobbyDirty = true;
                Msg.W w = new Msg.W();
                w.out.writeInt(pl.id);
                w.out.writeInt(maxPlayers);
                w.out.writeInt(snapshotRate);
                w.out.writeUTF(hostName);
                h.send(Msg.WELCOME, w.done());
                h.send(Msg.BUILD, Msg.utf(Msg.ownBuild));
                h.measureLatency();
                if (steadyControls) h.send(Msg.INPUT_MODE, new byte[] { 1 });
                h.offerCompression();
                try {
                    Udp.Host u = udp();
                    if (u != null) { // "you may also say hello by UDP, with this number"
                        u.add(pl);
                        Msg.W offer = new Msg.W();
                        offer.out.writeLong(pl.token);
                        offer.out.writeInt(port);
                        h.send(Msg.UDP_OFFER, offer.done());
                    }
                } catch (Throwable t) { udpProblem = String.valueOf(t); }
                events.add(pl.name + (old != null ? " reconnected (" : " joined (") + (players.size() + 1) + "/" + maxPlayers + ").");
                ModChannel.post(pl.name, pl.id, ModChannel.JOINED);
                broadcastNotice(pl.name + (old != null ? " reconnected." : " joined."), pl);
            } catch (IOException e) {
                h.close("bad hello");
            }
        }

        for (Iterator<Player> it = players.iterator(); it.hasNext();) {
            Player pl = it.next();
            Conn.Packet p;
            boolean bye = false;
            while ((p = pl.conn.poll()) != null) {
                try {
                    if (p.type == Msg.INPUT) pl.input.decodeIfNewer(p.data);
                    else if (p.type == Msg.UDP_READY) { pl.udpReady = true; pl.udpZip = p.data != null && p.data.length > 0 && (p.data[0] & 1) != 0; }
                    else if (p.type == Msg.SYNC_REQ) pl.needsSync = true;
                    else if (p.type == Msg.NEED_KEY) pl.needKey = true;
                    else if (p.type == Msg.READY) {
                        In in = Msg.reader(p.data);
                        pl.ready = in.readBoolean();
                        pl.built = in.readInt();
                        pl.skipped = in.readInt();
                        pl.watching = in.remaining() > 0 && in.readBoolean();
                        lobbyDirty = true;
                    }
                    else if (p.type == Msg.SUBSYSTEM) {
                        In in = Msg.reader(p.data);
                        int ship = in.readInt();
                        String cls = in.readUTF();
                        long now = System.currentTimeMillis();
                        if (now - pl.subsystemWindow > 1000) { pl.subsystemWindow = now; pl.subsystemsInWindow = 0; }
                        // Guard rail: a class name, not a book; and no more presses than fingers can make.
                        if (cls.length() <= 200 && ++pl.subsystemsInWindow <= 10 && pl.subsystemPresses.size() < 20) {
                            pl.subsystemPresses.add(new Object[] { ship, cls });
                        }
                    }
                    else if (p.type == Msg.LUNA_KEYS) {
                        pl.lunaKeys = LunaKeys.decode(p.data);
                    }
                    else if (p.type == Msg.CLAIM) {
                        In in = Msg.reader(p.data);
                        pl.claimSeq = in.readInt();
                        pl.claim = in.readInt();
                        pl.hasClaim = true;
                    }
                    else if (p.type == Msg.INPUTS) pl.buffer.arrive(p.data, System.currentTimeMillis());
                    else if (p.type == Msg.PICK) {
                        String id = Msg.reader(p.data).readUTF();
                        if (id.length() <= 64) pl.pick = id; // (the last one counts; the game thread checks it)
                    }
                    else if (p.type == Msg.REFIT_ASK) {
                        String id = Msg.reader(p.data).readUTF();
                        if (id.length() <= 64) pl.refitAsk = id; // likewise
                    }
                    else if (p.type == Msg.REFIT_REQUEST) {
                        if (p.data.length <= 64 * 1024) pl.refitRequest = p.data; // the last one counts; the game thread reads it
                    }
                    else if (p.type == Msg.MAP_JOIN) {
                        In in = Msg.reader(p.data);
                        int word = in.readByte();
                        String why = Roster.cleanLong(in.readUTF());
                        if (pl.mapWords.size() < 20) pl.mapWords.add(new Object[] { word, why });
                    }
                    else if (p.type == Msg.OFFICER_PICK) {
                        try { String id = Msg.readUtf(p.data); if (id.length() <= 100) pl.officerPick = id; } catch (Throwable t) { /* garbled */ }
                    }
                    else if (p.type == Msg.WISH) {
                        synchronized (pl.wishes) { // each change kept, in order, for the game thread (WishList)
                            if (p.data.length <= 16 * 1024 && pl.wishes.size() < 20) pl.wishes.add(p.data);
                        }
                    }
                    else if (p.type == Msg.MOD) {
                        long now = System.currentTimeMillis();
                        if (now - pl.modWindow > 1000) { pl.modWindow = now; pl.modsInWindow = 0; }
                        if (++pl.modsInWindow > ModChannel.PER_PLAYER_PER_SECOND) ModChannel.dropped.incrementAndGet();
                        else if (!ModChannel.received(pl.name, pl.id, p.data) && ++pl.badMessages > 20) bye = true;
                    }
                    else if (p.type == Msg.CHAT) {
                        long now = System.currentTimeMillis();
                        if (now - pl.chatWindow > 10000) { pl.chatWindow = now; pl.chatsInWindow = 0; }
                        String text = ChatLog.clean(Msg.readUtf(p.data));
                        // Guard rail: a few lines at a time, each short; past that they are dropped, quietly.
                        if (!text.isEmpty() && p.data.length <= 1024 && ++pl.chatsInWindow <= 6) chat(pl.slot, pl.name, text);
                    }
                    else if (p.type == Msg.BYE) bye = true;
                } catch (IOException e) {
                    // Guard rail: one garbled message is skipped. Only a player who keeps sending them is dropped.
                    if (++pl.badMessages > 20) bye = true;
                }
            }
            byte[] byUdp = pl.udpInput;
            if (byUdp != null) {
                pl.udpInput = null;
                try { pl.input.decodeIfNewer(byUdp); } catch (IOException e) { /* a garbled datagram is nothing */ }
            }
            long nowMs = System.currentTimeMillis();
            for (byte[] b; (b = pl.udpBundles.poll()) != null; ) {
                try { pl.buffer.arrive(b, nowMs); } catch (IOException e) { /* a garbled datagram is nothing */ }
            }
            // (bundles still arriving just after steady controls were switched off are dropped: the plain ones rule)
            if (steadyControls) { try { pl.buffer.playOut(nowMs, pl.input); } catch (IOException e) { pl.buffer.clear(); } }
            else pl.buffer.clear();
            if (bye) pl.conn.close("left");
            boolean timedOut = !pl.conn.isClosed() && pl.conn.idleMillis() > LINK_TIMEOUT_MS;
            if (timedOut) pl.conn.close("timed out");
            if (pl.conn.isClosed()) {
                if (udpHost != null) udpHost.remove(pl);
                it.remove();
                departed.add(pl);
                lobbyDirty = true;
                String how = timedOut ? " lost connection." : " left.";
                events.add(pl.name + how);
                broadcastNotice(pl.name + how, null);
                if (!pl.replaced) ModChannel.post(pl.name, pl.id, ModChannel.LEFT);
            }
        }
        long nowPing = System.currentTimeMillis();
        if (nowPing - pingsSentAt >= 2000 && !players.isEmpty()) { // everyone's round trip, for everyone's player lists
            pingsSentAt = nowPing;
            java.util.Map<Integer, Integer> m = new java.util.LinkedHashMap<Integer, Integer>();
            for (Player q : players) m.put(q.slot, q.conn.rttMs());
            broadcastAll(Msg.PINGS, Pings.encode(m));
        }
        return events;
    }

    private long pingsSentAt;

    /** A chat line (from a joiner, or the host as P1): kept here and handed to every joiner, the one who said it too. */
    public void chat(int slot, String name, String text) {
        text = ChatLog.clean(text);
        if (text.isEmpty()) return;
        ChatLog.add(slot, name, text);
        broadcastAll(Msg.CHAT, ChatLog.encode(slot, name, text));
    }

    /** The PC a connection comes from, without the port. */
    private static String addressOf(Conn c) { return hostPart(String.valueOf(c.getRemote())); }

    private void reject(final Conn h, String reason) {
        h.send(Msg.REJECT, Msg.utf(reason));
        // give the writer thread a moment to flush before closing
        Thread t = new Thread(new Runnable() {
            public void run() {
                try { Thread.sleep(500); } catch (InterruptedException ignored) {}
                h.close("rejected");
            }
        }, "Wingman-reject");
        t.setDaemon(true);
        t.start();
    }

    public void broadcast(byte type, byte[] data) {
        for (Player p : players) if (!p.needsSync) p.conn.send(type, data);
    }

    /** Returns false if any player's link was too backed up to take it. */
    public boolean broadcastDroppable(byte type, byte[] data) {
        boolean all = true;
        boolean looks = type == Msg.VISUALS || type == Msg.ASTEROIDS; // only for the eye: left out while a link fills up
        boolean byUdp = type != Msg.SNAPSHOT && type != Msg.SNAPSHOT_D && udpHost != null;
        for (Player p : players) {
            if (p.needsSync) continue;
            // by the UDP side road where it is open (protocol 69): these may be lost, and on the connection a
            // battle's hundred-plus a second held up what must arrive
            if (byUdp && p.udp && p.udpReady && udpHost.extra(p, type, data)) continue;
            if (!p.conn.sendDroppable(type, data)) all = false;
        }
        return all;
    }
    /** Updates limited for a link filling up, and effects left out for one (for the log). */
    public int fills, leftForLink;

    /** Everyone's next position update is to be one in full. */
    public void needKeyAll() { for (Player p : players) p.needKey = true; }

    /**
     * Send a position update to every player, each in the form that player can read: built on the last update
     * they are known to hold, or in full if there is none.
     *
     * By TCP everything arrives in order, so each update is built on the one before, and a player whose link
     * was too backed up to take one gets the next in full. By UDP an update may be lost, so each is built on
     * an update the player has said it has read; updates in full still go by TCP, which is sure to deliver
     * them. A player is on UDP while its acknowledgements keep coming, and back on TCP when they stop.
     *
     * Packed once, sent to many: players whose packer has remembered the same updates and who are to get an
     * update built on the same one share one packer and get the very same bytes (packing is the host's main cost
     * per player). They stay together as long as they can: players starting at the same moment, or taking an
     * update in full at the same moment, share (the periodic ones by TCP are kept apart on purpose: all at once
     * they would be a spike on the host's upload); UDP players on one packer are built on an update all
     * of them have read if that is at most 6 updates (0.2 s) older than a player's newest (else that player goes its own
     * way, on a copy). With a bandwidth limit (Budget), each player is packed for alone, as before.
     *
     * Returns false if any player's TCP link was too backed up to take what was meant for it.
     */
    public boolean broadcastUpdate(Snapshot s) {
        boolean all = true;
        long now = System.currentTimeMillis();
        boolean share = Budget.bytesPerSecond <= 0;
        List<Player> going = new ArrayList<Player>();
        for (Player p : players) {
            if (p.needsSync) { p.needKey = true; continue; }
            if (p.encoder == null) p.needKey = true; // (a packer is given at the update in full, below)
            // A link filling up (its round trip climbing) is limited before it backs up here: see LinkWatch.
            // (LinkWatch, which limited a player's updates when their round trip climbed, is off: in play it held
            // players at the lowest limit for whole battles. Only a link backing up in our own queue limits now.)
            // Which road? UDP once the player has seen our answer come back that way, for as long as its
            // acknowledgements keep arriving. (A gap in our own sending is not the player's silence.)
            if (now - p.lastUpdateAt > 500) p.ackAt = now;
            p.lastUpdateAt = now;
            boolean wantUdp = Conn.udp && udpHost != null && p.udpReady && p.udpAddress != null;
            if (p.udp && wantUdp && p.conn.udpOnly() && now - p.ackAt > 3000) {
                // Connected by UDP alone: the "TCP road" is the same road (a stream over UDP), so falling back to it
                // only queues 30 updates a second behind its retransmissions, the round trip climbing to seconds.
                // Stay on UDP: updates keep coming once datagrams get through again (in full if need be, below).
                p.ackAt = now;
                p.udpStalls++;
            } else if (p.udp && (!wantUdp || now - p.ackAt > 3000)) {
                p.udp = false;
                p.udpOffAt = now;
                p.udpFallbacks++;
                p.needKey = true;
                p.conn.send(Msg.UDP_MODE, new byte[] { 0 });
            } else if (!p.udp && wantUdp && now - p.udpOffAt > 5000 && (p.udpOffAt == 0 || now - p.udpHeardAt < 500)) {
                p.udp = true; // (after a fall back: only once its datagrams are getting through again)
                p.ackAt = now;
                p.conn.send(Msg.UDP_MODE, new byte[] { 1 });
            }
            if (p.udp) {
                // sized to what the road to them carries, by the joiner's reports (see Pacer); none while nothing queues
                p.pacer.step(now, p.budget.need(), p.conn.rttMs(), p.conn.streamBytesOut() + p.extraBytesOut); // (the stream and the effects by UDP: the rest of the road)
                p.budget.autoLimit = p.pacer.limit;
            } else if (p.pacer.limit > 0) {
                p.pacer.limit = 0;
                p.budget.autoLimit = 0;
            }
            going.add(p);
        }
        List<List<Player>> groups = plan(s.tick, going, share);

        for (List<Player> g : groups) {
            Player first = g.get(0);
            SnapshotCodec.Encoder enc = first.encoder;
            int base = first.wantBase;
            byte[] data = enc.encode(s, base);
            for (Player p : g) p.budget.offered(data.length);
            if (alone(first, share)) data = first.budget.fit(s, data, enc, base); // (one player per group here)
            boolean key = enc.lastKey;
            long[] parts = enc.lastParts.clone(); // where this update's bytes went (the last one encoded is the one sent)
            if (g.size() > 1) sharedSends += g.size() - 1;
            for (Player p : g) {
                boolean sameRoad = p.udp && p.conn.udpOnly();
                if (key && sameRoad) {
                    // In full, connected by UDP alone: by UDP too, not by the stream (where it would hold up
                    // everything behind it for seconds: a big battle's update in full is tens of KB). One may be
                    // lost, so another goes if none has been acknowledged within a round trip or so; meanwhile
                    // nothing is sent to this player (what could they build it on?).
                    long wait = keyWait(p.conn.rttMs());
                    if (now - p.udpKeyAt < wait && p.ackTick < p.udpKeyTick) { p.udpKeysHeld++; continue; }
                    udpHost.update(p, s.tick, data);
                    NetStats.parts(parts);
                    p.udpKeyAt = now;
                    p.udpKeyTick = s.tick;
                    p.needKey = false;
                    p.keysSent++;
                    p.sinceKey = 0;
                    p.updatesByUdp++;
                    continue;
                }
                if (key || !p.udp) {
                    // In full, or on the TCP road: by TCP. It will arrive, so the next one can be built on it at once.
                    if (p.conn.sendDroppable(Msg.SNAPSHOT_D, data)) {
                        NetStats.parts(parts);
                        p.baseTick = s.tick;
                        p.needKey = false;
                        p.budget.clean();
                        if (key) { p.keysSent++; p.sinceKey = 0; if (s.tick > p.ackTick) p.ackTick = s.tick; p.acked[s.tick & (SnapshotCodec.HISTORY - 1)] = s.tick; }
                        else p.updatesByTcp++;
                    } else {
                        // Backed up: this player alone gets a limit (their updates trimmed to what matters most
                        // to them), and everyone keeps the full rate.
                        p.needKey = true;
                        p.budget.choked();
                        chokes++;
                        all = false;
                    }
                } else {
                    udpHost.update(p, s.tick, data);
                    NetStats.parts(parts);
                    p.updatesByUdp++;
                }
            }
        }
        return all;
    }

    /**
     * Which update each player is to get built on, and who shares a packer (see broadcastUpdate): the players in
     * each returned group have one packer and one base. Package-private for the tests.
     */
    static List<List<Player>> plan(int tick, List<Player> going, boolean shareAll) {
        for (Player p : going) {
            int base = -1;
            if (!p.needKey && p.encoder != null) {
                if (p.udp) { int a = p.ackTick; base = p.encoder.has(a) ? a : -1; } // (read once: the UDP thread moves it)
                else {
                    // The periodic update in full, on each player's own count: never several players' at the same
                    // moment (updates in full are big, and all at once they would be a spike on the host's upload).
                    base = ++p.sinceKey < KEY_EVERY ? p.baseTick : -1;
                }
            }
            p.wantBase = base;
        }
        // UDP players on one packer: built on an update all of them hold, where that costs little.
        {
            java.util.Map<SnapshotCodec.Encoder, List<Player>> byEnc = new java.util.IdentityHashMap<SnapshotCodec.Encoder, List<Player>>();
            for (Player p : going) {
                if (alone(p, shareAll) || !p.udp || p.wantBase < 0) continue;
                List<Player> l = byEnc.get(p.encoder);
                if (l == null) byEnc.put(p.encoder, l = new ArrayList<Player>());
                l.add(p);
            }
            for (java.util.Map.Entry<SnapshotCodec.Encoder, List<Player>> e : byEnc.entrySet()) {
                List<Player> l = e.getValue();
                if (l.size() < 2) continue;
                int newest = -1;
                for (Player p : l) newest = Math.max(newest, p.wantBase);
                int best = -1, bestCount = 0;
                for (int t = newest; t >= newest - SHARED_BASE_LAG && t >= 0; t--) {
                    if (!e.getKey().has(t)) continue;
                    int count = 0;
                    for (Player p : l) if (t >= p.wantBase - SHARED_BASE_LAG && (t == p.wantBase || p.holds(t))) count++;
                    if (count > bestCount) { bestCount = count; best = t; }
                }
                if (bestCount < 2) continue;
                for (Player p : l) if (best >= p.wantBase - SHARED_BASE_LAG && (best == p.wantBase || p.holds(best))) p.wantBase = best;
            }
        }

        // Updates in full: the players taking one now share a new packer (a new epoch: their copies start afresh),
        // unless they are exactly the players of one packer already. Without sharing, each keeps their own.
        List<Player> keyers = new ArrayList<Player>();
        for (Player p : going) if (p.wantBase < 0 && !alone(p, shareAll)) keyers.add(p);
        if (!keyers.isEmpty()) {
            SnapshotCodec.Encoder one = keyers.get(0).encoder;
            boolean same = one != null;
            for (Player p : keyers) if (p.encoder != one) same = false;
            if (same) for (Player p : going) if (p.encoder == one && p.wantBase >= 0) same = false;
            SnapshotCodec.Encoder enc = same ? one : new SnapshotCodec.Encoder();
            for (Player p : keyers) give(p, enc);
        }
        for (Player p : going) if (p.wantBase < 0 && alone(p, shareAll) && p.encoder == null) give(p, new SnapshotCodec.Encoder());
        // A player whose updates may be cut down (a bandwidth limit) is packed for alone, on a packer of their own.
        java.util.Map<SnapshotCodec.Encoder, Integer> users = new java.util.IdentityHashMap<SnapshotCodec.Encoder, Integer>();
        for (Player p : going) { Integer n = users.get(p.encoder); users.put(p.encoder, n == null ? 1 : n + 1); }
        for (Player p : going) {
            if (!alone(p, shareAll) || users.get(p.encoder) < 2) continue;
            users.put(p.encoder, users.get(p.encoder) - 1);
            p.encoder = p.encoder.copy();
            users.put(p.encoder, 1);
        }

        // Group: one packer and one base per group. A packer wanted for two bases stays with the larger group;
        // the others go on copies of it.
        java.util.Map<SnapshotCodec.Encoder, java.util.Map<Integer, List<Player>>> plan =
                new java.util.IdentityHashMap<SnapshotCodec.Encoder, java.util.Map<Integer, List<Player>>>();
        for (Player p : going) {
            java.util.Map<Integer, List<Player>> m = plan.get(p.encoder);
            if (m == null) plan.put(p.encoder, m = new java.util.LinkedHashMap<Integer, List<Player>>());
            List<Player> l = m.get(p.wantBase);
            if (l == null) m.put(p.wantBase, l = new ArrayList<Player>());
            l.add(p);
        }
        List<List<Player>> groups = new ArrayList<List<Player>>();
        for (java.util.Map.Entry<SnapshotCodec.Encoder, java.util.Map<Integer, List<Player>>> e : plan.entrySet()) {
            List<List<Player>> gs = new ArrayList<List<Player>>(e.getValue().values());
            List<Player> keep = gs.get(0);
            for (List<Player> g : gs) if (g.size() > keep.size()) keep = g;
            for (List<Player> g : gs) {
                if (g != keep) { SnapshotCodec.Encoder c = e.getKey().copy(); for (Player p : g) p.encoder = c; }
                groups.add(g);
            }
        }

        return groups;
    }

    /** True if this player is packed for alone: sharing is off, or their updates may be cut down (see Budget). */
    /**
     * Each joiner's link as this host sees it, for the log every two minutes: its round trip (the ping the joiner
     * sees, from this end), on a UDP-only connection the stream's state (how much waits to go: hits, launches and
     * the like queue there), and the pacing of its updates. Null with nobody joined.
     */
    public String describeLinks() {
        StringBuilder sb = new StringBuilder();
        for (Player p : players) {
            sb.append(sb.length() == 0 ? "" : "; ").append(p.name).append(": round trip ").append(p.conn.rttMs()).append(" ms");
            int w = p.conn.waitingMs();
            if (w > 0) sb.append(", oldest message waiting to go ").append(w).append(" ms");
            String st = p.conn.describeStream();
            if (st != null) sb.append(", by UDP alone: ").append(st);
            String paced = p.pacer.describe();
            if (paced != null) sb.append(", updates ").append(paced);
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    /**
     * Line tests (see Udp.PROBE), during the ready check: each joiner whose connection has caught up (nothing
     * waiting to go) and whose UDP side road is open gets one burst of filler, once a battle. Returns true while
     * any is still to be sent or measured, or any joiner's connection still has data waiting (what the battle
     * start sent them: ships, fleets, descriptions), so the host can hold the start until it has all arrived.
     */
    public boolean settling() {
        boolean busy = false;
        long now = System.currentTimeMillis();
        for (Player p : players) {
            if (p.needsSync) { busy = true; continue; }
            if (p.conn.waitingMs() > 300) { busy = true; continue; }
            if (!p.probed && Conn.udp && udpHost != null && !(p.udpReady && p.udpAddress != null)) { busy = true; continue; } // (its UDP side road not open yet)
            if (!p.probed && p.udpReady && p.udpAddress != null && udpHost != null && Conn.udp) {
                p.probed = true;
                if (udpHost.probe(p, PROBE_BYTES)) { p.pacer.probed(now); busy = true; }
            } else if (p.pacer.testing()) busy = true;
        }
        return busy;
    }

    /** A line test's size: at 300 KB/s and over, two thirds of a second or less; on a slow road a few seconds. */
    static final int PROBE_BYTES = 200 * 1024;

    /** How long to wait for an update in full sent by UDP to be acknowledged before sending another (ms). */
    static long keyWait(int rttMs) { return rttMs < 0 ? 1000 : Math.max(400, Math.min(2000, rttMs + 250)); }

    static boolean alone(Player p, boolean shareAll) { return !shareAll || p.budget.limited(); }

    /** Give a player a packer (taking an update in full on it now): what it has read so far no longer counts. */
    private static void give(Player p, SnapshotCodec.Encoder enc) {
        if (p.encoder != enc) {
            p.encoder = enc;
            p.encoderEpoch = enc.epoch();
            java.util.Arrays.fill(p.acked, -1);
            p.ackTick = -1;
            p.baseTick = -1;
        }
    }

    /** How much older than a UDP player's newest read update the shared one may be. */
    private static final int SHARED_BASE_LAG = 6;
    /** Updates sent as the same bytes as another player's, packed once (for the log). */
    public long sharedSends;
    /** Each player's own limit, for the log. */
    public String describeLimits() {
        StringBuilder sb = new StringBuilder();
        for (Player p : players) if (p.budget.autoLimit > 0) sb.append(sb.length() == 0 ? "" : ", ").append(p.name).append(" ").append(p.budget.autoLimit / 1024).append(" KB/s");
        return sb.length() == 0 ? "no limits" : "updates trimmed for " + sb;
    }

    /** Times a player's link was too backed up to take an update (each sets or lowers their own limit). */
    public int chokes;

    /** By TCP, how many updates may pass before a player is sent one in full regardless, as a safety net. */
    private static final int KEY_EVERY = 120;

    /** Values the packers left unsent as near enough, and values sent, over all players so far. */
    public long[] packerCounts() {
        long held = 0, sent = 0, carried = 0;
        java.util.Map<SnapshotCodec.Encoder, Boolean> seen = new java.util.IdentityHashMap<SnapshotCodec.Encoder, Boolean>();
        for (Player p : players) if (p.encoder != null && seen.put(p.encoder, Boolean.TRUE) == null) { held += p.encoder.fieldsHeld; sent += p.encoder.fieldsSent; carried += p.encoder.carried; }
        return new long[] { held, sent, carried };
    }

    /** Sent to everyone connected, synced or not. */
    public void broadcastAll(byte type, byte[] data) {
        for (Player p : players) p.conn.send(type, data);
    }

    public void broadcastNotice(String text, Player except) {
        byte[] data = Msg.utf(text);
        for (Player p : players) if (p != except) p.conn.send(Msg.NOTICE, data);
    }

    public void shutdown() {
        if (udpHost != null) udpHost.close();
        server.close();
        for (Player p : players) p.conn.close("host closed");
        for (Conn h : handshaking) h.close("host closed");
        players.clear();
        handshaking.clear();
    }
}
