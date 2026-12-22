package wingman.net;

/**
 * A wreck our own ship rams. Wrecks are steered to where the host has them, and that word is a round trip old: steered
 * on through a ram, the wreck was put back into our ship's way every frame with the host's speed, as if nothing could
 * move it, and threw our ship about. So while our ship is at it, this game's own collision moves the wreck (as the
 * host's does there, our ship ramming it there too), with only a light pull to the host's place; a moment after the
 * last knock it is steered again, gently at first.
 */
public final class Nudge {
    /** Speed changed by more than this since we set it: something hit it (a wreck has no engines). */
    static final float KNOCK = 4f;
    /** Pulls toward the host's place, share of the gap a second: steered, just after a ram, during one. */
    static final float STEERED = 8f, AFTER = 3f, RAMMED = 1.2f;
    private float setVx, setVy, setAt = -100f, until = -100f;

    /** Before steering, each frame: its speed now, whether our ship is at it, the round trip (s, below 0: not known). */
    public boolean rammed(float clock, float vx, float vy, boolean ourShipAtIt, float roundTrip) {
        float dx = vx - setVx, dy = vy - setVy;
        if (ourShipAtIt && clock - setAt < 0.25f && dx * dx + dy * dy > KNOCK * KNOCK) {
            float rt = roundTrip < 0f ? 0.2f : Math.min(1f, roundTrip);
            until = clock + 0.3f + rt;
        }
        return clock < until;
    }

    /** The speed it was left with this frame. */
    public void left(float clock, float vx, float vy) { setVx = vx; setVy = vy; setAt = clock; }

    public float pull(float clock) { return clock < until ? RAMMED : clock < until + 0.7f ? AFTER : STEERED; }
}
