package wingman.net;

/**
 * A road that holds updates up for 1.5 s, then delivers them in one burst (Dec 6 timeline), at 60 frames a second
 * with 30 updates a second, a ship circling at 250 units a second. Before: guessed on for up to a second, then put
 * straight (a leap of hundreds of units in one frame). Now: held within a quarter second past the newest update,
 * then played through the burst a few times faster: no frame moves it much more than its own motion.
 */
public class StallTest {
    static int checks, failed;
    static void check(String what, boolean ok) { checks++; if (!ok) { failed++; System.out.println("FAIL: " + what); } else System.out.println("ok: " + what); }

    static float[] at(float t) {
        float r = 800f, sp = 250f, w = sp / r;
        return new float[] { r * (float) Math.cos(w * t), r * (float) Math.sin(w * t), -sp * (float) Math.sin(w * t), sp * (float) Math.cos(w * t) };
    }

    /** Worst one-frame move (units) and worst distance from the host's ship at the moment shown. */
    static float[] run(boolean smooth) {
        Smoother.Track tr = new Smoother.Track();
        Smoother.ShowClock sc = new Smoother.ShowClock();
        float clock = 0f, newest = -1000f, lastX = Float.NaN, lastY = 0f, worstStep = 0f, worstOff = 0f, nextUpdate = 0f;
        java.util.ArrayDeque<Float> road = new java.util.ArrayDeque<Float>();
        for (int fr = 0; fr < 600; fr++) {
            float amount = 1 / 60f; clock += amount;
            while (nextUpdate <= clock) { road.add(nextUpdate); nextUpdate += 1 / 30f; }
            boolean stalled = clock > 4f && clock < 5.5f;
            while (!stalled && !road.isEmpty()) { // delivered (a stall: all at once when it ends)
                float t = road.poll(); float[] s = at(t);
                tr.push(t, s[0], s[1], s[2], s[3], Float.NaN, Float.NaN, 90f, 0f, 0f);
                newest = Math.max(newest, t);
            }
            float aim = clock - 0.03f; // the newest updates' time, as the joiner works it out (a constant delay here)
            float show = smooth ? sc.step(aim, newest, amount) : aim;
            tr.sample(show, smooth, 1f, 0.25f, false);
            float[] truth = at(show);
            if (fr > 30) {
                if (!Float.isNaN(lastX)) worstStep = Math.max(worstStep, (float) Math.hypot(tr.mx - lastX, tr.my - lastY));
                worstOff = Math.max(worstOff, (float) Math.hypot(tr.mx - truth[0], tr.my - truth[1]));
            }
            lastX = tr.mx; lastY = tr.my;
        }
        return new float[] { worstStep, worstOff };
    }

    public static void main(String[] a) {
        float[] before = run(false), now = run(true);
        System.out.printf("before: worst one-frame move %.0f units, furthest from the host's ship at the moment shown %.0f%n", before[0], before[1]);
        System.out.printf("now:    worst one-frame move %.0f units, furthest from the host's ship at the moment shown %.0f%n", now[0], now[1]);
        // its own motion is 250/60 = 4 units a frame; catching up at 4x, 17
        check("after a 1.5 s stall no frame leaps (worst " + Math.round(now[0]) + " units, was " + Math.round(before[0]) + ")", now[0] < 20f && before[0] > 100f);
        check("and the copy stays on the host's path at the moment it shows (" + Math.round(now[1]) + " units off)", now[1] < 15f);
        // steady updates: the shown moment is the plain aim, untouched
        Smoother.ShowClock sc = new Smoother.ShowClock();
        float worst = 0f, clock = 0f;
        for (int fr = 0; fr < 300; fr++) { clock += 1 / 60f; float newest = (float) Math.floor((clock - 0.03f) * 30f) / 30f; float s = sc.step(clock - 0.03f, newest, 1 / 60f); if (fr > 5) worst = Math.max(worst, Math.abs(s - (clock - 0.03f))); }
        // before the first update: the joiner passes -1 (its "none"); the clock must run, not hold
        Smoother.ShowClock first = new Smoother.ShowClock();
        float fc = 0f, fs = 0f;
        for (int fr = 0; fr < 120; fr++) { fc += 1 / 60f; fs = first.step(fc, -1f, 1 / 60f); }
        check("before any update the shown moment runs on (" + Math.round((fc - fs) * 1000f) + " ms behind, " + first.heldFrames + " frames held)", Math.abs(fc - fs) < 0.001f && first.heldFrames == 0);
        Smoother.ShowClock nan = new Smoother.ShowClock();
        fc = 0f; for (int fr = 0; fr < 120; fr++) { fc += 1 / 60f; fs = nan.step(fc, Float.NaN, 1 / 60f); }
        check("NaN as the newest also counts as none", Math.abs(fc - fs) < 0.001f && nan.heldFrames == 0);
        check("with updates arriving steadily it shows just what it did before (" + Math.round(worst * 1000f) + " ms apart at most)", worst < 0.001f);
        System.out.println(failed == 0 ? "STALL PASSED (" + checks + " checks)" : "STALL FAILED (" + failed + " of " + checks + ")");
        System.exit(failed == 0 ? 0 : 1);
    }
}
