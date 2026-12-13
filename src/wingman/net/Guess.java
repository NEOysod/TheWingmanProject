package wingman.net;

/**
 * How a ship or missile is carried on between updates that speak of it (Dec 6), the same on the joiner (Smoother's
 * Track, from the newest real state it holds) and on the host (Budget, from the newest real state it sent: what the
 * joiner is showing, so the ships it shows furthest off go first when not everything fits).
 *
 * Until now: straight on at the last speed, plus the last acceleration for a quarter of a second. A ship circling
 * (most of a fight: orbiting, strafing round a target) keeps accelerating sideways for as long as it turns, so the
 * straight guess fell outside the curve within a few tenths of a second. Here the acceleration is split: across
 * the path it turns the speed's direction (at most MAX_TURN radians a second), for the whole time carried; along
 * the path it speeds up or slows for at most accReach (engines reach their top speed and stop adding).
 */
public final class Guess {
    private Guess() {}

    /** Fastest a guessed path turns (radians a second): more is a knock or a burst, not a curve. */
    public static final float MAX_TURN = 2.5f;
    /** Below this speed (units a second) the direction means little: straight on, as before. */
    private static final float SLOW = 20f;

    /**
     * Carry a thing at speed (vx, vy) with acceleration (ax, ay) on for {@code age} seconds. out: x offset, y offset,
     * vx, vy at the end.
     */
    public static void carry(float vx, float vy, float ax, float ay, float age, float accReach, float[] out) {
        float sp2 = vx * vx + vy * vy;
        float aa = Math.min(age, accReach);
        if (age <= 0f || sp2 < SLOW * SLOW) {
            out[0] = (vx + 0.5f * ax * aa) * age; out[1] = (vy + 0.5f * ay * aa) * age;
            out[2] = vx + ax * aa; out[3] = vy + ay * aa;
            return;
        }
        float sp = (float) Math.sqrt(sp2);
        float along = (vx * ax + vy * ay) / sp;              // speeding up (+) or slowing (-)
        float turn = (vx * ay - vy * ax) / sp2;               // radians a second, + to the left
        if (turn > MAX_TURN) turn = MAX_TURN; else if (turn < -MAX_TURN) turn = -MAX_TURN;
        if (Math.abs(turn) * age < 0.01f) {                   // a straight line: no need to step
            float ux = vx / sp, uy = vy / sp;
            float d = sp * age + 0.5f * along * aa * aa + along * aa * (age - aa);
            out[0] = ux * d; out[1] = uy * d;
            float s2 = Math.max(0f, sp + along * aa);
            out[2] = ux * s2; out[3] = uy * s2;
            return;
        }
        int steps = Math.max(2, Math.min(25, (int) Math.ceil(age / 0.04f)));
        float h = age / steps, px = 0f, py = 0f, cx = vx / sp, cy = vy / sp, s = sp, t = 0f;
        float c = (float) Math.cos(turn * h), sn = (float) Math.sin(turn * h);
        for (int i = 0; i < steps; i++) {
            float s0 = s;
            if (t < accReach) s = Math.max(0f, s + along * Math.min(h, accReach - t));
            // midpoint of the step: half a turn and the average speed
            float hc = (float) Math.cos(turn * h * 0.5f), hs = (float) Math.sin(turn * h * 0.5f);
            float mx = cx * hc - cy * hs, my = cx * hs + cy * hc;
            px += mx * 0.5f * (s0 + s) * h; py += my * 0.5f * (s0 + s) * h;
            float nx = cx * c - cy * sn, ny = cx * sn + cy * c;
            cx = nx; cy = ny; t += h;
        }
        out[0] = px; out[1] = py; out[2] = cx * s; out[3] = cy * s;
    }

    /** Updates further apart than this (s) say too little about acceleration; closer than MEASURE_MIN, too noisy. */
    public static final float MEASURE_MIN = 0.01f, MEASURE_MAX = 0.5f;

    /**
     * The acceleration (one axis) to carry on with after a new real state: measured from the speed change since the
     * previous one ({@code dt} seconds before) and blended with the old measure; 0 when there is no previous state or
     * the gap is outside MEASURE_MIN..MEASURE_MAX. The one rule for both ends: the joiner's track (Smoother.Track)
     * and the host's Budget, which must guess the joiner's copy exactly as the joiner does.
     */
    public static float measure(boolean hasOld, float oldAcc, float oldV, float newV, float dt, float vx, float vy) {
        if (!hasOld || !(dt > MEASURE_MIN && dt <= MEASURE_MAX)) return 0f;
        return blend(oldAcc, (newV - oldV) / dt, vx, vy);
    }

    /**
     * A new measure of acceleration from two speeds: half the new, half the old, held to what a ship can do
     * (a burst or a knock measured as acceleration would send the guess wild).
     */
    public static float blend(float old, float measured, float vx, float vy) {
        float a = 0.5f * old + 0.5f * measured;
        float cap = 400f + 4f * (float) Math.sqrt(vx * vx + vy * vy);
        return a > cap ? cap : a < -cap ? -cap : a;
    }
}
