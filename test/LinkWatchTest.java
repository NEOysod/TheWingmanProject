import wingman.net.LinkWatch;

/** wingman.net.LinkWatch: a link filling up is told from its round trip. Run: java -cp build/classes:build/test LinkWatchTest */
public class LinkWatchTest {
    static int checks, failed;
    static void check(boolean ok, String what) { checks++; if (!ok) failed++; System.out.println((ok ? "ok   " : "FAIL ") + what); }

    /** Round trips (ms) every 0.5 s; returns the chokes. */
    static int run(LinkWatch w, long[] t, int... rtts) {
        int chokes = 0;
        for (int r : rtts) { t[0] += 500; if (w.sample(t[0], r)) chokes++; }
        return chokes;
    }

    public static void main(String[] a) {
        LinkWatch w = new LinkWatch();
        long[] t = { 1000 };
        check(run(w, t, 300, 310, 305, 320, 300, 315, 330, 300, 310, 300) == 0 && !w.bloated, "a steady 300 ms link with some jitter: left alone");
        check(run(w, t, 380) == 0, "one round trip a little high: nothing");
        check(run(w, t, 600) == 0, "a jump to 600 ms: nothing yet (it has to last a second)");
        int c = run(w, t, 900, 1400);
        check(c == 1 && w.bloated, "still high a second on: filling, limited once (" + c + ")");
        c = run(w, t, 1900, 2400, 2700);
        check(c == 1, "while it stays high: limited again every 1.5 s, no more (" + c + ")");
        c = run(w, t, 1500, 700, 420);
        check(c == 0 && w.bloated, "draining but still over half the margin: still filling");
        run(w, t, 330);
        check(!w.bloated && w.usualMs == 300, "back near 300: not filling; usual still 300 (" + w.usualMs + ")");
        LinkWatch slow = new LinkWatch();
        long[] t2 = { 1000 };
        check(run(slow, t2, 900, 950, 920, 980, 1000, 940, 990) == 0, "a link that is always slow (900 ms): margin is half of it, left alone");
        check(run(new LinkWatch(), new long[] { 0 }, 300, 2000, 2000, 2000) == 0, "the first two seconds: only learning");
        System.out.println(failed == 0 ? "LINKWATCH PASSED (" + checks + " checks)" : "LINKWATCH FAILED (" + failed + " of " + checks + ")");
        if (failed > 0) System.exit(1);
    }
}
