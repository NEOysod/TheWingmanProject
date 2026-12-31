import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.List;

/**
 * Checks, against a copy of the game, every piece of the game's internals that Wingman finds by name at run time
 * (those fail silently in play: a feature just turns itself off with a log line). Run it after a game update:
 *   java -cp build/test InternalsCheck /path/to/starsector-core jars/Wingman.jar
 * Classes are loaded without being started, so no game window or native library is needed.
 * The names here are for Starsector 0.98.5a-RC9 and mirror the constants in the classes named in each check.
 */
public class InternalsCheck {
    static ClassLoader game;
    static int fails;

    static void ok(String what) { System.out.println("ok   " + what); }
    static void fail(String what, Object why) { System.out.println("FAIL " + what + ": " + why); fails++; }

    /** n capital O's (the game names some classes "o" and 255 of them, say). */
    static String os(int n) { return new String(new char[n]).replace((char) 0, 'O'); }

    static Class<?> cls(String name) throws Exception { return Class.forName(name, false, game); }

    static void hasClass(String what, String name) {
        try { cls(name); ok(what + ": class " + show(name)); } catch (Throwable t) { fail(what + ": class " + show(name), t); }
    }

    static void hasField(String what, String owner, String field, String type, boolean isStatic) {
        try {
            Field f = cls(owner).getDeclaredField(field);
            if (!f.getType().getName().equals(type)) { fail(what, "field " + show(field) + " is a " + f.getType().getName() + ", not " + type); return; }
            if (Modifier.isStatic(f.getModifiers()) != isStatic) { fail(what, "field " + show(field) + " static: " + !isStatic); return; }
            ok(what + ": " + show(owner) + "." + show(field));
        } catch (Throwable t) { fail(what + ": field " + show(field) + " of " + show(owner), t); }
    }

    static void hasMethod(String what, String owner, String method, String returns, String... params) {
        try {
            Class<?>[] p = new Class<?>[params.length];
            for (int i = 0; i < p.length; i++) p[i] = type(params[i]);
            Method m = null;
            for (Class<?> c = cls(owner); c != null && m == null; c = c.getSuperclass()) {
                try { m = c.getDeclaredMethod(method, p); } catch (NoSuchMethodException e) { /* up */ }
            }
            if (m == null) { fail(what, "no method " + show(method) + " in " + show(owner)); return; }
            if (!m.getReturnType().getName().equals(returns)) { fail(what, show(method) + " returns " + m.getReturnType().getName() + ", not " + returns); return; }
            ok(what + ": " + show(owner) + "." + show(method) + "()");
        } catch (Throwable t) { fail(what + ": method " + show(method) + " of " + show(owner), t); }
    }

    static Class<?> type(String n) throws Exception {
        if (n.equals("int")) return int.class;
        if (n.equals("long")) return long.class;
        if (n.equals("float")) return float.class;
        if (n.equals("boolean")) return boolean.class;
        if (n.equals("Object[]")) return Object[].class;
        return cls(n);
    }

    static String show(String s) {
        StringBuilder sb = new StringBuilder();
        for (char c : s.toCharArray()) sb.append(c < 128 ? String.valueOf(c) : String.format("\\u%04x", (int) c));
        return sb.toString();
    }

