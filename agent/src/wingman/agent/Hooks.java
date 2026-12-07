package wingman.agent;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.DamageType;
import com.fs.starfarer.api.combat.EmpArcEntityAPI;
import com.fs.starfarer.api.combat.EveryFrameCombatPlugin;
import com.fs.starfarer.api.combat.MutableStat;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.ViewportAPI;
import org.lwjgl.util.vector.Vector2f;

/**
 * What the swapped calls (see {@link Patcher}) go to instead.
 *
 * The idea: in a co-op battle, a ship another person flies is, on this PC, an ordinary AI ship (on the host: a
 * joiner's ship; on a joiner: the host's ship and the other joiners'). So scripts that do something for "the
 * player's ship" never do it for that ship here, and every PC disagrees about who the player is. While the
 * game runs a frame of a ship a person on another PC flies (its hullmods, ship system, weapons' scripts,
 * MagicLib subsystems), that ship is the <i>((ShipAPI) Shared.acting)</i> ship, and in code running for it:
 * <ul>
 * <li>{@code engine.getPlayerShip()} answers the ((ShipAPI) Shared.acting) ship, so "if this is the player's ship" is true for
 * it, as it is on its pilot's own screen;</li>
 * <li>{@code engine.setPlayerShipExternal(s)} goes to the Shared.bridge: on the host the joiner is moved into s
 * (Wingman claims it for them); on a joiner nothing happens here (the host decides);</li>
 * <li>the mouse is that person's cursor (where they point, on this screen), and no key is ever this PC's;</li>
 * <li>things only meant for one player's own screen and game speed do nothing here: the status line in the
 * corner, the camera, interface sounds, and the battle's time multiplier (a script slowing time for "the
 * player" would slow the battle for everyone).</li>
 * </ul>
 * Everything else, and everything outside an ((ShipAPI) Shared.acting) ship's frame (screen-wide plugins, this PC's own player's
 * ship), gets the real answer. With no Wingman Shared.bridge set (not in a co-op battle), nothing is changed.
 *
 * All of this is on the game thread; the one static field is fine.
 */
public final class Hooks {
    private Hooks() {}


    public static void setBridge(Bridge b) {
        Shared.bridge = b; Shared.acting = null; Shared.owners.clear(); Shared.guardScripts = false; Shared.offPlugins.clear();
        Shared.noteAllArcs = false; Shared.hideArcs = false;
    }

    /** See Shared.noteAllArcs / hideArcs. */
    public static void arcs(boolean noteAll, boolean hide) { Shared.noteAllArcs = noteAll; Shared.hideArcs = hide; }

    /** A joiner's battle: mods' scripts failing in wrapped methods are caught (see frameFailed). Until the next setBridge. */
    public static void guardScripts(boolean on) { Shared.guardScripts = on; Shared.offPlugins.clear(); }
    public static boolean installed() { return true; }
    public static Object acting() { return Shared.acting; }

    /** The mark Wingman's host writes on a ship a joiner flies (see wingman.PilotMarks). */
    static final String REMOTE = "wingman_remote";

    /** Whose frame this is: the ship itself if a joiner flies it; for a module or a fighter, the ship it belongs to. */
    static ShipAPI actingFor(ShipAPI s) {
        Bridge b = Shared.bridge;
        if (s == null || b == null) return null;
        try {
            if (!b.live()) return null;
            if (remote(s)) return s;
            ShipAPI parent = s.getParentStation();
            if (parent != null && remote(parent)) return parent;
            if (s.isFighter() && s.getWing() != null) {
                ShipAPI src = s.getWing().getSourceShip();
                if (src != null && remote(src)) return src;
            }
        } catch (Throwable t) { /* never break the game's frame */ }
        return null;
    }

    private static boolean remote(ShipAPI s) {
        Map<String, Object> d = s.getCustomData();
        return d != null && d.containsKey(REMOTE);
    }

    /** Run something with this ship ((ShipAPI) Shared.acting) (Wingman uses it when it fires a joiner's ability itself). */
    public static void runAs(ShipAPI ship, Runnable r) {
        ShipAPI prev = ((ShipAPI) Shared.acting);
        Shared.acting = actingFor(ship);
        try { r.run(); } finally { Shared.acting = prev; }
    }

