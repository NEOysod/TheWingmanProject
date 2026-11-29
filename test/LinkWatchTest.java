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
        // limited only while the round trip isn't coming down
        LinkWatch d = new LinkWatch();
        long[] t3 = { 1000 };
        run(d, t3, 300, 300, 300, 300, 300, 300);
        c = run(d, t3, 2000, 2700, 2700, 2700, 2000, 1500, 1100, 800, 600, 450);
        check(c == 1, "a spike that drains: limited once, not again while it comes down (" + c + ")");

        // the limit won back quickly once the link drained
        wingman.net.Budget b = new wingman.net.Budget();
        for (int i = 0; i < 60; i++) b.offered(1500, 1f / 30f); // 45 KB/s needed
        long ns = 1000000000L, at = 10 * ns;
        b.filling();
        for (int i = 0; i < 6; i++) b.choked();
        int low = b.autoLimit;
        b.holding = true;
        b.clean(at += ns);
        check(b.autoLimit == low, "while filling: not raised (" + low + " B/s)");
        b.holding = false;
        b.drained(at);
        int secs = 0;
        while (b.autoLimit > 0 && secs < 60) { secs++; b.clean(at += ns); }
        check(b.autoLimit == 0 && secs <= 8, "drained: no limit again within " + secs + " s (was cut to " + low / 1024 + " KB/s)");
        wingman.net.Budget slowWay = new wingman.net.Budget();
        for (int i = 0; i < 60; i++) slowWay.offered(1500, 1f / 30f);
        for (int i = 0; i < 6; i++) slowWay.choked();
        secs = 0;
        long at2 = System.nanoTime();
        while (slowWay.autoLimit > 0 && secs < 120) { secs++; slowWay.clean(at2 += ns); }
        check(secs > 30 && secs < 120, "a limit from our own queue backing up (no LinkWatch) still eases off the old slow way (" + secs + " s)");

        System.out.println(failed == 0 ? "LINKWATCH PASSED (" + checks + " checks)" : "LINKWATCH FAILED (" + failed + " of " + checks + ")");
        if (failed > 0) System.exit(1);
    }
}
