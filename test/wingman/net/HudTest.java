package wingman.net;

/**
 * The combat panel's figures (Msg.HUD, Extras.encodeHud/decodeHud): what the host's panel shows for a joiner's ship
 * comes through as it went, within the steps it is sent in (bars to 1/255, seconds to 1/100), small enough to send
 * four times a second, and a message from a build before overload time was added still reads (0 s of it).
 */
public class HudTest {
    static int checks, failed;
    static void check(String what, boolean ok) { checks++; if (!ok) { failed++; System.out.println("FAIL: " + what); } else System.out.println("ok: " + what); }

    public static void main(String[] a) throws Exception {
        Extras.Hud h = new Extras.Hud();
        h.ship = 4321;
        h.ammo = new int[] { -1, 120, 0, 3 };
        h.reload = new float[] { 0f, 0.5f, 0.25f, 0.99f };
        h.sysThere = new boolean[] { true, true };
        h.sysAmmo = new int[] { 2, -1 };
        h.sysReload = new float[] { 0.4f, 0f };
        h.sysCool = new float[] { 7.25f, 0.5f };
        h.sysState = new int[] { 4, 0 };
        h.wingSize = new int[] { 3, -1, 6 };
        h.lost = new int[] { 2, 0, 11 };
        h.overloadLeft = 4.37f;
        byte[] data = Extras.encodeHud(h);
        Extras.Hud b = Extras.decodeHud(data);
        check("ship", b.ship == 4321);
        check("ammo", java.util.Arrays.equals(b.ammo, h.ammo));
        boolean bars = true;
        for (int i = 0; i < 4; i++) if (h.ammo[i] >= 0 && Math.abs(b.reload[i] - h.reload[i]) > 1f / 255f + 1e-4f) bars = false;
        check("reload bars within a step", bars);
        check("systems there", b.sysThere[0] && b.sysThere[1]);
        check("system charges", b.sysAmmo[0] == 2 && b.sysAmmo[1] == -1);
        check("recharge bar", Math.abs(b.sysReload[0] - 0.4f) <= 1f / 255f + 1e-4f);
        check("cooldowns", Math.abs(b.sysCool[0] - 7.25f) < 0.011f && Math.abs(b.sysCool[1] - 0.5f) < 0.011f);
        check("stages", b.sysState[0] == 4 && b.sysState[1] == 0);
        check("wings", java.util.Arrays.equals(b.wingSize, h.wingSize) && java.util.Arrays.equals(b.lost, h.lost));
        check("overload left", Math.abs(b.overloadLeft - 4.37f) < 0.011f);
        check("small: " + data.length + " bytes", data.length < 64);
        // a message without the overload figure at the end (older host): still read, 0 s
        int tail = 2; // varint of 437 takes two bytes
        Extras.Hud old = Extras.decodeHud(java.util.Arrays.copyOf(data, data.length - tail));
        check("older message reads", old.ship == 4321 && old.overloadLeft == 0f && java.util.Arrays.equals(old.wingSize, h.wingSize));
        // nothing: no weapons, no systems, no hangars
        Extras.Hud e = Extras.decodeHud(Extras.encodeHud(new Extras.Hud()));
        check("empty", e.ammo.length == 0 && e.wingSize.length == 0 && !e.sysThere[0] && !e.sysThere[1]);
        // garbage is refused, not taken
        boolean refused = false;
        try { Extras.decodeHud(new byte[] { 1, (byte) 200 }); } catch (java.io.IOException x) { refused = true; } catch (RuntimeException x) { refused = true; }
        check("short garbage refused", refused);
        System.out.println(failed == 0 ? "HudTest OK (" + checks + " checks)" : "HudTest FAILED " + failed + "/" + checks);
        if (failed > 0) System.exit(1);
    }
}