    /**
     * Run something for a ship Wingman knows a joiner flies (it fires their ability itself): that ship acts, even
     * if its mark isn't written yet (they got it this frame).
     */
    public static void runAsPilot(Object ship, Runnable r) {
        Bridge b = Shared.bridge;
        Object prev = Shared.acting;
        boolean live = false;
        try { live = b != null && ship != null && b.live(); } catch (Throwable t) { /* as not live */ }
        Shared.acting = live ? ship : null;
        try { r.run(); } finally { Shared.acting = prev; }
    }

    // ---- the engine's per-ship frame ----

    public static void shipAdvance(com.fs.starfarer.combat.entities.Ship ship, float amount) {
        if (Shared.bridge == null) { ship.advance(amount); return; }
        ShipAPI prev = ((ShipAPI) Shared.acting);
        ShipAPI now = actingFor(ship);
        if (now != null) Shared.contexts++;
        Shared.acting = now;
        try { ship.advance(amount); } finally { Shared.acting = prev; }
    }

    /**
     * MagicLib advances every ship's subsystems from one screen-wide plugin: give each its ship's context. (No
     * java.lang.reflect here: this class may be a copy in the game's script loader, which refuses it. Shared does
     * the looking.)
     */
    public static void subsystemAdvance(Object subsystem, float amount) {
        ShipAPI prev = ((ShipAPI) Shared.acting);
        if (Shared.bridge != null) {
            try { Shared.acting = actingFor((ShipAPI) Shared.field(subsystem, "org.magiclib.subsystems.MagicSubsystem", "ship")); } catch (Throwable t) { Shared.acting = null; }
        }
        try {
            Shared.callFloat(subsystem, "org.magiclib.subsystems.MagicSubsystem", "advanceInternal", amount);
        } finally {
            Shared.acting = prev;
        }
    }

    /**
     * Screen-wide plugins a script added while running for a joiner's ship, and that keep hold of that ship (a
     * "slow time down while the player flies a fighter" script, say): their Shared.frames run for that ship too, as
     * long as a joiner still flies it. A plugin that holds no such ship is left alone: that is how a mod's
     * battle-wide manager looks when it happens to be added from the first ship whose frame runs, and it must
     * stay the host's. Weak keys: a plugin removed from the battle is forgotten with it.
     */

    public static void addPlugin(CombatEngineAPI engine, EveryFrameCombatPlugin plugin) {
        ShipAPI a = ((ShipAPI) Shared.acting);
        if (a != null && plugin != null && holds(plugin, a)) { Shared.owners.put(plugin, a); Shared.pluginsOwned++; }
        engine.addPlugin(plugin);
    }

    private static boolean same(ShipAPI x, ShipAPI y) { return x != null && x == y; }

    /** Does this object keep, in a field of its own, the ((ShipAPI) Shared.acting) ship (or one of its modules or fighters)? */
    static boolean holds(Object o, ShipAPI a) {
        try {
            for (Object v : Shared.fieldsOfType(o, ShipAPI.class)) {
                if (v == a || (v instanceof ShipAPI && same(actingFor((ShipAPI) v), actingFor(a)))) return true;
            }
        } catch (Throwable t) { /* can't look: leave it alone */ }
        return false;
    }

    public static void pluginAdvance(EveryFrameCombatPlugin plugin, float amount, List events) {
        if (Shared.guardScripts && Shared.offPlugins.containsKey(plugin)) return; // failed in this battle: switched off
        try {
            ShipAPI owner = Shared.bridge == null || Shared.owners.isEmpty() ? null : (ShipAPI) Shared.owners.get(plugin);
            if (owner == null) { plugin.advance(amount, events); return; }
            ShipAPI prev = ((ShipAPI) Shared.acting);
            Shared.acting = actingFor(owner);
            try { plugin.advance(amount, events); } finally { Shared.acting = prev; }
        } catch (Throwable t) {
            pluginFailed(plugin, t);
        }
    }

