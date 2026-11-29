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
 * further (Budget.choked) every 1.5 s until the round trip falls back within half the margin. While bloated, the
 * limit isn't raised again, and effects that only look (VISUALS, asteroids) aren't sent to that player.
 */
public final class LinkWatch {
    static final long SAMPLE_MS = 500, WINDOW_MS = 60000, SUSTAIN_MS = 1000, CHOKE_EVERY_MS = 1500;

    private final int[] samples = new int[(int) (WINDOW_MS / SAMPLE_MS)];
    private int next, count;
    private long sampledAt, overSince, chokedAt;
    /** The link is filling up right now. */
    public volatile boolean bloated;
    /** Times the limit was tightened for it, and the worst round trip seen meanwhile (ms), for the log. */
    public int chokes, worstMs;
    public int usualMs = -1;

    /** Called often; returns true when the player's updates should be limited further now. */
    public boolean sample(long now, int rttMs) {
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
            bloated = true;
            worstMs = Math.max(worstMs, rttMs);
            if (now - chokedAt < CHOKE_EVERY_MS) return false;
            chokedAt = now;
            chokes++;
            return true;
        }
        overSince = 0;
        if (rttMs <= base + margin / 2) bloated = false;
        return false;
    }
}
