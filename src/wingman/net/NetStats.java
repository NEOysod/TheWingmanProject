package wingman.net;

/**
 * Counts what this copy of the game sends and receives, by kind of message, so the log can say how much
 * bandwidth the mod really uses. Reset each time a report is taken.
 */
public final class NetStats {
    private NetStats() {}

    private static final long[] outBytes = new long[256], inBytes = new long[256];
    private static final int[] outCount = new int[256];
    private static int skipped;
    private static long wireOut, wireIn;
    /** Bytes that actually went onto or came off the network, after compression. */
    static synchronized void wireOut(int bytes) { wireOut += bytes; }
    static synchronized void wireIn(int bytes) { wireIn += bytes; }
    private static long since = System.currentTimeMillis();

    static synchronized void sent(byte type, int bytes) { outBytes[type & 0xFF] += bytes; outCount[type & 0xFF]++; }
    static synchronized void received(byte type, int bytes) { inBytes[type & 0xFF] += bytes; }
    /** Position updates' bytes by part (SnapshotCodec.PART_NAMES): sent by the host, read by a joiner. */
    private static final long[] parts = new long[SnapshotCodec.PARTS];
    static synchronized void parts(long[] p) { for (int i = 0; i < parts.length && i < p.length; i++) parts[i] += p[i]; }
    /** As parts(), for each player one update went to. */
    static synchronized void parts(long[] p, int times) { for (int i = 0; i < parts.length && i < p.length; i++) parts[i] += p[i] * times; }
    public static void partsRead(long[] p) { parts(p); }

    /** An update that was not sent because earlier ones were still waiting to go out. */
    static synchronized void skipped() { skipped++; }

    private static String name(int type) {
        switch (type) {
            case Msg.HELLO: return "hello";
            case Msg.INPUT: return "controls";
            case Msg.SYNC_REQ: return "resync request";
            case Msg.CLAIM: return "ship claim";
            case Msg.READY: return "ready check";
            case Msg.WELCOME: return "welcome";
            case Msg.REJECT: return "refusals";
            case Msg.RESET: return "resets";
            case Msg.NOTICE: return "notices";
            case Msg.ALERT: return "pop-ups";
            case Msg.BYE: return "goodbye";
            case Msg.SPAWN: return "ship descriptions";
            case Msg.DESPAWN: return "ship removals";
            case Msg.SNAPSHOT: return "position updates (old format)";
            case Msg.SNAPSHOT_D: return "position updates";
            case Msg.NEED_KEY: return "requests for a full update";
            case Msg.ASSIGN: return "ship assignment";
            case Msg.MISSILE_SPAWN: return "missile launches";
            case Msg.MISSILE_DESPAWN: return "missile removals";
            case Msg.LOBBY: return "lobby";
            case Msg.OBJECTIVES: return "objectives";
            case Msg.ORDERS: return "fleet orders";
            case Msg.BATTLE_INFO: return "battlefield";
            case Msg.ASTEROIDS: return "asteroids";
            case Msg.NEBULA: return "nebula";
            case Msg.DAMAGE: return "armor/ammo/EMP";
            case Msg.MISSILE_TARGET: return "missile targets";
            case Msg.PING: return "keep-alive";
            case Msg.WRECK_SPLIT: return "wreck break-ups";
            case Msg.HURTS: return "damage reports";
            case Msg.STATS: return "ship stats";
            case Msg.NOTES: return "script values";
            case Msg.SHOT_HIT: return "scripted shot hits";
            case Msg.MISSILE_HIT: return "missile hits";
            case Msg.BATTLE_END: return "battle end";
            case Msg.CAMPAIGN: return "campaign copy";
            case Msg.FLEET: return "fleets";
            case Msg.LUNA: return "mod settings";
            case Msg.LUNA_KEYS: return "mod keys";
            case Msg.SIDE: return "side changes";
            case Msg.OBJECTIVE_TEXT: return "objective texts";
            case Msg.COMBAT_MSG: return "battle messages";
            case Msg.SUBSYSTEM: return "extra abilities";
            case Msg.LANDING: return "landings";
            case Msg.MOD: return "other mods' messages";
            case Msg.MAP_JOIN: return "map requests";
            case Msg.MAP_OFFER: return "map answers";
            case Msg.MAP_PIECE: return "map copy";
            case Msg.MAP_STATE: return "map: host's fleet";
            case Msg.MAP_FLEETS: return "map: fleets";
            case Msg.MAP_FLEET: return "map: what fleets are";
            case Msg.MAP_THINGS: return "map: planets and objects";
            case Msg.UDP_OFFER: return "UDP set-up";
            case Msg.UDP_READY: return "UDP set-up";
            case Msg.UDP_MODE: return "UDP set-up";
            case Msg.ROSTER: return "lobby fleet";
            case Msg.PICK: return "ship picks";
            case Msg.REFIT_ASK: return "refit asks";
            case Msg.REFIT_DATA: return "refit data";
            case Msg.REFIT_REQUEST: return "refit requests";
            case Msg.REFIT_RESULT: return "refit results";
            case Msg.AIMS: return "point defense aims";
            case Msg.TARGETS: return "ships' targets";
            case Msg.BODY: return "ships' bodies";
            case Msg.MISSILE_WHO: return "missile owners";
            case Msg.STAT_NAMES: return "stat names";
            case Msg.STATS_MORE: return "more ship stats";
            case Msg.CLOCKS: return "peak time and carrier rates";
            case Msg.SHOT_FATES: return "shot fates";
            case Msg.VISUALS: return "host-only effects";
            case Msg.PACE: return "battle pace";
            case Msg.RULES: return "host rules";
            case Msg.HUD: return "combat panel figures";
            case Msg.MODULE_LOOSE: return "sections come loose";
            case Msg.WISH: return "wish list changes";
            case Msg.WISH_LIST: return "wish lists";
            case Msg.INPUT_MODE: return "controls mode";
            case Msg.INPUTS: return "controls (steady)";
            case Msg.REPORT: return "after-action report";
            case Msg.AFTERMATH: return "aftermath";
            case Msg.CHECK: return "sync checks";
            default: return "type " + type;
        }
    }