    /**
     * A mod's battle script (an EveryFrameCombatPlugin) failed in its advance. As frameFailed: thrown on as without
     * the agent, except in a joiner's co-op battle, where it is noted (Shared.failed) and that script is switched off
     * for the rest of the battle, the battle going on without it. Until Dec 6 this was left to PluginGuard, which can
     * only guard a script from the battle after the one it crashed: the first crash closed the game (Stillwel: a
     * weapon mod's script asked a copy's weapon for a barrel it doesn't have).
     */
    static void pluginFailed(EveryFrameCombatPlugin plugin, Throwable t) {
        Bridge b = Shared.bridge;
        if (!Shared.guardScripts || b == null || t instanceof VirtualMachineError || t instanceof ThreadDeath) throwAny(t);
        boolean live;
        try { live = b.live(); } catch (Throwable x) { live = false; }
        if (!live) throwAny(t);
        Shared.offPlugins.put(plugin, Boolean.TRUE);
        String where = where(t) + " (a battle script: switched off for this battle)";
        synchronized (Shared.failed) {
            Object[] f = Shared.failed.get(where);
            if (f != null) ((int[]) f[0])[0]++;
            else if (Shared.failed.size() < Shared.MAX_FAILED) Shared.failed.put(where, new Object[] { new int[] { 1 }, t });
        }
        Shared.failedCount++;
    }

    /** Throws any throwable from a method that declares none (the compiler's checked-exception rule bent). */
    @SuppressWarnings("unchecked")
    private static <T extends Throwable> void throwAny(Throwable t) throws T { throw (T) t; }

    // ---- mods' per-ship methods, wrapped (Patcher.Frame) ----

    /**
     * A wrapped method of a mod starts: as long as it runs, the ship it runs for is the ((ShipAPI) Shared.acting) ship (if a person
     * on another PC flies it; otherwise none). kind: 0 the ship itself, 1 a ship's stats, 2 a weapon, 3 a beam,
     * 4 a plugin (only one added for a joiner's ship, see addPlugin), 5 a projectile. Returns the ((ShipAPI) Shared.acting) ship
     * before, for exitFrame. Without a Shared.bridge nothing changes.
     */
    public static Object enterFrame(Object ctx, int kind) {
        ShipAPI prev = ((ShipAPI) Shared.acting);
        if (Shared.bridge == null || ctx == null) return prev;
        if (kind == 6 || kind == 7) {
            // An AI's or a damage listener's frame: effects drawn in it are noted (see empArc). What is handed back
            // carries what to put back after it (a plain array: this class may be a copy in another loader).
            Object[] back = new Object[] { VIS, prev, Integer.valueOf(Shared.visKind), Shared.visClass };
            Shared.visKind = kind;
            Shared.visClass = ctx.getClass().getName();
            return back;
        }
        try {
            ShipAPI s = null;
            switch (kind) {
                case 0: s = (ShipAPI) ctx; break;
                case 1: {
                    Object e = ((com.fs.starfarer.api.combat.MutableShipStatsAPI) ctx).getEntity();
                    s = e instanceof ShipAPI ? (ShipAPI) e : null;
                    break;
                }
                case 2: s = ((com.fs.starfarer.api.combat.WeaponAPI) ctx).getShip(); break;
                case 3: s = ((com.fs.starfarer.api.combat.BeamAPI) ctx).getSource(); break;
                case 4: {
                    if (Shared.owners.isEmpty()) return prev;
                    s = (ShipAPI) Shared.owners.get(ctx);
                    if (s == null) return prev; // not a joiner's plugin: as it was
                    break;
                }
                case 5: s = ((com.fs.starfarer.api.combat.DamagingProjectileAPI) ctx).getSource(); break;
                default: return prev;
            }
            if (s == null) return prev;
            ShipAPI now = actingFor(s);
            if (now != null) Shared.frames++;
            Shared.acting = now;
        } catch (Throwable t) { /* never break the mod's call */ }
        return prev;
    }

    /** Marks what enterFrame hands back for an AI or damage-listener frame (a literal: the same object in every loader). */
    static final String VIS = "wingman.visualFrame";

    public static void exitFrame(Object prev) {
        if (prev instanceof Object[]) {
            Object[] back = (Object[]) prev;
            if (back.length == 4 && back[0] == VIS) {
                Shared.acting = back[1];
                Shared.visKind = back[2] instanceof Integer ? ((Integer) back[2]).intValue() : 0;
                Shared.visClass = (String) back[3];
                return;
            }
        }
        Shared.acting = prev;
    }

    // ---- effects drawn in AI and damage-listener frames ----

    private static void note(String kind, float[] nums, Object a, Object b, java.awt.Color c1, java.awt.Color c2, String sound) {
        note(kind, nums, a, b, c1, c2, sound, null, false);
    }

