package wingman;

import com.fs.starfarer.api.Global;

/**
 * The battle timeline (setting recordTimeline): plain text lines, keyed by the host's battle time, written in
 * chunks of about ten seconds to saves/common (the sandbox allows writing nowhere else, a whole file at a time).
 * Files: wingman_tl_[host|joiner]_[when the battle started]_[chunk number]. The host's and a joiner's from the
 * same battle line up on the host's battle time (ms), the first number after each line's letter.
 *
 * Host lines:
 *   F hostMs wallMs frameMs                     this PC's frame (each sample: how long the frame before took)
 *   S hostMs id x y facing vx vy                 where a ship truly was (ten times a second)
 *   U hostMs player tick bytes paced queuedMs    an update sent to a player (its size; the pacing then)
 * Joiner lines:
 *   A hostMs wallMs tick late stale              an update arrived (its host time; how late; 1 if older than one held)
 *   J showMs wallMs newestMs pace moved frames   where this PC is showing (host time) and the newest update's time;
 *                                                copies the game moved over 3 units after Wingman placed them, of all
 *                                                copy-frames since the last J line
 *   D showMs id dx dy ms | ...                   one such move, with what might explain it (see the client's drift())
 *   V wallMs camX camY ownX ownY camShake ownShake  each drawn frame: the camera's centre and our ship; shake is how
 *                                                much the frame's move differs from the frame before's (a to-and-fro)
 *   S showMs id x y facing newestMs state        where a ship was shown; state i: between updates, e: guessed on
 *                                                past the newest, c: the newest said nothing of it (carried)
 *   E hostMs what...                             an event: a snap, a pace change, a gap in updates
 */
final class Timeline {
    private Timeline() {}

    private static StringBuilder sb;
    private static String name;
    private static int chunk;
    private static long chunkStart;
    private static boolean broken;
    static long lines;

    /** Starts a battle's timeline (role "host" or "joiner"); no-op unless the setting is on. */
    static void begin(String role, WingmanConfig cfg, Object battle) {
        end();
        owner = battle;
        if (cfg == null || !cfg.recordTimeline || broken) return;
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyyMMdd_HHmmss");
        name = "wingman_tl_" + role + "_" + f.format(new java.util.Date());
        chunk = 0;
        chunkStart = System.currentTimeMillis();
        sb = new StringBuilder(1 << 18);
        sb.append("# Wingman timeline, ").append(role).append(", build ").append(Build.ID).append('\n');
        Global.getLogger(Timeline.class).info("Wingman timeline: recording to saves/common/" + name + "_*");
    }

    /** The battle (its plugin) the timeline being written belongs to. */
    private static Object owner;

    static boolean on() { return sb != null; }

    /** Recording for this battle (a timeline left over from another battle doesn't count). */
    static boolean on(Object battle) { return sb != null && owner == battle; }

    /** A line (the caller builds it: letter, then numbers apart by spaces). */
    static StringBuilder line() {
        lines++;
        return sb;
    }

    /** Every frame: writes a chunk once ten seconds have gathered. */
    static void tick() {
        if (sb == null) return;
        if (System.currentTimeMillis() - chunkStart >= 10000 || sb.length() > 3_000_000) flush();
    }

    static void end() {
        if (sb == null) return;
        flush();
        Global.getLogger(Timeline.class).info("Wingman timeline: " + chunk + " files written (" + name + "_*), " + lines + " lines");
        sb = null;
        owner = null;
        lines = 0;
    }

    private static void flush() {
        if (sb == null || sb.length() == 0) return;
        String file = name + "_" + (chunk < 10 ? "00" : chunk < 100 ? "0" : "") + chunk;
        try {
            Global.getSettings().writeTextFileToCommon(file, sb.toString());
            chunk++;
        } catch (Throwable t) {
            broken = true;
            Global.getLogger(Timeline.class).warn("Wingman timeline: can't write " + file + "; recording off", t);
            sb = null;
            return;
        }
        sb.setLength(0);
        chunkStart = System.currentTimeMillis();
    }

    /** Battle seconds to ms, rounded. */
    static long ms(float seconds) { return Math.round(seconds * 1000.0); }

    /** A coordinate to a tenth of a unit. */
    static StringBuilder num(StringBuilder b, float v) {
        long t = Math.round(v * 10.0);
        if (t < 0) { b.append('-'); t = -t; }
        b.append(t / 10).append('.').append(t % 10);
        return b;
    }
}