    public static void main(String[] a) throws Exception {
        File core = new File(a[0]);
        List<URL> urls = new ArrayList<URL>();
        for (File f : core.listFiles()) if (f.getName().endsWith(".jar")) urls.add(f.toURI().toURL());
        if (a.length > 1) urls.add(new File(a[1]).toURI().toURL());
        game = new URLClassLoader(urls.toArray(new URL[0]), InternalsCheck.class.getClassLoader());

        // ShipIds: the ship class's private id field (set to the host's id on a joiner)
        hasField("ShipIds", "com.fs.starfarer.combat.entities.Ship", "id", "java.lang.String", false);

        // BayQuiet, BayLink: the launch bay class and its private fields
        String bay = null;
        try {
            // the class of a ship's launch bays: the one FighterLaunchBayAPI in the game jar
            java.util.zip.ZipFile z = new java.util.zip.ZipFile(new File(core, "starfarer_obf.jar"));
            Class<?> api = cls("com.fs.starfarer.api.combat.FighterLaunchBayAPI");
            for (java.util.Enumeration<? extends java.util.zip.ZipEntry> e = z.entries(); e.hasMoreElements();) {
                String n = e.nextElement().getName();
                if (!n.startsWith("com/fs/starfarer/combat/entities/ship/") || !n.endsWith(".class") || n.length() > 120) continue;
                try {
                    Class<?> c = cls(n.substring(0, n.length() - 6).replace('/', '.'));
                    if (!c.isInterface() && api.isAssignableFrom(c)) bay = c.getName();
                } catch (Throwable t) { /* not it */ }
            }
            z.close();
        } catch (Throwable t) { fail("launch bay class", t); }
        if (bay == null) fail("launch bay class", "none found");
        else {
            ok("launch bay class: " + show(bay));
            hasField("BayQuiet PENDING", bay, "öOõo00", "com.fs.starfarer.combat.ai.M$Oo", false);
            hasField("BayQuiet TIMER", bay, "ÔOõo00", "com.fs.starfarer.util.IntervalTracker", false);
            hasField("BayQuiet SPARKS", bay, "null.void$interface", "com.fs.starfarer.renderers.fx.A", false);
            hasField("BayQuiet QUEUED", bay, "class.void$interface", "int", false);
            hasField("BayLink FIELD", bay, "OOõo00", "com.fs.starfarer.combat.CombatFleetManager$O0", false);
        }
        // WreckDice
        hasField("WreckDice", "com.fs.starfarer.util.Tesselator", "class", "java.util.Random", true);
        // TitleMenu
        String widget = "com.fs.starfarer.title.B";
        hasField("TitleMenu", "com.fs.starfarer.title.TitleScreenState", "titleWidget", widget, false);
        // InstantTransfer: the command shuttle's AI and its destination
        hasMethod("InstantTransfer getAI", "com.fs.starfarer.combat.entities.Ship", "getAI", "com.fs.starfarer.combat.ai.AI");
        hasField("InstantTransfer to", "com.fs.starfarer.combat.ai.movement.maneuvers.TransferCommandAI", "to", "com.fs.starfarer.combat.entities.Ship", false);
        hasMethod("TitleMenu hide", widget, "hide", "void");
        hasMethod("TitleMenu show", widget, "show", "void");
        hasField("TitleMenu gameBusy", "com.fs.starfarer.title.TitleScreenState", "dialogType", "com.fs.starfarer.title.TitleScreenState$o", false);
        hasField("TitleMenu gameBusy (codex)", "com.fs.starfarer.codex2.CodexDialog", "showing", "boolean", true);
        hasMethod("TitleMenu closeCodex", "com.fs.starfarer.codex2.CodexDialog", "dismiss", "void", "int");
        hasMethod("TitleMenu fader", widget, "getFader", "com.fs.graphics.util.Fader");
        String scoreStore = "com.fs.starfarer.title.C.super.o" + new String(new char[255]).replace('\0', 'O');
        hasMethod("TitleLauncher high scores", "com.fs.starfarer.title.C.super.ooOO", "o00000", scoreStore);
        hasMethod("TitleLauncher high score get", scoreStore, "o00000", "int", "java.lang.String");
        hasMethod("TitleLauncher high score set", scoreStore, "o00000", "void", "java.lang.String", "int");
        // TitleLauncher
        hasMethod("TitleLauncher missions", "com.fs.starfarer.loading.SpecStore", "new", "java.util.List");
        hasMethod("TitleLauncher mission id", "com.fs.starfarer.title.C.N", "Õ00000", "java.lang.String");
        hasMethod("TitleLauncher accept", "com.fs.starfarer.title.TitleScreenState", "missionAccepted", "void", "com.fs.starfarer.title.C.for");
        hasMethod("TitleLauncher back", "com.fs.starfarer.title.TitleScreenState", "backToMenu", "void");
        try {
            Constructor<?> k = cls("com.fs.starfarer.title.C.for").getConstructor(cls("com.fs.starfarer.title.C.N"));
            ok("TitleLauncher mission: " + k);
        } catch (Throwable t) { fail("TitleLauncher mission constructor", t); }
        // MessageTap, MessageSpy
        // (the feed's own names are read from the game by the build, tools/GameNames: checked here as built)
        String feed = null, line = null, call = null;
        try {
            Class<?> f = cls("com.fs.starfarer.combat.CombatState").getDeclaredField("messageWidget").getType();
            feed = f.getName();
            for (Method m : f.getDeclaredMethods())
                if (m.getParameterTypes().length == 1 && m.getParameterTypes()[0] == Object[].class && !m.getReturnType().isPrimitive()) { call = m.getName(); line = m.getReturnType().getName(); }
            if (call == null) throw new NoSuchMethodException("(Object...) in the feed");
            ok("MessageTap feed: " + show(f.getName()) + ", its way in " + show(call));
        } catch (Throwable t) { fail("MessageTap feed", t); }
        if (feed != null && call != null) hasMethod("MessageSpy all lines", feed, call, line, "int", "Object[]");
        if (a.length > 1) {
            try {
                Class<?> spy = cls("wingman.MessageSpy");
                if (!spy.getSuperclass().getName().equals(feed)) fail("MessageSpy", "extends " + spy.getSuperclass().getName());
                else { spy.getDeclaredMethods(); ok("MessageSpy as built: extends the game's feed and links"); }
            } catch (Throwable t) { fail("MessageSpy as built", t); }
        }
        // ObjectiveMirror
        hasMethod("ObjectiveMirror spec lookup", "com.fs.starfarer.loading.SpecStore", "o00000", "java.lang.Object", "java.lang.Class", "java.lang.String");
        hasMethod("ObjectiveMirror set script", "com.fs.starfarer.loading.specs.S", "Ó00000", "void", "java.lang.String");
        hasMethod("ObjectiveMirror its script", "com.fs.starfarer.loading.specs.S", "String", "com.fs.starfarer.api.combat.BattleObjectiveEffect");
        // straight out of a battle (WingmanClientPlugin.straightOut), CampaignStandIn
        hasMethod("straightOut", "com.fs.starfarer.combat.CombatEngine", "getStateToReturnTo", "java.lang.String");
        hasMethod("straightOut", "com.fs.starfarer.combat.CombatEngine", "doEndOfCombatProcessing", "void");
        hasMethod("straightOut", "com.fs.starfarer.combat.CombatState", "goToState", "void", "java.lang.String");
        hasField("straightOut", "com.fs.starfarer.title.TitleScreenState", "STATE_ID", "java.lang.String", true);
        // teleporting systems (Movers.teleporterClass), Backdrop, GroupFire, FighterUnlock
        hasClass("teleporter system", "com.fs.starfarer.combat.systems.H");
        hasField("Backdrop light", "com.fs.starfarer.combat.entities.terrain.Planet", "lightColorOverride", "java.awt.Color", false);
        hasMethod("GroupFire", "com.fs.starfarer.combat.systems.WeaponGroup", "setCurrentActive", "void", "int");
        hasMethod("FighterUnlock", "com.fs.starfarer.combat.ai.M", "getLaunchCR", "float");
        // the agent (Patcher.engineRules, Launch)
        hasMethod("agent Ship.advance", "com.fs.starfarer.combat.entities.Ship", "advance", "void", "float");
        hasClass("agent main class", "com.fs.starfarer.StarfarerLauncher");

        // MapCopy, MapScreen, TitleLauncher.startFromMap: the host's campaign map on a joiner's PC
        String manager = "com.fs.starfarer.campaign.save.CampaignGameManager", xs = "com.thoughtworks.xstream.XStream";
        String engine = "com.fs.starfarer.campaign.CampaignEngine", map = "com.fs.starfarer.campaign.CampaignState";
        String tick = "com.fs.starfarer.util.o" + os(255) + ".new", marks = "com.fs.starfarer.String.F", tex = "com.fs.graphics.void";
        hasField("MapCopy shared reader", manager, "String", xs, true);
        hasMethod("MapCopy reader", manager, "new", xs, "java.lang.String");
        hasMethod("MapCopy autosave timer", manager, "o00000", "void", "long");
        hasMethod("MapCopy loading begins", marks, "\u00f400000", "void");
        hasMethod("MapCopy loading ends", marks, "return", "void");
        hasMethod("MapCopy textures late", tex, "super", "void", "boolean");
        hasMethod("MapCopy textures load", tex, "\u00d300000", "void");
        hasMethod("MapCopy mods' loader", "com.fs.starfarer.loading.scripts.ScriptStore", "\u00f400000", "org.codehaus.janino.JavaSourceClassLoader");
        hasMethod("MapCopy first moment", engine, "advance", "void", "float", tick);
        hasMethod("MapCopy place's first moment", "com.fs.starfarer.campaign.BaseLocation", "advanceEvenIfPaused", "void", "float", tick);
        hasMethod("MapCopy engine", engine, "resetInstance", "void");
        hasMethod("SaveWatch list of saves", manager, "new", "java.util.List");
        hasMethod("SaveWatch settings", "com.fs.starfarer.launcher.C", "\u00d300000", "com.fs.starfarer.launcher.C");
        hasMethod("SaveWatch Continue", "com.fs.starfarer.launcher.C", "new", "java.lang.String", "java.lang.String");
        hasMethod("SaveWatch Continue put back", "com.fs.starfarer.launcher.C", "o00000", "void", "java.lang.String", "java.lang.String");
        hasMethod("MapFollow fleets' ships", "com.fs.starfarer.campaign.fleet.CampaignFleet", "getFleetView", "com.fs.starfarer.campaign.fleet.CampaignFleetView");
        hasMethod("MapFollow fleets' ships", "com.fs.starfarer.campaign.fleet.CampaignFleetView", "advance", "void", "float");
        hasMethod("MapFollow fleets' ships", "com.fs.starfarer.campaign.fleet.CampaignFleetView", "clear", "void");
        hasMethod("MapCopy engine", engine, "setInstance", "void", engine);
        hasMethod("MapCopy save folder", engine, "setSaveDirName", "void", "java.lang.String");
        hasMethod("MapCopy map", map, "setEngine", "void", engine);
        hasMethod("MapCopy interface", map, "setHideUI", "void", "boolean");
        hasMethod("MapScreen into battle", "com.fs.starfarer.title.C.for", "load", "void");
        hasMethod("MapScreen into battle", "com.fs.starfarer.title.C.for", "finishRefitOnAllShips", "void");
        hasMethod("MapScreen back to the map", "com.fs.starfarer.combat.CombatEngine", "setStateToReturnTo", "void", "java.lang.String");

        System.out.println(fails == 0 ? "INTERNALS OK" : fails + " INTERNALS FAILED");
        if (fails != 0) System.exit(1);
    }
}