    /** anywhere: noted outside an AI's or damage listener's frame too (arcs, while noteAllArcs). */
    private static void note(String kind, float[] nums, Object a, Object b, java.awt.Color c1, java.awt.Color c2, String sound, Object src, boolean anywhere) {
        int vk = Shared.visKind;
        Bridge br = Shared.bridge;
        if ((vk == 0 && !anywhere) || br == null) return;
        try { if (!br.live()) return; } catch (Throwable t) { return; }
        synchronized (Shared.visuals) {
            if (Shared.visuals.size() >= Shared.MAX_VISUALS) { Shared.visualsDropped++; return; }
            Shared.visuals.add(new Object[] { kind, Integer.valueOf(vk), vk == 0 ? null : Shared.visClass, nums, a, b, c1, c2, sound, src });
        }
        Shared.visualsNoted++;
    }

    private static final java.awt.Color CLEAR = new java.awt.Color(0, 0, 0, 0);

    /** Is this arc to be drawn see-through and silent here (a joiner's, not of its own ship)? */
    private static boolean hiding(Object src, Object anchor) {
        Bridge b = Shared.bridge;
        if (!Shared.hideArcs || b == null) return false;
        try {
            if (!b.live()) return false; // a bridge left from a co-op battle: this one's arcs are its own
            CombatEngineAPI e = Global.getCombatEngine();
            ShipAPI me = e == null ? null : e.getPlayerShip();
            if (me != null && (src == me || (src == null && anchor == me))) return false;
        } catch (Throwable t) { return false; }
        Shared.arcsHidden++;
        return true;
    }

    /** The effects noted since last asked (and forgotten here). */
    public static java.util.List<Object[]> takeVisuals() {
        synchronized (Shared.visuals) {
            if (Shared.visuals.isEmpty()) return java.util.Collections.emptyList();
            java.util.List<Object[]> out = new java.util.ArrayList<Object[]>(Shared.visuals);
            Shared.visuals.clear();
            return out;
        }
    }

    private static void noteArc(EmpArcEntityAPI arc, Vector2f from, Object fromAnchor, Object target, float thickness, java.awt.Color fringe, java.awt.Color core, String sound, Object src) {
        if (Shared.visKind == 0 && !Shared.noteAllArcs) return;
        try {
            Vector2f to = arc != null && arc.getTargetLocation() != null ? arc.getTargetLocation()
                    : target instanceof com.fs.starfarer.api.combat.CombatEntityAPI ? ((com.fs.starfarer.api.combat.CombatEntityAPI) target).getLocation() : null;
            if (from == null || to == null) return;
            note("arc", new float[] { from.x, from.y, to.x, to.y, thickness }, fromAnchor, target, fringe, core, sound, src, Shared.noteAllArcs);
        } catch (Throwable t) { /* never break the mod's call */ }
    }

    public static EmpArcEntityAPI empArc(CombatEngineAPI e, ShipAPI src, Vector2f p, com.fs.starfarer.api.combat.CombatEntityAPI anchor,
            com.fs.starfarer.api.combat.CombatEntityAPI target, DamageType type, float dmg, float emp, float range, String sound, float thick,
            java.awt.Color fringe, java.awt.Color core) {
        if (hiding(src, anchor)) return e.spawnEmpArc(src, p, anchor, target, type, dmg, emp, range, null, thick, CLEAR, CLEAR);
        EmpArcEntityAPI arc = e.spawnEmpArc(src, p, anchor, target, type, dmg, emp, range, sound, thick, fringe, core);
        noteArc(arc, p, anchor, target, thick, fringe, core, sound, src);
        return arc;
    }

    public static EmpArcEntityAPI empArcP(CombatEngineAPI e, ShipAPI src, Vector2f p, com.fs.starfarer.api.combat.CombatEntityAPI anchor,
            com.fs.starfarer.api.combat.CombatEntityAPI target, DamageType type, float dmg, float emp, float range, String sound, float thick,
            java.awt.Color fringe, java.awt.Color core, EmpArcEntityAPI.EmpArcParams params) {
        if (hiding(src, anchor)) return e.spawnEmpArc(src, p, anchor, target, type, dmg, emp, range, null, thick, CLEAR, CLEAR, params);
        EmpArcEntityAPI arc = e.spawnEmpArc(src, p, anchor, target, type, dmg, emp, range, sound, thick, fringe, core, params);
        noteArc(arc, p, anchor, target, thick, fringe, core, sound, src);
        return arc;
    }

