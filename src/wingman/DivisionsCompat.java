package wingman;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.ShipAPI;

/**
 * Divisions: Command and Control (mod id division_ai) groups a fleet's ships into divisions and commands them: it
 * wraps their AI in its own captain and blocks or gives their commands directly (ship system, movement, shields,
 * venting, firing). The one ship it leaves alone is the local player's, when flown by hand. So:
 *  - On the host, a ship a joiner flies stayed in its division: its system was blocked whenever the division held
 *    systems back, and its moves were bent by the captain in front of Wingman's pilot. While a joiner flies a ship
 *    it is taken out of its division here and flagged so it isn't put back, and Wingman's pilot is given the
 *    controls again; when they leave it, the flag goes and Divisions takes it back as it would any ship.
 *  - On a joiner, Divisions would form divisions over the copies of the host's ships and give them orders of its
 *    own. Every ship there is flagged and kept out: the host's Divisions commands, and the copies follow the host.
 *
 * The flag is Divisions' own way to leave a ship out (custom data "divisionai_non_combat_prop": not a combat hull to
 * it). Its battle state (the plugin in the engine's custom data, its three battle groups, their divisions and
 * members) is reached through java.lang.invoke by name, as it is another mod; if any of that differs, the flag is
 * still set and the rest is left alone, with one log line. Its saved permanent divisions are never touched.
 */
final class DivisionsCompat {
    private DivisionsCompat() {}

    static final String PLUGIN_KEY = "divisionai_active_plugin";
    static final String FLAG = "divisionai_non_combat_prop";
    private static final String[] GROUPS = { "playerGroup", "alliedAiGroup", "enemyGroup" };

    private static boolean broken;
    private static Class<?> pluginClass;
    private static MethodHandle[] groupGetters;
    private static MethodHandle divisionsGet, idMapGet, membersGet, flagshipGet, flagshipSet;
    /** Ships flagged here (so only those are unflagged), by ship. */
    private static final Map<ShipAPI, Boolean> flagged = new WeakHashMap<ShipAPI, Boolean>();
    static int takenOut;

    /** Divisions' plugin in this battle, or null when the mod isn't running. */
    static Object plugin(CombatEngineAPI engine) {
        try { return engine == null ? null : engine.getCustomData().get(PLUGIN_KEY); } catch (Throwable t) { return null; }
    }

    /**
     * Keep this ship out of Divisions: flag it, and take it out of any division it is in. True if it was in one
     * (it was just taken out: its AI may still be Divisions' captain).
     */
    static boolean keepOut(CombatEngineAPI engine, Object plugin, ShipAPI s) {
        if (s == null || plugin == null) return false;
        try {
            Map<String, Object> data = s.getCustomData();
            if (!Boolean.TRUE.equals(data.get(FLAG))) {
                data.put(FLAG, Boolean.TRUE);
                flagged.put(s, Boolean.TRUE);
            }
        } catch (Throwable t) { return false; }
        return takeOut(plugin, s);
    }

    /** A ship that no longer needs keeping out: its flag goes, if it was set here. */
    static void release(ShipAPI s) {
        if (s == null || flagged.remove(s) == null) return;
        try { s.getCustomData().remove(FLAG); } catch (Throwable t) { /* stays out: harmless */ }
    }

    /** Release every ship flagged here that isn't in keep (the host, each check: the ships joiners fly now). */
    static void releaseAllBut(Collection<ShipAPI> keep) {
        if (flagged.isEmpty()) return;
        for (ShipAPI s : new ArrayList<ShipAPI>(flagged.keySet())) if (s != null && !keep.contains(s)) release(s);
    }

    static void battleEnded() {
        flagged.clear();
        takenOut = 0;
    }

    @SuppressWarnings("unchecked")
    private static boolean takeOut(Object plugin, ShipAPI s) {
        if (broken) return false;
        try {
            if (!ready(plugin.getClass())) return false;
            boolean was = false;
            for (MethodHandle g : groupGetters) {
                Object group = g.invoke(plugin);
                if (group == null) continue;
                Map<String, Object> ids = (Map<String, Object>) idMapGet.invoke(group);
                if (ids != null && s.getId() != null && ids.remove(s.getId()) != null) was = true;
                List<Object> divs = (List<Object>) divisionsGet.invoke(group);
                if (divs == null) continue;
                for (Object d : new ArrayList<Object>(divs)) {
                    if (d == null) continue;
                    List<Object> members = (List<Object>) membersGet.invoke(d);
                    if (members == null || !members.remove(s)) continue;
                    was = true;
                    if (flagshipGet.invoke(d) == s) flagshipSet.invoke(d, nextFlagship(members)); // (Divisions picks its own at its next look)
                }
            }
            if (was) takenOut++;
            return was;
        } catch (Throwable t) {
            broken = true;
            Global.getLogger(DivisionsCompat.class).warn("Wingman: ships can't be taken out of Divisions' divisions (another version of that mod?); "
                    + "they are only flagged, so ships already in a division stay under it", t);
            return false;
        }
    }

    private static ShipAPI nextFlagship(List<Object> members) {
        for (Object o : members) {
            if (!(o instanceof ShipAPI)) continue;
            ShipAPI m = (ShipAPI) o;
            if (m.isAlive() && !m.isHulk()) return m;
        }
        return null;
    }

    private static boolean ready(Class<?> pc) throws Throwable {
        if (pluginClass == pc && groupGetters != null) return true;
        ClassLoader cl = pc.getClassLoader();
        Class<?> group = Class.forName("divisionai.DivisionModel$BattleGroupState", false, cl);
        Class<?> division = Class.forName("divisionai.DivisionModel$DivisionState", false, cl);
        MethodHandle pli = MethodHandles.lookup().findStatic(MethodHandles.class, "privateLookupIn",
                MethodType.methodType(MethodHandles.Lookup.class, Class.class, MethodHandles.Lookup.class));
        MethodHandles.Lookup l = (MethodHandles.Lookup) pli.invoke(pc, MethodHandles.lookup());
        MethodHandle[] gs = new MethodHandle[GROUPS.length];
        for (int i = 0; i < GROUPS.length; i++) gs[i] = l.findGetter(pc, GROUPS[i], group);
        MethodHandles.Lookup pub = MethodHandles.publicLookup();
        divisionsGet = pub.findGetter(group, "divisions", List.class);
        idMapGet = pub.findGetter(group, "shipIdToDivision", Map.class);
        membersGet = pub.findGetter(division, "members", List.class);
        flagshipGet = pub.findGetter(division, "flagship", ShipAPI.class);
        flagshipSet = pub.findSetter(division, "flagship", ShipAPI.class);
        groupGetters = gs;
        pluginClass = pc;
        Global.getLogger(DivisionsCompat.class).info("Wingman: Divisions: Command and Control is running; players' ships are kept out of its divisions");
        return true;
    }
}
