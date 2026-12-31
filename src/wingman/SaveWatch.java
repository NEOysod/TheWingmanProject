package wingman;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.List;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.campaign.save.SaveGameData;

/**
 * The last of the four layers that keep a joiner's real saves apart from the host's map (see MapCopy): the list of
 * saves and where the title screen's Continue points, noted before the first map is opened and compared once it is
 * gone. Continue is put back if it moved. Saves are only looked at, by the game's own list; Wingman never changes one.
 */
final class SaveWatch {
    private SaveWatch() {}

    static final String PREFS = "com.fs.starfarer.launcher.C", PREFS_GET = "\u00d300000", CONTINUE = "continue";

    private static List<String> saves;
    private static String points;
    private static boolean noted;

    /** Before a map is opened. One opened over another (REFRESH) keeps the first note. */
    static void note() {
        if (noted) return;
        saves = null;
        points = null;
        try { saves = list(); } catch (Throwable t) { Global.getLogger(SaveWatch.class).warn("Wingman map: the list of saves could not be noted", t); }
        try { points = pointsTo(); noted = true; } catch (Throwable t) { Global.getLogger(SaveWatch.class).warn("Wingman map: Continue could not be noted", t); }
        noted |= saves != null;
        havePoint = points != null;
    }
    private static boolean havePoint;

    /** After it is gone: what the player should know, or "" (all is as it was). */
    static String check() {
        if (!noted) return "";
        noted = false;
        String out = "";
        try {
            if (saves != null) {
                String changed = changed(saves, list());
                if (!changed.isEmpty()) {
                    out = changed;
                    Global.getLogger(SaveWatch.class).error("Wingman map: the saves are not as they were before the map: " + changed);
                } else Global.getLogger(SaveWatch.class).info("Wingman map: the " + saves.size() + " saves are as they were");
            }
        } catch (Throwable t) { Global.getLogger(SaveWatch.class).warn("Wingman map: the saves could not be compared", t); }
        try {
            if (havePoint && !points.equals(pointsTo())) {
                Object prefs = prefs();
                MethodHandles.publicLookup().findVirtual(prefs.getClass(), "o00000", MethodType.methodType(void.class, String.class, String.class)).invoke(prefs, CONTINUE, points);
                Global.getLogger(SaveWatch.class).warn("Wingman map: Continue pointed somewhere else; put back");
                out += (out.isEmpty() ? "" : " ") + "Continue pointed somewhere else and was put back.";
            }
        } catch (Throwable t) { Global.getLogger(SaveWatch.class).warn("Wingman map: Continue could not be compared", t); }
        return out;
    }

    /** What differs between two lists of saves, in words; "" nothing. Each entry: what it is called, a tab, when it was saved. */
    static String changed(List<String> before, List<String> after) {
        List<String> more = new ArrayList<String>(after), less = new ArrayList<String>(before);
        for (String b : before) more.remove(b);
        for (String a : after) less.remove(a);
        if (more.isEmpty() && less.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        if (!more.isEmpty()) sb.append("New or changed since the host's map was opened: ").append(names(more)).append('.');
        if (!less.isEmpty()) sb.append(sb.length() == 0 ? "" : " ").append("No longer there as it was: ").append(names(less)).append('.');
        return sb.toString();
    }

    private static String names(List<String> l) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < l.size() && i < 3; i++) sb.append(i == 0 ? "" : ", ").append(l.get(i).substring(0, Math.max(0, l.get(i).indexOf('\t'))));
        if (l.size() > 3) sb.append(" and ").append(l.size() - 3).append(" more");
        return sb.toString();
    }

    private static List<String> list() throws Throwable {
        MethodHandle h = MethodHandles.publicLookup().findStatic(MapCopy.cls(MapCopy.MANAGER), "new", MethodType.methodType(List.class));
        List<String> out = new ArrayList<String>();
        for (Object o : (List<?>) h.invoke()) {
            SaveGameData d = (SaveGameData) o;
            out.add(d.getCharacterName() + ", level " + d.getCharacterLevel() + "\t" + (d.getSaveDate() == null ? 0 : d.getSaveDate().getTime()) + "/" + d.getSlotCreationTimestamp());
        }
        return out;
    }

    private static Object prefs() throws Throwable {
        Class<?> c = MapCopy.cls(PREFS);
        return MethodHandles.publicLookup().findStatic(c, PREFS_GET, MethodType.methodType(c)).invoke();
    }

    private static String pointsTo() throws Throwable {
        Object p = prefs();
        return (String) MethodHandles.publicLookup().findVirtual(p.getClass(), "new", MethodType.methodType(String.class, String.class)).invoke(p, CONTINUE);
    }
}