    public static EmpArcEntityAPI empArcPierce(CombatEngineAPI e, ShipAPI src, Vector2f p, com.fs.starfarer.api.combat.CombatEntityAPI anchor,
            com.fs.starfarer.api.combat.CombatEntityAPI target, DamageType type, float dmg, float emp, float range, String sound, float thick,
            java.awt.Color fringe, java.awt.Color core) {
        if (hiding(src, anchor)) return e.spawnEmpArcPierceShields(src, p, anchor, target, type, dmg, emp, range, null, thick, CLEAR, CLEAR);
        EmpArcEntityAPI arc = e.spawnEmpArcPierceShields(src, p, anchor, target, type, dmg, emp, range, sound, thick, fringe, core);
        noteArc(arc, p, anchor, target, thick, fringe, core, sound, src);
        return arc;
    }

    public static EmpArcEntityAPI empArcPierceP(CombatEngineAPI e, ShipAPI src, Vector2f p, com.fs.starfarer.api.combat.CombatEntityAPI anchor,
            com.fs.starfarer.api.combat.CombatEntityAPI target, DamageType type, float dmg, float emp, float range, String sound, float thick,
            java.awt.Color fringe, java.awt.Color core, EmpArcEntityAPI.EmpArcParams params) {
        if (hiding(src, anchor)) return e.spawnEmpArcPierceShields(src, p, anchor, target, type, dmg, emp, range, null, thick, CLEAR, CLEAR, params);
        EmpArcEntityAPI arc = e.spawnEmpArcPierceShields(src, p, anchor, target, type, dmg, emp, range, sound, thick, fringe, core, params);
        noteArc(arc, p, anchor, target, thick, fringe, core, sound, src);
        return arc;
    }

    public static EmpArcEntityAPI empArcVisual(CombatEngineAPI e, Vector2f from, com.fs.starfarer.api.combat.CombatEntityAPI fromAnchor, Vector2f to,
            com.fs.starfarer.api.combat.CombatEntityAPI toAnchor, float thick, java.awt.Color fringe, java.awt.Color core) {
        if (hiding(null, fromAnchor)) return e.spawnEmpArcVisual(from, fromAnchor, to, toAnchor, thick, CLEAR, CLEAR);
        EmpArcEntityAPI arc = e.spawnEmpArcVisual(from, fromAnchor, to, toAnchor, thick, fringe, core);
        if ((Shared.visKind != 0 || Shared.noteAllArcs) && from != null && to != null)
            note("arc", new float[] { from.x, from.y, to.x, to.y, thick }, fromAnchor, toAnchor, fringe, core, null, null, Shared.noteAllArcs);
        return arc;
    }

    public static EmpArcEntityAPI empArcVisualP(CombatEngineAPI e, Vector2f from, com.fs.starfarer.api.combat.CombatEntityAPI fromAnchor, Vector2f to,
            com.fs.starfarer.api.combat.CombatEntityAPI toAnchor, float thick, java.awt.Color fringe, java.awt.Color core, EmpArcEntityAPI.EmpArcParams params) {
        if (hiding(null, fromAnchor)) return e.spawnEmpArcVisual(from, fromAnchor, to, toAnchor, thick, CLEAR, CLEAR, params);
        EmpArcEntityAPI arc = e.spawnEmpArcVisual(from, fromAnchor, to, toAnchor, thick, fringe, core, params);
        if ((Shared.visKind != 0 || Shared.noteAllArcs) && from != null && to != null)
            note("arc", new float[] { from.x, from.y, to.x, to.y, thick }, fromAnchor, toAnchor, fringe, core, null, null, Shared.noteAllArcs);
        return arc;
    }

    public static void explosion(CombatEngineAPI e, Vector2f loc, Vector2f vel, java.awt.Color color, float size, float duration) {
        e.spawnExplosion(loc, vel, color, size, duration);
        if (Shared.visKind != 0 && loc != null) note("explosion", new float[] { loc.x, loc.y, vel == null ? 0f : vel.x, vel == null ? 0f : vel.y, size, duration, -1f, 1f }, null, null, color, null, null);
    }

