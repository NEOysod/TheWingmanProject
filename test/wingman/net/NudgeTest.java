package wingman.net;

/** Nudge: a wreck is steered to the host's place until our own ship rams it, then left to the collision for a moment. */
public class NudgeTest {
    static int checks, failed;
    static void check(String what, boolean ok) { checks++; if (!ok) { failed++; System.out.println("FAIL: " + what); } else System.out.println("ok: " + what); }

    public static void main(String[] a) {
        Nudge n = new Nudge();
        check("nothing set yet: no ram", !n.rammed(0f, 50f, 0f, true, 0.015f));
        n.left(0f, 10f, 0f);
        check("drifting as set: no ram", !n.rammed(0.016f, 10f, 0.5f, true, 0.015f));
        check("steered firmly", n.pull(0.016f) == Nudge.STEERED);
        check("knocked by something else, we are far: no ram", !n.rammed(0.016f, 60f, 0f, false, 0.015f));
        check("knocked by us: a ram", n.rammed(0.016f, 60f, 0f, true, 0.015f));
        check("only a light pull during it", n.pull(0.02f) == Nudge.RAMMED);
        n.left(0.016f, 60f, 0f);
        check("still going a moment later, no new knock", n.rammed(0.2f, 60f, 0f, true, 0.015f));
        check("over soon after the last knock (15 ms link)", !n.rammed(0.40f, 60f, 0f, true, 0.015f));
        check("gentle at first", n.pull(0.40f) == Nudge.AFTER);
        check("then firm again", n.pull(1.5f) == Nudge.STEERED);
        Nudge far = new Nudge();
        far.left(0f, 0f, 0f);
        far.rammed(0.016f, 30f, 0f, true, 0.3f);
        check("a slow link: left longer, till the host's word of the ram is back", far.rammed(0.55f, 0f, 0f, false, 0.3f));
        // Pushed for two seconds with the host's word a round trip behind: the gap stays small, the wreck keeps moving.
        Nudge p = new Nudge();
        float dt = 1f / 60f, x = 0f, v = 0f, ship = 80f, rt = 0.1f;
        p.left(0f, 0f, 0f);
        boolean threwBack = false;
        for (int i = 1; i <= 120; i++) {
            float t = i * dt, host = Math.max(0f, t - rt) * ship; // the host's wreck, pushed at the same speed, as we hear of it
            v = ship; x += v * dt;
            boolean r = p.rammed(t, i == 1 ? v : v + 5f, 0f, true, rt);
            float gap = host - x;
            x += gap * Math.min(1f, dt * p.pull(t));
            if (!r) v = 0f;
            if (!r) threwBack = true;
            p.left(t, v, 0f);
        }
        check("pushed for 2 s: never stopped in our way", !threwBack);
        check("and stays with the host's (" + Math.abs(2f * ship - x) + " units off)", Math.abs(2f * ship - x) < 15f);
        System.out.println(failed == 0 ? "NudgeTest OK (" + checks + " checks)" : "NudgeTest FAILED " + failed + "/" + checks);
        if (failed > 0) System.exit(1);
    }
}
