package wingman.net;

/**
 * Tells when a player's link is filling up, from its round trip (the host's echoes, which wait behind everything
 * queued for that player). A link can take more than it carries: the system's and the VPN's buffers (Radmin's,
 * Hamachi's) hold what doesn't fit, so sending never seems to stall here while the round trip climbs to seconds.
 * That is what happened when fleets closed in: shots, missiles and effects on top of the position updates, and the
 * round trip went from a few hundred milliseconds to almost three seconds.
 *
 * The usual round trip is the lowest of the last minute. Over it by more than a margin (120 ms, or half the usual,
 * whichever is more) for a second: the link is filling ("bloated"), and the player's updates are limited a little
 * further (Budget.choked), again every 1.5 s while the round trip isn't coming down, until it falls back within
 * half the margin. While bloated, the limit isn't raised again, and effects that only look (VISUALS, asteroids)
 * aren't sent to that player; once drained, the limit from before is won back within a few seconds.
 */
public final class LinkWatch {
    static final long SAMPLE_MS = 500, WINDOW_MS = 60000, SUSTAIN_MS = 1000, CHOKE_EVERY_MS = 1500;

    private final int[] samples = new int[(int) (WINDOW_MS / SAMPLE_MS)];
    private int next, count;
    private long sampledAt, overSince, chokedAt;
    private int chokedRtt;
    private long underSince;
    /** The link is filling up right now. */
    public volatile boolean bloated;
    /** Times the limit was tightened for it, and the worst round trip seen meanwhile (ms), for the log. */
    public int chokes, worstMs;
    public int usualMs = -1;

    /** True when the link has just drained (bloated → not), once. */
    public boolean drainedNow() { boolean d = wasBloated && !bloated; wasBloated = bloated; return d; }
    /** True when the link has just begun filling (not → bloated), once (call drainedNow first). */
    public boolean fillingNow() { boolean f = bloated && !sawFilling; sawFilling = bloated; return f; }
    private boolean wasBloated, sawFilling;

    /**
     * The host's own battle is running slow (its PC can't keep up: set from WingmanHostPlugin.tellPace). Its round
     * trips then rise with its busy CPU, not with any link, and cutting players' updates only made it worse: while
     * so, nothing is judged and no limit is held.
     */
    public static volatile boolean hostSlow;

    /** Called often; returns true when the player's updates should be limited further now. */
    public boolean sample(long now, int rttMs) {
        if (hostSlow) { bloated = false; overSince = 0; return false; }
        if (rttMs < 0 || now - sampledAt < SAMPLE_MS) return false;
        sampledAt = now;
        samples[next] = rttMs;
        next = (next + 1) % samples.length;
        if (count < samples.length) count++;
        int base = Integer.MAX_VALUE;
        for (int i = 0; i < count; i++) base = Math.min(base, samples[i]);
        usualMs = base;
        if (count < 4) return false; // two seconds to learn what is usual
        int margin = Math.max(120, base / 2);
        if (rttMs > base + margin) {
            if (overSince == 0) overSince = now;
            if (now - overSince < SUSTAIN_MS) return false;
            boolean first = !bloated;
            bloated = true;
            worstMs = Math.max(worstMs, rttMs);
            if (now - chokedAt < CHOKE_EVERY_MS) return false;
            // Once limited, again only while the round trip isn't coming down: what is queued takes a while to
            // drain even once less is sent, and limiting on through that (as at first) cut a player down to the
            // least there is after a spike of a few seconds.
            if (!first && rttMs < chokedRtt * 0.85f) return false;
            chokedAt = now;
            chokedRtt = rttMs;
            chokes++;
            return true;
        }
        overSince = 0;
        // Back under the margin: not filling once it has stayed so for 2 s. (Until 0.9.4: once within half the
        // margin. A busy host's round trips can hover between the two for a whole battle, and the player's limit
        // was held at its lowest all that time: others' ships carried on by guess and pulled straight, over and over.)
        if (rttMs <= base + margin / 2) { bloated = false; underSince = 0; }
        else if (bloated) { if (underSince == 0) underSince = now; else if (now - underSince >= 2000) { bloated = false; underSince = 0; } }
        return false;
    }
}
