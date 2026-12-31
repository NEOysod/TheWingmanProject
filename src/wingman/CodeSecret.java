package wingman;

import com.fs.starfarer.api.Global;
import wingman.net.HostSession;

/**
 * The secret in this PC's join codes (see wingman.net.JoinCode), kept in saves/common so that friends can still come
 * back with the code they have after the host's game was restarted. NEW CODE in the CO-OP panel makes a new one, and
 * codes given out before then stop working.
 */
final class CodeSecret {
    private CodeSecret() {}
    private static final String FILE = "wingman_code_secret";
    private static byte[] kept;

    static synchronized byte[] get() {
        if (kept != null) return kept;
        try {
            if (Global.getSettings().fileExistsInCommon(FILE)) kept = read(Global.getSettings().readTextFileFromCommon(FILE));
        } catch (Throwable t) { /* a new one, then */ }
        if (kept != null) return kept;
        renew();
        return kept;
    }

    /** A new secret: every code given out before stops working. False if it couldn't be saved (then the old one is back after a restart). */
    static synchronized boolean renew() {
        kept = HostSession.newCodeSecret();
        StringBuilder hex = new StringBuilder();
        for (byte b : kept) hex.append(Character.forDigit((b >> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
        try { Global.getSettings().writeTextFileToCommon(FILE, hex.toString()); return true; }
        catch (Throwable t) { Global.getLogger(CodeSecret.class).warn("Wingman: could not save the join codes' secret; codes work until the game is closed", t); }
        return false;
    }

    private static byte[] read(String text) {
        String s = text == null ? "" : text.trim();
        if (s.length() != 12) return null;
        byte[] b = new byte[6];
        for (int i = 0; i < 6; i++) {
            int hi = Character.digit(s.charAt(2 * i), 16), lo = Character.digit(s.charAt(2 * i + 1), 16);
            if (hi < 0 || lo < 0) return null;
            b[i] = (byte) (hi << 4 | lo);
        }
        return b;
    }
}
