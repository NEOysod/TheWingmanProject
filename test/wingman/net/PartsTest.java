package wingman.net;

/**
 * The traffic line's breakdown of position updates by part (SnapshotCodec.PART_NAMES): every byte of each update
 * is counted once, on the host (Encoder.lastParts, the last one encoded: what goes out after Budget.fit) and on the
 * joiner (Decoder.takeParts), and both ends count an update alike. Ships that move, turn, fire and take damage, and
 * missiles; updates in full and built on older ones, some cut down by a bandwidth limit.
 */
public class PartsTest {
    static int checks, failed;
    static void check(String what, boolean ok) { checks++; if (!ok) { failed++; System.out.println("FAIL: " + what); } else System.out.println("ok: " + what); }

    public static void main(String[] a) throws Exception {
        SnapshotCodec.Encoder en = new SnapshotCodec.Encoder();
        SnapshotCodec.Decoder de = new SnapshotCodec.Decoder();
        Budget b = new Budget();
        b.autoLimit = 4000;
        long[] hostAll = new long[SnapshotCodec.PARTS], joinerAll = new long[SnapshotCodec.PARTS];
        long bytes = 0;
        int mismatchSize = 0, mismatchEnds = 0, held = -1;
        java.util.ArrayDeque<Integer> acks = new java.util.ArrayDeque<Integer>();
        for (int f = 0; f < 300; f++) {
            float t = 5f + f / 30f;
            Snapshot s = new Snapshot(); s.tick = f; s.hostTime = t;
            for (int i = 0; i < 30; i++) {
                Snapshot.ShipState st = new Snapshot.ShipState();
                st.netId = i + 1;
                float w = 0.3f + i * 0.02f;
                st.x = 1000f * (float) Math.cos(w * t) + i * 40f; st.y = 1000f * (float) Math.sin(w * t);
                st.vx = -300f * (float) Math.sin(w * t); st.vy = 300f * (float) Math.cos(w * t);
                st.facing = (t * 40f + i * 10f) % 360f; st.angVel = 40f;
                st.hull = 1f - (f % 100) / 200f; st.cr = 0.7f; st.flux = (f * 37 + i * 11) % 3000; st.hardFlux = st.flux / 3f;
                st.firing = (f + i) % 5 == 0 ? 3L : 0L;
                st.weaponAngles = new short[] { (short) (f * 3 + i), (short) (f * 5) };
                st.shotTotals = new byte[] { (byte) (f / 7), (byte) (f / 11) };
                s.ships.add(st);
            }
            for (int m = 0; m < 20; m++) {
                Snapshot.MissileState ms = new Snapshot.MissileState();
                ms.id = 1000 + (f / 30) * 20 + m;
                ms.x = m * 50f + f * 10f; ms.y = m * 30f; ms.vx = 600f; ms.vy = 10f * m; ms.facing = 5f;
                s.missiles.add(ms);
            }
            byte[] full = en.encode(s, held);
            byte[] sent = b.fit(s, full, en, held, 1 / 30f);
            long sum = 0;
            for (long p : en.lastParts) sum += p;
            if (sum != sent.length) mismatchSize++;
            for (int i = 0; i < hostAll.length; i++) hostAll[i] += en.lastParts[i];
            bytes += sent.length;
            long[] before = joinerAll.clone();
            Snapshot g = de.decode(sent);
            de.takeParts(joinerAll);
            long[] got = new long[SnapshotCodec.PARTS];
            for (int i = 0; i < got.length; i++) got[i] = joinerAll[i] - before[i];
            if (g != null && !java.util.Arrays.equals(got, en.lastParts)) mismatchEnds++;
            acks.add(g == null ? -1 : f);
            if (acks.size() > 6) { int k = acks.poll(); if (k >= 0) held = k; }
        }
        check("every byte of each update sent is counted once on the host (" + mismatchSize + " updates off)", mismatchSize == 0);
        check("the joiner counts each update it reads as the host did (" + mismatchEnds + " updates differ)", mismatchEnds == 0);
        long total = 0;
        for (long p : hostAll) total += p;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < hostAll.length; i++) if (hostAll[i] > 0) sb.append(sb.length() > 0 ? ", " : "").append(SnapshotCodec.PART_NAMES[i]).append(' ').append(Math.round(hostAll[i] * 100f / total)).append('%');
        System.out.println("  " + bytes + " bytes in 300 updates: " + sb);
        check("positions, firing, missiles and flux each show up", hostAll[SnapshotCodec.P_POS] > 0 && hostAll[SnapshotCodec.P_FIRE] > 0 && hostAll[SnapshotCodec.P_MISSILES] > 0 && hostAll[SnapshotCodec.P_FLUX] > 0);
        // the traffic line
        NetStats.report(0f);
        NetStats.parts(hostAll);
        NetStats.sent(Msg.SNAPSHOT_D, (int) bytes);
        String line = NetStats.report(0f);
        System.out.println("  " + line);
        check("the traffic line has the breakdown", line != null && line.contains("Position updates by part: ") && line.contains("positions and speeds"));
        System.out.println(failed == 0 ? "PARTS PASSED (" + checks + " checks)" : "PARTS FAILED (" + failed + " of " + checks + ")");
        System.exit(failed == 0 ? 0 : 1);
    }
}
