package wingman.net;

/** The Pacer on reports alone: a real queue paces, a queue the round trip doesn't show (a clock set) doesn't. */
public class PacerTest {
    static int checks, failed;
    static void check(String what, boolean ok) { checks++; if (!ok) { failed++; System.out.println("FAIL: " + what); } else System.out.println("ok: " + what); }

    public static void main(String[] a) {
        long t = 1_000_000L;
        {   // a PC's clock set back 5 s: every report says 5 s of queue, the round trip stays 280 ms
            Pacer p = new Pacer();
            for (int i = 0; i < 40; i++) { t += 250; p.step(t, i < 4 ? 10 : 5000, 60 * 1024, 80 * 1024f, 280); }
            check("a queue the round trip doesn't show leaves the updates alone (limit " + p.limit + ", " + p.clockSteps + " held)", p.limit == 0 && p.clockSteps > 0);
        }
        {   // a real queue: the round trip climbs with it
            Pacer p = new Pacer();
            for (int i = 0; i < 4; i++) { t += 250; p.step(t, 10, 60 * 1024, 80 * 1024f, 280); }
            for (int i = 0; i < 8; i++) { t += 250; p.step(t, 600, 60 * 1024, 80 * 1024f, 280 + 600); }
            check("a real queue (round trip up as much) paces the updates (limit " + p.limit + ")", p.limit > 0 && p.limit < 80 * 1024);
        }
        System.out.println(failed == 0 ? "PACER PASSED (" + checks + " checks)" : "PACER FAILED (" + failed + " of " + checks + ")");
        System.exit(failed == 0 ? 0 : 1);
    }
}