    private static String rate(long bytes, float seconds) {
        float kb = bytes / 1024f / seconds;
        return kb >= 10f ? Math.round(kb) + " KB/s" : (Math.round(kb * 10f) / 10f) + " KB/s";
    }

    /**
     * One line describing traffic since the last report, then starts counting afresh. Returns null if nothing
     * moved, or if less than minSeconds have passed.
     */
    public static synchronized String report(float minSeconds) {
        long now = System.currentTimeMillis();
        float seconds = (now - since) / 1000f;
        if (seconds < minSeconds) return null;
        long out = 0, in = 0;
        for (int i = 0; i < 256; i++) { out += outBytes[i]; in += inBytes[i]; }
        String line = null;
        if (out + in > 0) {
            StringBuilder sb = new StringBuilder();
            // "On the wire" is what the connection really carried; the other figure is the messages before compression.
            sb.append("on the wire: sent ").append(rate(wireOut, seconds)).append(", received ").append(rate(wireIn, seconds))
              .append(" over ").append(Math.round(seconds)).append("s (before compression: sent ").append(rate(out, seconds))
              .append(", received ").append(rate(in, seconds)).append(")");
            if (skipped > 0) sb.append(", ").append(skipped).append(" updates skipped (link backed up)");
            appendTop(sb, "sent", outBytes, out, seconds, true);
            appendTop(sb, "received", inBytes, in, seconds, false);
            appendParts(sb, seconds);
            line = sb.toString();
        }
        for (int i = 0; i < 256; i++) { outBytes[i] = 0; inBytes[i] = 0; outCount[i] = 0; }
        java.util.Arrays.fill(parts, 0L);
        skipped = 0;
        wireOut = 0;
        wireIn = 0;
        since = now;
        return line;
    }

    /**
     * Where the position updates' bytes went (before compression), biggest first: "Position updates by part:
     * positions and speeds 2.1 KB/s (45%), firing and turrets 1.0 KB/s (21%), ...". Parts under 2% are summed as
     * "rest".
     */
    private static void appendParts(StringBuilder sb, float seconds) {
        long total = 0;
        for (long b : parts) total += b;
        if (total <= 0) return;
        Integer[] order = new Integer[parts.length];
        for (int i = 0; i < order.length; i++) order[i] = i;
        java.util.Arrays.sort(order, new java.util.Comparator<Integer>() {
            public int compare(Integer a, Integer b) { return Long.compare(parts[b], parts[a]); }
        });
        sb.append(". Position updates by part: ");
        long rest = 0;
        boolean first = true;
        for (int i : order) {
            if (parts[i] <= 0) continue;
            if (parts[i] * 50 < total) { rest += parts[i]; continue; }
            if (!first) sb.append(", ");
            first = false;
            sb.append(SnapshotCodec.PART_NAMES[i]).append(' ').append(rate(parts[i], seconds)).append(" (").append(Math.round(parts[i] * 100f / total)).append("%)");
        }
        if (rest > 0) sb.append(first ? "" : ", ").append("rest ").append(rate(rest, seconds));
    }

    /** The biggest few kinds of message, with their share and (for sent ones) their average size. */
    private static void appendTop(StringBuilder sb, String label, long[] bytes, long total, float seconds, boolean sizes) {
        if (total <= 0) return;
        sb.append(". Biggest ").append(label).append(": ");
        boolean[] used = new boolean[256];
        for (int n = 0; n < 4; n++) {
            int best = -1;
            for (int i = 0; i < 256; i++) if (!used[i] && bytes[i] > 0 && (best < 0 || bytes[i] > bytes[best])) best = i;
            if (best < 0) break;
            used[best] = true;
            if (n > 0) sb.append(", ");
            sb.append(name(best)).append(' ').append(rate(bytes[best], seconds)).append(" (").append(Math.round(bytes[best] * 100f / total)).append("%");
            if (sizes && outCount[best] > 0) sb.append(", avg ").append(bytes[best] / outCount[best]).append(" bytes");
            sb.append(')');
        }
    }
}
