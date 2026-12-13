package wingman.net;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A bandwidth limit for one player's position updates (host setting, off by default), with a priority
 * accumulator deciding what goes when not everything fits (after Glenn Fiedler's "state synchronization" and
 * Halo: Reach's networking).
 *
 * Each update, every ship, fighter and missile in it gains priority: more for ships than missiles; more the
 * nearer it is to what the player is looking at (their ship, or the host's); double while it is firing; and much
 * more the further the player's copy, as it is being carried on (the packer's guess, the same on both ends), now is
 * from the real thing. Something the player doesn't have yet goes at once. If the update fits in what the limit allows now (a token bucket: the limit per second, a quarter
 * second's worth at most saved up), everything goes and nothing changes. If not, the entities with the most
 * priority go, as many as fit, and theirs drops to zero; the rest wait, gaining priority, so nothing waits for
 * ever. A ship a player flies always goes; anything left out for 20 updates in a row goes regardless (the packer
 * forgets what it has not sent for 30). What is left out is carried on by its last speed on the joiner's screen,
 * exactly as the packer carries anything that moved as expected.
 *
 * Updates in full (a joiner's first, or after a loss) are never cut: they must arrive whole to be built on.
 * They are counted against the limit, so the updates after them are smaller.
 */
public final class Budget {
    /** Bytes a second; 0: no limit. Set from the host's settings. */
    public static volatile int bytesPerSecond;
    /**
     * This player's own limit, set by the host when their link backs up (bytes a second; 0: none): instead of
     * sending everyone fewer updates a second (0.9.3), this player keeps getting 30 a second, with what matters
     * least to them (far away, flying as expected) left for later. Raised again by a quarter every five clean
     * seconds, and dropped once it is well above what the battle needs.
     */
    public int autoLimit;
    /** The link is filling up (see LinkWatch): the limit isn't raised meanwhile, though updates get through. */
    public volatile boolean holding;
    /**
     * After a link filled up and drained again (LinkWatch): the limit it had before (0: none), won back quickly,
     * half as much again each second, instead of a quarter every five seconds; -1: none to win back. Until 0.9.4
     * only the slow way, so after a spike of a few seconds a player got cut-down updates (things far off carried on
     * by guess, pulled straight with each update) for most of a minute after the link was well again.
     */
    private int restoreTo = -1;
    private boolean recovering;
    /** Whether a backed-up link sets a player's own limit (see choked): off. */
    static boolean AUTO = false;
    static final int AUTO_MIN = 16 * 1024; // (6 KB/s until 0.9.4: far too little for a big fight; everything but a few things guessed)
    private float needEma = Float.NaN;
    private long offeredNanos, cleanSince;

    /** The limit in force for this player (bytes a second; 0: none). */
    public int limit() { int l = bytesPerSecond; return l > 0 ? l : autoLimit; }

    /** True if this player's updates may be cut down (and so are packed for them alone). */
    public boolean limited() { return limit() > 0; }

    /** What the battle's updates need for this player (bytes a second, as encoded), or 0 if not known yet. */
    public float need() { return Float.isNaN(needEma) ? 0f : needEma; }

    /** An update of this many bytes was ready for this player (before any cutting): what the battle needs. */
    public void offered(int bytes) {
        long now = System.nanoTime();
        float dt = offeredNanos == 0 ? 0f : (now - offeredNanos) / 1e9f;
        offeredNanos = now;
        offered(bytes, dt);
    }

    /** As above, with the time since the last one given (for tests). */
    public void offered(int bytes, float dt) {
        if (dt < 0.005f || dt > 1f) return;
        float rate = bytes / dt;
        needEma = Float.isNaN(needEma) ? rate : needEma * 0.9f + rate * 0.1f;
    }

    /** This player's link was too backed up to take an update: limit it to a bit under what it was managing. */
    public void choked() {
        // Off: a limit of its own on a player whose link backs up held players on cut-down updates in play (others'
        // ships guessed on and pulled straight). A backed-up update is now just skipped (Conn.sendDroppable), the
        // next one goes; the host's bandwidth setting (Budget.bytesPerSecond) still applies if set.
        if (!AUTO) return;
        recovering = false;
        float need = Float.isNaN(needEma) ? 30 * 1024 : needEma;
        float from = autoLimit > 0 ? Math.min(autoLimit, need) : need;
        // never under half of what the battle needs: below that most things are guessed on and pulled straight,
        // which looks worse than the odd skipped update
        autoLimit = Math.max(Math.max(AUTO_MIN, (int) (need * 0.5f)), (int) (from * 0.7f));
        cleanSince = System.nanoTime();
    }

    /** An update went through: after five clean seconds, allow more again (or drop the limit once it is not needed). */
    public void clean() { clean(System.nanoTime()); }

    /** The link began filling up (LinkWatch): the limit in force now is the one to win back once it has drained. */
    public void filling() { if (restoreTo < 0) restoreTo = autoLimit; recovering = false; }

    /** The link drained again (LinkWatch): win the old limit back quickly (see restoreTo). */
    public void drained(long now) { if (restoreTo >= 0) { recovering = true; cleanSince = now; } }

    /** As clean(), at the given time (for tests). */
    public void clean(long now) {
        if (!AUTO) return; // (the Pacer sets autoLimit now, from the joiner's reports)
        if (autoLimit <= 0) { restoreTo = -1; recovering = false; return; }
        if (holding) { cleanSince = now; return; }
        if (recovering) {
            if (now - cleanSince < 1000000000L) return;
            cleanSince = now;
            autoLimit = (int) (autoLimit * 1.5f);
            boolean none = restoreTo == 0 && !Float.isNaN(needEma) && autoLimit > needEma * 1.2f;
            if (none || (restoreTo > 0 && autoLimit >= restoreTo)) {
                autoLimit = none ? 0 : restoreTo;
                restoreTo = -1;
                recovering = false;
            }
            return;
        }
        if (now - cleanSince < 1000000000L) return; // (every 5 s until 0.9.4: stuck low for most of a fight)
        cleanSince = now;
        autoLimit = (int) (autoLimit * 1.25f);
        if (!Float.isNaN(needEma) && autoLimit > needEma * 1.5f) autoLimit = 0;
    }
    static final int FORCE_AFTER = 20;

    private float tokens = Float.NaN;
    /** Bytes one entity took in the cut-down updates lately (-1: none yet). Until 0.9.4 the average of the full
     *  update was used, and the updates came out a fraction of the limit (most entities cost next to nothing). */
    private float perEntity = -1f;
    private long lastNanos;
    private final Map<Integer, Entry> ships = new HashMap<Integer, Entry>(), missiles = new HashMap<Integer, Entry>();
    /** Where the player is looking (their ship, or the host's), set by the game each frame. */
    public volatile float focusX, focusY;
    public volatile boolean hasFocus;
    /** For the log: updates cut down, and entities left out of them. */
    public int cut, leftOut;

    /**
     * How much it matters that this goes now: its kind (base), how near it is to what the player is looking at,
     * whether it is firing, and above all how far the player's copy, as it is being carried on, now is from the
     * real thing ({@code off}, units; -1: the player has none): a ship flying straight on can wait, one that
     * turned can't.
     */
    private float weight(float off, float x, float y, float base, boolean firing) {
        if (off < 0f) return 1e6f;
        float near = 1f;
        if (hasFocus) {
            float dx = x - focusX, dy = y - focusY;
            float d = (float) Math.sqrt(dx * dx + dy * dy);
            near = 1f + 3f * Math.max(0f, 1f - d / 4000f);
        }
        return base * near * (firing ? 2f : 1f) * (1f + Math.min(off, 500f) / 20f);
    }

    /**
     * The update to send this player: {@code full} as encoded, or a smaller one (encoded again by the same
     * encoder, for the same tick, which replaces what it noted for that tick). Returns the bytes to send.
     */
    public byte[] fit(Snapshot s, byte[] full, SnapshotCodec.Encoder enc, int builtOn) {
        long now = System.nanoTime();
        float dt = lastNanos == 0 ? 0f : Math.min(1f, (now - lastNanos) / 1e9f);
        lastNanos = now;
        return fit(s, full, enc, builtOn, dt);
    }

    /** As above, with the time since the last update given (for tests, which run faster than the clock). */
    public byte[] fit(Snapshot s, byte[] full, SnapshotCodec.Encoder enc, int builtOn, float dt) {
        int limit = limit();
        if (limit <= 0) { tokens = Float.NaN; return full; }
        float cap = limit * 0.25f;
        if (Float.isNaN(tokens)) tokens = cap;
        tokens = Math.min(cap, tokens + limit * dt);
        // everything gains priority; what is in this update is noted
        // How far off the player's copy now is: as the joiner shows it, carried on from the newest real state it
        // was sent (see Guess; the joiner no longer lets an older guess over that), not from the update the next
        // one is built on, a round trip old (Dec 6).
        for (Snapshot.ShipState st : s.ships) {
            Entry p = entry(ships, st.netId);
            p.priority += weight(shownOff(p, st.x, st.y, s.hostTime, 1f), st.x, st.y, st.exact ? 100f : 3f, st.firing != 0L);
        }
        for (Snapshot.MissileState m : s.missiles) {
            Entry p = entry(missiles, m.id);
            p.priority += weight(shownOff(p, m.x, m.y, s.hostTime, 2f), m.x, m.y, 1f, false);
        }
        if (enc.lastKey || full.length <= tokens) {
            // (owed for at most a second: an update in full may be made again each frame while the last one is on
            // its way and not sent at all (HostSession, connected by UDP alone); counting each one left the player
            // owing minutes, every update after cut to one entity)
            tokens = Math.max(-limit, tokens - full.length);
            for (Snapshot.ShipState st : s.ships) { sent(ships, st.netId); left(ships, st.netId); note(ships.get(st.netId), st.x, st.y, st.vx, st.vy, s.hostTime); }
            for (Snapshot.MissileState m : s.missiles) { sent(missiles, m.id); left(missiles, m.id); note(missiles.get(m.id), m.x, m.y, m.vx, m.vy, s.hostTime); }
            tidy(s);
            return full;
        }
        int n = s.ships.size() + s.missiles.size();
        // what one entity costs in a cut-down update: as the last ones came out (those that go first are the ones
        // furthest off, dearer than the average one), else the average in the full one
        float each = Math.max(2f, perEntity > 0 ? perEntity : (full.length - 24f) / Math.max(1, n));
        int room = (int) Math.max(0f, (tokens - 24f) / each);
        List<Object> order = new ArrayList<Object>(n);
        order.addAll(s.ships);
        order.addAll(s.missiles);
        Collections.sort(order, new Comparator<Object>() {
            public int compare(Object a, Object b) { return Float.compare(rank(b), rank(a)); }
        });
        Snapshot cutDown = headerOf(s);
        int taken = 0;
        for (Object o : order) {
            boolean must = o instanceof Snapshot.ShipState
                    ? ((Snapshot.ShipState) o).exact || ships.get(((Snapshot.ShipState) o).netId).missed >= FORCE_AFTER
                    : missiles.get(((Snapshot.MissileState) o).id).missed >= FORCE_AFTER;
            if (taken >= room && !must) continue;
            if (o instanceof Snapshot.ShipState) cutDown.ships.add((Snapshot.ShipState) o); else cutDown.missiles.add((Snapshot.MissileState) o);
            taken++;
        }
        byte[] smaller = enc.encode(cutDown, builtOn);
        tokens -= smaller.length;
        if (taken > 0) {
            float got = Math.max(2f, (smaller.length - 24f) / taken);
            perEntity = perEntity > 0 ? perEntity * 0.7f + got * 0.3f : got;
        }
        for (Snapshot.ShipState st : cutDown.ships) { sent(ships, st.netId); note(ships.get(st.netId), st.x, st.y, st.vx, st.vy, s.hostTime); }
        for (Snapshot.MissileState m : cutDown.missiles) { sent(missiles, m.id); note(missiles.get(m.id), m.x, m.y, m.vx, m.vy, s.hostTime); }
        for (Snapshot.ShipState st : s.ships) left(ships, st.netId);
        for (Snapshot.MissileState m : s.missiles) left(missiles, m.id);
        cut++;
        leftOut += n - taken;
        tidy(s);
        return smaller;
    }

    private float rank(Object o) {
        return o instanceof Snapshot.ShipState ? ships.get(((Snapshot.ShipState) o).netId).priority : missiles.get(((Snapshot.MissileState) o).id).priority;
    }

    /** What the budget keeps for one ship or missile. */
    private static final class Entry {
        /** Grows each update it is in, back to 0 when sent. */
        float priority;
        /** Updates it was left out of in a row (0 the update it is sent; -1 between sent() and left()). */
        float missed;
        /** Whether a real state was ever sent; the newest one sent below (what the joiner's copy is carried on from). */
        boolean sent;
        float x, y, vx, vy;
        /** Acceleration, measured as the joiner's track measures it (Guess.measure). */
        float ax, ay;
        /** Host time of that state. */
        float t;
    }

    private static Entry entry(Map<Integer, Entry> m, int id) {
        Entry p = m.get(id);
        if (p == null) { p = new Entry(); m.put(id, p); }
        return p;
    }

    private final float[] g = new float[4];

    /** How far from (x, y) the joiner's copy is at host time t, carried on from the newest real state sent; -1: none sent. */
    private float shownOff(Entry p, float x, float y, float t, float maxAge) {
        if (!p.sent) return -1f;
        float age = Math.max(0f, Math.min(maxAge, t - p.t));
        Guess.carry(p.vx, p.vy, p.ax, p.ay, age, GUESS_ACC_REACH, g);
        float dx = p.x + g[0] - x, dy = p.y + g[1] - y;
        return (float) Math.sqrt(dx * dx + dy * dy);
    }

    /** The joiner's ship smoothing carries acceleration on for this long (its ACC_REACH). */
    static final float GUESS_ACC_REACH = 0.25f;

    /** A real state was sent: what the joiner's copy is carried on from now. */
    static void note(Entry p, float x, float y, float vx, float vy, float t) {
        float dt = t - p.t;
        // the same moment again (an update in full made once more): the same figures, the acceleration stands
        if (!(p.sent && dt == 0f)) {
            p.ax = Guess.measure(p.sent, p.ax, p.vx, vx, dt, vx, vy);
            p.ay = Guess.measure(p.sent, p.ay, p.vy, vy, dt, vx, vy);
        }
        p.x = x; p.y = y; p.vx = vx; p.vy = vy; p.t = t; p.sent = true;
    }

    private static void sent(Map<Integer, Entry> m, int id) { Entry p = m.get(id); p.priority = 0f; p.missed = -1f; }

    /** After sent(): those not sent were left out once more. */
    private static void left(Map<Integer, Entry> m, int id) { Entry p = m.get(id); p.missed = p.missed < 0f ? 0f : p.missed + 1f; }

    /** For tests: the acceleration the budget would carry a ship on with, after these real states were sent. */
    static float[] measuredAfter(float[][] states) {
        Entry p = new Entry();
        for (float[] st : states) note(p, st[1], st[2], st[3], st[4], st[0]);
        return new float[] { p.ax, p.ay };
    }

    /** Forget entities no longer in updates now and then. */
    private void tidy(Snapshot s) {
        if (ships.size() > s.ships.size() * 2 + 200 || missiles.size() > s.missiles.size() * 2 + 400) {
            Map<Integer, Entry> keepS = new HashMap<Integer, Entry>(), keepM = new HashMap<Integer, Entry>();
            for (Snapshot.ShipState st : s.ships) keepS.put(st.netId, ships.get(st.netId));
            for (Snapshot.MissileState m : s.missiles) keepM.put(m.id, missiles.get(m.id));
            ships.clear(); ships.putAll(keepS);
            missiles.clear(); missiles.putAll(keepM);
        }
    }

    static Snapshot headerOf(Snapshot s) {
        Snapshot c = new Snapshot();
        c.tick = s.tick; c.paused = s.paused; c.hostFlagship = s.hostFlagship; c.timeMult = s.timeMult;
        c.piloted = s.piloted; c.pilotedSeq = s.pilotedSeq; c.pilotedAge = s.pilotedAge; c.pilotedSysAmmo = s.pilotedSysAmmo;
        c.pilotedAimX = s.pilotedAimX; c.pilotedAimY = s.pilotedAimY; c.hasHostAim = s.hasHostAim; c.hostAimX = s.hostAimX; c.hostAimY = s.hostAimY;
        c.hostTime = s.hostTime;
        return c;
    }
}
