package wingman.net;

import java.util.*;

/**
 * A busy fight at a 300 ms round trip, end to end (Dec 6): the host's updates cut down to what the road takes
 * (Budget), each built on the update the joiner confirmed a round trip ago, decoded, and carried on by the
 * joiner's track. How far the joiner's copies are from the host's ships, with and without the rules that a guess
 * never replaces a newer real state and that a curving ship is guessed along its curve.
 */
public class GuessTest {
    static int checks, failed;
    static void check(String what, boolean ok) { checks++; if (!ok) { failed++; System.out.println("FAIL: " + what); } else System.out.println("ok: " + what); }

    static final int SHIPS = 60;
    /** Each ship: circling (radius, speed, phase), or flying straight and turning now and then. */
    static float[][] truth(float t) {
        float[][] s = new float[SHIPS][4];
        for (int i = 0; i < SHIPS; i++) {
            if (i % 4 == 3) { // jinking: a new heading every 0.6 s, turning hard between
                float seg = (float) Math.floor(t / 0.6f), u = t - seg * 0.6f;
                float h0 = (float) Math.sin(seg * 1.7f + i) * 2f, h1 = (float) Math.sin((seg + 1) * 1.7f + i) * 2f;
                float x = 0f, y = 0f;
                for (int k = 0; k <= (int) (t * 60); k++) { // integrate the path (60 steps a second)
                    float tk = k / 60f, sg = (float) Math.floor(tk / 0.6f), uk = tk - sg * 0.6f;
                    float a0 = (float) Math.sin(sg * 1.7f + i) * 2f, a1 = (float) Math.sin((sg + 1) * 1.7f + i) * 2f;
                    float hk = a0 + (a1 - a0) * uk / 0.6f;
                    x += 250f * (float) Math.cos(hk) / 60f; y += 250f * (float) Math.sin(hk) / 60f;
                }
                float h = h0 + (h1 - h0) * u / 0.6f;
                s[i][0] = x + i * 100f; s[i][1] = y; s[i][2] = 250f * (float) Math.cos(h); s[i][3] = 250f * (float) Math.sin(h);
            } else if (i % 3 != 2) { // orbiting a target, as most ships in a fight
                float r = 500f + 40f * i, sp = 120f + 4f * i, w = sp / r, a = w * t + i;
                float dir = i % 2 == 0 ? 1f : -1f;
                s[i][0] = (float) (r * Math.cos(dir * a)) + i * 100f; s[i][1] = (float) (r * Math.sin(dir * a));
                s[i][2] = (float) (-dir * sp * Math.sin(dir * a)); s[i][3] = (float) (dir * sp * Math.cos(dir * a));
            } else { // straight on, speeding up and slowing
                float sp = 200f + 100f * (float) Math.sin(t * 0.7f + i);
                float d = 200f * t - (100f / 0.7f) * ((float) Math.cos(t * 0.7f + i) - (float) Math.cos(i)) ;
                s[i][0] = d; s[i][1] = i * 150f; s[i][2] = sp; s[i][3] = 0f;
            }
        }
        return s;
    }

