package wingman;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.fs.starfarer.api.combat.ShipAPI;

/**
 * DivisionsCompat against the real Divisions: Command and Control classes (its DivisionAI.jar on the class path):
 * a joiner's ship is taken out of its division (members, the id map, the flagship handed on) and flagged so the mod
 * leaves it out; a second look finds nothing to do; release takes the flag away again, only from ships flagged here.
 * Without the jar on the class path it says so and passes (nothing to test against).
 */
public class DivisionsTest {
    static int checks, failed;
    static void check(String what, boolean ok) { checks++; if (!ok) { failed++; System.out.println("FAIL: " + what); } else System.out.println("ok: " + what); }

    /** A ship with an id, custom data, alive. */
    static ShipAPI ship(final String id) {
        final Map<String, Object> data = new HashMap<String, Object>();
        return (ShipAPI) Proxy.newProxyInstance(DivisionsTest.class.getClassLoader(), new Class<?>[] { ShipAPI.class }, new InvocationHandler() {
            public Object invoke(Object p, Method m, Object[] a) {
                String n = m.getName();
                if (n.equals("getId")) return id;
                if (n.equals("getCustomData")) return data;
                if (n.equals("isAlive")) return true;
                if (n.equals("isHulk")) return false;
                if (n.equals("hashCode")) return System.identityHashCode(p);
                if (n.equals("equals")) return p == a[0];
                if (n.equals("toString")) return "ship " + id;
                if (n.equals("getHullSize")) return ShipAPI.HullSize.CRUISER;
                if (m.getReturnType() == boolean.class) return false;
                if (m.getReturnType() == float.class) return 0f;
                if (m.getReturnType() == int.class) return 0;
                return null;
            }
        });
    }

    @SuppressWarnings("unchecked")
    public static void main(String[] args) throws Exception {
        Class<?> pc;
        try { pc = Class.forName("divisionai.DivisionAICombatPlugin"); }
        catch (ClassNotFoundException e) { System.out.println("DivisionsTest: DivisionAI.jar not on the class path, nothing to test (OK)"); return; }
        Class<?> groupClass = Class.forName("divisionai.DivisionModel$BattleGroupState");
        Class<?> divClass = Class.forName("divisionai.DivisionModel$DivisionState");
        Object plugin = pc.getConstructor().newInstance();
        Object group = null;
        for (Constructor<?> k : groupClass.getConstructors()) if (k.getParameterTypes().length == 2) group = k.newInstance(0, null);
        Object div = null;
        for (Constructor<?> k : divClass.getConstructors()) if (k.getParameterTypes().length == 6) div = k.newInstance("d1", 0, 1, null, "First Division", null);
        Field pg = pc.getDeclaredField("playerGroup"); pg.setAccessible(true); pg.set(plugin, group);

        ShipAPI joiners = ship("joiner"), other = ship("other"), loose = ship("loose");
        List<Object> members = (List<Object>) divClass.getField("members").get(div);
        members.add(joiners); members.add(other);
        divClass.getField("flagship").set(div, joiners);
        ((List<Object>) groupClass.getField("divisions").get(group)).add(div);
        Map<String, Object> ids = (Map<String, Object>) groupClass.getField("shipIdToDivision").get(group);
        ids.put("joiner", div); ids.put("other", div);

        String human = DivisionsCompat.humanKey(plugin);
        if (human != null) {
            // a Divisions with the "flown by a human" mark: the ship is marked, stays in its division, and counts as
            // flown by hand for every part of Divisions (isPlayerManuallyPiloting); release takes the mark away
            Method manual = Class.forName("divisionai.OtcAI").getMethod("isPlayerManuallyPiloting", com.fs.starfarer.api.combat.CombatEngineAPI.class, ShipAPI.class);
            check("human mark: Divisions' key", "divisionai_human_piloted".equals(human));
            check("human mark: newly marked", DivisionsCompat.markHuman(human, joiners));
            check("human mark: stays in its division", members.contains(joiners) && ids.containsKey("joiner"));
            check("human mark: Divisions sees it flown by hand", (Boolean) manual.invoke(null, null, joiners));
            check("human mark: others still Divisions'", !(Boolean) manual.invoke(null, null, other));
            check("human mark: second time, nothing new", !DivisionsCompat.markHuman(human, joiners));
            DivisionsCompat.releaseAllBut(new ArrayList<ShipAPI>());
            check("human mark: released", !joiners.getCustomData().containsKey(human) && !(Boolean) manual.invoke(null, null, joiners));
            System.out.println(failed == 0 ? "DivisionsTest OK, with the human mark (" + checks + " checks)" : "DivisionsTest FAILED " + failed + "/" + checks);
            if (failed > 0) System.exit(1);
            return;
        }
        check("taken out of its division", DivisionsCompat.keepOut(null, plugin, joiners));
        check("no longer a member", !members.contains(joiners) && members.contains(other));
        check("no longer in the id map", !ids.containsKey("joiner") && ids.containsKey("other"));
        check("flagship handed on", divClass.getField("flagship").get(div) == other);
        check("flagged for Divisions", Boolean.TRUE.equals(joiners.getCustomData().get(DivisionsCompat.FLAG)));
        check("second look: nothing to do", !DivisionsCompat.keepOut(null, plugin, joiners));
        check("a ship in no division: flagged, not 'taken out'", !DivisionsCompat.keepOut(null, plugin, loose) && Boolean.TRUE.equals(loose.getCustomData().get(DivisionsCompat.FLAG)));

        // Divisions' own test: a flagged ship is no combat hull to it (so it isn't put back), an unflagged one is
        Method eligible = Class.forName("divisionai.DivisionAutoFormer").getMethod("isEligibleCombatHull", ShipAPI.class);
        check("Divisions leaves a flagged ship out", !(Boolean) eligible.invoke(null, joiners));
        check("Divisions takes an unflagged ship", (Boolean) eligible.invoke(null, other));

        // a ship the mod (or another) flagged itself is never unflagged here
        ShipAPI prop = ship("prop");
        prop.getCustomData().put(DivisionsCompat.FLAG, Boolean.TRUE);
        DivisionsCompat.keepOut(null, plugin, prop);
        List<ShipAPI> keep = new ArrayList<ShipAPI>();
        keep.add(loose);
        DivisionsCompat.releaseAllBut(keep);
        check("released: flag gone", !joiners.getCustomData().containsKey(DivisionsCompat.FLAG));
        check("still flown: flag kept", Boolean.TRUE.equals(loose.getCustomData().get(DivisionsCompat.FLAG)));
        check("someone else's flag kept", Boolean.TRUE.equals(prop.getCustomData().get(DivisionsCompat.FLAG)));
        check("no plugin: nothing done", !DivisionsCompat.keepOut(null, null, other) && members.contains(other));

        System.out.println(failed == 0 ? "DivisionsTest OK (" + checks + " checks)" : "DivisionsTest FAILED " + failed + "/" + checks);
        if (failed > 0) System.exit(1);
    }
}
