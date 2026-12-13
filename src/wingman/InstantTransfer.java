package wingman;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.ShipAPI;

/**
 * Host setting {@code instantTransfer} (off by default): Transfer Command takes the player into the chosen ship at
 * once instead of flying there in the command shuttle. The game launches its shuttle as usual (the CR cost and the
 * rules about which ships may be chosen stay the game's); the frame after, the shuttle's destination is read from
 * its transfer AI, the player is put in that ship and the shuttle is taken off the field. Each PC does it for its
 * own player (the host for the host, each joiner for itself, told by the host's RULES); the host still grants or
 * refuses a joiner's ship as before.
 *
 * The destination is a private field ("to") of the game's TransferCommandAI, read with a method handle like
 * BayQuiet's (the sandbox refuses java.lang.reflect). A shuttle without that AI (the one the game gives when the
 * player's ship is destroyed) is left alone. Fail-soft: if the field can't be read in this game build, shuttles
 * fly as normal and the log says so once.
 */
final class InstantTransfer {
    private InstantTransfer() {}

    private static final String AI_CLASS = "com.fs.starfarer.combat.ai.movement.maneuvers.TransferCommandAI";
    private static final String SHIP_CLASS = "com.fs.starfarer.combat.entities.Ship";
    private static final String AI_IFACE = "com.fs.starfarer.combat.ai.AI";

    private static boolean broken, ready;
    private static MethodHandle getAI, getTo;
    private static Class<?> aiClass;
    /** For the log: transfers made at once this game. */
    static int done;

    /** If the player's ship is a command shuttle on its way to a ship, put the player in that ship now. */
    static boolean step(CombatEngineAPI engine) {
        if (broken || engine == null) return false;
        ShipAPI pod = engine.getPlayerShip();
        if (pod == null || !pod.isShuttlePod()) return false;
        try {
            ShipAPI to = destination(pod);
            if (to == null || to == pod || !to.isAlive() || to.isHulk() || !engine.isEntityInPlay(to)) return false;
            engine.setPlayerShipExternal(to);
            engine.removeEntity(pod);
            done++;
            Dbg.info(InstantTransfer.class, "Wingman: instant transfer into " + to.getHullSpec().getHullId());
            return true;
        } catch (Throwable t) {
            broken = true;
            Global.getLogger(InstantTransfer.class).warn("Wingman: instant transfer can't read the command shuttle's destination in this game build; shuttles fly as normal", t);
            return false;
        }
    }

    private static ShipAPI destination(ShipAPI pod) throws Throwable {
        if (!ready) {
            ClassLoader cl = pod.getClass().getClassLoader();
            Class<?> ship = Class.forName(SHIP_CLASS, false, cl);
            Class<?> iface = Class.forName(AI_IFACE, false, cl);
            aiClass = Class.forName(AI_CLASS, false, cl);
            getAI = MethodHandles.publicLookup().findVirtual(ship, "getAI", MethodType.methodType(iface));
            MethodHandle pli = MethodHandles.lookup().findStatic(MethodHandles.class, "privateLookupIn",
                    MethodType.methodType(MethodHandles.Lookup.class, Class.class, MethodHandles.Lookup.class));
            MethodHandles.Lookup l = (MethodHandles.Lookup) pli.invoke(aiClass, MethodHandles.lookup());
            getTo = l.findGetter(aiClass, "to", ship);
            ready = true;
        }
        Object ai = getAI.invoke((Object) pod);
        if (ai == null || !aiClass.isInstance(ai)) return null;
        Object to = getTo.invoke(ai);
        return to instanceof ShipAPI ? (ShipAPI) to : null;
    }
}
