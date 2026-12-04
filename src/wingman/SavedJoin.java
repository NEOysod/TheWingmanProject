package wingman;

import com.fs.starfarer.api.Global;

/**
 * The host address and player name last typed into the join screen. Kept in the game's own "common" save
 * folder (saves/common), the one place a mod is allowed to write, so nobody has to edit a file by hand.
 */
final class SavedJoin {
    private static final String FILE = "wingman_join";

    String address = "";
    String name = "";
    String password = "";

    static SavedJoin load() {
        SavedJoin s = new SavedJoin();
        try {
            if (!Global.getSettings().fileExistsInCommon(FILE)) return s;
            String text = Global.getSettings().readTextFileFromCommon(FILE);
            if (text == null) return s;
            String[] lines = text.split("\n");
            if (lines.length > 0) s.address = clean(lines[0], 64);
            if (lines.length > 1) s.name = clean(lines[1], 20);
            if (lines.length > 2) s.password = clean(lines[2], 32);
        } catch (Throwable t) {
            Global.getLogger(SavedJoin.class).warn("Wingman: could not read the saved host address", t);
        }
        return s;
    }

    void save() {
        try {
            Global.getSettings().writeTextFileToCommon(FILE, clean(address, 64) + "\n" + clean(name, 20) + "\n" + clean(password, 32) + "\n");
        } catch (Throwable t) {
            Global.getLogger(SavedJoin.class).warn("Wingman: could not save the host address; it will have to be typed again next time", t);
        }
    }

    private static String clean(String s, int max) {
        s = s == null ? "" : s.replace('\r', ' ').trim();
        return s.length() > max ? s.substring(0, max) : s;
    }

    /**
     * The host part of "host", "host:port", an IPv6 address ("2001:db8::1", or "[2001:db8::1]:24816" with a port).
     * A bare IPv6 address has more than one colon and no port: the last colon is not a port's.
     */
    static String hostOf(String address) {
        String a = address.trim();
        if (a.startsWith("[")) {
            int close = a.indexOf(']');
            return close > 0 ? a.substring(1, close).trim() : a.substring(1).trim();
        }
        if (a.indexOf(':') != a.lastIndexOf(':')) return a; // IPv6 without brackets: all of it is the address
        int i = a.lastIndexOf(':');
        return (i > 0 ? a.substring(0, i) : a).trim();
    }

    /** The port part of "host:port" or "[v6]:port", or the fallback if none (or nonsense) was given. */
    static int portOf(String address, int fallback) {
        String a = address.trim();
        int i;
        if (a.startsWith("[")) {
            int close = a.indexOf(']');
            if (close < 0 || close + 1 >= a.length() || a.charAt(close + 1) != ':') return fallback;
            i = close + 1;
        } else {
            if (a.indexOf(':') != a.lastIndexOf(':')) return fallback; // bare IPv6: no port
            i = a.lastIndexOf(':');
        }
        if (i <= 0) return fallback;
        try {
            int p = Integer.parseInt(a.substring(i + 1).trim());
            return p >= 1 && p <= 65535 ? p : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
