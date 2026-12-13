package wingman.net;

/**
 * The host's Budget guesses where the joiner shows each ship from what it sent, so both ends must measure
 * acceleration from the same states the same way (Guess.measure). Fed one stream of real states, the joiner's
 * track and the host's budget must end with the same acceleration: steady, curving, with gaps too short or too
 * long to measure from, and with the same moment sent twice.
 */
public class MeasureTest {
    static int checks, failed;
    static void check(String what, boolean ok) { checks++; if (!ok) { failed++; System.out.println("FAIL: " + what); } else System.out.println("ok: " + what); }

    static void same(String what, float[][] states) {
        Smoother.Track tr = new Smoother.Track();
        for (float[] s : states) tr.push(s[0], s[1], s[2], s[3], s[4], Float.NaN, Float.NaN, 0f, 0f, 0f);
        float[] host = Budget.measuredAfter(states);
        boolean ok = Math.abs(tr.newestAx() - host[0]) < 1e-3f && Math.abs(tr.newestAy() - host[1]) < 1e-3f;
        check(what + ": joiner " + fmt(tr.newestAx(), tr.newestAy()) + ", host " + fmt(host[0], host[1]), ok);
    }

    static String fmt(float a, float b) { return String.format("(%.2f, %.2f)", a, b); }

    public static void main(String[] a) {
        // t, x, y, vx, vy
        float[][] circle = new float[40][];
        for (int i = 0; i < 40; i++) { float t = i / 30f, w = 1.2f; circle[i] = new float[] { t, 300f * (float) Math.cos(w * t), 300f * (float) Math.sin(w * t), -360f * (float) Math.sin(w * t), 360f * (float) Math.cos(w * t) }; }
        same("circling, every 1/30 s", circle);
        same("one state only", new float[][] { { 0f, 0f, 0f, 100f, 0f } });
        same("speeding up, then a 0.8 s gap (too long to measure)", new float[][] { { 0f, 0f, 0f, 100f, 0f }, { 0.1f, 10f, 0f, 120f, 0f }, { 0.2f, 22f, 0f, 140f, 0f }, { 1.0f, 140f, 0f, 150f, 30f } });
        same("two states 5 ms apart (too close)", new float[][] { { 0f, 0f, 0f, 100f, 0f }, { 0.1f, 10f, 0f, 120f, 0f }, { 0.105f, 10.6f, 0f, 121f, 0f } });
        same("the same moment twice, same figures", new float[][] { { 0f, 0f, 0f, 100f, 0f }, { 0.1f, 10f, 0f, 130f, 10f }, { 0.1f, 10f, 0f, 130f, 10f }, { 0.2f, 23f, 1f, 150f, 15f } });
        System.out.println(failed == 0 ? "MEASURE PASSED (" + checks + " checks)" : "MEASURE FAILED (" + failed + " of " + checks + ")");
        System.exit(failed == 0 ? 0 : 1);
    }
}
