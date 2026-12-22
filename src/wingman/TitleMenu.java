package wingman;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

import com.fs.starfarer.api.Global;
import com.fs.state.AppDriver;
import com.fs.state.AppState;

/**
 * Hides and shows the game's own title screen menu and logo, so the co-op lobby can have the whole screen (the
 * game draws them over anything of ours). Uses the game's internals: the title screen's private field
 * "titleWidget" and its hide() and show(). The widget's class has a scrambled name that changes with game updates
 * (WIDGET_CLASS); it can't be taken from the field, as the game's script sandbox refuses java.lang.reflect. If
 * anything about them differs, hide() says no and the lobby stays the smaller box in the corner.
 */
final class TitleMenu {
    private TitleMenu() {}

    /**
     * The menu's class by game build, newest first: 0.98.5a-RC9 "B", RC8 "Oo" and 254 more capital O's (as 0.98a), RC7
     * and RC5 "Object", RC6 "C". Each is tried in full (the field's type must match), as a name can be another class in
     * another build. Checked by test/InternalsCheck.
     */
    private static final String[] WIDGET_CLASSES = { "com.fs.starfarer.title.B", "com.fs.starfarer.title.Oo" + repeat('O', 254), "com.fs.starfarer.title.Object", "com.fs.starfarer.title.C" };

    private static String repeat(char c, int n) { StringBuilder sb = new StringBuilder(n); for (int i = 0; i < n; i++) sb.append(c); return sb.toString(); }

    private static MethodHandle getter, hide, show, fader;
    /** The title screen's open dialog (its private "dialogType": settings, load game, codex, a high score...); null if not found. */
    private static MethodHandle dialogGetter, codexShowing;
    private static boolean busyTried;
    private static boolean broken, hidden;
    /** Back on the title screen from a battle: whether the menu is shown or hidden isn't known (see forget). */
    private static boolean unsure;

    private static boolean ready() {
        if (broken) return false;
        if (getter != null) return true;
        try {
            Class<?> title = com.fs.starfarer.title.TitleScreenState.class;
            // By name: the game's script sandbox refuses java.lang.reflect (so not the field's own type).
            // MethodHandles.privateLookupIn (Java 9 on) is looked up by name so this builds for Java 8 too.
            MethodHandle pli = MethodHandles.lookup().findStatic(MethodHandles.class, "privateLookupIn",
                    MethodType.methodType(MethodHandles.Lookup.class, Class.class, MethodHandles.Lookup.class));
            MethodHandles.Lookup l = (MethodHandles.Lookup) pli.invoke(title, MethodHandles.lookup());
            Throwable missing = null;
            for (String n : WIDGET_CLASSES) {
                try {
                    Class<?> widget = Class.forName(n, false, title.getClassLoader());
                    MethodHandle g = l.findGetter(title, "titleWidget", widget);
                    MethodHandle h = l.findVirtual(widget, "hide", MethodType.methodType(void.class));
                    MethodHandle s = l.findVirtual(widget, "show", MethodType.methodType(void.class));
                    getter = g; hide = h; show = s;
                    try { fader = l.findVirtual(widget, "getFader", MethodType.methodType(com.fs.graphics.util.Fader.class)); }
                    catch (Throwable t) { fader = null; } // then the menu's state is taken from what we last did
                    return true;
                } catch (ClassNotFoundException e) { missing = e; }
                catch (NoSuchFieldException e) { missing = e; }
                catch (NoSuchMethodException e) { missing = e; }
            }
            throw missing;
        } catch (Throwable t) {
            broken = true;
            Global.getLogger(TitleMenu.class).info("Wingman: the title menu can't be moved aside on this game version; the lobby is shown in the corner (" + t + ")");
            return false;
        }
    }

    private static Object widget() throws Throwable {
        AppState s = AppDriver.getInstance().getCurrentState();
        if (!(s instanceof com.fs.starfarer.title.TitleScreenState)) return null;
        return getter.invoke(s);
    }

    private static MethodHandle codexDismiss, codexFlagOff;
    private static long staleSince;

    /** The codex open on the title screen, or null. */
    private static Object openCodex() {
        try {
            AppState s = AppDriver.getInstance().getCurrentState();
            if (!(s instanceof com.fs.starfarer.title.TitleScreenState)) return null;
            Object panel = ((com.fs.starfarer.title.TitleScreenState) s).getScreenPanel();
            for (Object c : ((com.fs.starfarer.api.ui.UIPanelAPI) panel).getChildrenCopy2()) {
                if (c != null && "com.fs.starfarer.codex2.CodexDialog".equals(c.getClass().getName())) return c;
            }
        } catch (Throwable t) { /* not found */ }
        return null;
    }

    /**
     * Close the codex if it is open on the title screen, as its own close button does. True if it was told to close
     * (it is gone once gameBusy says so).
     */
    static boolean closeCodex() {
        Object codex = openCodex();
        if (codex == null) return false;
        try {
            if (codexDismiss == null) codexDismiss = MethodHandles.publicLookup().findVirtual(codex.getClass(), "dismiss", MethodType.methodType(void.class, int.class));
            codexDismiss.invoke(codex, 0);
            return true;
        } catch (Throwable t) {
            Global.getLogger(TitleMenu.class).info("Wingman: the codex could not be closed (" + t + ")");
            return false;
        }
    }