    private static void particle(String kind, Vector2f loc, Vector2f vel, float size, float brightness, float ramp, float duration, java.awt.Color color) {
        if (Shared.visKind != 0 && loc != null) note(kind, new float[] { loc.x, loc.y, vel == null ? 0f : vel.x, vel == null ? 0f : vel.y, size, duration, ramp, brightness }, null, null, color, null, null);
    }

    public static void hitParticle(CombatEngineAPI e, Vector2f loc, Vector2f vel, float size, float brightness, float duration, java.awt.Color color) {
        e.addHitParticle(loc, vel, size, brightness, duration, color);
        particle("hit", loc, vel, size, brightness, -1f, duration, color);
    }

    public static void hitParticleRamp(CombatEngineAPI e, Vector2f loc, Vector2f vel, float size, float brightness, float ramp, float duration, java.awt.Color color) {
        e.addHitParticle(loc, vel, size, brightness, ramp, duration, color);
        particle("hit", loc, vel, size, brightness, ramp, duration, color);
    }

    public static void hitParticleShort(CombatEngineAPI e, Vector2f loc, Vector2f vel, float size, float brightness, java.awt.Color color) {
        e.addHitParticle(loc, vel, size, brightness, color);
        particle("hit", loc, vel, size, brightness, -1f, -1f, color);
    }

    public static void smoothParticle(CombatEngineAPI e, Vector2f loc, Vector2f vel, float size, float brightness, float duration, java.awt.Color color) {
        e.addSmoothParticle(loc, vel, size, brightness, duration, color);
        particle("smooth", loc, vel, size, brightness, -1f, duration, color);
    }

    public static void smoothParticleRamp(CombatEngineAPI e, Vector2f loc, Vector2f vel, float size, float brightness, float ramp, float duration, java.awt.Color color) {
        e.addSmoothParticle(loc, vel, size, brightness, ramp, duration, color);
        particle("smooth", loc, vel, size, brightness, ramp, duration, color);
    }

    /**
     * A wrapped method of a mod failed (it has left its frame already). Thrown on, as without the agent, except in
     * a joiner's co-op battle: there the mod's scripts run on this PC's copy of the host's battle, where what they
     * look at can differ (a missile built here from the host's description, a ship this PC could only stand in
     * for), and the host's game, where they run for real, decides what happens anyway. So there the failure is
     * noted for Wingman's log (see Shared.failed) and the battle goes on without what the script would have done
     * this time. Plugins' advance is left to Wingman's own guard (PluginGuard), which switches a failing one off;
     * errors of the machine itself (out of memory and the like) are always thrown on.
     */
    public static void frameFailed(Throwable t, int kind) throws Throwable {
        Bridge b = Shared.bridge;
        if (!Shared.guardScripts || b == null || kind == 4 || t instanceof VirtualMachineError || t instanceof ThreadDeath) throw t;
        boolean live;
        try { live = b.live(); } catch (Throwable x) { live = false; }
        if (!live) throw t;
        String where = where(t);
        synchronized (Shared.failed) {
            Object[] f = Shared.failed.get(where);
            if (f != null) ((int[]) f[0])[0]++;
            else if (Shared.failed.size() < Shared.MAX_FAILED) Shared.failed.put(where, new Object[] { new int[] { 1 }, t });
        }
        Shared.failedCount++;
    }

    /** The mod's method a failure came out of (the wrapped one: its stack frame is the renamed original). */
    static String where(Throwable t) {
        try {
            for (StackTraceElement e : t.getStackTrace()) {
                String m = e.getMethodName();
                if (m.endsWith("$wingman")) return e.getClassName() + "." + m.substring(0, m.length() - 8);
            }
        } catch (Throwable x) { /* named by its kind alone */ }
        return t.getClass().getName();
    }

    // ---- what scripts ask ----

    public static ShipAPI getPlayerShip(CombatEngineAPI engine) {
        ShipAPI a = ((ShipAPI) Shared.acting);
        if (a != null) { Shared.playerShipAnswers++; return a; }
        return engine.getPlayerShip();
    }

