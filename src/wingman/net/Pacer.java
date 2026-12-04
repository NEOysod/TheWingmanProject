package wingman.net;

/**
 * Sizes one player's position updates to what the road to them carries (protocol 68).
 *
 * The joiner says four times a second how long the latest update pieces waited in a queue on the way (Udp.Road)
 * and how many bytes of them arrived a second. While nothing queues, nothing is limited: every update goes whole,
 * however big. Once pieces wait more than ON_MS for half a second, the road is carrying less than is sent, and what
 * arrives meanwhile is what it carries: this player's updates are held to a bit under that, more under the longer
 * the queue already is, so it drains in seconds. The Budget then decides what goes in each (a priority accumulator:
 * what is near the player, firing, or furthest from where their copy has it goes first; the rest wait their turn,
 * never more than 20 updates). Still queued a round trip later and not going down: a little lower again. Once the
 * queue is gone, what goes out is steered to 90% of what the road was seen to carry (feeling upward a little at a
 * time), and the limit is dropped once it is well over what the battle needs.
 *
 * Unlike the automatic limit of 0.9.3-0.9.4 (Budget.choked, from round trips that rose), this goes by the queue
 * the joiner measures (which a busy host PC doesn't show) and by what actually arrives (no fixed floor far under
 * what a big battle needs), and it lets go as soon as the queue is gone.
 */
public final class Pacer {
    /** Queue (ms) that turns it on, and under which the limit is raised again. */
    static int ON_MS = 150;
    static final int CLEAR_MS = 60;
    /** Never under this (bytes a second): with less, most of a battle is guessed on between pulls. */
    static final int FLOOR = 12 * 1024;

    /** The limit for this player's updates (bytes a second, as encoded, before compression); 0: none. */
    public volatile int limit;
    /** Latest report: queue (ms) and arrival rate (bytes a second, on the wire); when it came. */
    public volatile int queuedMs, arriving;
    public volatile long reportedAt;
    private int over;
    private long cutAt;
    /** For the log: times lowered, the worst queue reported, since last asked. */
    public int cuts, worstMs;

    /** An update of raw bytes went out as wire bytes (game thread). */
    void sent(int raw, int wire) {
        long now = System.currentTimeMillis();
        winRaw += raw; winWire += wire;
        if (winStart == 0) winStart = now;
        if (now - winStart >= 500) {
            float span = (now - winStart) / 1000f;
            float w = winWire / span;
            wireRate = wireRate < 0 ? w : wireRate * 0.5f + w * 0.5f;
            if (winWire > 0) ratio = ratio < 0 ? (float) winRaw / winWire : ratio * 0.5f + 0.5f * winRaw / winWire;
            winStart = now; winRaw = 0; winWire = 0;
        }
    }
    private long winStart, winRaw, winWire;
    /** Bytes a second going out to this player by UDP (wire), and update bytes per wire byte, lately; -1: not yet. */
    private volatile float wireRate = -1f, ratio = -1f;

    /** The joiner's report came (network thread). */
    void reported(int q, int rate) { queuedMs = Math.max(0, q); arriving = Math.max(0, rate); reportedAt = System.currentTimeMillis(); fresh = true; }
    private volatile boolean fresh;

    /** Game thread, each update: takes in a new report if any. need: what the battle's updates need (bytes a second). */
    public void step(long now, float need, int rttMs) {
        if (!fresh) return;
        fresh = false;
        step(now, queuedMs, arriving, need, rttMs);
    }

    /** As above with the report given (tests). */
    public void step(long now, int q, int rate, float need, int rttMs) {
        if (q > worstMs) worstMs = q;
        over = q > ON_MS ? Math.max(over + 1, q > 2 * ON_MS ? 2 : 0) : 0; // (a long queue at once: no need to wait for a second report)
        float raw = ratio > 0 ? ratio : 1f;
        if (over >= 1 && rate > 0) carries = rate; // queued: what arrives is what the road carries
        if (over >= 2) {
            // Lower at once, then again only if a round trip later the queue is not going down (while it drains, as
            // it should, the limit stays: lowering on would end far under what the road takes).
            // (A new spell of queueing - two reports over after one not - is lowered for at once too.)
            if (limit == 0 || over == 2 || (now - cutAt > Math.max(500, rttMs + 250) && q > queuedAtCut * 0.8f)) {
                float share = Math.max(0.5f, Math.min(0.85f, 0.9f - q / 2000f)); // the longer the queue, the faster it drains
                int target = (int) (carries * raw * share);
                limit = Math.max(FLOOR, limit == 0 || target < limit ? target : (int) (limit * 0.85f));
                cutAt = now;
                queuedAtCut = q;
                cuts++;
            }
        } else if (limit > 0 && q <= ON_MS && now - cutAt >= 1000 && now - steeredAt >= 500 && wireRate > 0) {
            // Not queued: steer what goes out (wire bytes, which is what the road takes; the limit counts update
            // bytes, which compress more or less as the battle goes) to 90% of what the road was seen to carry, and
            // feel upward 2% each half second while nothing queues (others on the road may have stopped).
            if (q < CLEAR_MS) carries = (int) (carries * 1.02f);
            float aim = carries * (q < CLEAR_MS ? 0.9f : 0.8f);
            float f = Math.max(0.8f, Math.min(1.1f, aim / Math.max(1f, wireRate)));
            limit = Math.max(FLOOR, (int) (limit * f));
            steeredAt = now;
            if (need > 0 && limit > need * 1.3f) limit = 0; // (well over what the battle needs: no limit)
        }
    }

    private int carries, queuedAtCut;
    private long steeredAt;

    /** For the log (null if nothing to say). */
    public String describe() {
        int c = cuts, w = worstMs;
        cuts = 0; worstMs = 0;
        if (limit == 0 && c == 0 && w < ON_MS) return null;
        return (limit > 0 ? "paced to " + limit / 1024 + " KB/s" : "not paced now") + " (worst queue on the way " + w + " ms, arriving "
                + arriving / 1024 + " KB/s" + (c > 0 ? ", lowered " + c + " times" : "") + ")";
    }
}