    /**
     * The codex's own "I am open" flag is one for the whole game, and stays on if a battle starts or ends over an open
     * codex: back on the title screen it said "open" for good. The game then opens no codex, and our screens stood
     * aside for a window that wasn't there, with the main menu hidden behind them: nothing left to click. On for a
     * second with no codex there: turned off.
     */
    private static boolean staleCodexFlag() {
        if (openCodex() != null) { staleSince = 0; return false; }
        long now = System.currentTimeMillis();
        if (staleSince == 0) { staleSince = now; return false; }
        if (now - staleSince < 1000) return false;
        try {
            if (codexFlagOff == null) {
                Class<?> codex = Class.forName("com.fs.starfarer.codex2.CodexDialog", false, com.fs.starfarer.title.TitleScreenState.class.getClassLoader());
                MethodHandle pli = MethodHandles.lookup().findStatic(MethodHandles.class, "privateLookupIn",
                        MethodType.methodType(MethodHandles.Lookup.class, Class.class, MethodHandles.Lookup.class));
                codexFlagOff = ((MethodHandles.Lookup) pli.invoke(codex, MethodHandles.lookup())).findStaticSetter(codex, "showing", boolean.class);
            }
            codexFlagOff.invoke(false);
            Global.getLogger(TitleMenu.class).info("Wingman: the codex was still marked open after a battle, with none on screen; put right");
        } catch (Throwable t) { /* at least our screens carry on */ }
        staleSince = 0;
        return true;
    }

    /**
     * True while the game has a window of its own open on the title screen: one of its dialogs (settings, load game,
     * a "new high score" note after a mission...) or the codex. Our screens then stand aside, drawing nothing and
     * taking no keys or clicks, so it can be seen and closed. (Until Dec 4 our screen could come up over such a
     * window and take every click: the window stayed open unseen, and the game opens no other while one is, so the
     * Codex button did nothing afterwards.)
     */
    static boolean gameBusy() {
        if (!busyTried) {
            busyTried = true;
            try {
                Class<?> title = com.fs.starfarer.title.TitleScreenState.class;
                MethodHandle pli = MethodHandles.lookup().findStatic(MethodHandles.class, "privateLookupIn",
                        MethodType.methodType(MethodHandles.Lookup.class, Class.class, MethodHandles.Lookup.class));
                MethodHandles.Lookup l = (MethodHandles.Lookup) pli.invoke(title, MethodHandles.lookup());
                Class<?> type = Class.forName(title.getName() + "$o", false, title.getClassLoader());
                dialogGetter = l.findGetter(title, "dialogType", type);
            } catch (Throwable t) {
                Global.getLogger(TitleMenu.class).info("Wingman: the title screen's open dialog can't be seen on this game version (" + t + ")");
            }
            try {
                Class<?> codex = Class.forName("com.fs.starfarer.codex2.CodexDialog", false, com.fs.starfarer.title.TitleScreenState.class.getClassLoader());
                codexShowing = MethodHandles.publicLookup().findStaticGetter(codex, "showing", boolean.class);
            } catch (Throwable t) {
                try {
                    Class<?> codex = Class.forName("com.fs.starfarer.codex2.CodexDialog", false, com.fs.starfarer.title.TitleScreenState.class.getClassLoader());
                    MethodHandle pli = MethodHandles.lookup().findStatic(MethodHandles.class, "privateLookupIn",
                            MethodType.methodType(MethodHandles.Lookup.class, Class.class, MethodHandles.Lookup.class));
                    MethodHandles.Lookup l = (MethodHandles.Lookup) pli.invoke(codex, MethodHandles.lookup());
                    codexShowing = l.findStaticGetter(codex, "showing", boolean.class);
                } catch (Throwable t2) { codexShowing = null; }
            }
        }
        try {
            AppState s = AppDriver.getInstance().getCurrentState();
            if (!(s instanceof com.fs.starfarer.title.TitleScreenState)) return false;
            if (dialogGetter != null && dialogGetter.invoke(s) != null) return true;
            if (codexShowing != null && (Boolean) codexShowing.invoke()) return !staleCodexFlag();
            staleSince = 0;
            return ((com.fs.starfarer.title.TitleScreenState) s).isShowingCodex();
        } catch (Throwable t) {
            return false;
        }
    }

    /** Whether the game's menu is really showing or coming in (the game shows it itself after its dialogs and missions). */
    private static boolean showing(Object w) {
        if (fader == null) return !hidden;
        try {
            com.fs.graphics.util.Fader f = (com.fs.graphics.util.Fader) fader.invoke(w);
            return f != null && !f.isFadedOut() && !f.isFadingOut();
        } catch (Throwable t) {
            return !hidden;
        }
    }

    /** Hide the menu and logo; false if that can't be done (then nothing changed). */
    static boolean hide() {
        if (!ready()) return false;
        try {
            Object w = widget();
            if (w == null) return false;
            // (Hidden again if the game showed it meanwhile: it does after its own dialogs, the codex and missions.)
            if (!hidden || unsure || showing(w)) hide.invoke(w);
            hidden = true;
            unsure = false;
            return true;
        } catch (Throwable t) {
            broken = true;
            Global.getLogger(TitleMenu.class).warn("Wingman: could not hide the title menu; the lobby is shown in the corner", t);
            return false;
        }
    }

    /** Show them again (when the lobby closes). Not while the game has a dialog or the codex open: it hid the menu for that. */
    static void show() {
        if ((!hidden && !unsure) || getter == null || gameBusy()) return;
        hidden = false;
        unsure = false;
        try {
            Object w = widget();
            if (w != null && !showing(w)) show.invoke(w);
        } catch (Throwable t) {
            Global.getLogger(TitleMenu.class).warn("Wingman: could not show the title menu again", t);
        }
    }

    /**
     * Back on the title screen from a battle. The game may keep the same title screen, with its menu still hidden
     * from before the battle: the next show() shows it whatever we last did (before, it was taken as shown, and the
     * menu could stay hidden for good after a few battles).
     */
    static void forget() { unsure = true; }

    static boolean isHidden() { return hidden; }
}