    public static void setPlayerShipExternal(CombatEngineAPI engine, ShipAPI ship) {
        ShipAPI a = ((ShipAPI) Shared.acting);
        Bridge b = Shared.bridge;
        if (a != null && b != null) {
            if (ship == a || ship == null) return;
            Shared.moves++;
            boolean moved;
            try { moved = b.moveRemote(a, ship); } catch (Throwable t) { moved = false; }
            if (moved) Shared.acting = ship; // the rest of this script runs for the ship the joiner is moving to
            return;
        }
        Shared.lastSet = new Throwable("a script handed the player another ship"); // (only where from: nothing asked of the ship)
        engine.setPlayerShipExternal(ship);
    }

    public static void maintainStatusForPlayerShip(CombatEngineAPI engine, Object key, String sprite, String title, String data, boolean debuff) {
        if (((ShipAPI) Shared.acting) != null) { Shared.statusDropped++; return; } // the joiner's own game shows it on their screen
        engine.maintainStatusForPlayerShip(key, sprite, title, data, debuff);
    }

    public static MutableStat getTimeMult(CombatEngineAPI engine) {
        if (((ShipAPI) Shared.acting) != null) {
            // The host's speed is everyone's: a copy, reading as the real one, that changes nothing.
            Shared.timeDropped++;
            float now = 1f;
            try { now = engine.getTimeMult().getModifiedValue(); } catch (Throwable t) { /* 1 then */ }
            return new MutableStat(now);
        }
        return engine.getTimeMult();
    }

    /**
     * "Is the player flying by hand?" (the game's {@code isUIAutopilotOn()}, true when they are). Scripts pair it
     * with "is this the player's ship?" to choose between the player's keys and their own AI logic: for someone
     * else's ship, it is that person's autopilot, not this PC's player's.
     */
    public static boolean autopilotOn(CombatEngineAPI engine) {
        ShipAPI a = ((ShipAPI) Shared.acting);
        Bridge b = Shared.bridge;
        if (a != null && b != null) {
            try { return b.manual(a); } catch (Throwable t) { return true; }
        }
        return engine.isUIAutopilotOn();
    }

    // ---- this PC's own screen: the camera and interface sounds ----

    public static void viewSet(ViewportAPI v, float llx, float lly, float w, float h) {
        if (((ShipAPI) Shared.acting) != null) { Shared.screenDropped++; return; }
        v.set(llx, lly, w, h);
    }

    public static void viewMult(ViewportAPI v, float zoom) {
        if (((ShipAPI) Shared.acting) != null) { Shared.screenDropped++; return; }
        v.setViewMult(zoom);
    }

    public static void viewExternal(ViewportAPI v, boolean external) {
        if (((ShipAPI) Shared.acting) != null) { Shared.screenDropped++; return; }
        v.setExternalControl(external);
    }

    public static void viewCenter(ViewportAPI v, org.lwjgl.util.vector.Vector2f c) {
        if (((ShipAPI) Shared.acting) != null) { Shared.screenDropped++; return; }
        v.setCenter(c);
    }

    /** Played silently for someone else's ship (a real sound, so a script that holds on to it still works). */
    public static com.fs.starfarer.api.SoundAPI uiSound(com.fs.starfarer.api.SoundPlayerAPI p, String id, float pitch, float volume) {
        if (((ShipAPI) Shared.acting) != null) { Shared.screenDropped++; return p.playUISound(id, pitch, 0f); }
        return p.playUISound(id, pitch, volume);
    }

    public static void uiLoop(com.fs.starfarer.api.SoundPlayerAPI p, String id, float pitch, float volume) {
        if (((ShipAPI) Shared.acting) != null) { Shared.screenDropped++; return; }
        p.playUILoop(id, pitch, volume);
    }

    public static int mouseX() {
        ShipAPI a = ((ShipAPI) Shared.acting);
        if (a != null) {
            float[] c = cursor(a);
            if (c != null) { Shared.mouseAnswers++; return Math.round(view().convertWorldXtoScreenX(c[0])); }
        }
        return org.lwjgl.input.Mouse.getX();
    }

    public static int mouseY() {
        ShipAPI a = ((ShipAPI) Shared.acting);
        if (a != null) {
            float[] c = cursor(a);
            if (c != null) return Math.round(view().convertWorldYtoScreenY(c[1]));
        }
        return org.lwjgl.input.Mouse.getY();
    }