    /** Returns the joiner's average and 99th percentile error, units. */
    static float[] run(boolean basisRule, int lag, int limit) throws Exception {
        SnapshotCodec.Encoder en = new SnapshotCodec.Encoder(); SnapshotCodec.Decoder de = new SnapshotCodec.Decoder();
        Budget b = new Budget(); b.autoLimit = limit;
        ArrayDeque<Integer> acks = new ArrayDeque<Integer>();
        int held = -1;
        Smoother.Track[] tr = new Smoother.Track[SHIPS];
        float[] realAt = new float[SHIPS];
        for (int i = 0; i < SHIPS; i++) { tr[i] = new Smoother.Track(); realAt[i] = -100f; }
        List<Float> errs = new ArrayList<Float>();
        float t = 5f;
        for (int f = 0; f < 600; f++) {
            float dt = 1 / 30f; t += dt;
            float[][] tru = truth(t);
            Snapshot s = new Snapshot(); s.tick = f; s.hostTime = t;
            for (int i = 0; i < SHIPS; i++) {
                Snapshot.ShipState st = new Snapshot.ShipState(); st.netId = i + 1; st.x = tru[i][0]; st.y = tru[i][1]; st.vx = tru[i][2]; st.vy = tru[i][3]; st.hull = 1f; st.facing = 90f;
                s.ships.add(st);
            }
            byte[] full = en.encode(s, held);
            byte[] w = b.fit(s, full, en, held, dt);
            Snapshot g = de.decode(w);
            acks.add(g == null ? -1 : f);
            if (acks.size() > lag) { int k = acks.poll(); if (k >= 0) held = k; }
            if (g == null) continue;
            for (Snapshot.ShipState st : g.ships) {
                int i = st.netId - 1;
                if (basisRule && st.carried && st.basis < realAt[i] - 0.0005f) continue;
                if (!st.carried) realAt[i] = t;
                tr[i].push(t, st.x, st.y, st.vx, st.vy, Float.NaN, Float.NaN, st.facing, 0f, 0f);
            }
            if (f < 120) continue;
            for (int i = 0; i < SHIPS; i++) {
                if (tr[i].empty()) continue;
                tr[i].sample(t, false, 1f, 0.25f, false);
                errs.add((float) Math.hypot(tr[i].mx - tru[i][0], tr[i].my - tru[i][1]));
            }
        }
        lastLeftOut = b.leftOut; lastCut = b.cut;
        Collections.sort(errs);
        float sum = 0f; for (float e : errs) sum += e;
        return new float[] { sum / errs.size(), errs.get(errs.size() * 99 / 100) };
    }

    static int lastLeftOut, lastCut;

    public static void main(String[] a) throws Exception {
        { // the guess along a curve, against straight on
            float r = 800f, sp = 250f, w = sp / r, worstCurve = 0f, worstStraight = 0f;
            float[] out = new float[4];
            for (float age = 0.1f; age <= 0.71f; age += 0.1f) {
                float tx = r * (float) Math.cos(w * age) - r, ty = r * (float) Math.sin(w * age); // from (r,0) going up
                Guess.carry(0f, sp, -sp * w, 0f, age, 0.25f, out);
                worstCurve = Math.max(worstCurve, (float) Math.hypot(out[0] - tx, out[1] - ty));
                float aa = Math.min(age, 0.25f), sx = 0.5f * (-sp * w) * aa * age, sy = sp * age;
                worstStraight = Math.max(worstStraight, (float) Math.hypot(sx - tx, sy - ty));
            }
            check("a ship circling at 250 u/s, guessed 0.1-0.7 s on: along its curve within " + Math.round(worstCurve) + " units, straight on " + Math.round(worstStraight),
                    worstCurve < 3f && worstStraight > 10f * worstCurve);
        }
        float[] none = run(true, 9, 0);
        float[] oldRule = run(false, 9, 6 * 1024);
        float[] newRule = run(true, 9, 6 * 1024);
        int lo = lastLeftOut, cu = lastCut;
        float[] low = run(true, 1, 6 * 1024);
        System.out.printf("60 ships, 30 updates a second: everything sent: average %.1f, 99%% within %.1f units%n", none[0], none[1]);
        System.out.printf("cut to 6 KB/s at 300 ms, any guess taken: average %.1f, 99%% within %.1f%n", oldRule[0], oldRule[1]);
        System.out.printf("cut to 6 KB/s at 300 ms, a guess never over a newer real state: average %.1f, 99%% within %.1f (%d updates cut, %d ship states left out)%n", newRule[0], newRule[1], cu, lo);
        System.out.printf("cut to 6 KB/s at 33 ms: average %.1f, 99%% within %.1f%n", low[0], low[1]);
        check("busy fight at 300 ms: old guesses no longer put over newer states (99% within " + Math.round(newRule[1]) + " units, was " + Math.round(oldRule[1]) + ")",
                newRule[1] * 3f < oldRule[1]);
        check("busy fight at 300 ms: copies within 25 units nearly always", newRule[1] < 25f);
        check("and about as close as at 33 ms (" + Math.round(low[1]) + ")", newRule[1] < low[1] * 2f + 5f);
        System.out.println(failed == 0 ? "GUESS PASSED (" + checks + " checks)" : "GUESS FAILED (" + failed + " of " + checks + ")");
        System.exit(failed == 0 ? 0 : 1);
    }
}