    public static boolean isKeyDown(int key) {
        ShipAPI a = ((ShipAPI) Shared.acting);
        Bridge b = Shared.bridge;
        if (a != null && b != null) { Shared.keyAnswers++; return b.keyDown(a, key); } // never the host's keys
        if (key > 0 && key < 256) Shared.polledKeys[key >> 6] |= 1L << (key & 63);
        return org.lwjgl.input.Keyboard.isKeyDown(key);
    }

    /** The keys asked about so far (see Shared.polledKeys), as a copy. */
    public static long[] polledKeys() { return Shared.polledKeys.clone(); }

    private static float[] cursor(ShipAPI a) {
        Bridge b = Shared.bridge;
        try { return b == null ? null : b.cursor(a); } catch (Throwable t) { return null; }
    }

    private static ViewportAPI view() { return Global.getCombatEngine().getViewport(); }


    // ---- campaign lookups a joiner's stand-in can't answer (recorded only while Wingman asks: Shared.recording) ----

    /** Wingman turns recording on for a joiner's battle and off when it ends. */
    public static void setRecording(boolean on) { Shared.recording = on; }

    /** The lookups recorded since the last call, most asked first; clears them. Key -> times asked. */
    public static Map<String, Integer> takeMisses() { return Shared.takeMisses(); }
    // (No nested or anonymous classes in Hooks: a copy of Hooks in another class loader couldn't reach them.)

    private static void missIfAbsent(MemoryAPI m, String key) {
        try { if (!m.contains(key)) Shared.miss(key); } catch (Throwable t) { /* not counted */ }
    }

    public static Object memGet(MemoryAPI m, String key) {
        Object v = m.get(key);
        if (v == null && Shared.recording) missIfAbsent(m, key);
        return v;
    }
    public static String memString(MemoryAPI m, String key) { if (Shared.recording) missIfAbsent(m, key); return m.getString(key); }
    public static float memFloat(MemoryAPI m, String key) { if (Shared.recording) missIfAbsent(m, key); return m.getFloat(key); }
    public static boolean memBoolean(MemoryAPI m, String key) { if (Shared.recording) missIfAbsent(m, key); return m.getBoolean(key); }
    public static long memLong(MemoryAPI m, String key) { if (Shared.recording) missIfAbsent(m, key); return m.getLong(key); }
    public static int memInt(MemoryAPI m, String key) { if (Shared.recording) missIfAbsent(m, key); return m.getInt(key); }
    public static boolean memContains(MemoryAPI m, String key) {
        boolean has = m.contains(key);
        if (!has && Shared.recording) Shared.miss(key);
        return has;
    }
    public static boolean memIs(MemoryAPI m, String key, Object value) { if (Shared.recording) missIfAbsent(m, key); return m.is(key, value); }
    public static boolean memIsF(MemoryAPI m, String key, float value) { if (Shared.recording) missIfAbsent(m, key); return m.is(key, value); }
    public static boolean memIsZ(MemoryAPI m, String key, boolean value) { if (Shared.recording) missIfAbsent(m, key); return m.is(key, value); }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> persistentData(com.fs.starfarer.api.campaign.SectorAPI sector) {
        Map<String, Object> m = sector.getPersistentData();
        return Shared.recording && m != null && !(m instanceof RecordingMap) ? new RecordingMap(m) : m;
    }

    /** One line for the log. */
    /** Where a script last handed this PC's player another ship (not for a joiner), or null; forgotten once asked. */
    public static Throwable takeLastSet() {
        Throwable t = Shared.lastSet;
        Shared.lastSet = null;
        return t;
    }

    public static String report() {
        String agent = "Wingman agent";
        try { if (Shared.reportSource != null) agent = String.valueOf(Shared.reportSource.call()); } catch (Throwable t) { /* just the counts */ }
        return agent + "; changed answers so far: player ship " + Shared.playerShipAnswers + ", ship moves " + Shared.moves + ", mouse " + Shared.mouseAnswers
                + ", keys " + Shared.keyAnswers + ", status lines dropped " + Shared.statusDropped + ", time changes dropped " + Shared.timeDropped + ", camera/UI sounds kept off this screen " + Shared.screenDropped
                + ", joiner ship frames " + Shared.contexts + " (and from mods' methods " + Shared.frames + ")" + ", plugins added for joiners " + Shared.pluginsOwned;
    }
}
