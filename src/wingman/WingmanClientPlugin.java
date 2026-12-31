package wingman;

import java.awt.Color;
import wingman.net.In;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.lwjgl.input.Mouse;
import org.lwjgl.util.vector.Vector2f;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.combat.ArmorGridAPI;
import com.fs.starfarer.api.combat.BaseEveryFrameCombatPlugin;
import com.fs.starfarer.api.combat.CollisionClass;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.CombatEntityAPI;
import com.fs.starfarer.api.combat.CombatFleetManagerAPI;
import com.fs.starfarer.api.combat.DamageType;
import com.fs.starfarer.api.combat.FighterWingAPI;
import com.fs.starfarer.api.combat.FluxTrackerAPI;
import com.fs.starfarer.api.combat.GuidedMissileAI;
import com.fs.starfarer.api.combat.MissileAIPlugin;
import com.fs.starfarer.api.combat.MissileAPI;
import com.fs.starfarer.api.combat.MutableShipStatsAPI;
import com.fs.starfarer.api.combat.ShieldAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.ShipSystemAPI;
import com.fs.starfarer.api.combat.ShipCommand;
import com.fs.starfarer.api.combat.ShipEngineControllerAPI;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.combat.ViewportAPI;
import com.fs.starfarer.api.combat.WeaponAPI;
import com.fs.starfarer.api.combat.WeaponGroupAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.fleet.FleetMemberType;
import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.api.loading.WeaponGroupSpec;
import com.fs.starfarer.api.loading.WeaponGroupType;

import wingman.net.ClientLink;
import wingman.api.Pvp;
import wingman.net.Conn;
import wingman.net.DamageState;
import wingman.net.InputState;
import wingman.net.Lobby;
import wingman.net.Msg;
import wingman.net.ShipSpawn;
import wingman.net.Smoother;
import wingman.net.Snapshot;

/**
 * Added only by the "Wingman: Join Game" mission. The local battle is an empty stage: every ship, fighter and
 * missile on it is a puppet rebuilt from the host's description and moved to wherever the host says it is.
 * Anything the local game creates by itself (fighters from carriers, missiles from launchers) is removed,
 * so what you see is only what the host has.
 */
public class WingmanClientPlugin extends BaseEveryFrameCombatPlugin {
    private static final String NO_DAMAGE = "wingman_puppet";
    private static final float HULL_TRICKLE = 0.0001f;
    private static final float INPUT_RATE = 60f, MOUSE_RATE = 30f, INPUT_FLOOR = 15f;
    private byte[] lastControls;
    private long lastInputSentNanos, lastAsteroidSweep;
    private int inputsSent;
    private final Prof prof = new Prof("messages", "strays", "ships", "missiles", "wrecks", "hits", "rescue+damage", "orders+controls");

    /** Old guesses (a left-out ship or missile, carried from a round-trip-old update) not put over a newer real state. */
    private int oldGuessesSkipped;

    private static final class Puppet {
        /** Host time of the newest update that sent this ship for real (not carried by a guess). */
        float realStateAt = -100f;
        /** Left the battle here by retreating (the host's word that it is gone comes a moment later). */
        boolean leftByRetreat() {
            try { return ship != null && ship.isRetreating() && !ship.isHulk(); } catch (Throwable t) { return false; }
        }
        int netId;
        int owner;
        boolean fighter;
        ShipAPI ship;
        WeaponAPI[] weapons = new WeaponAPI[0]; // indexed by the host's weapon order
        Snapshot.ShipState target;
        float targetAt;          // battle time when that state arrived
        short[] angles;          // each weapon's angle relative to the hull, as last sent by the host (65536 steps a turn)
        float[] turretRate;      // how fast each was turning relative to the hull (degrees/s, from the last two updates)
        float systemOff, cloakOff, phaseOff;
        float statsHoldUntil;   // its stats aren't compared before this (a system or cloak just changed stage; see statsSettled)
        boolean overloadedHere; float overloadHereAt = -100f; // overloaded on this PC, and since when
        float goneAt;            // when the host said it was gone (kept a little longer as the launcher of its last missiles) // how long our copy's systems have been in a different stage from the host's
        int transferState = -1; // -1 unknown, 0 allowed, 1 blocked
        DamageState.Ship damage; // latest armor / EMP state from the host
        ShipSpawn info;          // how to build this ship again if the local game loses it
        HullGuard guard;
        int rebuilds;
        boolean module;         // part of a multi-part ship: it goes where its ship goes
        boolean drone;          // a drone some ship's system launched
        boolean statsDue;       // new figures have arrived and are yet to be applied
        float[] hostStats;      // its stats as they stand on the host (NaN: not told yet); see ShipStats
        Map<Integer, Float> hostMore; // its other stats on the host, by the host's number for their name (MoreStats); NaN: gone
        int statTurn;
        int[] ahead;            // per weapon: shots fired here minus shots fired on the host
        boolean[] counted;      // per weapon: the host has sent a shot count for it at least once
        float[] lastCooldown, lastShotAt, aheadSince;
        boolean jumped;         // the host's ship has just moved in a way no engine could (a teleport): go straight there
        final wingman.net.Motion.Watch motion = new wingman.net.Motion.Watch(); // its bursts and jumps, as the host's figures show them
        float realVx, realVy, realAt = -1f; // its speed in the last update that actually spoke of it, and the host's time then
        float sysStartedAt = -100f; // when the host's system on it last started (a burst or jump soon after is put down to it)
        int sysUses, sysUseCounted = -1, sysBurstCounted = -1, sysJumpCounted = -1, sysJumpPending = -1, sysFastUse = -1; // its system's uses seen; the last one not to be judged by, or already credited
        float shieldRate;           // how fast the host's shield on it was turning (degrees/s, from its last two updates)
        float anglesAt = -100f;     // the host time of the turret angles held
        float anglesClock = -100f;  // our battle time when they arrived (they were true then, the link's delay taken out)
        float setX, setY, setVx, setVy, setAt = -100f; // where and how fast we left it last frame (see Motion.shoved)
        boolean blinking;       // the host's teleporter system on this ship is running (its look is drawn here: see teleportLook)
        /** Whether the host's ship was overloaded in the update before, once one has been seen (a new overload is heard). */
        boolean hostOverloaded, overloadKnown;
        float blinkSeen = -100f; // when it last was
        boolean probing;        // diagnostics: leave this puppet completely alone for a frame
        final wingman.net.Smoother.Track track = new wingman.net.Smoother.Track(); // its recent states, for smooth corrections and the jitter buffer
    }

    private static final class MissilePuppet {
        float realStateAt = -100f;
        MissileAPI missile;
        Snapshot.MissileState target;
        float targetAt;
        boolean flamedOut;
        boolean scripted;        // its own script runs here, for the show it puts on
        boolean tended;          // its launcher has a mod's script that looks after its shots (a fuse, a special ending)
        float hostMaxFlight;     // how long the host's copy can fly: a fuse script reads this
        float lifeFrac;          // how far through its flight it was when last seen
        PendingMissile launch;   // the host's description of the launch
        boolean builtHere;       // a plain copy built from that description, not a missile this game made itself
        float builtAt;
        CollisionClass collision; // what it could hit before we switched its collisions off (see takeOver)
        float hitX, hitY, hitBy;  // a hit the host reported, being played out: where, and the deadline for it
        boolean hitShield;
        ShipAPI hitTarget;
        float goneFor;           // how long our copy has been gone or burnt out while the host's flies on
        int revived;
        boolean endWatched;      // the host's script ended it: we are watching whether ours does the same
        float releaseBy = -1f;   // the host's copy has released its next stage: ours gets this long to do the same
        int wantTarget = -2;     // ship the host says it is aimed at, still to be passed to its script (-2: nothing to pass)
        final wingman.net.Motion.Watch motion = new wingman.net.Motion.Watch(); // its bursts, jumps and spins (see Motion)
        float realVx, realVy, realAt = -1f; // as for ships (see Puppet)
        boolean jumped;          // the host's missile has just moved in a way no engine could: go straight there
        final wingman.net.Smoother.Track track = new wingman.net.Smoother.Track(); // for smooth corrections
    }

    private CombatEngineAPI engine;
    private boolean ready, disabled;
    private WingmanConfig cfg;
    private final Settings.Menu settings = new Settings.Menu();
    private final PlayerTags tags = new PlayerTags();
    private ClientLink link;
    private ClientLink.State lastState = ClientLink.State.IDLE;
    private ShipAPI placeholder;
    private final Map<Integer, Puppet> puppets = new HashMap<Integer, Puppet>();
    /** The host's names for its stat numbers (STAT_NAMES), for MoreStats. */
    private final Map<Integer, String> hostStatNames = new HashMap<Integer, String>();
    private final Map<String, Integer> statByName = new HashMap<String, Integer>();
    /** Named stats for ships not built here yet, by the host's ship number. */
    private final Map<Integer, Map<Integer, Float>> pendingMore = new HashMap<Integer, Map<Integer, Float>>();
    private int moreFixes;
    /** What became of the host's ordinary shots (SHOT_FATES). */
    private final JoinerShots shotFates = new JoinerShots(new JoinerShots.World() {
        public ShipAPI ship(int netId) {
            Puppet pp = puppets.get(netId);
            return pp == null || pp.ship == null || engine == null || !engine.isEntityInPlay(pp.ship) ? null : pp.ship;
        }
        public CombatEngineAPI engine() { return engine; }
        public float hostNow() { return gapCount > 0 ? clock - gapMin : Float.NaN; }
        public int ownId() { return ownId; }
        public float roundTrip() { return Math.max(0f, Math.min(1f, roundTrip)); }
    });
    /** Effects the host's mods drew in ship AIs and damage listeners (VISUALS). */
    private final JoinerVisuals visuals = new JoinerVisuals(new JoinerVisuals.World() {
        public ShipAPI ship(int netId) {
            Puppet pp = puppets.get(netId);
            return pp == null || pp.ship == null || engine == null || !engine.isEntityInPlay(pp.ship) ? null : pp.ship;
        }
        public CombatEngineAPI engine() { return engine; }
        public int ownId() { return ownId; }
    });
    /** Ships' targets, bodies and missiles' owners from the host (TARGETS, BODY, MISSILE_WHO). */
    private final JoinerState shipState = new JoinerState(new JoinerState.World() {
        public ShipAPI ship(int netId) {
            Puppet pp = puppets.get(netId);
            return pp == null || pp.ship == null || engine == null || !engine.isEntityInPlay(pp.ship) ? null : pp.ship;
        }
        public MissileAPI missile(int id) {
            MissilePuppet mp = missiles.get(id);
            return mp == null ? null : mp.missile;
        }
        public int ownId() { return ownId; }
        public float clock() { return clock; }
        public float patience() { return Math.max(0.5f, Math.min(1.5f, roundTrip > 0f ? roundTrip + 0.3f : 0.5f)); }
        public boolean bodyIsOurs(ShipAPI s) {
            Puppet pp = byShip.get(s);
            return pp == null || pp.drone || pp.fighter || s.isHulk() || s == placeholder;
        }
    });
    private final Map<ShipAPI, Puppet> byShip = new IdentityHashMap<ShipAPI, Puppet>();
    private final Map<Integer, MissilePuppet> missiles = new HashMap<Integer, MissilePuppet>();
    private final Map<MissileAPI, MissilePuppet> byMissile = new IdentityHashMap<MissileAPI, MissilePuppet>();
    /** The host's fighter wings, by the host's number for each, so fighters are grouped here as they are there. */
    private final Map<Integer, FighterWingAPI> hostWings = new HashMap<Integer, FighterWingAPI>();
    private boolean wingsBroken;
    /** The join screen: shown instead of connecting blindly when there is no live connection to a host. */
    private boolean joinScreen;
    private final JoinForm form = new JoinForm();
    /** Script-run missiles whose host copy has released its next stage; see MISSILE_DESPAWN. */
    private final List<MissilePuppet> releasing = new ArrayList<MissilePuppet>();
    private int straysRemoved, missilesUnbuilt;
    /** Battle time: stands still while paused and runs fast or slow with the battle, like the host's. */
    private float clock;
    private int ownId = -1;
    private int claimSeq;
    private ShipAPI lastPlayerShip;
    private int hostFlagship = -1;
    private long lastInputNanos, lastSnapshotAt;
    private boolean stallWarned, welcomed, hintShown;
    private final InputState input = new InputState();
    private final List<String> missing = new ArrayList<String>();

    // Ready check and pop-ups
    private Lobby lobby;
    private boolean iAmReady, enterPressed, rejected;
    /**
     * The two stages before a battle: 1, choose a ship (or to watch without one); 2, ready. watching: chose to go
     * without a ship. changingShip: went back from stage 2 to choose another.
     */
    private boolean watching, changingShip;
    private int skippedShips;
    /** Host ships and fighters that could not be built here (missing content, or over the cap): id -> is a fighter. */
    private final Map<Integer, Boolean> skippedIds = new HashMap<Integer, Boolean>();
    /** Hulls a mod's script failed to build here (logged once each). */
    private final java.util.Set<String> spawnErrors = new java.util.HashSet<String>();
    private final SystemWatch watch = SystemWatch.get();
    private boolean guardNoticeShown;
    private boolean halted;
    private final List<MissilePuppet> recentBuilt = new ArrayList<MissilePuppet>();
    private boolean leaving, everUpdated, stallAlerted, helmHintsShown, watchNoticeShown;
    private long leaveAtMillis, retreatNowUntil, lastResyncAt, reboardUntil;
    private boolean retreatOffered;
    /** What Enter does on the alert that is showing: 0 dismiss it, 1 leave the battle, 2 leave and rejoin. */
    private int alertAction;
    private int checkMisses, wreckMisses, resyncs, reboardId = -1, capDrops;
    private boolean wreckResyncUsed;
    /** Getting back in after the link to the host dropped: see step(). */
    private boolean reconnecting;
    private int reconnectTries, rejoinShip = -1;
    private long nextReconnectAt;
    private String rejoinHull = "";
    private static final int RECONNECT_TRIES = 10;
    private static final int MAX_MISSILES = 2000, MAX_FIGHTERS = 800;
    private int sentBuilt = -1, sentSkipped = -1;
    private boolean sentReady, sentWatching;
    private long lastReadyMillis;
    private final Panel panel = new Panel();
    private final ClientEnvironment environment = new ClientEnvironment();
    private final ClientOrders orders = new ClientOrders(new ClientOrders.Ships() {
        public List<Integer> friendlyShips() {
            List<Integer> out = new ArrayList<Integer>();
            for (Puppet pp : puppets.values()) if (pp.owner == 0 && !pp.fighter && !pp.module && !pp.drone) out.add(pp.netId);
            return out;
        }
        public ShipAPI ship(int netId) { Puppet pp = puppets.get(netId); return pp == null ? null : pp.ship; }
        public Integer id(ShipAPI ship) { Puppet pp = ship == null ? null : byShip.get(ship); return pp == null ? null : pp.netId; }
        public int side(int netId) { Puppet pp = puppets.get(netId); return pp == null ? 0 : pp.owner; }
        public boolean isOwn(int netId) { return netId == ownId; }
    });

    // Targeting
    private static final int KEY_R = 19;
    private int targetKeyFrames;
    private Puppet forcedTarget;
    private boolean fallbackLogged, reapplyLogged, sampleLogged;
    private ShipAPI lastLoggedTarget;
    private long lastDebugMillis;
    private long lastDamageNanos;
    private int messageErrors;
    private long lastRescueMillis;
    private static final String TIME_KEY = "wingman_host_time";
    private float hostTimeMult = 1f;
    private float loggedTimeMult = 1f;
    private boolean localTimeNoted;
    private boolean wasFiring;
    private long lastFireLog;
    private boolean autopilot;
    private Puppet autopilotShip;
    private boolean damageBroken;
    private String alertTitle;
    private final List<String> alertLines = new ArrayList<String>();

    @Override
    public void init(CombatEngineAPI engine) {
        this.engine = engine;
        CommandTap.off(); // (a ship of the last battle)
        engine.getCustomData().put(WingmanHostPlugin.CLIENT_FLAG, Boolean.TRUE);
        CampaignStandIn.giveContext(engine); // "the fleets in this battle", for scripts that ask the context
        saveRememberedShip(); // (left last time before the battle ended)
    }

    @Override
    public void advance(float amount, List<InputEventAPI> events) {
        if (disabled || leaving || engine == null) return;
        // The joiner ended the battle from the game's own menu: straight back to the lobby, no results screen
        // (that screen only knows this PC's copy of the battle; the host's report is in the lobby).
        try {
            if (ready && engine.isCombatOver()) {
                Global.getLogger(WingmanClientPlugin.class).info("Wingman: the battle was ended on this PC; back to the lobby");
                leaveBattle(false);
                return;
            }
        } catch (Throwable t) { /* the results screen, as before */ }
        if (halted) {
            // Co-op stopped: the copies of the host's ships are no longer looked after, and left running the game's
            // own AI trips over them (fighters whose wing leader is gone crash it). Held paused until we leave.
            try { if (!engine.isPaused()) engine.setPaused(true); } catch (Throwable ignored) { /* nothing more to do */ }
            return;
        }
        try {
            if (!ready) {
                if (!prepare()) return;
            }
            long frameStart = System.nanoTime();
            long frameGap = lastFrameNanos == 0 ? 0 : frameStart - lastFrameNanos;
            lastFrameNanos = frameStart;
            step(amount);
            noteHitch(frameStart, frameGap, System.nanoTime() - frameStart);
        } catch (Throwable t) {
            Global.getLogger(WingmanClientPlugin.class).error("Wingman client error, co-op stopped", t);
            AgentGate.stop();
            Ui.say(engine, "Co-op: client error, stopped (see starsector.log): " + t);
            if (ready) {
                // Stop following the host, but stay able to show why and to offer the way out. The connection
                // is untouched, so the battle can simply be joined again.
                halted = true;
                try {
                    alertWith("CO-OP STOPPED", "Something went wrong on this PC and the co-op view of this battle has stopped.\n"
                            + "You are still connected. Leave and join again to carry on. (Details are in starsector.log.)", 1);
                } catch (Throwable ignored) { disabled = true; }
            } else {
                disabled = true;
            }
        }
    }

    // Slow frames, for the log: always noted for a few seconds after a change of ship, otherwise only when the
    // co-op code itself took long. A handful per battle at most.
    private long lastFrameNanos, shipChangeNanos;
    private int ventFailures;
    private int hitchLines;
    private static final int MAX_HITCH_LINES = 8;

    private void noteHitch(long frameStart, long gap, long ours) {
        if (hitchLines >= MAX_HITCH_LINES || engine.isPaused()) return;
        boolean afterChange = shipChangeNanos != 0 && frameStart - shipChangeNanos < 3000000000L;
        if (!(afterChange && (gap > 150000000L || ours > 40000000L)) && ours < 200000000L) return;
        hitchLines++;
        Global.getLogger(WingmanClientPlugin.class).info("Wingman slow frame: " + gap / 1000000L + " ms since the last one, of which the co-op code took "
                + ours / 1000000L + " ms" + (afterChange ? " (" + (frameStart - shipChangeNanos) / 1000000L + " ms after changing ship)" : "")
                + (hitchLines == MAX_HITCH_LINES ? "; no more of these this battle" : ""));
    }

    private MessageSpy spy;
    private long spyCheckedAt;

    /**
     * Follow the battle's message feed (see MessageTap): while the host's lines are coming, this PC's own
     * scripts' lines are held back, since the host's copies of the same scripts write them for everyone.
     */
    private void tapMessages() {
        spyCheckedAt = System.currentTimeMillis();
        MessageSpy s = MessageTap.install(engine);
        if (s == null || s == spy) return;
        spy = s;
        s.sink = new MessageSpy.Sink() {
            public boolean line(int indent, Object[] parts) {
                return !(welcomed && cfg != null && cfg.hostMessages && link != null && link.getState() == ClientLink.State.CONNECTED);
            }
        };
    }

    private int badLines, landingFailed;

    /** A script's line from the host's game: shown here as written there. */
    private void showHostLine(byte[] data) {
        if (cfg == null || !cfg.hostMessages) return;
        if (System.currentTimeMillis() - spyCheckedAt > 3000) tapMessages();
        try {
            Object[] d = MessageTap.decode(data, new MessageTap.LocalNames() {
                public ShipAPI ship(int hostId) {
                    Puppet pp = puppets.get(hostId);
                    return pp == null ? null : pp.ship;
                }
                public com.fs.starfarer.api.combat.BattleObjectiveAPI objective(int i) { return orders.placedAt(i); }
            });
            if (d == null) { if (badLines++ == 0) Global.getLogger(WingmanClientPlugin.class).warn("Wingman: a malformed message line from the host was skipped"); return; }
            int indent = (Integer) d[0];
            Object[] parts = new Object[d.length - 1];
            System.arraycopy(d, 1, parts, 0, parts.length);
            if (spy != null) spy.showHostLine(indent, parts);
            else if (engine.getCombatUI() != null) engine.getCombatUI().addMessage(indent, parts);
        } catch (Throwable t) {
            if (badLines++ == 0) Global.getLogger(WingmanClientPlugin.class).warn("Wingman: a message line from the host could not be shown", t);
        }
    }

    /** Wait until our stand-in ship is on the field, clear the stage, then connect. */
    private boolean prepare() {
        ShipAPI ps = engine.getPlayerShip();
        if (ps == null || ps.isShuttlePod() || engine.getTotalElapsedTime(false) < 0.5f) return false;
        placeholder = ps;
        lastPlayerShip = ps;
        engine.setDoNotEndCombat(true);
        for (ShipAPI s : new ArrayList<ShipAPI>(engine.getShips())) {
            if (s != placeholder && s.getOwner() != 0) engine.removeEntity(s);
        }
        placeholder.setCollisionClass(CollisionClass.NONE);
        makeInvulnerable(placeholder);
        try { placeholder.addListener(new HullGuard()); } catch (Throwable t) { /* damage cut still applies */ }
        ObjectiveMirror.restore(); // the objectives are made: held-back kinds get their own scripts back for later battles
        tapMessages();
        orders.start(engine);
        environment.start(engine);

        cfg = WingmanConfig.load();
        wingman.net.Conn.compression = cfg.compressLink;
        wingman.net.Conn.udp = cfg.useUdp;
        slack = cfg.syncTolerance;
        link = ClientLink.get();
        if (link.getState() == ClientLink.State.CONNECTED) {
            Conn c = link.getConn();
            while (c.poll() != null) { /* discard leftovers from the previous battle */ }
            c.send(Msg.SYNC_REQ, Msg.EMPTY);
            claim(c, -1);
            welcomed = true;
            Ui.say(engine, "Co-op: still connected, asking the host for the current battle...");
        } else {
            // No host yet: ask for the address on screen. The last one used is already filled in.
            SavedJoin saved = SavedJoin.load();
            form.load(cfg.playerName);
            String why = JoinSetup.rejectReason != null ? "The host refused the connection: " + JoinSetup.rejectReason.replace('\n', ' ')
                    : saved.address.isEmpty() ? "" : link.getError();
            openJoinScreen(why == null ? "" : why, Panel.WARN);
        }
        lastSnapshotAt = System.currentTimeMillis();
        ready = true;
        AgentGate.startJoiner(this);
        return true;
    }

    private void step(float amount) throws Exception {
        clock += amount;
        frameAmount = amount;
        notePause();
        int jumpsBefore = bufferClock.jumps;
        bufferClock.advance(clock);
        if (bufferClock.jumps != jumpsBefore && bufferLogs++ < 5) Global.getLogger(WingmanClientPlugin.class).info("Wingman: the link's delay "
                + (bufferClock.lastJump > 0f ? "rose" : "fell") + " by " + Math.round(Math.abs(bufferClock.lastJump) * 1000f)
                + " ms; other ships are shown as of now again, in one step");
        wingman.api.WingmanAPI.deliver();
        markPilots();
        applyAims();
        holdOthers();
        ClientLink.State state = link.getState();
        if (state != lastState) {
            if (state == ClientLink.State.CONNECTED && joinScreen) {
                joinScreen = false;
                Ui.say(engine, "Co-op: connected to the host.");
            }
            if (state == ClientLink.State.FAILED && !welcomed && !rejected) {
                // Could not get through: back to the join screen with the reason, to correct the address and retry.
                String why = JoinSetup.rejectReason != null ? "The host refused the connection: " + JoinSetup.rejectReason.replace('\n', ' ')
                        : form.address.length() == 0 ? "" : link.getError();
                openJoinScreen(why, Panel.BAD);
            } else if (state == ClientLink.State.FAILED && welcomed && !rejected) {
                // We were in a game and the link dropped. Hold everything where it is and try to get back in,
                // every few seconds for about half a minute. The battle on screen stays as it was.
                if (!reconnecting) {
                    reconnecting = true;
                    reconnectTries = 0;
                    Puppet mine = puppets.get(ownId);
                    if (mine != null && mine.info != null && engine.getPlayerShip() == mine.ship) {
                        rejoinShip = ownId;
                        rejoinHull = mine.info.hullId;
                    }
                    engine.setPaused(true);
                    lobby = null;
                    Ui.say(engine, "Co-op: connection to the host lost (" + link.getError() + "). Trying to reconnect...");
                    Global.getLogger(WingmanClientPlugin.class).warn("Wingman: connection lost (" + wingman.net.Redact.scrub(link.getError()) + "); reconnecting");
                    showReconnect(true);
                }
                nextReconnectAt = System.currentTimeMillis() + 3000;
            } // (any other failure is a refusal, which has already explained itself)
            lastState = state;
        }
        if (reconnecting) {
            long nowMs = System.currentTimeMillis();
            if (rejected) {
                reconnecting = false; // the host said no, and said why
                rejoinShip = -1;
            } else if (state == ClientLink.State.CONNECTED) {
                reconnecting = false;
                if ("CONNECTION LOST".equals(alertTitle)) { alertTitle = null; alertLines.clear(); alertAction = 0; }
                lastSnapshotAt = nowMs;
                stallWarned = false;
                stallAlerted = false;
                resyncs = 0;
                Ui.say(engine, "Co-op: reconnected. Loading the battle from the host again...");
                Global.getLogger(WingmanClientPlugin.class).info("Wingman: reconnected after " + reconnectTries + " attempt(s)");
            } else if (state == ClientLink.State.FAILED && nowMs >= nextReconnectAt) {
                if (reconnectTries >= RECONNECT_TRIES) {
                    reconnecting = false;
                    rejoinShip = -1;
                    alertWith("CONNECTION LOST", "Could not reconnect to the host (" + link.getError() + ").\n"
                            + "Leave the battle; you can join again from the CO-OP panel once the host can be reached.", 1);
                } else {
                    reconnectTries++;
                    String password = "";
                    try { password = SavedJoin.load().password; } catch (Throwable t) { /* an open game needs none */ }
                    link.connect(cfg.hostAddress, cfg.port, cfg.playerName, Mods.enabled(), Mods.gameVersion(), password);
                    showReconnect(false);
                }
            }
        }
        keepPlaceholderOutOfTheWay();
        if (state != ClientLink.State.CONNECTED) return;

        prof.begin();
        frame++;
        localDamage.advance(amount);
        if (!damageListening && cfg != null && cfg.damageReports) {
            damageListening = true;
            try { engine.getListenerManager().addListener(localDamage); }
            catch (Throwable th) { hurtsBroken = true; }
        }
        if (!heldModules.isEmpty() && clock - heldSince > 10f) { // their ship never came
            for (Integer id : new ArrayList<Integer>(heldModules.keySet())) giveUpModule(id);
        }
        Conn conn = link.getConn();
        Conn.Packet p;
        while ((p = conn.poll()) != null) {
            try {
                handle(p);
            } catch (Exception e) {
                // Guard rail: one message that can't be read or applied is skipped, not fatal. A steady stream
                // of them means something is really wrong, and then co-op stops with the usual notice.
                if (++messageErrors <= 5) {
                    Global.getLogger(WingmanClientPlugin.class).warn("Wingman: skipped a message of type " + p.type + " (" + p.data.length + " bytes)", e);
                }
                if (messageErrors > 40) throw e;
            }
        }

        // A long freeze on this PC can overflow the queue of messages from the host, and the ones thrown away
        // may have mattered (a ship appearing, a ship going). Don't wait to notice the damage: ask again now.
        // Position updates that came by UDP, beside the connection.
        byte[] byUdp;
        int udpRead = 0;
        while (udpRead++ < 400 && (byUdp = link.pollUpdate()) != null) {
            try {
                handle(Conn.packet(Msg.SNAPSHOT_D, byUdp));
            } catch (Exception e) {
                if (++messageErrors <= 5) Global.getLogger(WingmanClientPlugin.class).warn("Wingman: skipped an update that came by UDP (" + byUdp.length + " bytes)", e);
            }
        }
        int lostMessages = conn.takeDropped();
        if (lostMessages > 0) requestResync("this PC fell behind and " + lostMessages + " messages from the host were lost", 5000);

        prof.mark(0);
        followHostTime();
        removeLocalStrays();
        prof.mark(1);
        takeRememberedShip();
        reboard();
        if (instantTransfer) InstantTransfer.step(engine); // before the shuttle is seen as our ship (see watchPlayerShip)
        allowAutomated();
        watchPlayerShip(conn);
        sendSubsystems(conn);
        reportReady(conn);

        long nowNanos = System.nanoTime();
        Puppet own = puppets.get(ownId);
        if (own != null && engine.getPlayerShip() != own.ship) own = null;
        watchAutopilot(own);
        if (!autopilot) { matchSystemReadiness(own, amount); confirmSystemUse(own); }
        matchPanel(puppets.get(ownId), amount);
        // On autopilot our ship is flown by the host's AI, so show it exactly like any other host-flown ship.
        Puppet handsOn = autopilot ? null : own;
        if (handsOn == null && !autopilot && claimedId >= 0) {
            Puppet asked = puppets.get(claimedId);
            if (asked != null && asked.ship == engine.getPlayerShip()) handsOn = asked;
        }
        for (Puppet pp : puppets.values()) apply(pp, pp == handsOn, amount);
        recordTimeline();
        shipState.tick(amount);
        shotFates.tick(amount);
        visuals.tick(amount);
        retryRefs();
        catchUpShots(handsOn, amount);
        AgentGate.reportCaught();
        prof.mark(2);
        for (MissilePuppet mp : missiles.values()) applyMissile(mp, amount);
        reviveMissiles(amount);
        prof.mark(3);
        followWrecks(amount);
        prof.mark(4);
        finishStrikes();
        ghostScriptedShots();
        prof.mark(5);
        for (Iterator<MissilePuppet> it = releasing.iterator(); it.hasNext();) {
            MissilePuppet mp = it.next();
            boolean gone = !engine.isEntityInPlay(mp.missile); // its script released the stage and removed it
            if (!gone && clock < mp.releaseBy) continue;
            it.remove();
            byMissile.remove(mp.missile);
            if (!gone) engine.removeEntity(mp.missile);
            if (mp.endWatched && mp.launch != null) { // did our copy of the script end it as the host's did?
                if (gone) { scriptEndsLocal++; compat.good("missile:" + mp.launch.projId); }
                else {
                    scriptEndsPlain++;
                    compat.odd("missile:" + mp.launch.projId);
                    if (plainEndWarned.add(mp.launch.projId)) Global.getLogger(WingmanClientPlugin.class).warn("Wingman guard: the host's script ended a '"
                            + mp.launch.projId + "' missile; this PC's copy of the script did not do the same within 0.6 s, so the missile was taken away quietly");
                }
            }
        }
        if (Dbg.on) targeting(own); // diagnostics only
        rescueLostShips();
        if (nowNanos - lastDamageNanos > 500000000L) { // re-assert twice a second in case the local game drifted
            lastDamageNanos = nowNanos;
            for (Puppet pp : puppets.values()) if (pp.damage != null) applyDamage(pp, false);
        }
        if (Dbg.on) probeTargetable(own);
        prof.mark(6);
        orders.tick();
        // Bandwidth meter: detailed every 30 seconds with debug logging; otherwise a short line every two minutes,
        // so a playtest's log says what the mod cost and how evenly updates arrived.
        if (!Dbg.on) {
            takeUpdateParts();
            String brief = wingman.net.NetStats.report(120f);
            if (brief != null) {
                Global.getLogger(WingmanClientPlugin.class).info("Wingman traffic (joiner): " + brief
                        + (lateN > 0 ? "; updates arrived on average " + Math.round(1000f * lateSum / lateN) + " ms later than the promptest ones" : "")
                        + (roundTrip >= 0f ? "; round trip " + Math.round(roundTrip * 1000f) + " ms" : "")
                        + (staleWindow > 0 ? "; " + takeStale() + " updates older than one already in passed over" : "")
                        + (oldGuessesSkipped > 0 ? "; " + takeSkipped() + " old guesses not put over newer real positions" : "")
                        + stallReport()
                        + "; point defense pointed at its own target " + aimsUsed + " gun-frames, by the host's angle " + aimsDeclined
                        + controlChanges() + ownBrief() + "; " + ClientLink.get().describeUdp());
                aimsUsed = 0;
                aimsDeclined = 0;
                lateSum = 0f;
                lateN = 0;
                String agent = AgentGate.report();
                if (agent != null) Global.getLogger(WingmanClientPlugin.class).info(agent);
            }
        }
        takeUpdateParts();
        String traffic = Dbg.on ? wingman.net.NetStats.report(30f) : null; // bandwidth meter, one line every 30 seconds
        if (traffic != null) {
            Dbg.info(WingmanClientPlugin.class, "Wingman traffic (joiner): " + traffic);
            Dbg.info(WingmanClientPlugin.class, "Wingman time (joiner, " + puppets.size() + " ships and fighters, " + missiles.size() + " missiles, "
                    + wrecks.size() + " wrecks; controls sent " + inputsSent + " times): " + prof.report());
            inputsSent = 0;
            if (ownErrN > 0) Dbg.info(WingmanClientPlugin.class, "Wingman own ship: on average " + Math.round(ownErrSum / ownErrN)
                    + " units from the real one on the host once the delay is taken out, at most " + Math.round(ownWorst) + ", put straight back "
                    + ownSnaps + " times; compared " + reconChecks + " times, " + reconMisses + " could not be compared; ship system used "
                    + sysUsesTotal + " times so far (" + sysConfirmed + " seen to happen on the host, " + sysResent + " sent a second time, "
                    + sysUnconfirmed + " never happened there); flux bar pulled toward the host's " + fluxFixes + " frames (" + fluxSnaps + " put right at once, "
                    + fluxSteps.skipped + " comparisons left out by a step); jumps (a teleporting system or a script) "
                    + ownJumps.jumpsHere + " here, " + ownJumps.jumpsThere + " on the host, " + ownJumps.skipped + " comparisons left out around them, "
                    + jumpSnaps + " times put straight to the real one after one");
            if (partsLost + partsLoose + ramFrames + ghostWrecks > 0) {
                Dbg.info(WingmanClientPlugin.class, "Wingman wrecks (joiner): " + partsLost + " ship sections destroyed as on the host, " + partsLoose
                        + " came loose there and were cut loose here; our ship pushed wrecks for " + ramFrames + " frames; "
                        + ghostWrecks + " wrecks the host doesn't have let through");
                partsLost = 0; partsLoose = 0; ramFrames = 0; ghostWrecks = 0;
            }
            String panel = panelReport();
            if (panel != null) Dbg.info(WingmanClientPlugin.class, "Wingman combat panel (joiner): " + panel);
            fluxFixes = 0;
            ownJumps.jumpsHere = 0; ownJumps.jumpsThere = 0; ownJumps.skipped = 0; jumpSnaps = 0; fluxSnaps = 0; fluxSteps.skipped = 0;
            if (fastBursts + fastJumps + fastSpins + missileBursts + missileJumps + shotsCaughtUp + localShoves + ownKnocks + ownHostKnocks.taken > 0 || Movers.learnedThisSession() > 0) {
                Dbg.info(WingmanClientPlugin.class, "Wingman fast movement: " + fastBursts + " bursts, " + fastJumps + " jumps and " + fastSpins
                        + " spins of ships seen in the host's figures, " + missileBursts + " bursts and " + missileJumps + " jumps of missiles; "
                        + Movers.learnedThisSession() + " ship systems learned this session to move their ship (see wingman_movers.txt); "
                        + shotsCaughtUp + " shots of others' guns caught up with the host's (by " + Math.round(1000f * wingman.net.ShotLead.lead(lastLate, updateGap)) + " ms now); "
                        + localShoves + " pushes of copies by this game's own collisions taken back; our ship knocked here " + ownKnocks + " times, its speed put to the host's after a knock there " + ownHostKnocks.taken + " times"
                        + (retreatsMirrored > 0 ? "; " + retreatsMirrored + " copies set retreating as on the host (let off the map's edge)" : "")
                        + (jumpsTakenForBursts > 0 ? "; " + jumpsTakenForBursts + " jumps during a system's use not taken for teleports (the ship was seen dashing in the same use)" : ""));
                jumpsTakenForBursts = 0;
                fastBursts = 0; fastJumps = 0; fastSpins = 0; missileBursts = 0; missileJumps = 0; shotsCaughtUp = 0; localShoves = 0; ownKnocks = 0; ownHostKnocks.taken = 0;
            }
            if (lateN > 0) Dbg.info(WingmanClientPlugin.class, "Wingman timing: updates arrived on average " + Math.round(1000f * lateSum / lateN)
                    + " ms later than the promptest ones (over " + lateN + " updates)" + (staleWindow > 0 ? "; " + takeStale() + " older than one already in, passed over" : "")
                    + (oldGuessesSkipped > 0 ? "; " + takeSkipped() + " old guesses not put over newer real positions" : "") + stallReport());
            if (bufferedFrames > 0) Dbg.info(WingmanClientPlugin.class, "Wingman jitter buffer: other ships shown " + Math.round(1000f * bufferClock.delay)
                    + " ms in the past; " + Math.round(100f * bufferedBetween / bufferedFrames) + "% of the time an update after the moment shown had arrived"
                    + (bufferClock.queued() >= 0.15f ? "; updates now come " + Math.round(1000f * bufferClock.queued()) + " ms later than at their promptest this battle (waiting in a queue on the way, most likely: the road carries less than is sent)" : ""));
            bufferedFrames = 0; bufferedBetween = 0;
            lateSum = 0f; lateN = 0; reconChecks = 0; reconMisses = 0;
            ownErrSum = 0f; ownErrN = 0; ownWorst = 0f; ownSnaps = 0;
        }

        // Our controls are looked at up to 60 times a second. A key or button pressed or let go (or another group,
        // target, autofire, a counted press) is sent at once; the mouse and the heading alone at most 30 times a
        // second (the host's updates come 30 times a second, so more told it nothing new: 0.9.3 sent up to 60 while
        // the mouse moved, the main part of a joiner's upload). While nothing changes they are repeated 15 times a
        // second. (The timers allow a few milliseconds' slack: frames don't land exactly on the tick.)
        // By UDP a set can be lost on the way and is not sent again by the network, so a key change is repeated
        // once in the next frame (the host takes each numbered set once). Not with steady controls: there every
        // datagram already carries the two sets before it.
        if (udpRepeats > 0 && lastControls != null && link.controlsByUdp() && !link.steady) {
            udpRepeats--;
            link.sendControls(lastControls, decoder.ackEpoch(), decoder.ackTick());
        }
        boolean floorDue = nowNanos - lastInputSentNanos >= (long) (1000000000L / INPUT_FLOOR) - 6000000L;
        boolean mouseDue = nowNanos - lastInputSentNanos >= (long) (1000000000L / MOUSE_RATE) - 3000000L;
        if (nowNanos - lastInputNanos >= (long) (1000000000L / INPUT_RATE) - 3000000L) {
            lastInputNanos = nowNanos;
            captureInput(own);
            byte[] controls = input.encode();
            boolean edge = InputState.edgeDiffer(controls, lastControls);
            if (floorDue || edge || (mouseDue && InputState.differ(controls, lastControls))) {
                // Numbered, and the moment noted, so the host's answer can be matched to it (see reconcile()).
                input.seq = ++ownSeq;
                controls = input.encode();
                seqNumber[ownSeq & 255] = ownSeq;
                seqClock[ownSeq & 255] = clock;
                if (link.sendControls(controls, decoder.ackEpoch(), decoder.ackTick())) {
                    if (edge) noteChanges();
                    udpRepeats = edge && !floorDue ? 1 : 0;
                    lastControls = controls;
                    lastInputSentNanos = nowNanos;
                    inputsSent++;
                }
            }
        }
        prof.mark(7);
        prof.end();

        long nowMs = System.currentTimeMillis();
        if (welcomed && !stallWarned && nowMs - lastSnapshotAt > 4000) {
            stallWarned = true;
            Ui.say(engine, "Co-op: no updates from the host (battle over, or the host is not in a battle yet).");
        }
        // Twenty seconds of silence on a link that is still alive: either the host left the battle some way that
        // could not be announced, or the host's game is barely running (a game window in the background can
        // slow right down, which is what happens with two copies on one PC). Offer the way out, but never on
        // plain Enter: that is also the ready key, and a player pressing it for that must not be thrown out.
        if (welcomed && everUpdated && !stallAlerted && alertTitle == null && nowMs - lastSnapshotAt > 20000) {
            stallAlerted = true;
            alertWith("NO UPDATES FROM THE HOST", "Nothing has arrived from the host's battle for twenty seconds, though the connection is up.\n"
                    + "The host may have left the battle, or the host's game may be running very slowly (for example in a\n"
                    + "background window). You stay connected either way.", 3);
        }
        if (leaveAtMillis > 0 && nowMs >= leaveAtMillis) { leaveBattle(false); return; }
        watch.tick();
        PluginGuard.scan(engine);
        keepCopiesOutOfDivisions();
        if (!guardNoticeShown && !watch.newlyGuarded.isEmpty()) {
            guardNoticeShown = true;
            Ui.say(engine, "Co-op: the game closed last time on an error in these mods' battle scripts: " + watch.newlyGuarded
                    + ". On this PC they now run guarded: if one hits an error again, it is switched off for that battle instead of"
                    + " closing the game. To undo this, open the CO-OP panel on the title screen and press F5.");
            Global.getLogger(WingmanClientPlugin.class).warn("Wingman: mods' battle scripts guarded here after a crash: " + watch.newlyGuarded);
        }
        if (!watchNoticeShown && !watch.newlyBlocked.isEmpty()) {
            watchNoticeShown = true;
            Ui.say(engine, "Co-op: the game closed last time while these mod ship systems were first in use, so they are no longer "
                    + "mirrored on this PC: " + watch.newlyBlocked + ". To switch them back on, open the CO-OP panel on the title screen and press F5.");
            Global.getLogger(WingmanClientPlugin.class).warn("Wingman: ship systems no longer mirrored here after a possible crash: " + watch.newlyBlocked);
        }
        // At our own edge of the map (the bottom), flying a ship: offer to retreat with it.
        retreatOffered = own != null && !autopilot && own.owner == 0 && alertTitle == null
                && !Pvp.active() // (no retreat in a PvP match)
                && own.ship.getLocation().y < -engine.getMapHeight() / 2f + 600f;
    }

    /**
     * Ask the host for the whole battle again, and sit back down in our ship when it arrives. Limited to a few
     * times a battle and not more often than minGapMs, so a fault that a refresh doesn't cure can't loop.
     */
    private void requestResync(String why, long minGapMs) {
        long nowMs = System.currentTimeMillis();
        if (resyncs >= 5 || nowMs - lastResyncAt < minGapMs) return;
        resyncs++;
        lastResyncAt = nowMs;
        reboardId = ownId;
        reboardUntil = nowMs + 15000L;
        Global.getLogger(WingmanClientPlugin.class).warn("Wingman guard: " + why + "; asking the host for everything again (" + resyncs + " of 5)");
        Ui.say(engine, "Co-op: refreshing your copy of the battle from the host.");
        link.getConn().send(Msg.SYNC_REQ, Msg.EMPTY);
    }

    /**
     * After a refresh of the whole battle: sit back down in the ship we were flying, as soon as it has been built
     * again and while we sit in the stand-in. Tried on the host's answer and then every frame, for up to 15 seconds
     * (0.9.3 tried only once, on the host's answer, which can come before the ship is rebuilt; then the player was
     * left in the stand-in, or in the host's flagship, with no controls of their own). Sitting down goes the usual way (watchPlayerShip): the host is asked
     * for the ship, our controls go to it, and the other copies are made inert again.
     */
    private void reboard() {
        if (reboardId < 0) return;
        if (System.currentTimeMillis() > reboardUntil) { reboardId = -1; return; }
        ShipAPI now = engine.getPlayerShip();
        Puppet in = now == null ? null : byShip.get(now);
        if (in != null && in.netId == reboardId) { reboardId = -1; return; } // already back in it
        // Anywhere else (the stand-in, or a ship that isn't ours: with lost messages the game could seat us in the
        // host's flagship, the fleet's flagship here, and we were stuck there), into ours once it is built again.
        Puppet back = puppets.get(reboardId);
        if (back == null || back.ship == null || !back.ship.isAlive()) return; // not built again yet
        engine.setPlayerShipExternal(back.ship);
        Global.getLogger(WingmanClientPlugin.class).info("Wingman: back in our ship after the refresh");
        reboardId = -1;
    }

    /** The notice shown while trying to get back in. Once dismissed it stays away, unless forced. */
    private void showReconnect(boolean force) {
        if (!force && !"CONNECTION LOST".equals(alertTitle)) return;
        alertWith("CONNECTION LOST", "The connection to the host was lost. Trying to reconnect"
                + (reconnectTries == 0 ? "..." : " (attempt " + reconnectTries + " of " + RECONNECT_TRIES + ")...") + "\n"
                + "If it works you are put back in the battle, and in your ship if it is still free.", 1);
    }

    private void alertWith(String title, String text, int action) {
        alertLines.clear();
        alert(title, text);
        alertAction = action;
    }

    /**
     * Leave this battle; the connection to the host stays. Used when the host's battle is over, when the
     * player chooses to go, and (with rejoin) to come straight back in on a correctly sized map.
     */
    private void leaveBattle(boolean rejoin) {
        if (Timeline.on(this)) Timeline.end();
        leaving = true;
        leaveAtMillis = 0;
        watch.objectivesSurvived();
        watch.battleEnded();
        CommandTap.off();
        PluginGuard.battleEnded();
        DivisionsCompat.battleEnded();
        MissedLookups.log(CampaignStandIn.copyInUse());
        CampaignStandIn.remove();
        LunaCopy.restore();
        compat.save();
        WingmanTitlePlugin.rejoinRequested = rejoin;
        // Back on the title screen: if the host's battle is over, wait for the next; if we walked out of one
        // still going, don't walk straight back in.
        WingmanTitlePlugin.hostBattleOver = hostEnded;
        WingmanTitlePlugin.leftOnPurpose = !hostEnded && !rejoin;
        if (rejoin) WingmanTitlePlugin.lastAutoRejoin = System.currentTimeMillis();
        JoinSetup.forget(); // the next join asks the host about its battlefield afresh
        try {
            if (engine.isPaused()) engine.setPaused(false);
            // Straight back to the title screen (the lobby), without the join mission's own results screen: it
            // only knows this PC's copy of the battle, and the host's report is shown in the lobby instead.
            // (The battle is kept from ending by itself meanwhile, so the results screen can't open during the fade.)
            if (!straightOut()) {
                engine.setDoNotEndCombat(false);
                engine.endCombat(0.1f);
            }
        } catch (Throwable t) {
            Global.getLogger(WingmanClientPlugin.class).warn("Wingman: could not end the battle here; leave it from the game's own menu", t);
            Ui.say(engine, "Co-op: could not leave automatically. Use the game's menu (Esc) to leave the battle.");
        }
    }

    /**
     * Leave the battle the way the results screen's "Continue" would, without showing that screen: the battle's
     * end-of-combat work, then back to the title screen. Uses the game's internals (0.98.5a); false if they
     * aren't as expected, and the battle is then ended the usual way (with the results screen).
     */
    private boolean straightOut() {
        try {
            Object ui = engine.getCombatUI();
            if (!(ui instanceof com.fs.starfarer.combat.CombatState) || !(engine instanceof com.fs.starfarer.combat.CombatEngine)) return false;
            com.fs.starfarer.combat.CombatEngine ce = (com.fs.starfarer.combat.CombatEngine) engine;
            String back = ce.getStateToReturnTo();
            boolean map = MapCopy.CAMPAIGN.equals(back) && MapCopy.isCopy(); // joined from the host's map: back to it
            if (!map && !com.fs.starfarer.title.TitleScreenState.STATE_ID.equals(back)) return false; // only a battle started from the title screen
            ce.doEndOfCombatProcessing();
            if (map) {
                com.fs.state.AppDriver.getInstance().getSession().remove(MapCopy.RESULT); // nothing on the map waits for it
                MapCopy.holdAutosave(); // (a long battle would have it come due the moment we are back)
            }
            ((com.fs.starfarer.combat.CombatState) ui).goToState(back);
            Global.getLogger(WingmanClientPlugin.class).info("Wingman: leaving the battle straight to the " + (map ? "host's map" : "lobby") + " (no results screen)");
            return true;
        } catch (Throwable t) {
            Global.getLogger(WingmanClientPlugin.class).warn("Wingman: could not skip the results screen; leaving the usual way", t);
            return false;
        }
    }

    private void claim(Conn conn, int netId) {
        claimSeq++;
        conn.send(Msg.CLAIM, Msg.twoInts(claimSeq, netId));
    }

    /**
     * Ship selection is the game's own transfer-command order. Whenever the ship under our control changes
     * (we boarded a puppet, or left one), tell the host which ship we now want; it answers with ASSIGN.
     */
    private float fighterSince = -100f;
    private int fighterAutopilotLines, droneGoneLines;
    private float ownBurstUntil = -100f;

    /** Is the ship in our hands in a burst of speed from its system (or right-click system), here or on the host? */
    /**
     * Is the ship in our hands moving fast (see Motion), here or on the host? A burst in the host's figures lately,
     * ours going faster than the hull can by itself, or a system that moves its ship (see Movers) starting or ending
     * on either side, where a few milliseconds between the two is tens of units apart.
     */
    private float ownSystemUntil = -100f;

    /** A system that moves its ship (see Movers) running on our ship, here or on the host: both sides speed up, a few milliseconds apart. */
    private boolean ownSystemMoving(ShipAPI ship, Snapshot.ShipState t) {
        try {
            ShipSystemAPI sys = ship.getSystem();
            if (sys == null || !Movers.moves(sys)) return false;
            ShipSystemAPI.SystemState here = sys.getState();
            return t.system >= 1 && t.system <= 3 || here == ShipSystemAPI.SystemState.IN || here == ShipSystemAPI.SystemState.ACTIVE
                    || here == ShipSystemAPI.SystemState.OUT;
        } catch (Throwable th) {
            return true;
        }
    }

    private boolean ownFast(Puppet pp, ShipAPI ship, Snapshot.ShipState t) {
        try {
            // knocked here (a collision, an explosion): speed changed since last frame more than the engines can
            Vector2f v0 = ship.getVelocity();
            float kdt = clock - ownLeftAt;
            if (kdt > 0f && kdt < 0.1f && wingman.net.Motion.knocked(v0.x - ownLeftVx, v0.y - ownLeftVy, kdt, engineAcc(ship))) {
                if (clock - ownKnockAt >= wingman.net.Motion.HOLD) ownKnocks++;
                ownKnockAt = clock;
            }
            if (clock - ownKnockAt < wingman.net.Motion.HOLD) return true;
            if (pp.motion.surging(clock)) return true;
            Vector2f v = ship.getVelocity();
            if (wingman.net.Motion.burst(v.x, v.y, 0f, 0f, normalTop(ship), 0f)) return true;
            ShipSystemAPI sys = ship.getSystem();
            if (sys == null || !Movers.moves(sys)) return false;
            ShipSystemAPI.SystemState here = sys.getState();
            return t.system == 1 || t.system == 3 || here == ShipSystemAPI.SystemState.IN || here == ShipSystemAPI.SystemState.OUT;
        } catch (Throwable th) {
            return false;
        }
    }

    /** The ship's top speed by its own means (as modified, with the zero-flux boost); very high if it can't be read. */
    /** Going over twice its hull's top speed before any bonus (and its zero-flux boost, and 50 more): a dash. */
    private static boolean dashing(ShipAPI s, float vx, float vy) {
        try {
            MutableShipStatsAPI m = s.getMutableStats();
            float base = m.getMaxSpeed().getBaseValue();
            if (base <= 0f) return false;
            float top = base * 2f + Math.max(0f, m.getZeroFluxSpeedBoost().getModifiedValue()) + 50f;
            return vx * vx + vy * vy > top * top;
        } catch (Throwable t) {
            return false;
        }
    }

    private static float normalTop(ShipAPI s) {
        try {
            // Its own engines' top speed, as if they all worked (a ship drifting after a flameout is no burst), with
            // the zero-flux boost once (the game's own "zero_flux_boost" on the stat is left out with the penalty).
            MutableShipStatsAPI m = s.getMutableStats();
            return ShipStats.withoutEngines(m.getMaxSpeed()) + Math.max(0f, m.getZeroFluxSpeedBoost().getModifiedValue());
        } catch (Throwable t) {
            return 100000f;
        }
    }

    /** How sharply its engines change its speed (acceleration or deceleration, the more); very high if unknown. */
    private static float engineAcc(ShipAPI s) {
        try {
            MutableShipStatsAPI m = s.getMutableStats();
            return Math.max(m.getAcceleration().getModifiedValue(), m.getDeceleration().getModifiedValue());
        } catch (Throwable t) {
            return 100000f;
        }
    }

    /**
     * A new state from the host for a missile: a jump (a script moving it), a burst along its way (a split, a
     * dash: faster than its engine, or beyond its top speed) or a spin (see Motion)? A homing missile's turn
     * bends its path without counting: only the change of speed along its flight does.
     */
    private void noteMissileMotion(MissilePuppet mp, Snapshot.MissileState ms, float hostTime, float now) {
        try {
            Snapshot.MissileState was = mp.target;
            MissileAPI m = mp.missile;
            if (ms.carried) return; // the unpacker's guess: nothing new about how it moves
            if (was != null) {
                float dt = mp.track.empty() ? 0f : hostTime - mp.track.newestTime();
                if (dt <= 0f || dt > 1f) dt = Math.max(0f, Math.min(1f, now - mp.targetAt));
                float slack = was.carried ? wingman.net.Motion.guessSlack(mp.realVx, mp.realVy, mp.realAt, ms.vx, ms.vy, hostTime) : 0f;
                if (wingman.net.Motion.jumped(was.x, was.y, was.vx, was.vy, ms.x, ms.y, ms.vx, ms.vy, dt, slack)) {
                    mp.jumped = true;
                    mp.track.markJump(hostTime);
                    mp.motion.jump(now);
                    missileJumps++;
                }
            }
            if (hostTime > mp.realAt) { mp.realVx = ms.vx; mp.realVy = ms.vy; mp.realAt = hostTime; }
            if (m == null) return;
            if (wingman.net.Motion.burstAlong(ms.vx, ms.vy, ms.ax, ms.ay, m.getMaxSpeed(), m.getAcceleration())) {
                if (!mp.motion.surging(now)) missileBursts++;
                mp.motion.burst(now);
            }
            if (wingman.net.Motion.spin(ms.angVel, ms.angAcc, m.getMaxTurnRate(), m.getTurnAcceleration())) mp.motion.spin(now);
        } catch (Throwable th) { /* this missile is moved as before */ }
    }

    /** Other ships' shots still catching up with the host's: {distance x, distance y, time left} (see ShotLead). */
    private final IdentityHashMap<com.fs.starfarer.api.combat.DamagingProjectileAPI, float[]> catching =
            new IdentityHashMap<com.fs.starfarer.api.combat.DamagingProjectileAPI, float[]>();
    /** Shots already looked at. */
    private final IdentityHashMap<com.fs.starfarer.api.combat.DamagingProjectileAPI, Boolean> shotsSeen =
            new IdentityHashMap<com.fs.starfarer.api.combat.DamagingProjectileAPI, Boolean>();
    private float lastLate, updateGap = 1f / 30f, lastSnapHostTime = -1f;
    private boolean catchUpBroken;

    /**
     * Shots fired here by copies of others' guns start a little behind the host's (see ShotLead): each new one
     * leaves the barrel as before and makes up the distance over its first tenth of a second, so it hits when
     * the host's does. Not our own ship's (those fire here at once), not missiles (built from the host's own
     * description, already where it is), not shots placed where the host's struck.
     */
    private void catchUpShots(Puppet handsOn, float amount) {
        if (catchUpBroken) return;
        try {
            List<com.fs.starfarer.api.combat.DamagingProjectileAPI> all = engine.getProjectiles();
            float lead = wingman.net.ShotLead.lead(lastLate, updateGap);
            for (com.fs.starfarer.api.combat.DamagingProjectileAPI p : all) {
                if (shotsSeen.put(p, Boolean.TRUE) != null) continue;
                if (p instanceof MissileAPI || lead < 0.002f || p.getElapsed() > 0.1f) continue;
                ShipAPI src = p.getSource();
                Puppet pp = src == null ? null : byShip.get(src);
                if (pp == null || pp == handsOn || pp.probing) continue;
                Vector2f v = p.getVelocity();
                catching.put(p, new float[] { v.x * lead, v.y * lead, wingman.net.ShotLead.OVER });
                shotsCaughtUp++;
            }
            if (amount > 0f) {
                Iterator<Map.Entry<com.fs.starfarer.api.combat.DamagingProjectileAPI, float[]>> it = catching.entrySet().iterator();
                while (it.hasNext()) {
                    Map.Entry<com.fs.starfarer.api.combat.DamagingProjectileAPI, float[]> e = it.next();
                    com.fs.starfarer.api.combat.DamagingProjectileAPI p = e.getKey();
                    float[] c = e.getValue();
                    if (c[2] <= 0f || p.isExpired() || p.didDamage() || p.isFading() || !engine.isEntityInPlay(p)) { it.remove(); continue; }
                    float f = wingman.net.ShotLead.share(c[2], amount);
                    float mx = c[0] * f, my = c[1] * f;
                    Vector2f loc = p.getLocation();
                    loc.set(loc.x + mx, loc.y + my);
                    c[0] -= mx; c[1] -= my; c[2] -= amount;
                }
            }
            if (shotsSeen.size() > all.size() * 2 + 500) { // forget shots no longer in play
                java.util.Set<Object> live = java.util.Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
                live.addAll(all);
                shotsSeen.keySet().retainAll(live);
            }
        } catch (Throwable t) {
            catchUpBroken = true;
            catching.clear();
            Global.getLogger(WingmanClientPlugin.class).warn("Wingman: making others' shots catch up with the host's failed; they fire as before for this battle", t);
        }
    }

    /**
     * The host's turret angles for a ship have arrived (made at host time hostTime): how fast each was turning
     * since the last ones, so it is carried on between updates as a shield is. The same list again (nothing new):
     * the host resends a turret only once it has turned 1.4° from what it last sent (see WingmanHostPlugin.TURRET_STEP),
     * so each goes on turning as it was, up to that far (until Dec 4: stood still until the next change, which
     * looked fine only while the host resent at 0.09°, a turret in nearly every update).
     */
    private void noteTurrets(Puppet pp, short[] now, float hostTime, float arrived) {
        try {
            short[] was = pp.angles;
            if (was == now && pp.turretRate != null) return; // nothing new: carried on as it was
            float dt = hostTime - pp.anglesAt;
            if (pp.turretRate == null || pp.turretRate.length != now.length) pp.turretRate = new float[now.length];
            boolean usable = was != null && was != now && was.length == now.length && dt > 0.001f && dt < 0.5f;
            for (int i = 0; i < now.length; i++) {
                pp.turretRate[i] = usable ? Math.max(-720f, Math.min(720f, shortestTurn(Snapshot.unpackTurret(was[i]), Snapshot.unpackTurret(now[i])) / dt)) : 0f;
            }
            if (was != now) { pp.anglesAt = hostTime; pp.anglesClock = arrived; }
        } catch (Throwable th) {
            pp.turretRate = null;
        }
    }

    /** The ship's top turn rate by its own means (degrees/s); very high if it can't be read. */
    private static float maxTurn(ShipAPI s) {
        try { return s.getMutableStats().getMaxTurnRate().getModifiedValue(); } catch (Throwable t) { return 100000f; }
    }

    /** How sharply it can change its turn rate (degrees/s²); very high if unknown. */
    private static float turnAcc(ShipAPI s) {
        try { return s.getMutableStats().getTurnAcceleration().getModifiedValue(); } catch (Throwable t) { return 100000f; }
    }

    private int fastBursts, fastJumps, fastSpins, missileBursts, missileJumps, shotsCaughtUp, localShoves, ownKnocks;
    /** Our own ship's speed as we left it last frame, and when; and when it was last knocked here (see ownFast). */
    private float ownLeftVx, ownLeftVy, ownLeftAt = -100f, ownKnockAt = -100f;

    /**
     * A new state from the host for one ship: did it jump since the one before, or is it in a burst (see Motion)?
     * Either, soon after its system started on the host, is put down to that system, which is then learned (see
     * Movers): a teleporter is no longer run on copies, and a moving system holds its copies close from the start.
     */
    private void noteMotion(Puppet pp, Snapshot.ShipState st, float hostTime, float now) {
        try {
            Snapshot.ShipState was = pp.target;
            boolean running = st.system >= 1 && st.system <= 3;
            boolean ranBefore = was != null && was.system >= 1 && was.system <= 3;
            boolean phased = st.cloak >= 1 && st.cloak <= 3;
            // Its engines out or damaged: it may drift faster than its own engines allow, or be knocked about,
            // whatever its system does; such a use isn't counted either way.
            boolean engineTrouble = pp.damage != null && (pp.damage.flamedOut || pp.damage.enginesDisabled != 0);
            if (running && !ranBefore) {
                pp.sysStartedAt = now;
                pp.sysUses++;
                if (!pp.module && !phased && !engineTrouble && !st.carried) Movers.used(pp.ship.getSystem()); else pp.sysUseCounted = pp.sysUses;
            }
            // put down to its system only soon after the system started, and not while phased (phase speed is the
            // cloak's); and only once per use, for a burst and for a jump (see Movers.saw)
            boolean byItsSystem = (running || ranBefore) && now - pp.sysStartedAt < 1.5f && !phased && !engineTrouble && pp.sysUseCounted != pp.sysUses;
            // A state the unpacker carried on by its guess (the update said nothing of the ship) is no news of how
            // it moves: it is neither judged nor, below, taken as a measure of bursts and spins. When the update
            // before was such a guess, the jump test allows for how far off that guess may have drifted.
            boolean news = !st.carried;
            if (news && was != null) {
                float dt = pp.track.empty() ? 0f : hostTime - pp.track.newestTime();
                if (dt <= 0f || dt > 1f) dt = Math.max(0f, Math.min(1f, now - pp.targetAt));
                float slack = was.carried ? wingman.net.Motion.guessSlack(pp.realVx, pp.realVy, pp.realAt, st.vx, st.vy, hostTime) : 0f;
                if (wingman.net.Motion.jumped(was.x, was.y, was.vx, was.vy, st.x, st.y, st.vx, st.vy, dt, slack)) {
                    pp.jumped = true;
                    pp.track.markJump(hostTime);
                    pp.motion.jump(now);
                    fastJumps++;
                    // Learned from only when the update before spoke of the ship too, and came just before.
                    // Not credited yet: held until this use's window ends (see below), in case it was a burst too fast
                    // for the updates on either side of it to show (UAF's Dimensional Drift: speed x49 for a moment,
                    // then set back to top speed, so the two updates around it both read "normal speed").
                    if (byItsSystem && !pp.module && !was.carried && dt <= wingman.net.Motion.LEARN_GAP && pp.sysJumpCounted != pp.sysUses) {
                        pp.sysJumpCounted = pp.sysUses;
                        pp.sysJumpPending = pp.sysUses;
                    }
                }
            }
            // Flying at well over its hull's unboosted top speed during the use: a dash. (Motion.burst measures against
            // the top speed as it is now, which a speed system's own multiplier is part of, copied from the host.)
            if (news && !pp.module && (running || ranBefore) && now - pp.sysStartedAt < 1.5f && dashing(pp.ship, st.vx, st.vy)) pp.sysFastUse = pp.sysUses;
            // A jump seen in a use is put down to the system once that use's window is over, and only if the ship was
            // never seen at a burst's speed in it: a ship that flies its way there fast is not a teleporter. (Taken
            // for one, its system was no longer run on copies, and none of what its script draws showed.)
            if (pp.sysJumpPending >= 0 && (pp.sysJumpPending != pp.sysUses || now - pp.sysStartedAt >= 1.5f)) {
                if (pp.sysFastUse != pp.sysJumpPending) Movers.sawJump(pp.ship.getSystem());
                else jumpsTakenForBursts++;
                pp.sysJumpPending = -1;
            }
            if (news && hostTime > pp.realAt) { pp.realVx = st.vx; pp.realVy = st.vy; pp.realAt = hostTime; }
            if (news && !pp.module && wingman.net.Motion.burst(st.vx, st.vy, st.ax, st.ay, normalTop(pp.ship), engineAcc(pp.ship))) {
                if (!pp.motion.surging(now)) fastBursts++;
                pp.motion.burst(now);
                if ((running || ranBefore) && now - pp.sysStartedAt < 1.5f) pp.sysFastUse = pp.sysUses;
                if (byItsSystem && pp.sysBurstCounted != pp.sysUses) { pp.sysBurstCounted = pp.sysUses; Movers.sawBurst(pp.ship.getSystem()); }
            }
            if (news && !pp.module && wingman.net.Motion.spin(st.angVel, st.angAcc, maxTurn(pp.ship), turnAcc(pp.ship))) {
                if (!pp.motion.spinning(now)) fastSpins++;
                pp.motion.spin(now);
                if (byItsSystem && pp.sysBurstCounted != pp.sysUses) { pp.sysBurstCounted = pp.sysUses; Movers.sawBurst(pp.ship.getSystem()); }
            }
            // The shield's turn rate, so it can be carried on between updates instead of standing still in steps.
            boolean shieldNow = (st.flags & Snapshot.F_DEFENSE) != 0, shieldBefore = was != null && (was.flags & Snapshot.F_DEFENSE) != 0;
            float sdt = pp.track.empty() ? 0f : hostTime - pp.track.newestTime();
            if (shieldNow && shieldBefore && sdt > 0.001f && sdt < 0.5f) {
                pp.shieldRate = Math.max(-720f, Math.min(720f, shortestTurn(was.shieldFacing, st.shieldFacing) / sdt));
            } else {
                pp.shieldRate = 0f;
            }
        } catch (Throwable th) { /* this ship is moved as before */ }
    }

    private int fighterBounces, jumpsTakenForBursts;
    /** The host's rule: Transfer Command takes us into the ship at once (see InstantTransfer, Msg.RULES). */
    private boolean instantTransfer;
    /** The host lets joiners fly automated ships (RULES flag 2): our copies of them are made valid Transfer Command targets. */
    private boolean automatedShips;
    private float automatedCheckAt;

    private void watchPlayerShip(Conn conn) {
        ShipAPI ps = engine.getPlayerShip();
        if (ps == lastPlayerShip) return;
        ShipAPI was = lastPlayerShip;
        lastPlayerShip = ps;
        // The game hands the ship we left to its own AI; puppets must stay inert.
        for (Puppet pp : puppets.values()) if (pp.ship != ps) pp.ship.setShipAI(new PuppetAI());
        if (ps != placeholder) placeholder.setShipAI(new PuppetAI());
        Puppet now = ps == null ? null : byShip.get(ps);
        // Taken out of a fighter a script handed us, back into the ship we flew, within a few seconds: note why it
        // might have happened (a carrier script ends the hand-over when the carrier's system stops), for the log.
        Puppet left = was == null ? null : byShip.get(was);
        if (left != null && left.fighter && now != null && !now.fighter && clock - fighterSince < 5f && fighterBounces++ < 5) {
            String sys = "none";
            try {
                ShipSystemAPI cs = ps.getSystem();
                if (cs != null) sys = cs.getId() + " " + cs.getState() + ", cooldown left " + Math.round(cs.getCooldownRemaining() * 10f) / 10f
                        + (now.target == null ? "" : ", host's stage " + STAGES[Math.max(0, Math.min(STAGES.length - 1, now.target.system))]);
            } catch (Throwable t) { /* just the fact then */ }
            Global.getLogger(WingmanClientPlugin.class).info("Wingman: put back into " + ps.getHullSpec().getHullId() + " from its fighter after "
                    + Math.round((clock - fighterSince) * 1000f) + " ms (fighter alive " + was.isAlive() + "; carrier system: " + sys + ")");
        }
        if (now != null && now.fighter) fighterSince = clock;
        // A fighter only when a mod's script handed us one from the ship we flew (UAF's Isenoria does).
        boolean ok = now != null && (!now.fighter || WingmanHostPlugin.linked(ps, was));
        claim(conn, ok ? now.netId : -1);
        claimedId = ok && !now.fighter ? now.netId : -1;
        shipChangeNanos = System.nanoTime();
    }

    /**
     * The ship we just sat down in and asked the host for, until its answer comes. Meanwhile it is flown here as
     * our own (see step): otherwise, for one round trip, this game's controls pushed it one way while the host's
     * positions pulled it the other, and the change of ship felt like a stutter.
     */
    private int claimedId = -1;

    /**
     * MagicLib subsystems of the ship we fly that the player just switched on with their key: tell the host,
     * where the real ship's subsystems wait for exactly that (see Subsystems).
     */
    private void sendSubsystems(Conn conn) {
        if (cfg == null || !cfg.joinerSubsystems) return;
        Puppet own = ownId < 0 ? null : puppets.get(ownId);
        if (own == null || engine.getPlayerShip() != own.ship) return;
        for (String cls : Subsystems.pressed(own.ship)) {
            Msg.W w = new Msg.W();
            try {
                w.out.writeInt(ownId);
                w.out.writeUTF(cls.length() > 200 ? cls.substring(0, 200) : cls);
            } catch (java.io.IOException ex) { continue; }
            conn.send(Msg.SUBSYSTEM, w.done());
            Dbg.info(WingmanClientPlugin.class, "Wingman subsystems: used " + cls + " on our ship; the host is told");
        }
    }

    /** Local fighters and missiles that the host never told us about would be lies on screen: drop them. */
    private final Map<ShipAPI, Boolean> ghosted = new IdentityHashMap<ShipAPI, Boolean>();

    /** Which stats have needed correcting so far, for the log. */
    private String statNames() {
        if (statFixedMask == 0L) return "";
        StringBuilder sb = new StringBuilder(" (");
        int n = 0;
        for (int i = 0; i < ShipStats.COUNT; i++) {
            if ((statFixedMask & (1L << i)) == 0) continue;
            if (n++ > 0) sb.append(", ");
            if (n > 10) { sb.append("..."); break; }
            sb.append(ShipStats.name(i));
        }
        return sb.append(")").toString();
    }

    private void ghostDrone(ShipAPI drone) {
        try {
            if (!ghosted.containsKey(drone)) {
                if (ghosted.size() > 500) ghosted.clear();
                ghosted.put(drone, Boolean.TRUE);
                drone.setShipAI(new PuppetAI());
                drone.setCollisionClass(CollisionClass.NONE);
                makeInvulnerable(drone);
            }
            drone.setExtraAlphaMult(0f);
            drone.setApplyExtraAlphaToEngines(true);
            List<WeaponAPI> guns = drone.getAllWeapons();
            for (int i = 0; i < guns.size(); i++) guns.get(i).setForceNoFireOneFrame(true);
        } catch (Throwable t) { /* it stays visible; harmless */ }
    }

    // ---- Ships this game's own scripts make ----
    // A mod's script can put a ship on the field by itself: an objective's turret or reinforcements (Secrets
    // of the Frontier), a summoned escort. It runs here as on the host, so the same ship appears here too, a
    // moment earlier or later than the host's word of its own. Like a missile launched here, the one made
    // here is the one to keep when it matches, because the script that made it keeps hold of it (to repair
    // it, to switch it to the other side when the objective changes hands). Until then it is made harmless
    // at once, and if the host never reports a matching ship it is taken off the field.
    private static final float LOCAL_SHIP_GRACE = 3f, FRESH_WINDOW = 3f;
    private final Map<ShipAPI, Float> localShips = new HashMap<ShipAPI, Float>();
    /** Ships built here from the host's description in the last few seconds, which a local one may stand in for. */
    private final Map<Puppet, Float> freshlyBuilt = new HashMap<Puppet, Float>();
    private int localShipsAdopted, localShipsRemoved;
    private boolean localShipsBroken;

    /** One ship here that is not one of ours. Returns true if it is to be taken off the field now. */
    private boolean localShip(ShipAPI s) {
        if (s == placeholder || s.isHulk() || localShipsBroken) return false;
        try {
            Float seen = localShips.get(s);
            if (seen == null) {
                s.setShipAI(new PuppetAI()); // harmless at once: no AI, no damage
                makeInvulnerable(s);
                localShips.put(s, clock);
                if (localShips.size() > 200) localShips.clear(); // guard rail: something is making ships by the hundred
                Puppet p = freshMatch(s);
                if (p != null && swapIn(p, s)) return false;
                return false;
            }
            if (clock - seen < LOCAL_SHIP_GRACE) return false;
            localShips.remove(s);
            localShipsRemoved++;
            Dbg.info(WingmanClientPlugin.class, "Wingman local ship: " + s.getHullSpec().getHullId() + " (side " + s.getOwner()
                    + ") was made by a script here but the host has no such ship; removed");
            for (ShipAPI m : s.getChildModulesCopy()) {
                try { m.setShipAI(new PuppetAI()); engine.removeEntity(m); } catch (Throwable t) { /* goes with its ship */ }
            }
            return true;
        } catch (Throwable t) {
            localShipsBroken = true;
            Global.getLogger(WingmanClientPlugin.class).warn("Wingman: matching ships made here to the host's switched off", t);
            return false;
        }
    }

    /** Same side, same hull, same guns in the same slots: the ship the host described. */
    private static boolean sameShip(ShipSpawn sp, ShipAPI s) {
        if (s.getOwner() != sp.owner || s.getHullSpec() == null || !sp.hullId.equals(s.getHullSpec().getHullId())) return false;
        if (!sp.moduleIds.isEmpty() || !s.getChildModulesCopy().isEmpty()) return false; // multi-part ships: built from the description
        Map<String, String> here = new HashMap<String, String>();
        for (WeaponAPI w : s.getAllWeapons()) if (w.getSlot() != null) here.put(w.getSlot().getId(), w.getId());
        for (int i = 0; i < sp.weaponOrder.size() && i < sp.weaponOrderIds.size(); i++) {
            String slot = sp.weaponOrder.get(i), want = sp.weaponOrderIds.get(i), have = here.get(slot);
            if (slot.isEmpty()) continue;
            if (want.isEmpty() ? have != null : !want.equals(have)) return false;
        }
        return true;
    }

    /** A ship made here, waiting, that is the one the host has just described. */
    private ShipAPI takeLocalShip(ShipSpawn sp) {
        if (localShipsBroken || sp.kind != ShipSpawn.SHIP || !sp.wingId.isEmpty()) return null;
        try {
            ShipAPI best = null;
            float bestD = Float.MAX_VALUE;
            for (Map.Entry<ShipAPI, Float> e : localShips.entrySet()) {
                ShipAPI s = e.getKey();
                if (clock - e.getValue() > LOCAL_SHIP_GRACE || !engine.isEntityInPlay(s) || s.isHulk() || !sameShip(sp, s)) continue;
                float dx = s.getLocation().x - sp.x, dy = s.getLocation().y - sp.y, d = dx * dx + dy * dy;
                if (d < bestD) { bestD = d; best = s; }
            }
            if (best == null) return null;
            localShips.remove(best);
            moveTo(best, sp.x, sp.y, sp.facing);
            localShipsAdopted++;
            Dbg.info(WingmanClientPlugin.class, "Wingman local ship: " + sp.hullId + " made by a script here stands in for the host's (net " + sp.netId + ")");
            return best;
        } catch (Throwable t) {
            localShipsBroken = true;
            Global.getLogger(WingmanClientPlugin.class).warn("Wingman: matching ships made here to the host's switched off", t);
            return null;
        }
    }

    /** A ship built here from the host's description moments ago that this newly made one should replace. */
    private Puppet freshMatch(ShipAPI s) {
        Puppet best = null;
        for (Iterator<Map.Entry<Puppet, Float>> it = freshlyBuilt.entrySet().iterator(); it.hasNext();) {
            Map.Entry<Puppet, Float> e = it.next();
            Puppet p = e.getKey();
            if (clock - e.getValue() > FRESH_WINDOW || puppets.get(p.netId) != p) { it.remove(); continue; }
            if (best == null && p.info != null && p.netId != ownId && sameShip(p.info, s)) best = p;
        }
        return best;
    }

    /** Put a ship made here in the place of the copy built for the host's ship, keeping everything learned. */
    private boolean swapIn(Puppet old, ShipAPI s) {
        if (engine.getPlayerShip() == old.ship) return false; // never pull a ship out from under the player
        freshlyBuilt.remove(old);
        localShips.remove(s);
        float x = old.ship.getLocation().x, y = old.ship.getLocation().y, f = old.ship.getFacing();
        puppets.remove(old.netId);
        byShip.remove(old.ship);
        moveTo(s, x, y, f);
        Puppet fresh = register(old.info, s);
        fresh.target = old.target;
        fresh.targetAt = old.targetAt;
        fresh.angles = old.angles;
        fresh.damage = old.damage;
        if (fresh.damage != null) applyDamage(fresh, true);
        try { old.ship.setShipAI(new PuppetAI()); } catch (Throwable t) { /* removed regardless */ }
        if (engine.isEntityInPlay(old.ship)) engine.removeEntity(old.ship);
        localShipsAdopted++;
        Dbg.info(WingmanClientPlugin.class, "Wingman local ship: " + old.info.hullId + " made by a script here replaces the copy built for the host's (net " + old.netId + ")");
        return true;
    }

    private static void moveTo(ShipAPI s, float x, float y, float facing) {
        s.getLocation().set(x, y);
        s.setFacing(facing);
        // A station a script pinned in place stays pinned, but where the host has it.
        try { if (s.getFixedLocation() != null) s.setFixedLocation(new Vector2f(x, y)); } catch (Throwable t) { /* not pinned */ }
    }

    private void removeLocalStrays() {
        ShipAPI ps = engine.getPlayerShip();
        List<CombatEntityAPI> strays = null;
        for (ShipAPI s : engine.getShips()) {
            if (s == ps || s.isShuttlePod() || byShip.containsKey(s)) continue;
            if (s.isDrone()) {
                // A drone launched by a ship system on one of our copies. It is ours alone (the host has its
                // own), and harmless while its ship is here; once that ship is gone it must not linger.
                ShipAPI from = null;
                try { from = s.getDroneSource(); } catch (Throwable t) { /* not that kind of drone */ }
                if (from != null && byShip.containsKey(from) && engine.isEntityInPlay(from) && !from.isHulk()) {
                    // The host's drones are shown as copies of their own (see spawn). This one, which the
                    // system on our copy of the ship launched by itself, is kept out of sight and out of the
                    // way: taking it off the field would only make the system launch another.
                    ghostDrone(s);
                    continue;
                }
                // A drone whose launcher can't be told (some drone systems, on fighters too, leave it unset): the host
                // sends its own drones as copies, so this one of ours is kept out of sight and out of the way as well.
                if (from == null) { ghostDrone(s); continue; }
            } else if (!s.isFighter()) {
                if (localShip(s)) {
                    if (strays == null) strays = new ArrayList<CombatEntityAPI>();
                    strays.add(s);
                    straysRemoved++;
                }
                continue;
            }
            if (strays == null) strays = new ArrayList<CombatEntityAPI>();
            strays.add(s);
            straysRemoved++;
        }
        matchMissiles(); // missiles made here are matched to the host's rather than removed on sight
        // Asteroids the game adds by itself turn up rarely and do no harm for a moment: looked for four times a second.
        long sweepNow = System.nanoTime();
        if (sweepNow - lastAsteroidSweep >= 250000000L) {
            lastAsteroidSweep = sweepNow;
            for (CombatEntityAPI a : engine.getAsteroids()) {
                if (environment.isMine(a)) continue;
                if (strays == null) strays = new ArrayList<CombatEntityAPI>();
                strays.add(a);
            }
        }
        if (strays == null) return;
        // Switch every stray fighter's AI off before removing any of them: a fighter whose wing leader has just
        // been taken away crashes the game if its own AI gets to run again first.
        for (CombatEntityAPI e : strays) {
            if (e instanceof ShipAPI) {
                try { ((ShipAPI) e).setShipAI(new PuppetAI()); } catch (Throwable t) { /* removed below regardless */ }
            }
        }
        for (CombatEntityAPI e : strays) engine.removeEntity(e);
    }

    private final wingman.net.SnapshotCodec.Decoder decoder = new wingman.net.SnapshotCodec.Decoder();
    private final long[] partsTaken = new long[wingman.net.SnapshotCodec.PARTS];

    /** The position updates' bytes by part since last time, into the traffic line's counts (NetStats). */
    private void takeUpdateParts() {
        java.util.Arrays.fill(partsTaken, 0L);
        decoder.takeParts(partsTaken);
        wingman.net.NetStats.partsRead(partsTaken);
        if (vizOn) for (int i = 0; i < partsTaken.length; i++) vizParts[i] += partsTaken[i];
    }

    /** The sync view's last second of position updates by part, and its line. */
    private final long[] vizParts = new long[wingman.net.SnapshotCodec.PARTS];
    private String vizPartsLine = "position updates: -";

    /** "position updates 3.1 KB/s: positions and speeds 45%, firing and turrets 21%, ..." over the last second. */
    private String partsLine(long[] p, float seconds) {
        long total = 0;
        for (long b : p) total += b;
        if (total <= 0) return "position updates: none in the last second";
        Integer[] order = new Integer[p.length];
        for (int i = 0; i < order.length; i++) order[i] = i;
        final long[] q = p;
        java.util.Arrays.sort(order, new java.util.Comparator<Integer>() { public int compare(Integer a, Integer b) { return Long.compare(q[b], q[a]); } });
        StringBuilder sb = new StringBuilder("position updates " + Math.round(total / 102.4f / seconds) / 10f + " KB/s (before compression): ");
        int shown = 0;
        for (int i : order) {
            if (p[i] <= 0 || shown >= 6) continue;
            sb.append(shown++ > 0 ? ", " : "").append(wingman.net.SnapshotCodec.PART_NAMES[i]).append(' ').append(Math.round(p[i] * 100f / total)).append('%');
        }
        return sb.toString();
    }
    private boolean hostEnded;
    private long askedForKeyAt;
    private int udpRepeats;
    private int keysAsked, updatesUnreadable;

    /**
     * An update sent as changes since the one before. If that one never reached us (we have just arrived, or
     * messages were lost while the game was frozen), this one can't be read: ask the host for one in full.
     */
    private Snapshot readUpdate(byte[] data) {
        Snapshot snap = null;
        try {
            snap = decoder.decode(data);
        } catch (Throwable t) {
            if (updatesUnreadable++ == 0) Global.getLogger(WingmanClientPlugin.class).warn("Wingman: a position update could not be read; asking the host for a full one", t);
        }
        if (snap != null) {
            link.ack(decoder.ackEpoch(), decoder.ackTick()); // the host builds the next one on what we say we hold
            return snap;
        }
        // Older than one already read (they can overtake each other by UDP): nothing to do.
        if (decoder.result == wingman.net.SnapshotCodec.Decoder.OLD) return null;
        long now = System.currentTimeMillis();
        Conn conn = link.getConn();
        if (now - askedForKeyAt >= 200 && conn != null) {
            askedForKeyAt = now;
            keysAsked++;
            conn.send(Msg.NEED_KEY, Msg.EMPTY);
        }
        return null;
    }

    private void handle(Conn.Packet p) throws Exception {
        switch (p.type) {
            case Msg.WELCOME: {
                In in = Msg.reader(p.data);
                in.readInt();
                int max = in.readInt();
                in.readInt();
                String host = in.readUTF();
                welcomed = true;
                WingmanTitlePlugin.sendLunaKeys(link.getConn());
                Ui.say(engine, "Co-op: joined " + host + "'s game (up to " + max + " players).");
                break;
            }
            case Msg.RULES: { // the host's rules for this PC's own game
                byte[] d = p.data;
                int f = d != null && d.length > 0 ? d[0] : 0;
                boolean was = instantTransfer;
                instantTransfer = (f & Msg.RULE_INSTANT_TRANSFER) != 0;
                if (instantTransfer && !was) Ui.say(engine, "Co-op: the host has instant ship transfer on: Transfer Command takes you straight there.");
                boolean wasAuto = automatedShips;
                automatedShips = (f & Msg.RULE_AUTOMATED_SHIPS) != 0;
                if (automatedShips != wasAuto) automatedCheckAt = 0f; // put the copies right at once
                if (automatedShips && !wasAuto) Ui.say(engine, "Co-op: the host lets you fly automated ships.");
                break;
            }
            case Msg.REJECT:
                Ui.say(engine, "Co-op: the host refused the connection. " + Msg.readUtf(p.data));
                rejected = true;
                alert("CONNECTION REFUSED", Msg.readUtf(p.data));
                alertLines.add("Fix the difference, then restart the game and this mission.");
                break;
            case Msg.FLEET:
                CampaignStandIn.onFleet(viewed(wingman.net.FleetInfo.decode(p.data)));
                break;
            case Msg.REPORT:
                AfterAction.onReport(p.data);
                break;
            case Msg.AFTERMATH:
                AfterAction.onAftermath(p.data);
                break;
            case Msg.LUNA: // kept for a rejoin; this battle's were put in place as the mission was set up
                LunaCopy.remember(p.data);
                break;
            case Msg.AIMS: { // point defense aims: what each autofiring weapon on the host aims at
                In in = Msg.reader(p.data);
                int n = in.readVarInt();
                if (n < 0 || n > 100000) break;
                for (int i = 0; i < n; i++) {
                    int ship = in.readInt();
                    int weapon = in.readByte() & 0xFF, kind = in.readByte() & 0xFF;
                    int target = in.readInt();
                    long key = ((long) ship << 8) | weapon;
                    if (kind == 0) pdAims.remove(key);
                    else pdAims.put(key, ((long) kind << 32) | (target & 0xFFFFFFFFL));
                }
                if (pdAims.size() > 4096) { // ships gone
                    for (Iterator<Long> it = pdAims.keySet().iterator(); it.hasNext();) if (!puppets.containsKey((int) (it.next() >>> 8))) it.remove();
                }
                break;
            }
            case Msg.CAMPAIGN: // kept for a rejoin; this battle's stand-in was set up from the one heard on the title screen
                JoinSetup.rememberCampaign(p.data);
                break;
            case Msg.BATTLE_INFO:
                // Remembered, so that hopping out and back in (below) builds the right map at once.
                try { JoinSetup.remember(wingman.net.BattleInfo.decode(p.data)); } catch (Throwable t) { /* asked for again on rejoining */ }
                environment.onBattleInfo(p.data);
                if (environment.mapMismatch != null) {
                    // Offer to hop out and straight back in on a map of the right size, unless that was just
                    // tried (then the plain notice, so this can never go round in circles).
                    boolean justTried = System.currentTimeMillis() - WingmanTitlePlugin.lastAutoRejoin < 30000;
                    alertWith("BATTLEFIELD DIFFERS", environment.mapMismatch, justTried ? 0 : 2);
                }
                break;
            case Msg.NEBULA:
                environment.onNebula(p.data);
                break;
            case Msg.ASTEROIDS:
                environment.onAsteroids(p.data);
                break;
            case Msg.DAMAGE:
                for (DamageState.Ship d : DamageState.decode(p.data).ships) {
                    Puppet pp = puppets.get(d.netId);
                    if (pp == null) continue;
                    d.mergeOnto(pp.damage); // armor may arrive as just the cells that changed
                    pp.damage = d;
                    applyDamage(pp, true);
                }
                break;
            case Msg.OBJECTIVES:
                orders.onObjectives(p.data);
                break;
            case Msg.LANDING: {
                // A ship of the host's lands on a carrier, or takes off again (Arma Armatura's strikecraft refit).
                In in = Msg.reader(p.data);
                int id = in.readInt(), carrierId = in.readInt();
                byte what = in.readByte();
                Puppet pp = puppets.get(id);
                if (pp == null) break;
                try {
                    if (what == 1) {
                        Puppet c = carrierId < 0 ? null : puppets.get(carrierId);
                        if (c != null && !pp.ship.isLanding() && !pp.ship.isFinishedLanding()) pp.ship.beginLandingAnimation(c.ship);
                    } else if (what == 2 && (pp.ship.isLanding() || pp.ship.isFinishedLanding())) {
                        pp.ship.setAnimatedLaunch();
                    }
                } catch (Throwable t) {
                    if (landingFailed++ == 0) Global.getLogger(WingmanClientPlugin.class).warn("Wingman: a landing on a carrier could not be shown here", t);
                }
                break;
            }
            case Msg.COMBAT_MSG:
                showHostLine(p.data);
                break;
            case Msg.OBJECTIVE_TEXT:
                orders.onObjectiveText(p.data);
                break;
            case Msg.STATS:
                if (cfg == null || !cfg.syncStats) break;
                for (wingman.net.Extras.Stats st : wingman.net.Extras.decodeStats(p.data)) {
                    Puppet pp = puppets.get(st.ship);
                    if (pp == null) continue;
                    if (pp.hostStats == null) { pp.hostStats = new float[ShipStats.COUNT]; java.util.Arrays.fill(pp.hostStats, Float.NaN); }
                    for (int i = 0, k = 0; i < 64 && k < st.values.length; i++) {
                        if ((st.mask & (1L << i)) == 0) continue;
                        float v = st.values[k++];
                        if (i < ShipStats.COUNT && !Snapshot.bad(v)) pp.hostStats[i] = v;
                    }
                    pp.statsDue = true;
                }
                break;
            case Msg.STAT_NAMES:
                for (wingman.net.Extras.StatName n : wingman.net.Extras.decodeStatNames(p.data)) { hostStatNames.put(n.index, n.name); statByName.put(n.name, n.index); }
                break;
            case Msg.STATS_MORE:
                if (cfg == null || !cfg.syncStats) break;
                for (wingman.net.Extras.MoreStats st : wingman.net.Extras.decodeMoreStats(p.data)) {
                    Puppet pp = puppets.get(st.ship);
                    Map<Integer, Float> into;
                    if (pp != null) {
                        if (pp.hostMore == null) pp.hostMore = new HashMap<Integer, Float>();
                        into = pp.hostMore;
                        pp.statsDue = true;
                    } else { // not built here yet: kept for when it is
                        into = pendingMore.get(st.ship);
                        if (into == null) {
                            if (pendingMore.size() >= 500) continue;
                            into = new HashMap<Integer, Float>();
                            pendingMore.put(st.ship, into);
                        }
                    }
                    for (int i = 0; i < st.index.length; i++) {
                        float v = st.values[i];
                        if (v == v && Snapshot.bad(v)) continue;
                        into.put(st.index[i], v);
                    }
                }
                break;
            case Msg.TARGETS:
                if (cfg != null && cfg.syncScriptMemory) shipState.onAims(p.data);
                break;
            case Msg.BODY:
                if (cfg != null && cfg.syncStats) shipState.onBodies(p.data);
                break;
            case Msg.MISSILE_WHO:
                if (cfg != null && cfg.syncStats) shipState.onMissileWho(p.data);
                break;
            case Msg.CLOCKS:
                if (cfg != null && cfg.syncStats) shipState.onClocks(p.data);
                break;
            case Msg.HUD:
                try { hud = wingman.net.Extras.decodeHud(p.data); hudAt = clock; } catch (java.io.IOException e) { /* the next one */ }
                break;
            case Msg.PACE: {
                float r = Msg.reader(p.data).readFloat();
                // smoothed over about two seconds: a busy host's pace swings from one half second to the next, and
                // following each swing (as at first) slowed and sped our battle by turns, our ship pulled to and fro
                if (r > 0.01f && r < 20f) { hostRate = hostRateWall == 0L ? r : hostRate + (r - hostRate) * 0.35f; hostRateWall = System.nanoTime(); }
                break;
            }
            case Msg.VISUALS:
                if (cfg != null && cfg.damageReports) visuals.onVisuals(p.data);
                break;
            case Msg.SHOT_FATES:
                if (cfg != null && cfg.shotCounts) shotFates.onFates(p.data);
                break;
            case Msg.NOTES:
                if (cfg == null || !cfg.syncScriptMemory) break;
                for (wingman.net.Extras.Note n : wingman.net.Extras.decodeNotes(p.data)) {
                    if (n.key.startsWith("wingman") || n.key.startsWith("nonAI_SAIF_")) continue;
                    Object v = n.value(n.wide);
                    try {
                        if (n.kind >= wingman.net.Extras.SHIP_REF) {
                            int r = putRefNote(n);
                            if (r > 0) notesApplied++;
                            else if (r < 0 && refsWaiting.size() < 300) { refsWaiting.add(n); refsWaitingSince.add(clock); }
                            continue;
                        }
                        if (n.onMissile) {
                            MissilePuppet holder = missiles.get(n.ship);
                            if (holder == null || holder.missile == null) continue;
                            if (v == null) holder.missile.removeCustomData(n.key); else holder.missile.setCustomData(n.key, v);
                        } else if (n.ship < 0) {
                            if (v == null) engine.getCustomData().remove(n.key); else engine.getCustomData().put(n.key, v);
                        } else {
                            Puppet pp = puppets.get(n.ship);
                            if (pp == null) continue;
                            // The ship we fly runs its scripts here, under our own controls, a round trip ahead of
                            // the host's (as its system does): a value they changed here lately is left as it is.
                            // Copying the host's over it put it back by that much (a counter back up, a charge
                            // given again, a timer run twice). A value only the host's scripts set is copied as before.
                            if (n.ship == ownId && ownNoteLocal(pp.ship, n.key)) { ownNotesKept++; continue; }
                            if (v == null) pp.ship.removeCustomData(n.key); else pp.ship.setCustomData(n.key, v);
                            if (n.ship == ownId) ownNoteLeft.put(n.key, v);
                        }
                        notesApplied++;
                    } catch (Throwable th) { /* that one value is skipped */ }
                }
                break;
            case Msg.HURTS:
                if (cfg == null || !cfg.damageReports || hurtsBroken) break;
                try {
                    for (wingman.net.Extras.Hurt h : wingman.net.Extras.decodeHurts(p.data)) {
                        Puppet pp = puppets.get(h.target);
                        if (pp == null || pp.ship.isHulk() || !engine.isEntityInPlay(pp.ship)) continue;
                        hurtsSeen++;
                        // What this game has itself thrown at the ship lately accounts for part of it or all of
                        // it. Only a clear shortfall is played out: damage here that this game never produced
                        // (a script on the host, an explosion we did not have).
                        float missing = h.amount - localDamage.lately(pp.ship);
                        if (h.amount < 1f || missing < 40f + 0.5f * h.amount) continue;
                        Puppet from = puppets.get(h.source);
                        DamageType type = DamageType.values()[Math.max(0, Math.min(DamageType.values().length - 1, h.type))];
                        localDamage.replaying = true;
                        try {
                            engine.applyDamage(pp.ship, new Vector2f(h.x, h.y), missing, type, h.emp, !h.onShield, false,
                                    from == null ? null : from.ship, false);
                        } finally {
                            localDamage.replaying = false;
                        }
                        hurtsPlayed++;
                    }
                } catch (Throwable th) {
                    hurtsBroken = true;
                    Global.getLogger(WingmanClientPlugin.class).error("Wingman: playing out damage the host reported failed; off for this battle", th);
                }
                break;
            case Msg.ORDERS:
                orders.onOrders(viewed(wingman.net.Orders.decode(p.data)));
                break;
            case Msg.LOBBY:
                lobby = Lobby.decode(p.data);
                if (!lobby.readyCheck) iAmReady = false;
                break;
            case Msg.ALERT: {
                In in = Msg.reader(p.data);
                String title = in.readUTF();
                alert(title, in.readUTF());
                break;
            }
            case Msg.NOTICE:
                Ui.say(engine, "Co-op: " + Msg.readUtf(p.data));
                break;
            case Msg.RESET: {
                hostPaused = false;
                pdAims.clear();
                shipState.reset();
                shotFates.reset();
                visuals.reset();
                refsWaiting.clear();
                refsWaitingSince.clear();
                hostStatNames.clear(); // they come again with the battle
                statByName.clear();
                pendingMore.clear();
                Subsystems.reset();
                // A refresh we asked for (requestResync), not a new battle: the ship we fly is kept as it is, and
                // we stay at its helm, with its modules. Its description comes again and is passed over (spawn: it
                // is already here). Until 0.9.4 it was torn down and built again like every other ship, and we
                // were put in the stand-in meanwhile and seated again after: a step that could fail and leave
                // players out of their ships for no reason they could see.
                Puppet keep = null;
                if (reboardId >= 0 && reboardId == ownId) {
                    Puppet mine = puppets.get(ownId);
                    try {
                        if (mine != null && !mine.fighter && !mine.module && mine.ship != null && mine.ship.isAlive() && !mine.ship.isHulk()
                                && engine.isEntityInPlay(mine.ship) && engine.getPlayerShip() == mine.ship) keep = mine;
                    } catch (Throwable t) { keep = null; }
                }
                List<Puppet> kept = new ArrayList<Puppet>();
                if (keep != null) {
                    kept.add(keep);
                    for (Puppet pp : puppets.values()) {
                        try { if (pp.module && pp.ship.getParentStation() == keep.ship) kept.add(pp); } catch (Throwable t) { /* rebuilt with the rest */ }
                    }
                    refreshesKept++;
                    Global.getLogger(WingmanClientPlugin.class).info("Wingman: refreshing the battle; we stay in our ship (" + keep.ship.getHullSpec().getHullId()
                            + (kept.size() > 1 ? ", with " + (kept.size() - 1) + " modules" : "") + ")");
                } else {
                    toPlaceholder();
                }
                for (Puppet pp : puppets.values()) if (!kept.contains(pp)) engine.removeEntity(pp.ship);
                for (MissilePuppet mp : missiles.values()) engine.removeEntity(mp.missile);
                puppets.clear();
                byShip.clear();
                for (Puppet pp : kept) { puppets.put(pp.netId, pp); byShip.put(pp.ship, pp); }
                hostWings.clear();
                departed.clear();
                for (MissilePuppet mp : releasing) engine.removeEntity(mp.missile);
                releasing.clear();
                recentBuilt.clear();
                for (Wreck w : wrecks.values()) if (engine.isEntityInPlay(w.ship)) engine.removeEntity(w.ship);
                wrecks.clear();
                for (Iterator<Wreck> it = deadParts.values().iterator(); it.hasNext();) { // (those on the ship we stay in stay with it)
                    Wreck w = it.next();
                    boolean ours = false;
                    try { ours = keep != null && w.ship.getParentStation() == keep.ship; } catch (Throwable t) { /* told afresh */ }
                    if (ours) continue;
                    if (engine.isEntityInPlay(w.ship)) engine.removeEntity(w.ship);
                    it.remove();
                }
                lostWrecks.clear();
                heldModules.clear();
                ghosted.clear();
                localDamage.clear();
                launchedBy.clear();
                unconfirmed.clear();
                silenced.clear();
                gapCount = 0;
                gapNext = 0;
                paceWall = 0;
                reconReady = false;
                ackFresh = false;
                wreckMisses = 0;
                pendingSplits.clear();
                splitDue.clear();
                splitSeeds.clear();
                cutChains.clear();
                replays.clear();
                catching.clear();
                shotsSeen.clear();
                replayShots.clear();
                ghostShots.clear();
                ownHits.clear();
                heldHits.clear();
                compat.save();
                for (MissilePuppet mp : striking) engine.removeEntity(mp.missile);
                striking.clear();
                untouchable.clear();
                pending.clear();
                for (MissileAPI m : localMissiles.keySet()) engine.removeEntity(m);
                localMissiles.clear();
                missiles.clear();
                byMissile.clear();
                ownId = keep != null ? keep.netId : -1;
                hostFlagship = -1;
                missing.clear();
                skippedShips = 0;
                skippedIds.clear();
                checkMisses = 0;
                stallAlerted = false;
                for (ShipAPI s : new ArrayList<ShipAPI>(engine.getShips())) { // drones our copies launched
                    try { if (s.isDrone() && s.getDroneSource() != null && (keep == null || s != keep.ship)) engine.removeEntity(s); } catch (Throwable t) { /* stays */ }
                }
                orders.reset();
                environment.reset();
                localShips.clear();
                freshlyBuilt.clear();
                iAmReady = false;
                watching = false;
                changingShip = false;
                sentBuilt = -1;
                lobby = null;
                break;
            }
            case Msg.SIDE: {
                // A ship changed sides on the host (boarded, hacked, taken over by a script).
                In in = Msg.reader(p.data);
                int id = in.readInt(), side = in.readByte();
                if (side != 0 && side != 1 && side != 100) break;
                side = Pvp.view(side);
                Puppet pp = puppets.get(id);
                if (pp == null) break;
                pp.owner = side;
                if (pp.info != null) pp.info.owner = side;
                setSide(pp.ship, side);
                Dbg.info(WingmanClientPlugin.class, "Wingman: " + describe(pp) + " is now on side " + side + " (as on the host)");
                break;
            }
            case Msg.HULL_SIZE: {
                // A mod changed a ship's hull size on the host (a mech landing or taking off): the same here, so the
                // two copies count ships and fighters alike.
                In in = Msg.reader(p.data);
                int id = in.readInt(), size = in.readByte();
                if (size < 0 || size >= ShipAPI.HullSize.values().length) break;
                Puppet pp = puppets.get(id);
                if (pp == null) break;
                applyHullSize(pp.ship, size);
                if (pp.info != null) pp.info.hullSize = size;
                Dbg.info(WingmanClientPlugin.class, "Wingman: " + describe(pp) + " is now a " + ShipAPI.HullSize.values()[size] + " hull (as on the host)");
                break;
            }
            case Msg.SPAWN:
                spawn(viewed(ShipSpawn.decode(p.data)));
                if (!hintShown && !puppets.isEmpty()) {
                    hintShown = true;
                    Ui.say(engine, "Co-op: target a friendly ship and use Transfer Command to take control of it.");
                }
                break;
            case Msg.DESPAWN: {
                In in = Msg.reader(p.data);
                int id = in.readInt();
                byte how = in.readByte();
                boolean tracked = in.remaining() > 0; // a section of a ship: the host goes on telling us of what is left of it
                heldModules.remove(id); // its ship never came, or stays as it is here: nothing to build it on
                Boolean neverBuilt = skippedIds.remove(id);
                Puppet pp = puppets.remove(id);
                if (pp == null && (how == Msg.DESPAWN_DESTROYED || how == Msg.DESPAWN_WRECKED)) {
                    // A ship we could not build has been destroyed: the host now has a wreck we don't.
                    if (neverBuilt != null && !neverBuilt && !tracked) lostWrecks.add(id);
                    break;
                }
                if (pp == null) { // not a live ship: a wreck or a piece of one that is gone on the host
                    Wreck wreck = wrecks.remove(id);
                    if (wreck == null) wreck = deadParts.remove(id);
                    if (wreck != null && engine.isEntityInPlay(wreck.ship)) engine.removeEntity(wreck.ship);
                    lostWrecks.remove(id);
                    for (int i = pendingSplits.size() - 1; i >= 0; i--) {
                        if (pendingSplits.get(i)[1] == id) { pendingSplits.remove(i); splitDue.remove(i); splitSeeds.remove(id); }
                    }
                    break;
                }
                if (pp.drone && droneGoneLines < 8) { // (see the fighter report on the host: whose drones go, and how)
                    droneGoneLines++;
                    Puppet mine = ownId < 0 ? null : puppets.get(ownId);
                    Global.getLogger(WingmanClientPlugin.class).info("Wingman: the host removed drone " + id + " (" + pp.ship.getHullSpec().getHullId()
                            + ", " + (how == Msg.DESPAWN_REMOVED ? "taken off the field" : "destroyed") + ")" + (mine != null && mine.fighter ? " while we fly a fighter" : ""));
                }
                byShip.remove(pp.ship);
                if (pp.weapons.length > 0) { // its missiles may still be on their way to us
                    pp.goneAt = clock;
                    departed.put(id, pp);
                    if (departed.size() > 60) departed.remove(departed.keySet().iterator().next());
                }
                if (engine.getPlayerShip() == pp.ship) toPlaceholder();
                if (how == Msg.DESPAWN_DESTROYED || how == Msg.DESPAWN_WRECKED || how == Msg.DESPAWN_NO_WRECK) {
                    pp.guard.standAside = true;
                    // A drone the size of a fighter is reported destroyed as a fighter is (its blast), but the host
                    // keeps no wreck of a drone or a module (see WingmanHostPlugin.trackShips): until 0.9.4, one was
                    // kept here, the counts of wrecks no longer agreed, and every joiner refreshed the whole battle
                    // a few seconds later, which took them out of their ships.
                    if (pp.drone) { try { pp.ship.setHulkChanceOverride(0f); } catch (Throwable t) { /* the game decides */ } }
                    if (!pp.fighter && !pp.drone && !pp.module && how != Msg.DESPAWN_NO_WRECK) {
                        // The host has a wreck where this ship was, so there is one here too, and it stays
                        // under the host's direction (see followWrecks).
                        try { pp.ship.setHulkChanceOverride(1f); } catch (Throwable t) { /* the game decides */ }
                        if (how == Msg.DESPAWN_WRECKED) { // it died before we got here: no fireworks now
                            try { pp.ship.setExplosionScale(0f); } catch (Throwable t) { /* it goes off once */ }
                        }
                        if (wrecks.size() < 200) {
                            Wreck wreck = new Wreck();
                            wreck.ship = pp.ship;
                            wreck.guard = pp.guard;
                            wreck.info = pp.info;
                            wrecks.put(id, wreck);
                        } else {
                            lostWrecks.add(id);
                        }
                    }
                    if (pp.module && how == Msg.DESPAWN_WRECKED) { // lost before we got here: no fireworks now
                        try { pp.ship.setExplosionScale(0f); } catch (Throwable t) { /* it goes off once */ }
                    }
                    if (!pp.ship.isHulk()) destroy(pp.ship); // (a section can already have died with its ship here)
                    if (pp.module && tracked) {
                        Wreck left = new Wreck();
                        left.ship = pp.ship;
                        left.guard = pp.guard;
                        left.part = true;
                        deadParts.put(id, left);
                        partsLost++;
                    }
                } else {
                    if (pp.fighter) { // landed on its carrier: off the field, but still one of its wing (as on the host) until it flies again
                        try {
                            if (pp.ship.getWing() != null) {
                                if (cfg != null && cfg.fighterHangars && !wingsBroken) keepLandedInWing(pp.ship);
                                else pp.ship.getWing().removeMember(pp.ship);
                            }
                        } catch (Throwable t) { /* gone either way */ }
                    }
                    engine.removeEntity(pp.ship);
                }
                break;
            }
            case Msg.SUBSYSTEM: {
                // Someone else used a MagicLib subsystem on the ship they fly (host's or another joiner's): the
                // same here, on our copy (whose subsystems otherwise wait, see holdOthers).
                In in = Msg.reader(p.data);
                int id = in.readInt();
                String cls = in.readUTF();
                Puppet pp = id == ownId ? null : puppets.get(id);
                if (pp != null && cfg != null && cfg.joinerSubsystems) fireForOther(pp, cls);
                break;
            }
            case Msg.ASSIGN: {
                In in = Msg.reader(p.data);
                int seq = in.readInt();
                int id = in.readInt();
                boolean movedByScript = in.remaining() > 0 && in.readByte() == 1;
                if (id != ownId && id >= 0) {
                    Ui.say(engine, "Co-op: you have the helm.");
                    if (!helmHintsShown) {
                        helmHintsShown = true;
                        Ui.say(engine, "Co-op: Transfer Command again to change ship. U hands the ship to the host's AI and back.");
                        Ui.say(engine, "Co-op: to leave with your ship, give it the Retreat order, or fly to the bottom edge and press Enter.");
                    }
                }
                // The host moved us to another ship of its own accord (back to our carrier when the fighter we
                // flew from it is done): sit down in it, if we are still in that fighter or have nothing to fly.
                // Only an answer that has seen our latest request: a late answer to an older one (we asked for the
                // carrier, then for a fighter, and the carrier's answer comes now) must not pull us back.
                if (seq == claimSeq && id >= 0 && id != ownId && puppets.containsKey(id)) {
                    ShipAPI now = engine.getPlayerShip();
                    Puppet there = puppets.get(id);
                    // Or a mod's script on the host moved us (Isenoria's override passing control to a fighter, run
                    // there for our ship): follow it.
                    if (there.ship != null && there.ship != now && (movedByScript || now == null || now == placeholder || now.isFighter() || !now.isAlive())) {
                        engine.setPlayerShipExternal(there.ship); // (and the usual change of ship follows, see watchPlayerShip)
                    }
                }
                ownId = id;
                if (seq == claimSeq) claimedId = -1; // answered: the ship is ours now, or not
                if (id >= 0) { pickId = id; rememberShip(puppets.get(id)); }
                // Back after a dropped connection, and the battle has been loaded again: sit down in the ship we
                // were flying, if it is still there. The game then sees us change ship, and the host is asked
                // for it in the usual way (and may say no, if someone else took it meanwhile).
                if (rejoinShip >= 0 && id < 0) {
                    Puppet back = puppets.get(rejoinShip);
                    if (back != null && !back.fighter && back.owner == 0 && back.info != null && back.info.hullId.equals(rejoinHull)
                            && engine.getPlayerShip() == placeholder) {
                        engine.setPlayerShipExternal(back.ship);
                    }
                    rejoinShip = -1;
                }
                // After a refresh of the whole battle, sit back down in the ship we were flying (see reboard()). The
                // host says which ship is ours: if that is another one (ours was lost meanwhile), there is nothing to
                // go back to.
                if (reboardId >= 0 && id >= 0 && id != reboardId) reboardId = -1;
                reboard();
                // If the host has seen our latest request and still says the ship we sit in isn't ours, step out.
                Puppet in2 = byShip.get(engine.getPlayerShip());
                if (seq == claimSeq && in2 != null && in2.netId != ownId) toPlaceholder();
                break;
            }
            case Msg.MISSILE_SPAWN:
                spawnMissile(Msg.reader(p.data));
                break;
            case Msg.MISSILE_DESPAWN: {
                In in = Msg.reader(p.data);
                int gone = in.readInt();
                MissilePuppet mp = missiles.remove(gone);
                byte how = in.readByte();
                for (Iterator<PendingMissile> it = pending.iterator(); it.hasNext();) if (it.next().id == gone) it.remove();
                if (mp == null) break;
                boolean endedByScript = how == Msg.DESPAWN_SCRIPTED;
                if (endedByScript) scriptEndsSeen++;
                if ((how == Msg.DESPAWN_REMOVED || endedByScript) && (mp.scripted || mp.tended) && !mp.flamedOut && engine.isEntityInPlay(mp.missile)) {
                    // The host's copy has just released its next stage, or been ended by its script. Ours is a
                    // moment away from doing the same under its own copy of that script, flash and sound
                    // included, so give it that moment before removing it.
                    mp.releaseBy = clock + (endedByScript ? 0.6f : 0.35f);
                    mp.endWatched = endedByScript;
                    mp.target = null;
                    releasing.add(mp);
                    break;
                }
                byMissile.remove(mp.missile);
                if (!engine.isEntityInPlay(mp.missile)) { // it already ended on our screen
                    if (endedByScript && mp.launch != null) { scriptEndsLocal++; compat.good("missile:" + mp.launch.projId); }
                    break;
                }
                if (endedByScript && mp.launch != null) { // no script here to end it: the plain explosion will have to do
                    scriptEndsPlain++;
                    compat.odd("missile:" + mp.launch.projId);
                    if (plainEndWarned.add(mp.launch.projId)) Global.getLogger(WingmanClientPlugin.class).warn("Wingman guard: the host's script ended a '"
                            + mp.launch.projId + "' missile, but this copy has no script of its own to do the same; shown as a plain explosion");
                }
                if (how == Msg.DESPAWN_DESTROYED || endedByScript) {
                    mp.missile.setHitpoints(1f);
                    engine.applyDamage(mp.missile, mp.missile.getLocation(), 100000f, DamageType.FRAGMENTATION, 0f,
                            false, false, null);
                } else {
                    engine.removeEntity(mp.missile);
                }
                break;
            }
            case Msg.MISSILE_HIT: {
                In in = Msg.reader(p.data);
                int id = in.readInt(), targetId = in.readInt();
                float x = in.readFloat(), y = in.readFloat(), facing = in.readFloat(), vx = in.readFloat(), vy = in.readFloat();
                boolean onShield = in.readBoolean();
                for (Iterator<PendingMissile> it = pending.iterator(); it.hasNext();) if (it.next().id == id) it.remove();
                MissilePuppet mp = missiles.remove(id);
                if (mp == null) break;
                if (!engine.isEntityInPlay(mp.missile)) { byMissile.remove(mp.missile); break; }
                if (Snapshot.bad(x) || Snapshot.bad(y) || Snapshot.bad(vx) || Snapshot.bad(vy) || Snapshot.bad(facing)) {
                    byMissile.remove(mp.missile);
                    engine.removeEntity(mp.missile);
                    break;
                }
                strike(mp, targetId, x, y, facing, vx, vy, onShield);
                break;
            }
            case Msg.MODULE_LOOSE: {
                int id = Msg.reader(p.data).readInt();
                Wreck part = deadParts.remove(id);
                if (part == null) break; // not built here
                try { part.ship.setStationSlot(null); } catch (Throwable t) { /* it stays on its ship, but is steered all the same */ }
                wrecks.put(id, part);
                partsLoose++;
                break;
            }
            case Msg.WRECK_SPLIT: {
                In in = Msg.reader(p.data);
                int[] split = { in.readInt(), in.readInt(), 0, 0 };
                long seed = in.readLong();
                split[3] = in.readInt();
                Wreck from = wrecks.get(split[0]);
                if (from != null) from.split = true;
                // Tried now, and if the game finds no line to break along, again every couple of seconds for half a minute.
                if (pendingSplits.size() < 300) {
                    pendingSplits.add(split);
                    splitDue.add(new float[] { clock, clock + 30f });
                    if (seed != 0L) {
                        splitSeeds.put(split[1], seed);
                        if (cutChains.size() > 2000) cutChains.clear(); // (old seeds whose cuts are long done)
                        if (!cutChains.containsKey(seed)) cutChains.put(seed, new long[] { WreckDice.Dice.stateOf(seed), 0L, 0L });
                    }
                }
                else lostWrecks.add(split[1]);
                break;
            }
            case Msg.SHOT_HIT:
                replayShot(Msg.reader(p.data));
                break;
            case Msg.BATTLE_END:
                hostPaused = false;
                Global.getLogger(WingmanClientPlugin.class).info("Wingman: the host says its battle is over");
                hostEnded = true;
                if (Timeline.on(this)) Timeline.end();
                saveRememberedShip();
                JoinSetup.battleOver();
                if (leaveAtMillis == 0) {
                    alertWith("BATTLE OVER", "The host's battle has ended. Leaving in a moment.\n"
                            + (cfg != null && cfg.autoJoin ? "You stay connected, and join the host's next battle when it begins."
                                    : "You stay connected: join the next battle from the CO-OP panel on the title screen."), 1);
                    leaveAtMillis = System.currentTimeMillis() + 3500;
                }
                break;
            case Msg.CHECK: {
                // The host says how many ships and fighters there should be. Spawns and removals reach us in
                // order on the same link, so at this moment our copy should agree exactly. If it keeps
                // disagreeing, something went wrong building or removing one: ask for everything afresh.
                In in = Msg.reader(p.data);
                int ships = in.readInt(), fighters = in.readInt(), sum = in.readInt();
                int hostWrecks = in.readInt(), hostWreckSum = in.readInt();
                // Wrecks the same way, counting the ones we know of but could not show. A difference there is
                // only looks, so it has to last longer, and only ever causes one refresh a battle.
                int myWrecks = lostWrecks.size() + pendingSplits.size(), myWreckSum = 0;
                for (Map.Entry<Integer, Wreck> w : wrecks.entrySet()) if (!w.getValue().part) { myWrecks++; myWreckSum += w.getKey(); } // (loose sections aren't counted)
                for (Integer w : lostWrecks) myWreckSum += w;
                for (int[] w : pendingSplits) myWreckSum += w[1];
                if (hostWrecks == myWrecks && hostWreckSum == myWreckSum) wreckMisses = 0;
                else if (++wreckMisses >= 5 && !wreckResyncUsed) {
                    wreckResyncUsed = true;
                    wreckMisses = 0;
                    requestResync("the wrecks here have drifted from the host's (" + myWrecks + " here / " + hostWrecks + " on the host)", 20000);
                    break;
                }
                int myShips = 0, myFighters = 0, mySum = 0;
                // Sorted as the host sorts them, by hull size: a drone (UAF's Rafflesya launches some) has no wing,
                // so it is not a "fighter" here otherwise, but it is fighter-sized and counted as one there.
                for (Puppet pp : puppets.values()) {
                    boolean small = pp.fighter;
                    try { if (pp.ship != null) small = pp.ship.isFighter(); } catch (Throwable t) { /* by its wing */ }
                    if (small) myFighters++; else myShips++;
                    mySum += pp.netId;
                }
                for (Map.Entry<Integer, Boolean> e : skippedIds.entrySet()) { if (e.getValue()) myFighters++; else myShips++; mySum += e.getKey(); }
                if (ships == myShips && fighters == myFighters && sum == mySum) { checkMisses = 0; break; }
                if (++checkMisses < 3) break;
                checkMisses = 0;
                requestResync("this copy of the battle has drifted (ships " + myShips + " here / " + ships + " on the host, fighters "
                        + myFighters + " / " + fighters + ")", 20000);
                break;
            }
            case Msg.MISSILE_TARGET: {
                In in = Msg.reader(p.data);
                int mid = in.readInt(), aim = in.readInt();
                MissilePuppet mp = missiles.get(mid);
                if (mp != null && mp.scripted) mp.wantTarget = aim;
                for (PendingMissile q : pending) if (q.id == mid) q.wantTarget = aim;
                break;
            }
            case Msg.SNAPSHOT_D:
            case Msg.SNAPSHOT: {
                Snapshot snap = p.type == Msg.SNAPSHOT ? Snapshot.decode(p.data) : readUpdate(p.data);
                if (snap == null) break; // built on an update we never got; one in full has been asked for
                // An update older than one already taken in (it came the slow way, or the long way round: an update
                // in full on the connection behind the newer ones by UDP, a datagram held up in a router) is no
                // news: nothing in it is applied. Until Dec 6 it was: every ship's latest state went back to the
                // older one (and the next update forward again), and a ship that had moved since counted as having
                // jumped, the smoothing then snapping it there: ships flicking between two places, the one shown
                // already out of date. (Its codec work is done: what later updates are built on stays known.)
                boolean stale = newestHostTime >= 0f && snap.hostTime < newestHostTime - 0.0005f && snap.hostTime > newestHostTime - 1f;
                if (Timeline.on(this)) {
                    Timeline.line().append("A ").append(Timeline.ms(snap.hostTime)).append(' ').append(System.currentTimeMillis()).append(' ')
                            .append(snap.tick).append(' ').append(Timeline.ms(Math.max(0f, clock - snap.hostTime - gapMin))).append(' ').append(stale ? 1 : 0).append('\n');
                }
                if (stale) { staleUpdates++; staleWindow++; break; }
                if (Timeline.on(this) && lastSnapWall > 0 && System.currentTimeMillis() - lastSnapWall > 250)
                    timelineEvent("gap " + (System.currentTimeMillis() - lastSnapWall));
                lastSnapWall = System.currentTimeMillis();
                vizRateN++;
                if (lastSnapWall - vizRateAt >= 1000) { vizRate = vizRateAt == 0 ? vizRateN : vizRateN * 1000f / (lastSnapWall - vizRateAt); vizRateAt = lastSnapWall; vizRateN = 0; }
                if (snap.hostTime > newestHostTime || snap.hostTime < newestHostTime - 1f) newestHostTime = snap.hostTime;
                // When was this true on the host? Updates don't arrive evenly: one is held up a frame, the next
                // is not. The host's clock in each one shows which were held up (their clock is older than the
                // moment of arrival suggests, going by the promptest of the last few), and those are treated
                // as that much older, so a fast thing is carried exactly as far forward as it should be.
                keepPace(snap);
                float gap = clock - snap.hostTime;
                if (gapCount > 0 && Math.abs(gap - gapMin) > 1f) gapCount = 0; // the clocks jumped apart: start over
                gaps[gapNext] = gap;
                gapNext = (gapNext + 1) % gaps.length;
                if (gapCount < gaps.length) gapCount++;
                gapMin = Float.MAX_VALUE;
                for (int gi = 0; gi < gapCount; gi++) if (gaps[gi] < gapMin) gapMin = gaps[gi];
                float late = Math.max(0f, Math.min(0.1f, gap - gapMin));
                lateEma += (Math.max(0f, Math.min(0.5f, gap - gapMin)) - lateEma) * 0.05f;
                lateSum += late;
                lateN++;
                lastLate = late;
                if (lastSnapHostTime >= 0f && snap.hostTime > lastSnapHostTime)
                    updateGap += (Math.min(0.5f, snap.hostTime - lastSnapHostTime) - updateGap) * 0.1f;
                if (snap.hostTime > lastSnapHostTime || snap.hostTime < lastSnapHostTime - 1f) lastSnapHostTime = snap.hostTime;
                float now = clock - late;
                for (int pi = 0; pi < snap.piloted.length; pi++) {
                    if (snap.piloted[pi] != ownId || snap.pilotedAge[pi] >= 2.5f) continue;
                    ackSeq = snap.pilotedSeq[pi];
                    ackAge = snap.pilotedAge[pi];
                    ackFresh = true;
                    noteRoundTrip(now);
                    hostSysAmmo = snap.pilotedSysAmmo[pi];
                }
                lastSnapshotAt = System.currentTimeMillis();
                stallWarned = false;
                everUpdated = true;
                stallAlerted = false;
                hostFlagship = snap.hostFlagship;
                hostTimeMult = snap.timeMult > 0.001f ? snap.timeMult : 1f;
                aims.clear();
                for (int ai = 0; ai < snap.piloted.length && ai < snap.pilotedAimX.length; ai++) {
                    if (snap.piloted[ai] != ownId) aims.put(snap.piloted[ai], new float[] { snap.pilotedAimX[ai], snap.pilotedAimY[ai] });
                }
                if (snap.hasHostAim && snap.hostFlagship >= 0) aims.put(snap.hostFlagship, new float[] { snap.hostAimX, snap.hostAimY });
                markTransferTargets(snap.piloted);
                for (Snapshot.ShipState st : snap.ships) {
                    Puppet pp = puppets.get(st.netId);
                    if (pp == null) {
                        Wreck wreck = wrecks.get(st.netId);
                        if (wreck != null) { wreck.target = st; wreck.targetAt = now; }
                        continue;
                    }
                    // A ship this update left out comes "carried": guessed on by the decoder from the update this
                    // one was built on, the last one this PC confirmed, a round trip old (300 ms at 300 ms). When
                    // the road is full (a busy fight), only some ships fit in each update, and a ship sent for
                    // real a moment ago was then put back on that old guess in the next, forward again in the one
                    // after: every ship flicking between the host's position and an old guess, many times a
                    // second (Dec 6). A guess never replaces something newer this PC already has: the ship is
                    // carried on from its newest real state instead (the smoothing does that by itself). Each guess
                    // says which real state it is built on (basis): one built on that very state (the host left the
                    // ship out because the guess is right) is taken as before.
                    if (st.carried && st.basis < pp.realStateAt - 0.0005f && snap.hostTime >= pp.realStateAt) {
                        oldGuessesSkipped++;
                        continue;
                    }
                    if (!st.carried) pp.realStateAt = snap.hostTime;
                    noteMotion(pp, st, snap.hostTime, now);
                    pp.target = st;
                    if ((st.flags & Snapshot.F_RETREATING) != 0 && st.netId != ownId && !pp.module) retreatLikeHost(pp);
                    pp.targetAt = now;
                    // (acceleration measured by the track from the states it holds, as the host's Budget does: see Guess)
                    pp.track.push(snap.hostTime, st.x, st.y, st.vx, st.vy, Float.NaN, Float.NaN, st.facing, st.angVel, st.angAcc);
                    if (st.weaponAngles != null) {
                        noteTurrets(pp, st.weaponAngles, snap.hostTime, now);
                        pp.angles = st.weaponAngles;
                    }
                    if (st.shots != null) {
                        if (pp.ahead == null) {
                            int n = Math.min(64, pp.weapons.length);
                            pp.ahead = new int[n]; pp.counted = new boolean[n];
                            pp.lastCooldown = new float[n]; pp.lastShotAt = new float[n]; pp.aheadSince = new float[n];
                            for (int wi = 0; wi < n; wi++) if (pp.weapons[wi] != null) pp.lastCooldown[wi] = pp.weapons[wi].getCooldownRemaining();
                        }
                        for (int si = 0; si + 1 < st.shots.length; si += 2) {
                            int wi = st.shots[si] & 0xFF, count = st.shots[si + 1] & 0xFF;
                            if (wi >= pp.ahead.length) continue;
                            pp.counted[wi] = true;
                            pp.ahead[wi] = Math.max(-6, pp.ahead[wi] - count);
                            pp.aheadSince[wi] = clock;
                        }
                    }
                }
                for (Snapshot.MissileState ms : snap.missiles) {
                    MissilePuppet mp = missiles.get(ms.id);
                    if (mp == null) continue;
                    if (ms.carried && ms.basis < mp.realStateAt - 0.0005f && snap.hostTime >= mp.realStateAt) {
                        oldGuessesSkipped++;
                        continue; // (as for ships, above)
                    }
                    if (!ms.carried) mp.realStateAt = snap.hostTime;
                    noteMissileMotion(mp, ms, snap.hostTime, now);
                    mp.target = ms;
                    mp.targetAt = now;
                    mp.track.push(snap.hostTime, ms.x, ms.y, ms.vx, ms.vy, Float.NaN, Float.NaN, ms.facing, ms.angVel, ms.angAcc);
                }
                bufferClock.update(clock, snap.hostTime);
                hostPaused = snap.paused;
                if (snap.paused != engine.isPaused()) engine.setPaused(snap.paused);
                break;
            }
            default:
                break;
        }
    }

    /**
     * Tell the game which ships Transfer Command may not target: enemies, fighters, the host's own ship and
     * ships another player is flying. The game then refuses them itself, before any shuttle is launched.
     */
    /** The key that takes the marked ship in the ready check: F. */
    private static final int KEY_PICK = 33;
    private int pickId = -1;
    private String pickNote = "";

    /** The ships of our side that a player could in principle fly, in a steady order. */
    private List<Puppet> pickable() {
        List<Puppet> out = new ArrayList<Puppet>();
        for (Puppet pp : puppets.values()) {
            if (pp.owner != 0 || pp.fighter || pp.module || pp.drone || pp.info == null) continue;
            if (!engine.isEntityInPlay(pp.ship) || pp.ship.isHulk()) continue;
            out.add(pp);
        }
        java.util.Collections.sort(out, new java.util.Comparator<Puppet>() {
            public int compare(Puppet a, Puppet b) {
                int size = b.ship.getHullSize().ordinal() - a.ship.getHullSize().ordinal(); // biggest first
                return size != 0 ? size : a.netId - b.netId;
            }
        });
        return out;
    }

    /** Why this ship is not ours to take ("the host's", "taken"...), or null if it is free. */
    private String cannotFly(Puppet pp) {
        if (pp.netId == hostFlagship) return "the host's";
        if (pp.transferState == 1) return "taken";
        try {
            if (lobby != null && pp.ship.getHullSize().ordinal() > ShipAPI.HullSize.valueOf(lobby.maxShipSize).ordinal()) return "over the host's size limit";
        } catch (Throwable t) { /* no limit known */ }
        return null;
    }

    private boolean rememberTried;
    private static final String SHIP_FILE = "wingman_ship";
    private static String rememberedShip;

    /** Note which ship we fly, so the next battle can put us straight back in it. */
    private void rememberShip(Puppet pp) {
        if (pp == null || pp.info == null) return;
        try {
            String line = pp.info.hullId + "\n" + (pp.info.name == null ? "" : pp.info.name.replace('\n', ' ')) + "\n";
            if (line.equals(rememberedShip)) return;
            rememberedShip = line;
            // Written to disk when the battle ends, not now: a file write in the middle of a battle can hold up a
            // frame (an antivirus scanning it, a slow disk), and this happens on every change of ship.
            rememberUnsaved = true;
        } catch (Throwable t) { /* asked again next battle, that is all */ }
    }

    private static boolean rememberUnsaved;

    /** The ship we flew last, to disk (see rememberShip). At the end of a battle, and at the start of the next. */
    private static void saveRememberedShip() {
        if (!rememberUnsaved || rememberedShip == null) return;
        rememberUnsaved = false;
        try { Global.getSettings().writeTextFileToCommon(SHIP_FILE, rememberedShip); } catch (Throwable t) { /* asked again next battle */ }
    }

    /**
     * Once per battle, when everything is loaded and we have no ship: sit down in the ship we flew last time,
     * if it is in this battle and free. The host is asked for it in the usual way and may still say no.
     */
    private void takeRememberedShip() {
        if (rememberTried || cfg == null || !cfg.rememberShip || lobby == null) return;
        if (!(builtShips() + skippedShips >= lobby.expected && lobby.expected > 0)) return;
        rememberTried = true;
        if (ownId >= 0 || rejoinShip >= 0 || reboardId >= 0 || engine.getPlayerShip() != placeholder) return;
        if (lobbyPickHere() != null) return; // picked in the lobby before the battle: the host seats us in that one
        try {
            if (rememberedShip == null) {
                rememberedShip = Global.getSettings().fileExistsInCommon(SHIP_FILE) ? Global.getSettings().readTextFileFromCommon(SHIP_FILE) : "";
                if (rememberedShip == null) rememberedShip = "";
            }
            String[] parts = rememberedShip.split("\n", -1);
            if (parts.length < 2 || parts[0].trim().isEmpty()) return;
            String hull = parts[0].trim(), name = parts[1].trim();
            Puppet found = null;
            int same = 0;
            for (Puppet pp : pickable()) {
                if (!hull.equals(pp.info.hullId) || cannotFly(pp) != null) continue;
                boolean named = name.equals(pp.info.name == null ? "" : pp.info.name.trim());
                if (named) { found = pp; same = 1; break; }
                // (the same class under another name counts only if it is the only one of its class)
                if (found == null) found = pp;
                same++;
            }
            if (found == null || same != 1) return;
            pickId = found.netId;
            engine.setPlayerShipExternal(found.ship);
            Ui.say(engine, "Co-op: you are back in the ship you flew last time. Backspace in the ready check chooses another.");
        } catch (Throwable t) {
            Global.getLogger(WingmanClientPlugin.class).warn("Wingman: could not put you back in your last ship; pick one as usual", t);
        }
    }

    private void markTransferTargets(int[] piloted) {
        for (Puppet pp : puppets.values()) {
            if (pp.owner != 0) continue; // the game never lets you board an enemy, so leave their flags untouched
            boolean blocked = pp.fighter || pp.module || pp.drone || pp.netId == hostFlagship;
            for (int i = 0; !blocked && i < piloted.length; i++) {
                if (piloted[i] == pp.netId && pp.netId != ownId) blocked = true;
            }
            int state = blocked ? 1 : 0;
            if (state == pp.transferState) continue;
            pp.transferState = state;
            pp.ship.setInvalidTransferCommandTarget(blocked);
        }
    }

    private void alert(String title, String text) {
        alertAction = 0;
        alertTitle = title;
        for (String line : text.split("\n")) alertLines.add(line);
        while (alertLines.size() > 14) alertLines.remove(0);
    }

    private int builtShips() {
        int n = 0;
        for (Puppet pp : puppets.values()) if (!pp.fighter) n++;
        return n;
    }

    /**
     * During the host's ready check: tell the host how much of the battle we have built, and whether we
     * pressed ready. Ready only counts once every ship the host has is accounted for on our side.
     */
    private void reportReady(Conn conn) {
        if (lobby == null || !lobby.readyCheck) { enterPressed = false; return; }
        int built = builtShips();
        boolean synced = built + skippedShips >= lobby.expected && lobby.expected > 0;
        if (ownId >= 0) watching = false;
        boolean chosen = stage() == 2;
        if (enterPressed && chosen) iAmReady = synced && !iAmReady;
        if (!synced || !chosen) iAmReady = false;
        enterPressed = false;
        long now = System.currentTimeMillis();
        if (built == sentBuilt && skippedShips == sentSkipped && iAmReady == sentReady && watching == sentWatching && now - lastReadyMillis < 1000) return;
        sentBuilt = built;
        sentSkipped = skippedShips;
        sentReady = iAmReady;
        sentWatching = watching;
        lastReadyMillis = now;
        Msg.W w = new Msg.W();
        try {
            w.out.writeBoolean(iAmReady);
            w.out.writeInt(built);
            w.out.writeInt(skippedShips);
            w.out.writeBoolean(watching);
        } catch (java.io.IOException ex) { throw new IllegalStateException(ex); }
        conn.send(Msg.READY, w.done());
    }

    /** Which stage of the ready check we are in: 1 choosing a ship, 2 ready (see watching). */
    private int stage() {
        return (ownId >= 0 || watching) && !changingShip ? 2 : 1;
    }

    /** The lobby pick (ship name, hull name) if that ship is in this battle on our side, else null. */
    private Puppet lobbyPickHere() {
        String[] pick = JoinSetup.lobbyPick;
        if (pick == null) return null;
        for (Puppet pp : pickable()) {
            String name = pp.ship.getName() == null ? "" : pp.ship.getName();
            if (name.equals(pick[0]) && pp.ship.getHullSpec().getHullName().equals(pick[1])) return pp;
        }
        return null;
    }

    @Override
    public void processInputPreCoreControls(float amount, List<InputEventAPI> events) {
        if (disabled || !ready || events == null) return;
        if (joinScreen) {
            if (form.keys(events, link.getState() == ClientLink.State.CONNECTING, false)) submitJoin();
            return;
        }
        try {
            if (!settings.open && cfg != null && cfg.playerTags) PlayerTags.toggleKey(events, engine);
            if (!settings.open) {
                for (InputEventAPI e : events) { // Ctrl+Shift+O: the settings page
                    if (!Keys.is("settings", e)) continue;
                    settings.open(cfg);
                    e.consume();
                }
            }
            if (settings.open) {
                settings.keys(events);
                for (String key : settings.changed) {
                    if ("syncTolerance".equals(key)) slack = cfg.syncTolerance;
                    Global.getLogger(WingmanClientPlugin.class).info("Wingman: setting changed in battle: " + key
                            + ("password".equals(key) ? "" : " = " + cfg.get(key)));
                }
                settings.changed.clear();
                return;
            }
        } catch (Throwable t) {
            settings.open = false;
            Global.getLogger(WingmanClientPlugin.class).warn("Wingman: the settings page failed", t);
        }
        watchTargetKey(events);
        watchCameraKeys(events);
        boolean popup = alertTitle != null;
        if (popup) { // a popup's buttons take clicks (and no click on it fires the guns underneath)
            for (InputEventAPI e : events) {
                if (e.isConsumed() || !e.isMouseEvent() || e.isMouseMoveEvent()) continue;
                float mx = Style.mx(), my = Style.my();
                if (!panel.contains(mx, my)) continue;
                if (e.isLMBDownEvent()) {
                    Panel.Hit h = panel.hitAt(mx, my);
                    if (h != null && h.kind == Panel.Hit.KEY) popupKey(h.value, h.ctrl);
                }
                e.consume();
            }
            popup = alertTitle != null;
        }
        boolean lobbyUp = lobby != null && lobby.readyCheck;
        if (!popup && !lobbyUp && !retreatOffered) return;
        if (!popup && lobbyUp) { // the ready check's key hints take clicks (the battle hasn't started: no gun fires)
            for (InputEventAPI e : events) {
                if (e.isConsumed() || !e.isMouseEvent() || e.isMouseMoveEvent()) continue;
                float mx = Style.mx(), my = Style.my();
                if (!panel.contains(mx, my)) continue;
                if (e.isLMBDownEvent()) {
                    Panel.Hit h = panel.hitAt(mx, my);
                    if (h != null && h.kind == Panel.Hit.KEY) readyKey(h.value, h.ctrl, true);
                }
                e.consume();
            }
        }
        for (InputEventAPI e : events) {
            if (e.isConsumed() || !e.isKeyDownEvent()) continue;
            int key = e.getEventValue();
            if (popup) { // a popup takes the keys it answers to, and nothing else is acted on under it
                if (popupKey(key, e.isCtrlDown())) e.consume();
                continue;
            }
            if (readyKey(key, e.isCtrlDown(), lobbyUp)) e.consume();
        }
    }

    /** A key (or a click on its hint) while the ready check, or the retreat offer, is up. True if it was acted on. */
    private boolean readyKey(int key, boolean ctrl, boolean lobbyUp) {
        boolean choosing = lobbyUp && stage() == 1;
        boolean takeKey = key == KEY_PICK || (choosing && Panel.isEnter(key) && !ctrl);
        if (choosing && (key == 200 || key == 208 || takeKey)) { // stage 1, the ship list: Up, Down, F or Enter
            try {
                List<Puppet> ships = pickable();
                if (!ships.isEmpty()) {
                    int at = 0;
                    for (int i = 0; i < ships.size(); i++) if (ships.get(i).netId == pickId) at = i;
                    if (key == 200) at = (at + ships.size() - 1) % ships.size();
                    else if (key == 208) at = (at + 1) % ships.size();
                    Puppet chosen = ships.get(at);
                    pickId = chosen.netId;
                    if (takeKey) {
                        String why = cannotFly(chosen);
                        if (chosen.netId == ownId) { changingShip = false; pickNote = ""; } // keep the ship we have
                        else if (why != null) pickNote = "That ship is " + why + ".";
                        else { // the host is asked for it, as with Transfer Command; stage 2 once it says yes
                            pickNote = "Asking the host for " + (chosen.ship.getName() == null ? chosen.ship.getHullSpec().getHullName() : chosen.ship.getName()) + "...";
                            changingShip = false;
                            watching = false;
                            engine.setPlayerShipExternal(chosen.ship);
                        }
                    } else pickNote = "";
                }
            } catch (Throwable t) {
                Global.getLogger(WingmanClientPlugin.class).warn("Wingman: choosing a ship from the list failed; use Transfer Command", t);
            }
            return true;
        }
        if (choosing && key == 17) { // W: go without a ship, watching
            if (ownId >= 0) toPlaceholder();
            watching = true;
            changingShip = false;
            pickNote = "";
            return true;
        }
        if (lobbyUp && !choosing && key == 14) { // Backspace in stage 2: back to choosing a ship
            changingShip = true;
            iAmReady = false;
            if (ownId >= 0) pickId = ownId;
            return true;
        }
        if (!Panel.isEnter(key)) return false;
        if (lobbyUp) {
            enterPressed = true;
        } else {
            retreatNowUntil = System.currentTimeMillis() + 1500;
            Ui.say(engine, "Co-op: retreating. The ship leaves the battle under its own power.");
        }
        return true;
    }

    /** Ctrl+Enter, as a popup's button gives it (a button carries no Ctrl). */
    private static final int CTRL_ENTER = 1028;

    /**
     * A key (or a popup button standing for one) on the popup: Enter does what it says, Backspace (or Esc, or the
     * close box) is "not now" / dismiss, Ctrl+Enter leaves on a "keep waiting" one. Returns true if it answered.
     */
    private boolean popupKey(int key, boolean ctrl) {
        if (alertTitle == null) return false;
        boolean enter = Panel.isEnter(key) || key == CTRL_ENTER;
        if (key == CTRL_ENTER) ctrl = true;
        if (alertAction == 3 && enter) { // stay unless Ctrl+Enter
            alertTitle = null;
            alertLines.clear();
            alertAction = 0;
            if (ctrl) leaveBattle(false);
            return true;
        }
        if (alertAction != 0 && (key == 14 || key == 1)) { // Backspace (Esc, the close box): not now
            alertTitle = null;
            alertLines.clear();
            alertAction = 0;
            return true;
        }
        if (enter || key == 1) {
            int action = alertAction;
            alertTitle = null;
            alertLines.clear();
            alertAction = 0;
            if (action != 0 && enter) leaveBattle(action == 2);
            return true;
        }
        return false;
    }

    private void openJoinScreen(String status, Color color) {
        joinScreen = true;
        form.status = status == null ? "" : status;
        form.statusColor = color;
    }

    private void submitJoin() {
        if (!form.valid()) return;
        form.save();
        String address = form.address.toString().trim(), name = form.name();
        int port = SavedJoin.portOf(address, cfg.port);
        String host = SavedJoin.hostOf(address);
        cfg.hostAddress = host;
        cfg.port = port;
        cfg.playerName = name;
        rejected = false;
        JoinSetup.rejectReason = null;
        alertTitle = null;
        alertLines.clear();
        form.status = "";
        lastState = ClientLink.State.IDLE;
        link.connect(host, port, name, Mods.enabled(), Mods.gameVersion(), form.password.toString().trim());
        lastSnapshotAt = System.currentTimeMillis();
        Global.getLogger(WingmanClientPlugin.class).info("Wingman join screen: connecting to the host as " + name);
    }

    /**
     * U in Starsector hands your ship to the AI and takes it back. Here the AI that counts is the host's, so
     * while the game says autopilot is on we tell the host, which lets the real ship's AI fly it. Every change
     * is logged with what the game reports, because whether U toggles cleanly can only be seen in a real run.
     */
    private void watchAutopilot(Puppet own) {
        boolean now = false;
        try {
            now = own != null && engine.getCombatUI() != null && engine.getCombatUI().isAutopilotOn();
        } catch (Throwable t) { /* older API: no autopilot support */ }
        if (now == autopilot && own == autopilotShip) return;
        if (own != null) {
            ShipAPI s = own.ship;
            String ai = "none";
            try { if (s.getShipAI() != null) ai = s.getShipAI().getClass().getName(); } catch (Throwable t) { ai = "?"; }
            String line = "Wingman autopilot: " + (now ? "ON" : "OFF") + " on " + describe(own)
                    + ", controls locked " + s.controlsLocked() + ", ship AI " + ai + ", retreating order "
                    + (engine.getFleetManager(0).getTaskManager(false).getAssignmentFor(s) != null
                        ? String.valueOf(engine.getFleetManager(0).getTaskManager(false).getAssignmentFor(s).getType()) : "none");
            // A fighter handed to us by a script (Isenoria) is where this has gone wrong: said in the normal log.
            if (own.fighter && fighterAutopilotLines++ < 12) Global.getLogger(WingmanClientPlugin.class).info(line);
            else Dbg.info(WingmanClientPlugin.class, line);
        }
        autopilot = now;
        autopilotShip = own;
    }

    /**
     * The battle runs at the host's pace, strictly. Phase cloaks slow time for whoever is flying the phased
     * ship, and speed-up mods change it outright; on a joiner's machine either would make this copy of the
     * battle run at a different speed from the real one. So every frame we take whatever the local game and
     * other mods have set and scale it to land exactly on the host's value.
     */
    private void followHostTime() {
        try {
            com.fs.starfarer.api.combat.MutableStat time = engine.getTimeMult();
            time.unmodify(TIME_KEY);
            float local = time.getModifiedValue();
            float want = hostTimeMult * pace;
            if (local > 0.0001f && Math.abs(local - want) > 0.0005f) time.modifyMult(TIME_KEY, want / local);
            if (Math.abs(hostTimeMult - loggedTimeMult) > 0.01f) {
                loggedTimeMult = hostTimeMult;
                Dbg.info(WingmanClientPlugin.class, "Wingman time: following the host at x" + hostTimeMult);
            }
            if (!localTimeNoted && Math.abs(local - 1f) > 0.01f) {
                localTimeNoted = true;
                Dbg.info(WingmanClientPlugin.class, "Wingman time: something here set the battle speed to x" + local
                        + " (a phase cloak or a speed-up mod); it is overridden, only the host's speed counts");
            }
        } catch (Throwable t) {
            // leave time alone rather than risk the battle
        }
    }

    /** Notes that the target key was pressed, without taking the key away from the game. */
    private void watchTargetKey(List<InputEventAPI> events) {
        if (events == null) return;
        for (InputEventAPI e : events) {
            if (e.isKeyDownEvent() && e.getEventValue() == KEY_R && !e.isRepeat()) targetKeyFrames = 2;
            if (e.isKeyDownEvent() && e.getEventValue() == KEY_VIZ && !e.isRepeat() && !e.isCtrlDown() && !e.isAltDown()) {
                vizOn = !vizOn;
                Ui.say(engine, vizOn ? "Co-op: sync view on (F9): + where the host's newest update had each ship, line to where it is shown; green between updates, yellow guessed on, red guessed on long, grey not in the newest update." : "Co-op: sync view off.");
            }
        }
    }

    /**
     * The game normally handles targeting by itself. If it was asked to target (R) and ended up with nothing
     * although a ship is under the cursor, pick that ship ourselves and keep it picked. Also writes what
     * happened to the log, since targeting can't be checked any other way.
     */
    private void targeting(Puppet own) {
        if (own == null) { forcedTarget = null; targetKeyFrames = 0; return; }
        ShipAPI me = own.ship;

        // The game handles R by itself again now that puppets count as targetable (see makeInvulnerable).
        // An earlier build stepped in here when the game refused to target; that would now undo the player's
        // own "R to clear target", so nothing is forced any more. Target changes are still logged below.
        targetKeyFrames = 0;
        forcedTarget = null;

        ShipAPI t = me.getShipTarget();
        if (t != lastLoggedTarget) {
            lastLoggedTarget = t;
            Puppet tp = t == null ? null : byShip.get(t);
            Dbg.info(WingmanClientPlugin.class, "Wingman targeting: target is now "
                    + (t == null ? "nothing" : tp == null ? "a ship the host doesn't know" : describe(tp)));
        }

        long now = System.currentTimeMillis();
        if (now - lastDebugMillis > 30000) {
            lastDebugMillis = now;
            int friends = 0, foes = 0, wrongSide = 0, foesVisible = 0, foesTargetable = 0, friendsTargetable = 0;
            Puppet sample = null;
            for (Puppet pp : puppets.values()) {
                if (pp.fighter) continue;
                if (pp.owner == 0) friends++; else foes++;
                try { if (pp.owner == 0 && pp.ship.isTargetable()) friendsTargetable++; } catch (Throwable th) { /* diagnostics only */ }
                if (pp.ship.getOwner() != pp.owner) wrongSide++;
                if (pp.owner != 0) {
                    try {
                        if (engine.getFogOfWar(0).isVisible(pp.ship)) foesVisible++;
                        if (pp.ship.isTargetable()) foesTargetable++; else if (sample == null) sample = pp;
                    } catch (Throwable th) { /* diagnostics only */ }
                }
            }
            int fighters = 0;
            for (Puppet pp : puppets.values()) if (pp.fighter) fighters++;
            Dbg.info(WingmanClientPlugin.class, "Wingman fighters: showing " + fighters + " of the host's fighters in " + hostWings.size()
                    + " wings, " + missiles.size() + " missiles (" + adopted + " were this game's own launches confirmed by the host, " + builtHere
                    + " had to be built as copies, " + swapped + " copies were swapped for the real one, " + missilesRevived
                    + " that ended here but not on the host were put back; hits reported by the host: " + hitsNatural
                    + " made by the game, " + hitsForced + " carried out by hand; scripted shot hits: " + shotHitsNatural
                    + " made by the game, " + shotHitsForced + " by hand; ships built under a fleet commander's skills: " + underCommand + ", fighters with officers of their own: " + officeredFighters
                    + "; full updates asked for: " + keysAsked + " (" + decoder.missed + " updates could not be used, " + decoder.late + " arrived after a newer one); " + link.describeUdp() + "; link: " + (link.getConn() == null ? "none" : link.getConn().compressionState())
                    + "; of the host's scripted hits " + hitsMatched + " were also made here, "
                    + hitsCopied + " were copied from the host, and " + hitsOwnOnly + " made here were not reported by the host; wrecks followed: " + wrecks.size() + ", break-ups copied " + wreckSplitsDone + " (" + wreckCutsSame + " cut as on the host, " + wreckCutsOwn + " cut here)"
                    + ", not possible " + wreckSplitsFailed + "); " + straysRemoved + " fighters/missiles made by this game were cleared away, "
                    + missilesUnbuilt + " host missiles could not be built here, " + standIns + " were built with a borrowed launcher (" + wrongLaunchers + " not even of the same weapon, their hits made by hand)" + caughtLine() + "; ship systems switched to match the host " + systemsForced + " times, started the proper way " + systemsStarted + " times, stopped the proper way " + systemsStopped + " times, teleports drawn " + blinksDrawn + " times, overloads heard " + overloadsHeard + ", system starts heard (pushed) " + systemSoundsPlayed + ", our ship's script values kept over the host's older ones " + ownNotesKept + " times, refreshes we stayed in our ship " + refreshesKept + ", fighter builds cleared from bays " + BayQuiet.cleared + " times; modules shown " + modulesShown + ", drones shown " + dronesShown + "; stats corrected " + statFixes + " times (held back " + statsHeldBack + " times while a system or cloak changed stage), other stats " + moreFixes + " times (" + hostStatNames.size() + " named); ships given the host's id " + ShipIds.given + ", targets put on " + shipState.aimsApplied + ", bodies " + shipState.bodiesApplied + " (ours taken " + shipState.ownBodiesTaken + "), missiles changed sides " + shipState.whoApplied + ", peak times and carrier rates " + shipState.clocksApplied
                    + "; host's shots found here " + shotFates.matched + " (not found " + shotFates.unmatched + "): struck by themselves " + shotFates.struckByThemselves
                    + ", finished with a flash " + shotFates.flashed + ", taken off " + shotFates.removed + ", turned " + shotFates.turned + ", bursts shown " + shotFates.burstsShown + " (ours already " + shotFates.burstsOurs + ")" + "; host's AI and damage-listener effects drawn " + visuals.drawn + " (" + visuals.matched + " were ours already), host's arcs drawn instead of ours " + visuals.arcsFromHost + statNames()
                    + "; script values copied " + notesApplied + "; damage reports " + hurtsSeen + " (" + hurtsPlayed + " played out here); shots made up " + shotsMadeUp
                    + " frames, held " + shotsHeld + " frames; launchers held back from firing ahead of the host " + launchesHeld + " frames, " + launchesRefuted
                    + " missiles fired here that the host never fired; missiles ended by a script on the host: "
                    + scriptEndsSeen + " (" + scriptEndsLocal + " ended the same way here by the script, " + scriptEndsPlain + " not; " + tendedTold + " copies were introduced to their launcher's script)");
            Dbg.info(WingmanClientPlugin.class, "Wingman status: " + friends + " friendly ships"
                    + " (" + friendsTargetable + " targetable), " + foes + " enemy ships (" + foesVisible + " visible through fog, " + foesTargetable + " targetable, "
                    + wrongSide + " on the wrong side), my side " + me.getOwner() + ", my target "
                    + (t == null ? "none" : byShip.get(t) == null ? "unknown" : describe(byShip.get(t))));
            if (sample != null && !sampleLogged) {
                sampleLogged = true;
                try {
                    ShipAPI e = sample.ship;
                    Dbg.info(WingmanClientPlugin.class, "Wingman status: untargetable enemy " + describe(sample)
                            + ": alive " + e.isAlive() + ", hulk " + e.isHulk() + ", phased " + e.isPhased() + ", collision "
                            + e.getCollisionClass() + ", alpha " + e.getAlphaMult() + "/" + e.getExtraAlphaMult()
                            + ", hull " + e.getHitpoints() + ", CR " + e.getCurrentCR() + ", ally flag " + e.isAlly()
                            + ", original side " + e.getOriginalOwner() + ", has fleet member " + (e.getFleetMember() != null)
                            + ", known to enemy fleet " + (engine.getFleetManager(1).getDeployedFleetMember(e) != null)
                            + ", known to our fleet " + (engine.getFleetManager(0).getDeployedFleetMember(e) != null));
                } catch (Throwable th) { /* diagnostics only */ }
            }
        }
    }

    // ---- Diagnostics: why does the game refuse to treat enemy puppets as targets? ----
    // Takes one enemy puppet and, one frame at a time, undoes each thing this mod does to puppets, asking the
    // game after each whether the ship is now targetable. The answers go to the log. Runs once per battle.
    private static final String[] PROBE_STEPS = {
        "nothing changed", "hull damage block removed", "armor damage block removed", "EMP block removed",
        "fighter bay slowdown removed", "the game's own AI restored", "mod left the ship alone for a frame",
        "transfer-target flag cleared", "all of the above together",
    };
    private int probeStep = PROBE_STEPS.length; // finished: it found the cause (see makeInvulnerable)
    private Puppet probe;
    private long probeAt;
    private final StringBuilder probeReport = new StringBuilder();

    private void probeChange(int step, boolean undo) {
        ShipAPI s = probe.ship;
        MutableShipStatsAPI st = s.getMutableStats();
        boolean all = step == 8;
        if (step == 1 || all) { if (undo) st.getHullDamageTakenMult().modifyMult(NO_DAMAGE, HULL_TRICKLE); else st.getHullDamageTakenMult().unmodify(NO_DAMAGE); }
        if (step == 2 || all) { if (undo) st.getArmorDamageTakenMult().modifyMult(NO_DAMAGE, 0f); else st.getArmorDamageTakenMult().unmodify(NO_DAMAGE); }
        if (step == 3 || all) { if (undo) st.getEmpDamageTakenMult().modifyMult(NO_DAMAGE, 0f); else st.getEmpDamageTakenMult().unmodify(NO_DAMAGE); }
        if (step == 4 || all) { if (undo) st.getFighterRefitTimeMult().modifyMult(NO_DAMAGE, 100000f); else st.getFighterRefitTimeMult().unmodify(NO_DAMAGE); }
        if (step == 5 || all) { if (undo) s.setShipAI(new PuppetAI()); else s.resetDefaultAI(); }
        if (step == 6 || all) probe.probing = !undo;
        if (step == 7 || all) { if (!undo) s.setInvalidTransferCommandTarget(false); }
    }

    private void probeTargetable(Puppet own) {
        if (probeStep >= PROBE_STEPS.length || own == null || engine.isPaused()) return;
        try {
            long now = System.currentTimeMillis();
            if (probeStep < 0) {
                if (probeAt == 0) { probeAt = now + 8000; return; }
                if (now < probeAt) return;
                for (Puppet pp : puppets.values()) {
                    if (pp.owner != 0 && !pp.fighter && engine.getFogOfWar(0).isVisible(pp.ship)) { probe = pp; break; }
                }
                if (probe == null) { probeAt = now + 3000; return; }
                probeStep = 0;
                probeChange(0, false);
                return;
            }
            if (!puppets.containsKey(probe.netId)) { probeStep = -1; probe = null; probeAt = now + 3000; probeReport.setLength(0); return; }
            // One frame has passed with this step's change in place: ask, undo, move on.
            probeReport.append(probeReport.length() == 0 ? "" : "; ").append(PROBE_STEPS[probeStep]).append(" -> ")
                    .append(probe.ship.isTargetable() ? "TARGETABLE" : "no");
            probeChange(probeStep, true);
            probeStep++;
            if (probeStep < PROBE_STEPS.length) {
                probeChange(probeStep, false);
            } else {
                probe.probing = false;
                Dbg.info(WingmanClientPlugin.class, "Wingman probe on " + describe(probe) + ": " + probeReport);
            }
        } catch (Throwable t) {
            probeStep = PROBE_STEPS.length;
            if (probe != null) probe.probing = false;
            Global.getLogger(WingmanClientPlugin.class).warn("Wingman probe failed", t);
        }
    }

    private static String describe(Puppet pp) {
        String name = pp.ship.getName();
        return (pp.owner == 0 ? "friendly " : pp.owner == 100 ? "neutral " : "enemy ") + (name == null || name.isEmpty()
                ? pp.ship.getHullSpec().getHullId() : name) + " (ship thinks it is side " + pp.ship.getOwner() + ")";
    }

    /** The ship nearest the mouse cursor, if the cursor is on or right next to it. Ships before fighters. */
    private Puppet puppetUnderCursor(ShipAPI me) {
        Vector2f m = me.getMouseTarget();
        if (m == null) return null;
        Puppet best = null;
        float bestScore = Float.MAX_VALUE;
        for (Puppet pp : puppets.values()) {
            if (pp.ship == me) continue;
            Vector2f loc = pp.ship.getLocation();
            float dx = loc.x - m.x, dy = loc.y - m.y;
            float dist = (float) Math.sqrt(dx * dx + dy * dy);
            if (dist > pp.ship.getCollisionRadius() + 100f) continue;
            float score = dist + (pp.fighter ? 300f : 0f);
            if (score < bestScore) { bestScore = score; best = pp; }
        }
        return best;
    }

    // ---- other people's ships: where they point, their subsystems, Wingman's agent ----

    /** Where the host and the other joiners point, by the ship they fly (from the host's updates). */
    private final Map<Integer, float[]> aims = new HashMap<Integer, float[]>();

    /**
     * Their ships' mouse targets follow where they point, so a ship system or script that aims "where the pilot
     * points" (the ship's mouse target, as the game's own systems do) aims there on this PC too.
     */
    private void applyAims() {
        for (Map.Entry<Integer, float[]> e : aims.entrySet()) {
            Puppet pp = puppets.get(e.getKey());
            if (pp == null || pp.ship == null || e.getKey() == ownId) continue;
            try {
                org.lwjgl.util.vector.Vector2f mt = pp.ship.getMouseTarget();
                if (mt != null) mt.set(e.getValue()[0], e.getValue()[1]);
            } catch (Throwable t) { /* the ship keeps its own */ }
        }
    }

    /** Ships others fly whose MagicLib subsystems are held here (see holdOthers), as of last frame. */
    private final Set<ShipAPI> othersHeld = java.util.Collections.newSetFromMap(new IdentityHashMap<ShipAPI, Boolean>());

    /**
     * MagicLib subsystems on ships other people fly don't fire by their own (AI) logic here: they fire when their
     * pilot used them, which the host relays (SUBSYSTEM). As on the host for joiners' ships.
     */
    private void holdOthers() {
        if (cfg == null || !cfg.joinerSubsystems) {
            for (ShipAPI s : othersHeld) Subsystems.release(s);
            othersHeld.clear();
            return;
        }
        Set<ShipAPI> now = java.util.Collections.newSetFromMap(new IdentityHashMap<ShipAPI, Boolean>());
        for (ShipAPI s : engine.getShips()) {
            if (s == null || !s.isAlive() || !s.getCustomData().containsKey(wingman.api.WingmanAPI.REMOTE_KEY)) continue;
            Subsystems.hold(s);
            now.add(s);
        }
        for (ShipAPI s : othersHeld) if (!now.contains(s)) Subsystems.release(s);
        othersHeld.clear();
        othersHeld.addAll(now);
    }

    private int othersFired;

    /** Fire a subsystem the pilot of this copy used on the host's battle, as part of that ship's frame. */
    private void fireForOther(Puppet pp, final String cls) {
        final ShipAPI ship = pp.ship;
        if (ship == null || !ship.isAlive()) return;
        ShipAPI before = engine.getPlayerShip();
        java.util.Map<ShipAPI, java.util.Set<Object>> subsBefore = Subsystems.snapshotAll(engine);
        final boolean[] fired = new boolean[1];
        AgentGate.runAs(ship, new Runnable() { public void run() { fired[0] = Subsystems.fire(ship, cls); } });
        ShipAPI after = engine.getPlayerShip();
        if (after != before && before != null) {
            // It handed "the player" another ship (Isenoria's override, run here without the agent): that is the
            // other pilot's business. We stay where we are, and the switch-back it gave that ship goes again.
            engine.setPlayerShipExternal(before);
            lastPlayerShip = before;
            Subsystems.dropAddedSince(after, subsBefore);
        }
        if (othersFired++ < 20) Dbg.info(WingmanClientPlugin.class, "Wingman subsystems: " + cls + " used on " + ship.getHullSpec().getHullId()
                + " by its pilot" + (fired[0] ? "" : " (not ready here)"));
    }

    /** Co-op is following the host in the battle being played (for Wingman's agent, see JoinerAgentLink). */
    boolean agentLive() { return ready && !disabled && !halted && !leaving && engine == Global.getCombatEngine(); }

    /** Where the person flying this ship points, or null (for Wingman's agent). */
    float[] aimOf(ShipAPI s) {
        Puppet pp = s == null ? null : byShip.get(s);
        return pp == null ? null : aims.get(pp.netId);
    }

    private final PilotMarks marks = new PilotMarks();

    /** Who flies what, written on the ships for other mods (see WingmanAPI): the host's ship, ours, and the other joiners'. */
    private void markPilots() {
        if (lobby != null) {
            Puppet host = puppets.get(hostFlagship);
            if (host != null) marks.flown(host.ship, lobby.hostName, true);
            for (Lobby.Entry e : lobby.players) {
                Puppet pp = e.shipNetId >= 0 ? puppets.get(e.shipNetId) : null;
                if (pp != null) marks.flown(pp.ship, e.name, e.shipNetId != ownId);
            }
        }
        Puppet mine = ownId >= 0 ? puppets.get(ownId) : null;
        if (mine != null && cfg != null) marks.flown(mine.ship, cfg.playerName, false);
        marks.apply();
    }

    /** Everyone's P number and round trip for the readout (the host's is 0). */
    private java.util.Map<Integer, Integer> readoutSlots() {
        java.util.Map<Integer, Integer> m = new java.util.LinkedHashMap<Integer, Integer>();
        m.put(1, 0);
        if (lobby != null) for (Lobby.Entry e : lobby.players) m.put(e.slot, wingman.net.Pings.of(e.slot));
        return m;
    }

    /** F9 in a joiner's battle: the sync view (see drawSyncView). */
    private static final int KEY_VIZ = 67;
    private boolean vizOn;

    /**
     * The sync view: for every ship, a + where the host's newest update had it (at the update's own time), a line
     * from there to where this PC shows it, and the ship's state by colour: green, shown between two updates (as
     * it should be); yellow, guessed on past the newest update; red, guessed on for over 0.3 s; grey, the newest
     * update said nothing of it (left out, guessed right on the host's side). Top left: how far in the past ships
     * are shown, the newest update's age, updates a second and updates passed over as older than one already in.
     */
    private void drawSyncView(ViewportAPI vp) {
        if (!vizOn || vp == null || joinScreen) return;
        float sw = Global.getSettings().getScreenWidth(), sh = Global.getSettings().getScreenHeight();
        float vw = vp.getVisibleWidth(), vh = vp.getVisibleHeight();
        if (vw <= 0f || vh <= 0f) return;
        float show = showingHostTime();
        int nGreen = 0, nYellow = 0, nRed = 0, nGrey = 0;
        org.lwjgl.opengl.GL11.glPushAttrib(org.lwjgl.opengl.GL11.GL_ENABLE_BIT | org.lwjgl.opengl.GL11.GL_CURRENT_BIT
                | org.lwjgl.opengl.GL11.GL_COLOR_BUFFER_BIT | 0x00000004 /* GL_LINE_BIT */);
        try {
            org.lwjgl.opengl.GL11.glDisable(org.lwjgl.opengl.GL11.GL_TEXTURE_2D);
            org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_BLEND);
            org.lwjgl.opengl.GL11.glBlendFunc(org.lwjgl.opengl.GL11.GL_SRC_ALPHA, org.lwjgl.opengl.GL11.GL_ONE_MINUS_SRC_ALPHA);
            org.lwjgl.opengl.GL11.glLineWidth(1.5f);
            org.lwjgl.opengl.GL11.glBegin(org.lwjgl.opengl.GL11.GL_LINES);
            for (Puppet pp : puppets.values()) {
                if (pp.module || pp.ship == null || pp.track.empty() || !engine.isEntityInPlay(pp.ship) || pp.ship.isHulk()) continue;
                float newest = pp.track.newestTime(), past = show - newest;
                float r, g, b;
                if (pp.target != null && pp.target.carried) { r = 0.6f; g = 0.6f; b = 0.6f; nGrey++; }
                else if (past > 0.3f) { r = 1f; g = 0.25f; b = 0.2f; nRed++; }
                else if (past > 0.001f) { r = 1f; g = 0.85f; b = 0.2f; nYellow++; }
                else { r = 0.3f; g = 1f; b = 0.4f; nGreen++; }
                float hx = (pp.track.newestX() - vp.getLLX()) / vw * sw, hy = (pp.track.newestY() - vp.getLLY()) / vh * sh;
                float px = (pp.ship.getLocation().x - vp.getLLX()) / vw * sw, py = (pp.ship.getLocation().y - vp.getLLY()) / vh * sh;
                if ((hx < -50f || hx > sw + 50f || hy < -50f || hy > sh + 50f) && (px < -50f || px > sw + 50f || py < -50f || py > sh + 50f)) continue;
                org.lwjgl.opengl.GL11.glColor4f(r, g, b, 0.9f);
                float c = 6f;
                org.lwjgl.opengl.GL11.glVertex2f(hx - c, hy); org.lwjgl.opengl.GL11.glVertex2f(hx + c, hy);
                org.lwjgl.opengl.GL11.glVertex2f(hx, hy - c); org.lwjgl.opengl.GL11.glVertex2f(hx, hy + c);
                org.lwjgl.opengl.GL11.glColor4f(r, g, b, 0.5f);
                org.lwjgl.opengl.GL11.glVertex2f(hx, hy); org.lwjgl.opengl.GL11.glVertex2f(px, py);
            }
            org.lwjgl.opengl.GL11.glEnd();
        } finally {
            org.lwjgl.opengl.GL11.glPopAttrib();
        }
        long age = lastSnapWall == 0 ? -1 : System.currentTimeMillis() - lastSnapWall;
        long nowMs = System.currentTimeMillis();
        if (nowMs - vizDriftAt >= 1000) {
            vizDriftShare = vizDriftN == 0 ? -1f : (float) vizDriftMoved / vizDriftN;
            vizDriftShown = (float) Math.sqrt(vizDriftWorst);
            vizDriftN = 0; vizDriftMoved = 0; vizDriftWorst = 0f; vizDriftAt = nowMs;
            vizCamShown = vizCamShake; vizOwnShown = vizOwnShake; vizCamShare = vizViewFrames == 0 ? -1f : (float) vizCamShakes / vizViewFrames;
            vizCamShake = 0f; vizOwnShake = 0f; vizCamShakes = 0; vizViewFrames = 0;
            vizPartsLine = partsLine(vizParts, 1f);
            java.util.Arrays.fill(vizParts, 0L);
        }
        String[] text = {
            "SYNC VIEW (F9)   shown " + Math.round(1000f * (clock - show)) + " ms in the past   newest update " + (age < 0 ? "none" : age + " ms ago")
                    + "   pace " + Math.round(pace * 100f) + "%",
            "updates " + Math.round(vizRate) + "/s   passed over as old " + staleUpdates + "   ships: " + nGreen + " between updates, " + nYellow + " guessed on, "
                    + nRed + " guessed on long, " + nGrey + " not in the newest",
            "moved by this PC's game between frames (drawn off where Wingman put them): "
                    + (vizDriftShare < 0f ? "-" : Math.round(vizDriftShare * 100f) + "% of ships each frame, worst " + Math.round(vizDriftShown) + " units"),
            "camera shake: " + (vizCamShare < 0f ? "-" : Math.round(vizCamShare * 100f) + "% of frames over 3 units, worst " + Math.round(vizCamShown) + " units")
                    + "   own ship shake: worst " + Math.round(vizOwnShown) + " units",
            vizPartsLine,
        };
        boolean pushed = Style.push();
        try {
            float y = sh - 40f;
            for (String s : text) { Style.text(s, Style.SMALL_FONT, Style.TEXT, 12f, y, sw - 24f); y -= Style.lineHeight(Style.SMALL_FONT) + 2f; }
        } finally { Style.pop(pushed); }
    }

    /** Updates a second taken in, smoothed (for the sync view). */
    private float vizRate;
    private long vizRateAt;
    private int vizRateN;

    /**
     * Every ship flickering, standing ones too (Dec 6), points at the view itself: the camera, or our own ship it
     * follows, going to and fro from one frame to the next. Measured each drawn frame: how far the camera centre and
     * our ship moved, and how much that differs from the frame before ("shake", the second difference: steady
     * motion is none, a to-and-fro is twice its size). The timeline gets a V line a frame:
     *   V wallMs cameraX cameraY ownX ownY cameraShake ownShake
     */
    private void watchView(ViewportAPI vp) {
        if (vp == null) return;
        float cx = vp.getLLX() + vp.getVisibleWidth() / 2f, cy = vp.getLLY() + vp.getVisibleHeight() / 2f;
        ShipAPI o = engine == null ? null : engine.getPlayerShip();
        float ox = o == null ? 0f : o.getLocation().x, oy = o == null ? 0f : o.getLocation().y;
        float camShake = 0f, ownShake = 0f;
        if (viewSeen >= 2) {
            camShake = (float) Math.hypot((cx - viewCx) - (viewCx - viewCx2), (cy - viewCy) - (viewCy - viewCy2));
            ownShake = (float) Math.hypot((ox - viewOx) - (viewOx - viewOx2), (oy - viewOy) - (viewOy - viewOy2));
            if (camShake > vizCamShake) vizCamShake = camShake;
            if (ownShake > vizOwnShake) vizOwnShake = ownShake;
            if (camShake > 3f) vizCamShakes++;
            vizViewFrames++;
        }
        viewCx2 = viewCx; viewCy2 = viewCy; viewOx2 = viewOx; viewOy2 = viewOy;
        viewCx = cx; viewCy = cy; viewOx = ox; viewOy = oy;
        if (viewSeen < 2) viewSeen++;
        if (Timeline.on(this)) {
            StringBuilder b = Timeline.line().append("V ").append(System.currentTimeMillis()).append(' ');
            Timeline.num(b, cx).append(' '); Timeline.num(b, cy).append(' ');
            Timeline.num(b, ox).append(' '); Timeline.num(b, oy).append(' ');
            Timeline.num(b, camShake).append(' '); Timeline.num(b, ownShake).append('\n');
        }
    }
    private int viewSeen, vizViewFrames, vizCamShakes;
    private float viewCx, viewCy, viewCx2, viewCy2, viewOx, viewOy, viewOx2, viewOy2, vizCamShake, vizOwnShake;
    private float vizCamShown, vizOwnShown, vizCamShare = -1f;

    @Override
    public void renderInUICoords(ViewportAPI viewport) {
        if (disabled || !ready) return;
        try { if (!joinScreen) watchView(viewport); } catch (Throwable t) { /* not measured */ }
        try { drawSyncView(viewport); } catch (Throwable t) { vizOn = false; Global.getLogger(WingmanClientPlugin.class).warn("Wingman: the sync view failed; off", t); }
        if (!joinScreen && cfg != null && cfg.playerTags) { // who is flying what: the host is P1, the rest as the host numbers them
            Puppet hostShip = puppets.get(hostFlagship);
            if (hostShip != null) tags.draw(viewport, hostShip.ship, 1, cfg.playerOutlines, lobby == null ? null : lobby.hostName);
            if (lobby != null) {
                for (Lobby.Entry e : lobby.players) {
                    Puppet pp = e.shipNetId >= 0 ? puppets.get(e.shipNetId) : null;
                    if (pp != null) tags.draw(viewport, pp.ship, e.slot, cfg.playerOutlines, e.name);
                }
            }
        }
        boolean pushed = Style.push(); // our panels in the size set for them (the tags above are on the ships)
        try { panels(); } finally { Style.pop(pushed); }
    }

    private void panels() {
        if (!joinScreen && cfg != null && !"off".equals(cfg.pingReadout)) {
            try { PingReadout.draw(cfg.pingReadout, link.rttMs(), link.worstRecentMs(), readoutSlots()); } catch (Throwable t) { /* a readout is not worth a failure */ }
        }
        List<String> lines = new ArrayList<String>();
        List<Color> colors = new ArrayList<Color>();
        if (joinScreen) {
            boolean busy = link.getState() == ClientLink.State.CONNECTING;
            Panel.Doc d = new Panel.Doc("JOIN A CO-OP GAME").keys(JoinForm.FOOTER);
            d.section("The host");
            form.doc(d, busy);
            panel.render(d);
            return;
        }
        if (settings.open) {
            try {
                panel.render(settings.doc());
            } catch (Throwable t) {
                settings.open = false;
                Global.getLogger(Panel.class).error("Wingman: the settings page could not be shown and was closed", t);
            }
            return;
        }
        if (alertTitle != null) { // clickable too: its buttons do what the keys do
            Panel.Doc d = new Panel.Doc(alertTitle).keys(alertAction == 0 ? "Enter: dismiss"
                    : alertAction == 1 ? "Enter: leave the battle     Backspace: stay"
                    : alertAction == 3 ? "Enter: keep waiting     Ctrl+Enter: leave the battle"
                    : "Enter: leave and rejoin with the right map     Backspace: stay");
            for (String line : lines) d.line(line, Panel.TEXT);
            for (String line : alertLines) d.line(line, Panel.WARN);
            if (alertAction == 0) d.buttons(Panel.Doc.button("OK", 28, Panel.GOOD));
            else if (alertAction == 1) d.buttons(Panel.Doc.button("LEAVE THE BATTLE", 28, Panel.WARN), Panel.Doc.button("STAY", 14, Panel.TEXT));
            else if (alertAction == 3) d.buttons(Panel.Doc.button("KEEP WAITING", 28, Panel.GOOD), Panel.Doc.button("LEAVE THE BATTLE", CTRL_ENTER, Panel.WARN));
            else d.buttons(Panel.Doc.button("LEAVE AND REJOIN", 28, Panel.WARN), Panel.Doc.button("STAY", 14, Panel.TEXT));
            panel.mouse = true;
            try { panel.render(d); } finally { panel.mouse = false; }
            return;
        }
        if (retreatOffered && (lobby == null || !lobby.readyCheck)) {
            float w = 330f;
            panel.button((Style.sw() - w) / 2f, 150f, w, 46f, "RETREAT", "Enter: leave the battle with this ship", false);
        }
        if (hostPaused && (lobby == null || !lobby.readyCheck)) {
            panel.banner("PAUSED", "The host has paused the battle.", Panel.WARN);
        }
        if (lobby == null || !lobby.readyCheck) return;
        int built = builtShips();
        boolean synced = built + skippedShips >= lobby.expected && lobby.expected > 0;
        int stage = stage();
        lines.add(lobby.hostName + " (host):  " + lobby.expected + " ships in the battle");
        colors.add(Panel.TEXT);
        for (Lobby.Entry e : lobby.players) {
            lines.add(lobby.describe(e));
            boolean chose = !e.ship.isEmpty() || e.watching;
            colors.add(!lobby.isSynced(e) ? Panel.WARN : e.skipped > 0 ? Panel.BAD : !chose ? Panel.WARN : e.ready ? Panel.GOOD : Panel.TEXT);
        }
        lines.add("");
        colors.add(Panel.DIM);
        if (stage == 1) {
            // Stage 1: choose a ship (or to watch), before the battle starts.
            String[] pick = JoinSetup.lobbyPick;
            if (pick != null) {
                boolean here = lobbyPickHere() != null;
                lines.add("Your pick from the lobby: " + (pick[0].isEmpty() ? pick[1] : pick[0] + ", " + pick[1])
                        + (here ? (ownId >= 0 ? "" : "  (the host is seating you in it)") : "  (not in this battle: choose another)"));
                colors.add(here ? Panel.GOOD : Panel.WARN);
            }
            if (!synced) {
                lines.add("Loading the battle: " + built + "/" + lobby.expected + " ships...");
                colors.add(Panel.WARN);
            } else {
                try {
                    List<Puppet> ships = pickable();
                    if (!ships.isEmpty()) {
                        int at = 0;
                        for (int i = 0; i < ships.size(); i++) if (ships.get(i).netId == pickId) at = i;
                        pickId = ships.get(at).netId;
                        int from = Math.max(0, Math.min(at - 4, ships.size() - 9)), to = Math.min(ships.size(), from + 9);
                        for (int i = from; i < to; i++) {
                            Puppet pp = ships.get(i);
                            String why = pp.netId == ownId ? "YOURS" : cannotFly(pp);
                            String name = pp.ship.getName() == null ? "" : pp.ship.getName() + ",  ";
                            lines.add((i == at ? ">  " : "    ") + name + pp.ship.getHullSpec().getHullName() + "  ("
                                    + String.valueOf(pp.ship.getHullSize()).toLowerCase().replace('_', ' ') + ")" + (why == null ? "" : "     [" + why + "]"));
                            colors.add(pp.netId == ownId ? Panel.GOOD : why != null ? Panel.DIM : i == at ? Panel.TEXT : Panel.TEXT);
                        }
                        if (ships.size() > 9) { lines.add("    ..." + (at + 1) + " of " + ships.size()); colors.add(Panel.DIM); }
                    } else {
                        lines.add("No ship of the host's side is free to fly. W: watch the battle without one.");
                        colors.add(Panel.WARN);
                    }
                } catch (Throwable t) { /* the list is a convenience: Transfer Command still works */ }
                if (!pickNote.isEmpty()) { lines.add(pickNote); colors.add(Panel.WARN); }
            }
            String footer = !synced ? "Choose a ship once the battle has loaded."
                    : "Up: previous     Down: next     Enter: take this ship     W: watch without a ship" + (ownId >= 0 ? "     (Enter on yours: keep it)" : "");
            panel.mouse = true; // (the battle hasn't started: the hints take clicks)
            try { panel.render("1 / 2   CHOOSE YOUR SHIP", lines, colors, footer); } finally { panel.mouse = false; }
            return;
        }
        // Stage 2: the ready check.
        Puppet mine = ownId >= 0 ? puppets.get(ownId) : null;
        if (mine != null) {
            String name = mine.ship.getName() == null ? "" : mine.ship.getName() + ",  ";
            lines.add("You fly:  " + name + mine.ship.getHullSpec().getHullName() + "  (" + String.valueOf(mine.ship.getHullSize()).toLowerCase().replace('_', ' ') + ")");
            colors.add(Panel.GOOD);
        } else {
            lines.add("You watch this battle without a ship. Transfer Command still takes one during the battle.");
            colors.add(Panel.TEXT);
        }
        String footer;
        String back = "     Backspace: change ship";
        if (!synced) {
            footer = "Loading the battle: " + built + "/" + lobby.expected + " ships..." + back;
        } else if (skippedShips > 0 && !iAmReady) {
            footer = skippedShips + " ships are missing on your side (mods differ from the host).     Enter: ready anyway" + back;
        } else if (!iAmReady) {
            footer = "Enter: ready" + back;
        } else {
            footer = "You are ready. Waiting for the host to start.     Enter: not ready" + back;
        }
        panel.mouse = true;
        try { panel.render("2 / 2   READY CHECK", lines, colors, footer); } finally { panel.mouse = false; }
    }

    /** The host's battle is paused (as of the last update): shown in large letters, since only the host can unpause. */
    private boolean hostPaused;

    /** Put the player back in the invisible stand-in ship. */
    private void toPlaceholder() {
        if (engine.getPlayerShip() != placeholder) engine.setPlayerShipExternal(placeholder);
    }

    /** Modules whose ship has not been described yet (the host always describes the modules first). */
    private final Map<Integer, ShipSpawn> heldModules = new java.util.LinkedHashMap<Integer, ShipSpawn>();
    private float heldSince;
    private int modulesShown, dronesShown;

    private boolean builtNow;

    private void spawn(ShipSpawn sp) {
        if (puppets.containsKey(sp.netId)) return;
        if (sp.kind == ShipSpawn.MODULE) {
            if (heldModules.isEmpty()) heldSince = clock;
            heldModules.put(sp.netId, sp);
            return;
        }
        boolean isFighter = !sp.wingId.isEmpty();
        ShipAPI ship = null;
        if (isFighter && fighterCount() >= MAX_FIGHTERS) {
            // Guard rail: more fighters than any real battle has. Whatever is making them on the host is not
            // going to bury this PC as well.
            if (capDrops++ == 0) Global.getLogger(WingmanClientPlugin.class).warn("Wingman guard: over " + MAX_FIGHTERS + " fighters; further ones are not shown");
        } else {
            ship = isFighter ? null : takeLocalShip(sp);
            if (ship == null) {
                try {
                    ship = isFighter ? spawnFighter(sp) : spawnShip(sp);
                } catch (RuntimeException e) {
                    // A mod's script failed while the ship was being built here (a hullmod reading something a
                    // joiner's game lacks). It is counted as a ship we can't show, like an unknown hull, so the
                    // battle check doesn't ask the host for everything again and again over it.
                    if (spawnErrors.add(sp.hullId)) {
                        Global.getLogger(WingmanClientPlugin.class).warn("Wingman: a mod's script failed while a " + sp.hullId
                                + " was being built on this PC; that ship is not shown here", e);
                    }
                    ship = null;
                }
                if (ship != null && !isFighter && sp.kind == ShipSpawn.SHIP && sp.moduleIds.isEmpty()) builtNow = true;
            }
        }
        if (ship == null) {
            if (!isFighter) skippedShips++;
            skippedIds.put(sp.netId, isFighter);
            for (Integer moduleId : sp.moduleIds) giveUpModule(moduleId); // no ship, so no modules either
            return;
        }
        Puppet made = register(sp, ship);
        if (builtNow) {
            freshlyBuilt.put(made, clock);
            builtNow = false;
        }
        if (sp.kind == ShipSpawn.DRONE) {
            made.drone = true;
            dronesShown++;
            try { ship.setCollisionClass(CollisionClass.FIGHTER); } catch (Throwable t) { /* it may bump its own ship */ }
        }
        // The modules the game built along with it are now matched, slot by slot, to the host's.
        if (!sp.moduleIds.isEmpty()) {
            List<ShipAPI> parts = null;
            try { parts = ship.getChildModulesCopy(); } catch (Throwable t) { /* none */ }
            for (Integer moduleId : sp.moduleIds) {
                ShipSpawn part = heldModules.remove(moduleId);
                if (part == null) continue;
                ShipAPI found = null;
                for (int i = 0; parts != null && i < parts.size(); i++) {
                    ShipAPI c = parts.get(i);
                    try {
                        if (!byShip.containsKey(c) && c.getStationSlot() != null && part.slotId.equals(c.getStationSlot().getId())) { found = c; break; }
                    } catch (Throwable t) { /* not this one */ }
                }
                if (found == null) {
                    skippedShips++;
                    skippedIds.put(moduleId, false);
                    reportMissing("module", part.hullId);
                    continue;
                }
                Puppet mp = register(part, found);
                mp.module = true;
                neverDetach(found);
                modulesShown++;
            }
        }
    }

    /**
     * A copy's section never comes off its ship by this game's own dice: half the time a dying section does, and an
     * armed one takes the bare plates touching it along (cut loose, then killed; here only cut loose, as our guard
     * stops the killing: they floated off undamaged). The host's dice decide, see Msg.MODULE_LOOSE.
     */
    private static void neverDetach(ShipAPI section) {
        try {
            section.getMutableStats().getDynamic().getStat(com.fs.starfarer.api.impl.campaign.ids.Stats.MODULE_DETACH_CHANCE_MULT).modifyMult(NO_DAMAGE, 0f);
        } catch (Throwable t) { /* it may come off by itself */ }
    }

    private void giveUpModule(int moduleId) {
        if (heldModules.remove(moduleId) == null) return;
        skippedShips++;
        skippedIds.put(moduleId, false);
    }

    /** Make a ship in this battle the stand-in for one of the host's: inert, unhurtable, and on our books. */
    private Puppet register(ShipSpawn sp, ShipAPI ship) {
        ShipIds.give(ship, sp.shipId); // before its scripts' first frame, so keys they make from it are the host's
        ship.setShipAI(new PuppetAI());
        makeInvulnerable(ship);
        HullGuard guard = new HullGuard();
        try { ship.addListener(guard); } catch (Throwable t) { /* the damage cut above still applies */ }
        setSide(ship, sp.owner);
        float cr = !sp.wingId.isEmpty() && sp.cr <= 0.01f ? 0.7f : sp.cr; // (a fighter with no figure of its own: see apply)
        ship.setCRAtDeployment(cr);
        ship.setCurrentCR(cr);

        Puppet pp = new Puppet();
        pp.netId = sp.netId;
        pp.owner = sp.owner;
        pp.info = sp;
        pp.guard = guard;
        pp.fighter = !sp.wingId.isEmpty();
        pp.ship = ship;
        Map<String, WeaponAPI> bySlot = new HashMap<String, WeaponAPI>();
        for (WeaponAPI w : ship.getAllWeapons()) {
            if (w.getSlot() != null) bySlot.put(w.getSlot().getId(), w);
        }
        pp.weapons = new WeaponAPI[sp.weaponOrder.size()];
        for (int i = 0; i < pp.weapons.length; i++) pp.weapons[i] = bySlot.get(sp.weaponOrder.get(i));

        // Numbers check: with the same hull, hullmods and officer the ship should come out the same as the host's.
        // If it doesn't, something still differs (fleet-wide skills, a mod's own script). Max flux is corrected
        // on the spot because the flux bar is drawn against it; the rest is reported in the log.
        if (!pp.fighter && sp.maxFlux > 0f) {
            try {
                float flux = ship.getMaxFlux(), hull = ship.getMaxHitpoints(), speed = ship.getMaxSpeed();
                // Top speed is reported but not judged: it moves with the zero-flux boost and ship systems.
                boolean off = Math.abs(flux - sp.maxFlux) > sp.maxFlux * 0.01f || Math.abs(hull - sp.maxHull) > sp.maxHull * 0.01f;
                if (off) {
                    Dbg.info(WingmanClientPlugin.class, "Wingman stats: " + describe(pp) + " (" + sp.hullId + ") host/here: max flux "
                            + Math.round(sp.maxFlux) + "/" + Math.round(flux) + ", max hull " + Math.round(sp.maxHull) + "/" + Math.round(hull)
                            + ", top speed " + Math.round(sp.maxSpeed) + "/" + Math.round(speed));
                }
                if (Math.abs(flux - sp.maxFlux) > 1f) ship.getMutableStats().getFluxCapacity().modifyFlat("wingman_match", sp.maxFlux - flux);
            } catch (Throwable t) { /* diagnostics only */ }
        }

        // Loadout check: say so in the log if our copy ended up with different weapons from the host's ship.
        if (!pp.fighter) {
            int differ = 0;
            StringBuilder detail = new StringBuilder();
            for (int i = 0; i < sp.weaponOrder.size() && i < sp.weaponOrderIds.size(); i++) {
                String slot = sp.weaponOrder.get(i), want = sp.weaponOrderIds.get(i);
                if (slot.isEmpty()) continue;
                WeaponAPI have = bySlot.get(slot);
                String haveId = have == null ? "nothing" : have.getId();
                if (want.equals(haveId) || (want.isEmpty() && have == null)) continue;
                differ++;
                if (differ <= 6) detail.append(differ == 1 ? "" : "; ").append("slot ").append(slot).append(": host ")
                        .append(want.isEmpty() ? "nothing" : want).append(", here ").append(haveId);
            }
            if (differ > 0) {
                Dbg.info(WingmanClientPlugin.class, "Wingman loadout: " + describe(pp) + " (" + sp.hullId + ") differs from the host's in "
                        + differ + " weapon slot(s): " + detail);
            }
        }
        Map<Integer, Float> waiting = pendingMore.remove(sp.netId);
        if (waiting != null) { pp.hostMore = waiting; pp.statsDue = true; }
        puppets.put(sp.netId, pp);
        byShip.put(ship, pp);
        return pp;
    }

    private int fighterCount() {
        int n = 0;
        for (Puppet pp : puppets.values()) if (pp.fighter) n++;
        return n;
    }

    private void reportMissing(String what, String id) {
        if (missing.contains(id)) return;
        missing.add(id);
        Ui.say(engine, "Co-op: you don't have the " + what + " '" + id + "' (different mods than the host?). "
                + "It will be invisible.");
    }

    /** The loadout of one of the host's ships (or of a module of one), rebuilt from its description. */
    private ShipVariantAPI buildVariant(ShipSpawn sp) {
        ShipHullSpecAPI spec;
        try {
            spec = Global.getSettings().getHullSpec(sp.hullId);
        } catch (Throwable t) {
            spec = null;
        }
        if (spec == null) { reportMissing("ship", sp.hullId); return null; }
        ShipVariantAPI v = Global.getSettings().createEmptyVariant("wingman_" + sp.netId, spec);
        v.setNumFluxVents(sp.vents);
        v.setNumFluxCapacitors(sp.caps);
        // The variant's tags, which hullmods and skills test (UAF's mimics: "uaf_mimic_ship").
        for (String tag : sp.variantTags) { try { v.addTag(tag); } catch (Throwable t) { /* that one is left out */ } }
        // Hullmods, each added the way the host has it: built in with a story point (which gives its bonus),
        // permanent, or ordinary. Their effects then come from the hullmods' own scripts, the same as on the host.
        for (String mod : sp.hullMods) {
            try {
                if (Global.getSettings().getHullModSpec(mod) == null) continue;
                if (sp.sMods.contains(mod)) v.addPermaMod(mod, true);
                else if (sp.permaMods.contains(mod)) v.addPermaMod(mod);
                else v.addMod(mod);
            } catch (Throwable t) { /* hullmod from a mod we don't have */ }
        }
        try {
            for (String mod : sp.sModdedBuiltIns) v.getSModdedBuiltIns().add(mod);
            for (String mod : sp.suppressedMods) v.addSuppressedMod(mod);
        } catch (Throwable t) { /* extras only */ }
        for (int i = 0; i < sp.weaponSlots.size() && i < sp.weaponIds.size(); i++) {
            try {
                if (Global.getSettings().getWeaponSpec(sp.weaponIds.get(i)) != null && hasSlot(v, sp.weaponSlots.get(i), sp.hullId, sp.weaponIds.get(i))) {
                    v.addWeapon(sp.weaponSlots.get(i), sp.weaponIds.get(i));
                }
            } catch (Throwable t) { /* weapon from a mod we don't have */ }
        }
        // Everything else the host's ship carries. Some weapons aren't "fitted" in the usual sense: a hullmod or
        // a script puts them into a built-in or special slot when the ship is made (a mod's swappable main gun,
        // for instance). Whatever the reason, if the host has a weapon in a slot and our copy doesn't have
        // the same one there, put it there.
        for (int i = 0; i < sp.weaponOrder.size() && i < sp.weaponOrderIds.size(); i++) {
            String slot = sp.weaponOrder.get(i), id = sp.weaponOrderIds.get(i);
            if (slot.isEmpty() || id.isEmpty()) continue;
            try {
                if (id.equals(v.getWeaponId(slot))) continue;
                if (Global.getSettings().getWeaponSpec(id) == null || !hasSlot(v, slot, sp.hullId, id)) continue;
                v.clearSlot(slot);
                v.addWeapon(slot, id);
            } catch (Throwable t) { /* reported by the loadout check after the ship is built */ }
        }

        // Fighter wings, so our copy of a carrier has its fighter controls. The fighters themselves come from
        // the host; anything this copy launches is removed, and its bays are slowed to a crawl.
        try {
            for (int i = 0; i < sp.wings.size(); i++) {
                String wing = sp.wings.get(i);
                if (!wing.isEmpty() && Global.getSettings().getFighterWingSpec(wing) != null) v.setWingId(i, wing);
            }
        } catch (Throwable t) { /* a carrier without fighter controls still flies */ }
        try {
            if (sp.groups.isEmpty()) {
                v.autoGenerateWeaponGroups();
            } else {
                v.getWeaponGroups().clear();
                for (ShipSpawn.Group g : sp.groups) {
                    WeaponGroupSpec group = new WeaponGroupSpec(WeaponGroupType.valueOf(g.type));
                    group.setAutofireOnByDefault(g.autofire);
                    for (String slot : g.slots) group.addSlot(slot);
                    v.addWeaponGroup(group);
                }
            }
        } catch (Throwable t) {
            Global.getLogger(WingmanClientPlugin.class).warn("Wingman: could not copy weapon groups for " + sp.hullId, t);
        }

        return v;
    }

    private ShipAPI spawnShip(ShipSpawn sp) {
        ShipVariantAPI v = buildVariant(sp);
        if (v == null) return null;
        // A multi-part ship: its modules were described just before it. Each goes into its slot now, so the
        // game builds the whole ship in one piece, as it does on the host.
        for (Integer moduleId : sp.moduleIds) {
            ShipSpawn part = heldModules.get(moduleId);
            if (part == null || part.slotId.isEmpty()) continue;
            try {
                ShipVariantAPI pv = buildVariant(part);
                if (pv != null) v.setModuleVariant(part.slotId, pv);
            } catch (Throwable t) { /* the ship is built without that module; it is then counted as missing */ }
        }

        FleetMemberAPI member = Global.getFactory().createFleetMember(FleetMemberType.SHIP, v);
        if (!sp.name.isEmpty()) member.setShipName(sp.name);
        // A ship with no crew counts as 0% combat readiness whatever else is set, so crew it first.
        member.getCrewComposition().setCrew(member.getNeededCrew());
        member.getRepairTracker().setCR(sp.cr);
        member.setOwner(sp.owner);
        // The officer and their skills, which are a large part of what a ship's numbers end up as.
        if (sp.hasCaptain) {
            try {
                member.setCaptain(officerOf(sp));
            } catch (Throwable t) {
                Global.getLogger(WingmanClientPlugin.class).warn("Wingman: could not recreate the officer for " + sp.hullId, t);
            }
        } // a new fleet member defaults to the player's side whichever fleet spawns it
        if (!sp.memberId.isEmpty()) { try { member.setId(sp.memberId); } catch (Throwable t) { /* its own id */ } }
        // The ship's own fleet as the host has it (faction, flags, commander), if the host described it;
        // otherwise a commander with its fleet's skills and its side's stand-in fleet, as before.
        com.fs.starfarer.api.campaign.CampaignFleetAPI home = cfg != null && !cfg.campaignStandIn ? null : CampaignStandIn.fleetByKey(sp.fleetKey);
        boolean housed = false;
        if (home != null) {
            try {
                CampaignStandIn.dropMember(home, sp.memberId);
                home.getFleetData().addFleetMember(member);
                member.setOwner(sp.owner);
                PersonAPI boss = home.getCommander();
                if (boss != null && !boss.isDefault()) member.setFleetCommanderForStats(boss, home.getFleetData());
                else underCommander(member, sp);
                housed = true;
            } catch (Throwable t) {
                Global.getLogger(WingmanClientPlugin.class).warn("Wingman: could not put " + sp.hullId + " in its fleet's stand-in", t);
            }
        }
        if (!housed) {
            underCommander(member, sp);
            CampaignStandIn.enlist(member, sp.owner); // a fleet of its own side, for scripts that ask
        }
        ShipMasteryBridge.track(member); // (in its fleet now: the commander whose masteries apply is known)
        CombatFleetManagerAPI fm = engine.getFleetManager(sp.owner);
        if (sp.ally) { try { member.setAlly(true); } catch (Throwable t) { /* shown as the player's */ } }
        fm.setSuppressDeploymentMessages(true);
        ShipAPI ship = fm.spawnFleetMember(member, new Vector2f(sp.x, sp.y), sp.facing, 0f);
        fm.setSuppressDeploymentMessages(false);
        // An allied ship (another fleet on the player's side) is marked so, as on the host: the game shows it as an
        // ally, and it can't be taken over (the host refuses that too).
        if (sp.ally && ship != null) { try { ship.setAlly(true); } catch (Throwable t) { /* shown as the player's */ } }
        applyHullSize(ship, sp.hullSize); // a size a mod gave it in battle on the host (ShipAPI.setHullSize, 0.98.5a)
        // Arma Armatura sends a strikecraft that needs repairs to a carrier by itself. Here that is the host's
        // decision (a LANDING message says when): its own off switch is set for good on every copy.
        try { if (ship != null) ship.getCustomData().put(WingmanHostPlugin.ARMAA_NO_REFIT, 1e9f); } catch (Throwable t) { /* no such mod: nothing to do */ }
        return ship;
    }

    /** A ship's hull size set as on the host, if a mod changed it there (setHullSize is new in 0.98.5a). */
    private static void applyHullSize(ShipAPI ship, int ordinal) {
        if (ship == null || ordinal < 0 || ordinal >= ShipAPI.HullSize.values().length) return;
        try {
            ShipAPI.HullSize want = ShipAPI.HullSize.values()[ordinal];
            if (ship.getHullSize() != want) ship.setHullSize(want);
        } catch (Throwable t) { /* shown at its hull's size */ }
    }

    /**
     * The game can only create fighters a whole wing at a time. We spawn a wing, keep its leader as the puppet
     * for this one fighter and clear the rest away. The fighter is then moved into one shared wing with the
     * other fighters that fly together on the host, so a wing here has the same members as the wing there.
     */
    /** The officer the host's ship has, made afresh here with the same name, face and skills. */
    private static PersonAPI officerOf(ShipSpawn sp) {
        PersonAPI captain = Global.getFactory().createPerson();
        captain.setName(new FullName(sp.captainFirst, sp.captainLast, FullName.Gender.ANY));
        if (!sp.captainPortrait.isEmpty()) captain.setPortraitSprite(sp.captainPortrait);
        if (!sp.captainAiCore.isEmpty()) captain.setAICoreId(sp.captainAiCore);
        captain.getStats().setLevel(sp.captainLevel);
        for (int i = 0; i < sp.skillIds.size(); i++) {
            try {
                if (Global.getSettings().getSkillSpec(sp.skillIds.get(i)) == null) continue;
                captain.getStats().setSkillLevel(sp.skillIds.get(i), sp.skillLevels.get(i));
            } catch (Throwable t) { /* skill from a mod we don't have */ }
        }
        // Who they are, for scripts that ask: id ("is this captain Sirius?"), faction, rank, personality, tags, memory.
        if (sp.captain != null) CampaignStandIn.fillPerson(captain, sp.captain, false);
        return captain;
    }

    /** Stand-ins for the host's fleet commanders, one per distinct set of skills. */
    private final Map<String, PersonAPI> commanders = new HashMap<String, PersonAPI>();
    private int commandersFailed, underCommand, officeredFighters;

    /**
     * Put the ship under a commander with the fleet-wide skills its fleet's commander has on the host, so
     * that those skills act on this copy as they do on the real ship. Must be done before the ship is made.
     */
    private void underCommander(FleetMemberAPI member, ShipSpawn sp) {
        if (sp.fleetSkillIds.isEmpty()) return;
        try {
            StringBuilder key = new StringBuilder();
            for (int i = 0; i < sp.fleetSkillIds.size(); i++) key.append(sp.fleetSkillIds.get(i)).append('=').append(sp.fleetSkillLevels.get(i)).append(';');
            PersonAPI commander = commanders.get(key.toString());
            if (commander == null) {
                commander = Global.getFactory().createPerson();
                for (int i = 0; i < sp.fleetSkillIds.size(); i++) {
                    try {
                        if (Global.getSettings().getSkillSpec(sp.fleetSkillIds.get(i)) == null) continue;
                        commander.getStats().setSkillLevel(sp.fleetSkillIds.get(i), sp.fleetSkillLevels.get(i));
                    } catch (Throwable t) { /* skill from a mod we don't have */ }
                }
                if (commanders.size() > 50) commanders.clear();
                commanders.put(key.toString(), commander);
                Dbg.info(WingmanClientPlugin.class, "Wingman skills: a fleet commander with " + sp.fleetSkillIds.size() + " skills stands over ships here as on the host: " + sp.fleetSkillIds);
            }
            member.setFleetCommanderForStats(commander, null);
            underCommand++;
        } catch (Throwable t) {
            if (commandersFailed++ == 0) Global.getLogger(WingmanClientPlugin.class).warn("Wingman: could not give " + sp.hullId
                    + " its fleet commander's skills; its stats are still corrected to the host's", t);
        }
    }

    private ShipAPI spawnFighter(ShipSpawn sp) {
        try {
            if (Global.getSettings().getFighterWingSpec(sp.wingId) == null) throw new IllegalStateException();
        } catch (Throwable t) {
            reportMissing("fighter wing", sp.wingId);
            return null;
        }
        CombatFleetManagerAPI fm = engine.getFleetManager(sp.owner);
        // The wing is asked for as a wing, in so many words. The game's shortcut (spawnShipOrWing) decides
        // "wing or ship?" by whether the name ends in "_wing". Vanilla wings do; many mod wings don't
        // ("uaf_wing_ai_naga"), and those were built as whatever ship the game made of the name instead.
        ShipAPI leader = null;
        PersonAPI officer = null;
        fm.setSuppressDeploymentMessages(true);
        try {
            FleetMemberAPI member = Global.getFactory().createFleetMember(FleetMemberType.FIGHTER_WING, sp.wingId);
            member.setOwner(sp.owner);
            // The wing's launch readiness comes from this record. Left at nothing, the game counts its fighters as
            // "not combat-ready" and locks the controls of one a player flies (Isenoria's Manual Override).
            // (at least 70%: the host's figure for a fighter can be low or nothing, and this one is fixed for good)
            try { member.getRepairTracker().setCR(Math.max(0.7f, sp.cr)); } catch (Throwable t) { /* as the game made it */ }
            underCommander(member, sp);
            // A fighter with an officer of its own (some mods make them): the officer goes aboard, so their
            // skills act here and their face shows when the fighter is looked at.
            if (sp.hasCaptain) {
                try { officer = officerOf(sp); member.setCaptain(officer); }
                catch (Throwable t) { /* tried again on the fighter itself below */ }
            }
            leader = fm.spawnFleetMember(member, new Vector2f(sp.x, sp.y), sp.facing, 0f);
        } catch (Throwable t) {
            if (!missing.contains("wingfail:" + sp.wingId)) {
                missing.add("wingfail:" + sp.wingId);
                Global.getLogger(WingmanClientPlugin.class).warn("Wingman: the game could not create fighter wing '" + sp.wingId + "'", t);
            }
        }
        fm.setSuppressDeploymentMessages(false);
        if (leader == null) return null;
        // Check that what came out really is this fighter, and say so in the log once per wing type.
        String got = leader.getHullSpec() == null ? "?" : leader.getHullSpec().getHullId();
        boolean right = leader.isFighter() && leader.getWing() != null && (sp.hullId.isEmpty() || sp.hullId.equals(got));
        if (!missing.contains("wingseen:" + sp.wingId)) {
            missing.add("wingseen:" + sp.wingId);
            Dbg.info(WingmanClientPlugin.class, "Wingman fighters: wing '" + sp.wingId + "' is hull '" + sp.hullId + "' on the host, built here as '"
                    + got + "' (" + (right ? "match" : "WRONG, not shown") + ")");
        }
        if (!right) {
            try {
                leader.setShipAI(new PuppetAI());
                if (leader.getWing() != null) {
                    for (ShipAPI m : new ArrayList<ShipAPI>(leader.getWing().getWingMembers())) {
                        m.setShipAI(new PuppetAI());
                        engine.removeEntity(m);
                    }
                    fm.removeDeployed(leader.getWing(), false);
                } else {
                    fm.removeDeployed(leader, false);
                }
                engine.removeEntity(leader);
            } catch (Throwable t) { /* best effort */ }
            reportMissing("fighter", sp.wingId);
            return null;
        }
        // The rest of the wing must be made harmless at once, not on the next frame. Each wingman's own AI
        // steers by asking the wing leader's AI where to fly; our leader is a puppet with no such AI, and a
        // wingman left running for even one frame crashes the game when it asks.
        leader.setShipAI(new PuppetAI());
        try {
            FighterWingAPI wing = leader.getWing();
            if (wing != null) {
                for (ShipAPI m : new ArrayList<ShipAPI>(wing.getWingMembers())) {
                    if (m == leader) continue;
                    m.setShipAI(new PuppetAI());
                    try { wing.removeMember(m); } catch (Throwable t) { /* still inert and about to be removed */ }
                    engine.removeEntity(m);
                }
            }
        } catch (Throwable t) {
            Global.getLogger(WingmanClientPlugin.class).warn("Wingman: could not clear spare wing members for " + sp.wingId, t);
        }
        joinHostWing(leader, sp, fm);
        if (sp.hasCaptain) {
            try {
                if (officer == null) officer = officerOf(sp);
                if (leader.getCaptain() != officer) leader.setCaptain(officer);
                officeredFighters++;
            } catch (Throwable t) {
                Global.getLogger(WingmanClientPlugin.class).warn("Wingman: could not put the officer aboard fighter " + sp.wingId, t);
            }
        }
        return leader;
    }

    /**
     * Put a freshly made fighter into the wing it belongs to on the host. Every member of such a wing is a
     * puppet, so nothing in it ever runs the game's own fighter AI. The one-fighter wing it was created in is
     * emptied and struck from the fleet's deployed list (the game's own swarm launcher does exactly this);
     * left behind, each would linger as a phantom deployed wing.
     */
    private void joinHostWing(ShipAPI fighter, ShipSpawn sp, CombatFleetManagerAPI fm) {
        if (wingsBroken || sp.wingNet < 0) return;
        try {
            FighterWingAPI own = fighter.getWing();
            if (own == null) return;
            FighterWingAPI group = hostWings.get(sp.wingNet);
            if (group != null) { // only join a wing that still has a living member; otherwise start it afresh
                boolean alive = false;
                for (ShipAPI m : group.getWingMembers()) {
                    if (m != null && byShip.containsKey(m) && m.isAlive() && !m.isHulk()) { alive = true; break; }
                }
                if (!alive) {
                    // The wing it replaces goes from the fleet's deployed list: left there, still naming the carrier
                    // as its own, it showed in the carrier's fighter panel beside the new one, a group twice over.
                    if (group != own) {
                        try { fm.removeDeployed(group, false); } catch (Throwable t) { /* it stays listed */ }
                    }
                    group = null;
                }
            }
            if (group == null || group == own) {
                hostWings.put(sp.wingNet, own);
                Puppet carrier = sp.carrierId < 0 ? null : puppets.get(sp.carrierId);
                // The wing's source ship, as on the host, whether or not it has a hangar: fighters a weapon launches
                // have none (Secrets of the Frontier's drone launchers set the firing ship), and scripts ask every
                // wing of theirs for it without checking (SotF's findAlliedWing: the game closed on a joiner).
                if (carrier != null) {
                    try { if (own.getSourceShip() == null) own.setSourceShip(carrier.ship); } catch (Throwable t) { /* left without */ }
                }
                if (carrier != null && cfg != null && cfg.fighterHangars) BayLink.attach(carrier.ship, sp.bay, own, fighter, fm);
                if (hostWings.size() > 400) { // long battle: forget wings that have no fighters left
                    for (Iterator<FighterWingAPI> it = hostWings.values().iterator(); it.hasNext();) {
                        FighterWingAPI w = it.next();
                        if (w != own && w.getWingMembers().isEmpty()) it.remove();
                    }
                }
                return;
            }
            own.removeMember(fighter);
            fm.removeDeployed(own, false);
            fighter.setWing(group);
            standInRelieved(group);
            group.addMember(fighter);
        } catch (Throwable t) {
            wingsBroken = true;
            Global.getLogger(WingmanClientPlugin.class).warn("Wingman: grouping fighters into the host's wings failed; "
                    + "from here on each fighter is shown as a wing of its own", t);
        }
    }

    /**
     * Ships the host has just reported destroyed or gone. A ship can die a moment after launching, and the
     * word that it is gone can overtake its last missiles; those still need to name it as their launcher.
     */
    private final Map<Integer, Puppet> departed = new java.util.LinkedHashMap<Integer, Puppet>();
    private int standIns, wrongLaunchers;
    /** Refreshes of the whole battle in which we stayed in our ship (see RESET). */
    private int refreshesKept;

    private static String caughtLine() {
        String c = AgentGate.caughtSummary();
        return c.isEmpty() ? "" : "; mods' scripts caught failing here (the agent): " + c;
    }

    /** The ship's weapon of this name, if it has one. */
    private static WeaponAPI named(ShipAPI ship, String weaponId) {
        if (ship == null || weaponId == null) return null;
        try {
            for (WeaponAPI w : ship.getAllWeapons()) if (weaponId.equals(w.getId())) return w;
        } catch (Throwable t) { /* none, then */ }
        return null;
    }

    /** The ship that launched a missile: on the field, or gone within the last twenty seconds. */
    private Puppet launcherShip(int netId) {
        Puppet pp = puppets.get(netId);
        if (pp != null) return pp;
        pp = departed.get(netId);
        if (pp == null) return null;
        if (clock - pp.goneAt > 20f) { departed.remove(netId); return null; }
        return pp;
    }

    /** A missile the host has launched that has no counterpart on this side yet. */
    private static final class PendingMissile {
        int id, sourceId, weaponIndex, owner, wantTarget = -2;
        String weaponId, projId;
        boolean scripted;
        boolean standIn; // built with a borrowed launcher because its own is not on our side
        boolean wrongLauncher; // and that launcher is not even the same weapon (none of that name anywhere here)
        float x, y, facing, vx, vy, at;
        float flown, maxFlight, arming = -1f; // the host's lifetime numbers for it
    }
    private final List<PendingMissile> pending = new ArrayList<PendingMissile>();
    /** Missiles this game made by itself (a weapon fired, a script released a stage), and when each was first seen. */
    private final Map<MissileAPI, Float> localMissiles = new IdentityHashMap<MissileAPI, Float>();
    private int adopted, builtHere, swapped;
    /** Locally made missiles not yet paired with the host's: the collision class each had before it was switched off. */
    private final Map<MissileAPI, CollisionClass> untouchable = new IdentityHashMap<MissileAPI, CollisionClass>();
    private final Compat compat = Compat.get();
    private final Map<String, Boolean> shotScripted = new HashMap<String, Boolean>();
    /** Shots made here whose weapon has an on-hit script: they pass through everything; the frame each was last seen. */
    private final Map<com.fs.starfarer.api.combat.DamagingProjectileAPI, int[]> ghostShots =
            new IdentityHashMap<com.fs.starfarer.api.combat.DamagingProjectileAPI, int[]>();
    /** A shot fired here to play out a hit the host reported. */
    private static final class Replay {
        com.fs.starfarer.api.combat.DamagingProjectileAPI shot;
        ShipAPI target;
        float x, y, by;
        boolean onShield;
        String kind;
    }
    private final List<Replay> replays = new ArrayList<Replay>();
    private final Map<com.fs.starfarer.api.combat.DamagingProjectileAPI, Boolean> replayShots =
            new IdentityHashMap<com.fs.starfarer.api.combat.DamagingProjectileAPI, Boolean>();
    private int shotFrame, shotHitsNatural, shotHitsForced;

    /** A hit this game made by itself with a scripted shot (its on-hit script has already run here). */
    private static final class OwnHit {
        String kind;
        ShipAPI from;
        CombatEntityAPI target;
        float at;
    }
    /** A hit the host reported that this game may be just about to make itself: held back for a moment. */
    private static final class HeldHit {
        Puppet from;
        WeaponAPI gun;
        String weaponId, kind;
        int targetId;
        float x, y, facing, until;
        boolean onShield;
    }
    private final List<OwnHit> ownHits = new ArrayList<OwnHit>();
    private final List<HeldHit> heldHits = new ArrayList<HeldHit>();
    private int hitsMatched, hitsCopied, hitsOwnOnly;
    private boolean matchBroken;

    private static final float OWN_HIT_FIRST = 0.25f;

    private float matchWindow() { return cfg == null ? 0.1f : cfg.matchWindowMs / 1000f; }

    /** Make a note of a hit one of this game's own scripted shots has just made. */
    private void noteOwnHit(com.fs.starfarer.api.combat.DamagingProjectileAPI pr, String kind) {
        if (ownHits.size() >= 400) { ownHits.remove(0); hitsOwnOnly++; }
        OwnHit h = new OwnHit();
        h.kind = kind;
        h.from = pr.getSource();
        h.target = pr.getDamageTarget();
        h.at = clock;
        ownHits.add(h);
    }

    /**
     * Has this game itself just made the hit the host is reporting? The same kind of shot from the same ship,
     * on the same target, within the window. Each of our hits answers for one of the host's.
     */
    private boolean claimOwnHit(String kind, ShipAPI from, ShipAPI target) {
        // A hit of ours that came first is given longer than the window: the shots of the ship flown from this PC
        // land here before the host's word of the same hit can have made the trip. Pairing an older hit of ours
        // with a newer one of the host's does no harm, since each still answers for only one.
        float window = matchWindow() + OWN_HIT_FIRST;
        for (int i = 0; i < ownHits.size(); i++) {
            OwnHit h = ownHits.get(i);
            if (clock - h.at > window || !kind.equals(h.kind) || h.from != from) continue;
            // The host names only ships. Anything else it struck matches anything else we struck.
            if (target != null ? !sameShip(h.target, target) : h.target instanceof ShipAPI) continue;
            ownHits.remove(i);
            return true;
        }
        return false;
    }

    /** The same ship, or two parts of the same ship (a module and what it is fixed to). */
    private static boolean sameShip(CombatEntityAPI hit, ShipAPI want) {
        if (hit == want) return true;
        if (!(hit instanceof ShipAPI)) return false;
        ShipAPI a = (ShipAPI) hit;
        try {
            ShipAPI pa = a.getParentStation() != null ? a.getParentStation() : a;
            ShipAPI pw = want.getParentStation() != null ? want.getParentStation() : want;
            return pa == pw;
        } catch (Throwable t) { return false; }
    }

    /**
     * One of this game's own shots of that kind from that ship that could still make the hit: in flight, not
     * yet spent, and near enough to the host's point of impact to get there within the window.
     */
    private com.fs.starfarer.api.combat.DamagingProjectileAPI shotAboutToHit(String kind, ShipAPI from, float x, float y) {
        com.fs.starfarer.api.combat.DamagingProjectileAPI best = null;
        float bestD = Float.MAX_VALUE, window = matchWindow();
        for (Map.Entry<com.fs.starfarer.api.combat.DamagingProjectileAPI, int[]> e : ghostShots.entrySet()) {
            com.fs.starfarer.api.combat.DamagingProjectileAPI pr = e.getKey();
            int[] stamp = e.getValue();
            if (stamp[1] != 0 || stamp[0] != shotFrame || pr.getSource() != from || !kind.equals(pr.getProjectileSpecId())) continue;
            float dx = pr.getLocation().x - x, dy = pr.getLocation().y - y, d = dx * dx + dy * dy;
            float vx = pr.getVelocity().x, vy = pr.getVelocity().y;
            float reach = (float) Math.sqrt(vx * vx + vy * vy) * window + 120f;
            if (d > reach * reach || d >= bestD) continue;
            bestD = d;
            best = pr;
        }
        return best;
    }

    /**
     * Shots from guns with an on-hit script are the host's to judge, like missiles. The ones this game fires
     * are made to pass through everything and are taken away as they reach a ship, so they neither hit nor
     * set off their script by themselves. When the host reports that one struck, a fresh shot is fired from
     * the same gun a hair short of the host's point of impact (see SHOT_HIT), and that one makes the hit.
     */
    private void ghostScriptedShots() {
        if (cfg == null || !cfg.hostDecidesScriptedShots) return;
        boolean match = cfg.matchHits() && !matchBroken;
        // Going through every shot in flight is the costly part. Shots made to pass through things must be
        // caught the frame they appear; shots only being watched for a hit can be looked at every other frame
        // (one that hits and vanishes in between is still noticed, by its absence).
        if (!match || (frame & 1) == 0) scanScriptedShots(match);
        settleHeldHits();
        playReplays();
    }

    private void scanScriptedShots(boolean match) {
        shotFrame++;
        List<com.fs.starfarer.api.combat.DamagingProjectileAPI> all = engine.getProjectiles();
        List<com.fs.starfarer.api.combat.DamagingProjectileAPI> spent = null;
        for (int i = 0, n = all.size(); i < n; i++) {
            com.fs.starfarer.api.combat.DamagingProjectileAPI pr = all.get(i);
            if (pr instanceof MissileAPI || replayShots.containsKey(pr)) continue;
            String kind = pr.getProjectileSpecId();
            if (kind == null) continue;
            Boolean scripted = shotScripted.get(kind);
            if (scripted == null) {
                boolean has = false;
                try {
                    com.fs.starfarer.api.loading.ProjectileSpecAPI spec = pr.getProjectileSpec();
                    String cls = spec == null ? null : spec.getOnHitClassName();
                    has = cls != null && !cls.trim().isEmpty();
                } catch (Throwable t) { /* an ordinary shot */ }
                scripted = has;
                shotScripted.put(kind, scripted);
            }
            if (!scripted) continue;
            int[] stamp = ghostShots.get(pr);
            if (stamp == null) {
                // { frame last seen, 0 = watched and left to hit by itself / 1 = its hit is noted / 2 = made to pass through }
                ghostShots.put(pr, new int[] { shotFrame, match ? 0 : 2 });
                if (!match) try { pr.setCollisionClass(CollisionClass.NONE); } catch (Throwable t) { /* it may hit by itself */ }
                continue;
            }
            stamp[0] = shotFrame;
            if (stamp[1] != 2) { // left to hit by itself: note when it does, for comparing with the host's word
                if (stamp[1] == 0 && pr.didDamage()) { stamp[1] = 1; noteOwnHit(pr, kind); }
                continue;
            }
            // Reached a ship of the other side: this is where it would have hit. Take it away; if it really
            // hit on the host, the host's word brings the hit.
            float px = pr.getLocation().x, py = pr.getLocation().y;
            for (Puppet pp : puppets.values()) {
                if (pp.owner == pr.getOwner()) continue;
                ShipAPI ship = pp.ship;
                float dx = ship.getLocation().x - px, dy = ship.getLocation().y - py;
                ShieldAPI sh = ship.getShield();
                float r = sh != null && sh.isOn() ? sh.getRadius() : ship.getCollisionRadius() * 0.6f;
                if (dx * dx + dy * dy > r * r) continue;
                if (spent == null) spent = new ArrayList<com.fs.starfarer.api.combat.DamagingProjectileAPI>();
                spent.add(pr);
                break;
            }
        }
        if (spent != null) for (com.fs.starfarer.api.combat.DamagingProjectileAPI pr : spent) { ghostShots.remove(pr); engine.removeEntity(pr); }
        if (match || (ghostShots.size() > 64 && (shotFrame & 31) == 0)) { // forget the ones that have left the field
            for (Iterator<Map.Entry<com.fs.starfarer.api.combat.DamagingProjectileAPI, int[]>> it = ghostShots.entrySet().iterator(); it.hasNext();) {
                Map.Entry<com.fs.starfarer.api.combat.DamagingProjectileAPI, int[]> e = it.next();
                int[] stamp = e.getValue();
                if (stamp[0] == shotFrame) continue;
                // Gone between two frames: if it went by hitting something, that is a hit of ours all the same.
                try {
                    if (stamp[1] == 0 && e.getKey().didDamage()) noteOwnHit(e.getKey(), e.getKey().getProjectileSpecId());
                } catch (Throwable t) { /* that one goes unnoted */ }
                it.remove();
            }
        }
    }

    private void playReplays() {
        for (Iterator<Replay> it = replays.iterator(); it.hasNext();) {
            Replay r = it.next();
            if (!engine.isEntityInPlay(r.shot)) { // the game made the hit
                it.remove();
                replayShots.remove(r.shot);
                shotHitsNatural++;
                compat.good("shot:" + r.kind);
                continue;
            }
            if (clock < r.by) continue;
            it.remove();
            replayShots.remove(r.shot);
            shotHitsForced++;
            compat.odd("shot:" + r.kind);
            try { // carried out by hand at the host's exact point
                com.fs.starfarer.api.loading.ProjectileSpecAPI spec = r.shot.getProjectileSpec();
                com.fs.starfarer.api.combat.OnHitEffectPlugin script = spec == null ? null : spec.getOnHitEffect();
                Vector2f point = new Vector2f(r.x, r.y);
                r.shot.getLocation().set(r.x, r.y);
                // The host only names ships. If it struck something else (a missile, an asteroid), the script
                // is given whatever of that sort is at the spot here; with nothing there, there is nothing to hit.
                CombatEntityAPI struck = r.target != null ? r.target : nearestSmallThing(r.x, r.y, 90f);
                if (script != null && struck != null) script.onHit(r.shot, struck, point, r.onShield, new NoDamage(), engine);
            } catch (Throwable t) {
                compat.odd("script:" + r.kind);
                if (!hitScriptWarned) {
                    hitScriptWarned = true;
                    Global.getLogger(WingmanClientPlugin.class).warn("Wingman: an on-hit script failed when run for a hit the host reported (" + r.kind + ")", t);
                }
            }
            engine.removeEntity(r.shot);
        }
    }

    /**
     * Hits the host reported that were held back because a shot of ours looked about to make them. Each is
     * settled as soon as ours lands, or played out from the host's report once the window has passed.
     */
    private void settleHeldHits() {
        for (int i = ownHits.size() - 1; i >= 0; i--) { // ours that the host never reported: nothing to undo, just counted
            if (clock - ownHits.get(i).at > matchWindow() + OWN_HIT_FIRST + 0.05f) { ownHits.remove(i); hitsOwnOnly++; }
        }
        if (heldHits.isEmpty()) return;
        try {
            for (Iterator<HeldHit> it = heldHits.iterator(); it.hasNext();) {
                HeldHit h = it.next();
                Puppet target = puppets.get(h.targetId);
                if (claimOwnHit(h.kind, h.from.ship, target == null ? null : target.ship)) {
                    it.remove();
                    hitsMatched++;
                    compat.good("shot:" + h.kind);
                    continue;
                }
                if (clock < h.until) continue;
                it.remove();
                // Ours has not landed in time. Take it away so the hit is not seen twice, and show the host's.
                com.fs.starfarer.api.combat.DamagingProjectileAPI late = shotAboutToHit(h.kind, h.from.ship, h.x, h.y);
                if (late != null) { ghostShots.remove(late); engine.removeEntity(late); }
                hitsCopied++;
                fireReplay(h.from, h.gun, h.weaponId, h.kind, h.targetId, h.x, h.y, h.facing, h.onShield);
            }
        } catch (Throwable t) {
            matchBroken = true;
            heldHits.clear();
            ownHits.clear();
            Global.getLogger(WingmanClientPlugin.class).error("Wingman: comparing this game's scripted hits with the host's failed; "
                    + "for the rest of this battle only the host's hits are shown", t);
        }
    }

    private void replayShot(In in) throws Exception {
        int fromId = in.readInt(), weaponIndex = in.readShort();
        String weaponId = in.readUTF(), kind = in.readUTF();
        int targetId = in.readInt();
        float x = in.readFloat(), y = in.readFloat(), facing = in.readFloat();
        boolean onShield = in.readBoolean();
        if (cfg == null || !cfg.hostDecidesScriptedShots || replays.size() >= 150) return;
        if (Snapshot.bad(x) || Snapshot.bad(y) || Snapshot.bad(facing)) return;
        Puppet from = launcherShip(fromId);
        if (from == null) return;
        WeaponAPI gun = weaponIndex >= 0 && weaponIndex < from.weapons.length ? from.weapons[weaponIndex] : null;
        if (gun == null || !weaponId.equals(gun.getId())) {
            gun = null;
            for (WeaponAPI w : from.ship.getAllWeapons()) if (weaponId.equals(w.getId())) { gun = w; break; }
        }
        if (gun == null) return;
        if (cfg.matchHits() && !matchBroken) {
            try {
                // Did this game make the same hit itself a moment ago? Then its script has run here already.
                Puppet target = puppets.get(targetId);
                if (claimOwnHit(kind, from.ship, target == null ? null : target.ship)) {
                    hitsMatched++;
                    compat.good("shot:" + kind);
                    return;
                }
                // Is a shot of ours just about to? Then give it the length of the window to do so.
                if (matchWindow() > 0f && heldHits.size() < 300 && shotAboutToHit(kind, from.ship, x, y) != null) {
                    HeldHit h = new HeldHit();
                    h.from = from; h.gun = gun; h.weaponId = weaponId; h.kind = kind; h.targetId = targetId;
                    h.x = x; h.y = y; h.facing = facing; h.onShield = onShield;
                    h.until = clock + matchWindow();
                    heldHits.add(h);
                    return;
                }
                hitsCopied++; // neither: the host's hit is played out here as reported
            } catch (Throwable t) {
                matchBroken = true;
                Global.getLogger(WingmanClientPlugin.class).error("Wingman: comparing this game's scripted hits with the host's failed; "
                        + "for the rest of this battle only the host's hits are shown", t);
            }
        }
        fireReplay(from, gun, weaponId, kind, targetId, x, y, facing, onShield);
    }

    /** Fire a fresh shot a hair short of where the host's struck, so the game makes the hit and runs its script. */
    private void fireReplay(Puppet from, WeaponAPI gun, String weaponId, String kind, int targetId, float x, float y, float facing, boolean onShield) {
        if (replays.size() >= 150) return;
        float dx = (float) Math.cos(Math.toRadians(facing)), dy = (float) Math.sin(Math.toRadians(facing));
        CombatEntityAPI e;
        try {
            e = engine.spawnProjectile(from.ship, gun, weaponId, new Vector2f(x - dx * 8f, y - dy * 8f), facing, new Vector2f(0f, 0f));
        } catch (Throwable t) {
            compat.odd("shot:" + kind);
            return;
        }
        if (!(e instanceof com.fs.starfarer.api.combat.DamagingProjectileAPI) || e instanceof MissileAPI) {
            if (e != null) engine.removeEntity(e);
            return;
        }
        Replay r = new Replay();
        r.shot = (com.fs.starfarer.api.combat.DamagingProjectileAPI) e;
        shotsSeen.put(r.shot, Boolean.TRUE); // placed where the host's struck: nothing to catch up
        Puppet target = puppets.get(targetId);
        r.target = target == null ? null : target.ship;
        r.x = x; r.y = y; r.onShield = onShield; r.kind = kind;
        r.by = clock + 0.1f;
        replays.add(r);
        replayShots.put(r.shot, Boolean.TRUE);
    }

    /** A destroyed ship's wreck, or a piece that has come off one. The host says where it is. */
    private static final class Wreck {
        ShipAPI ship;
        HullGuard guard;
        Snapshot.ShipState target;
        float targetAt;
        boolean sealed;
        ShipSpawn info;   // how to build the ship it was, should the wreck be lost here (whole wrecks only)
        boolean split;    // it has broken up, or is about to: no longer the whole ship
        boolean rebuilt;
        boolean part;     // a destroyed section of a multi-part ship
        float goneAt;
        final wingman.net.Nudge nudge = new wingman.net.Nudge();
    }
    /** Destroyed sections still fixed to their ship here, by number: they go where it goes (see Msg.MODULE_LOOSE). */
    private final Map<Integer, Wreck> deadParts = new HashMap<Integer, Wreck>();
    private int partsLost, partsLoose, ramFrames, ghostWrecks;
    private float ghostLookAt;
    /** Wrecks here the host knows nothing of, and since when. */
    private final Map<ShipAPI, Float> unknownWrecks = new java.util.WeakHashMap<ShipAPI, Float>();

    /** Now that it is a wreck, nothing on this PC may damage or break it. */
    private void seal(Wreck w) {
        w.sealed = true;
        try {
            MutableShipStatsAPI stats = w.ship.getMutableStats();
            stats.getHullDamageTakenMult().modifyMult(NO_DAMAGE, 0f);
            stats.getArmorDamageTakenMult().modifyMult(NO_DAMAGE, 0f);
            stats.getBreakProb().modifyMult(NO_DAMAGE, 0f);
            if (w.guard != null) w.guard.standAside = false; else w.ship.addListener(new HullGuard());
        } catch (Throwable t) { /* it may then be shot apart here while the host's remains */ }
    }

    /** Our own ship is touching this wreck, or as good as. */
    private boolean weAreAt(ShipAPI wreck) {
        ShipAPI mine = engine.getPlayerShip();
        if (mine == null || mine == placeholder || !mine.isAlive() || !byShip.containsKey(mine)) return false;
        float dx = mine.getLocation().x - wreck.getLocation().x, dy = mine.getLocation().y - wreck.getLocation().y;
        float reach = mine.getCollisionRadius() + wreck.getCollisionRadius() + 60f;
        return dx * dx + dy * dy < reach * reach;
    }

    /**
     * Once a second: a wreck on this screen that is not one the host told us of (a piece this game broke off by
     * itself, one of a mod's script) is no obstacle on the host, so it is none here: ships and shots pass through it.
     */
    private void passGhostWrecks() {
        if (clock - ghostLookAt < 1f) return;
        ghostLookAt = clock;
        Set<ShipAPI> known = java.util.Collections.newSetFromMap(new IdentityHashMap<ShipAPI, Boolean>());
        for (Wreck w : wrecks.values()) known.add(w.ship);
        for (Wreck w : deadParts.values()) known.add(w.ship);
        for (ShipAPI s : engine.getShips()) {
            if (s == null || !s.isHulk() || s.isFighter() || s == placeholder || s.isStationModule() || known.contains(s) || byShip.containsKey(s)) continue;
            if (s.getCollisionClass() == CollisionClass.NONE) continue;
            Float since = unknownWrecks.get(s);
            if (since == null) { unknownWrecks.put(s, clock); continue; }
            if (clock - since < 3f) continue; // word of it may be on its way
            s.setCollisionClass(CollisionClass.NONE);
            ghostWrecks++;
        }
    }
    private final Map<Integer, Wreck> wrecks = new HashMap<Integer, Wreck>();
    /** Wrecks and pieces the host has that could not be made here. Known about, so not counted as drift. */
    private final Set<Integer> lostWrecks = new HashSet<Integer>();
    /** Break-ups the host has reported and we have yet to carry out: { wreck, new piece, tries }; for each, { next try, give up } in battle time. */
    private final List<int[]> pendingSplits = new ArrayList<int[]>();
    private final List<float[]> splitDue = new ArrayList<float[]>();
    private int wreckSplitsDone, wreckSplitsFailed, wreckCutsSame, wreckCutsOwn, diceLines;
    /** The dice seed each pending piece was cut with on the host (see WreckDice). */
    private final Map<Integer, Long> splitSeeds = new HashMap<Integer, Long>();
    /** Per seed: { dice state for its next cut, which cut is next, 1 if the chain is broken }. */
    private final Map<Long, long[]> cutChains = new HashMap<Long, long[]>();
    private boolean wrecksBroken;

    /**
     * Wrecks follow the host. A wreck here never breaks up or is blown apart by itself (see makeInvulnerable
     * and the sealing below); it breaks when the host's does, and each piece then goes where the host's goes.
     */
    private void followWrecks(float amount) {
        if (wrecksBroken) return;
        try {
            for (int i = pendingSplits.size() - 1; i >= 0; i--) {
                int[] split = pendingSplits.get(i);
                float[] due = splitDue.get(i);
                if (clock < due[0]) continue;
                Wreck parent = wrecks.get(split[0]);
                // (not ready: its ship has not finished dying on our screen yet)
                boolean readyToBreak = parent != null && engine.isEntityInPlay(parent.ship) && parent.ship.isHulk();
                ShipAPI piece = null;
                if (readyToBreak) {
                    // The same cut as the host's: the game's wreck dice set to where the host's were for this cut.
                    // Cuts made with one seed are made in the host's order, each drawing on from the last.
                    Long seed = splitSeeds.get(split[1]);
                    long[] chain = seed == null ? null : cutChains.get(seed);
                    if (chain != null && chain[2] == 0L && split[3] != chain[1]) {
                        if (clock - (due[1] - 30f) < 3f) { due[0] = clock + 0.05f; continue; } // an earlier cut first
                        chain[2] = 1L; // that one never came: this seed's cuts go their own way
                    }
                    WreckDice.Dice dice = chain != null && chain[2] == 0L ? WreckDice.dice() : null;
                    if (dice != null) { dice.restore(chain[0]); dice.draws = 0; }
                    String before = diceLines < 40 ? WingmanHostPlugin.outline(parent.ship) : null;
                    parent.split = true;
                    try { piece = parent.ship.splitShip(); } catch (Throwable t) { /* tried again later */ }
                    if (before != null) {
                        diceLines++;
                        Global.getLogger(WingmanClientPlugin.class).info("Wingman wreck dice: piece " + split[1] + " off wreck " + split[0]
                                + " (" + parent.ship.getHullSpec().getHullId() + ", outline " + before + ")"
                                + (seed == null ? ": host sent no seed" : chain == null ? ": no chain" : dice == null ? ": seed " + seed + " not used (chain broken)"
                                : ": seed " + seed + ", " + dice.draws + " numbers") + (piece == null ? ", no cut made" : ""));
                    }
                    if (dice != null) {
                        if (piece != null) { chain[0] = dice.state(); chain[1]++; wreckCutsSame++; }
                        else chain[2] = 1L; // the host's cut can't be made here: let the game pick its own
                    } else if (piece != null) wreckCutsOwn++;
                    if (piece == null) split[2]++; // the game found no line to break along this time
                }
                if (piece == null) {
                    boolean hopeless = clock > due[1] || (parent == null && lostWrecks.contains(split[0]));
                    if (hopeless) {
                        pendingSplits.remove(i);
                        splitDue.remove(i);
                        Long gone = splitSeeds.remove(split[1]);
                        long[] chain = gone == null ? null : cutChains.get(gone);
                        if (chain != null) chain[2] = 1L;
                        wreckSplitsFailed++;
                        lostWrecks.add(split[1]);
                    } else {
                        due[0] = clock + (!readyToBreak ? 0.1f : split[2] < 6 ? 0f : 2f); // a quick burst, then every two seconds
                    }
                    continue;
                }
                pendingSplits.remove(i);
                splitDue.remove(i);
                splitSeeds.remove(split[1]);
                wreckSplitsDone++;
                Wreck w = new Wreck();
                w.ship = piece;
                w.split = true;
                lostWrecks.remove(split[1]);
                wrecks.put(split[1], w);
            }
            for (Map.Entry<Integer, Wreck> entry : wrecks.entrySet()) {
                Wreck w = entry.getValue();
                ShipAPI ship = w.ship;
                if (!engine.isEntityInPlay(ship)) {
                    // Gone here, still there on the host (or we would have been told). A whole wreck can be put
                    // back, once: the ship is built again where the host's wreck is and quietly made a wreck.
                    if (w.info == null || w.split || w.rebuilt) continue;
                    if (System.currentTimeMillis() - lastSnapshotAt > 2000) continue; // the host has gone quiet: nothing to keep up with
                    if (w.goneAt == 0f) { w.goneAt = clock; continue; }
                    if (clock - w.goneAt < 1f) continue;
                    w.rebuilt = true;
                    rebuildWreck(entry.getKey(), w);
                    continue;
                }
                if (!ship.isHulk()) continue;
                if (!w.sealed) seal(w);
                Snapshot.ShipState t = w.target;
                if (t == null) continue;
                float age = Math.max(0f, Math.min(5f, clock - w.targetAt));
                float tx = t.x + t.vx * age, ty = t.y + t.vy * age;
                Vector2f loc = ship.getLocation();
                float dx = tx - loc.x, dy = ty - loc.y;
                boolean far = dx * dx + dy * dy > 400f * 400f;
                boolean rammed = amount > 0f && !far && w.nudge.rammed(clock, ship.getVelocity().x, ship.getVelocity().y, weAreAt(ship), roundTrip);
                float k = Math.min(1f, amount * w.nudge.pull(clock));
                if (amount <= 0f || far) k = 1f;
                loc.set(loc.x + dx * k, loc.y + dy * k);
                ship.setFacing(ship.getFacing() + shortestTurn(ship.getFacing(), t.facing + t.angVel * age) * k);
                if (rammed) ramFrames++; // our ship is pushing it: this game's collision has its speed and spin (see Nudge)
                else {
                    ship.getVelocity().set(t.vx, t.vy);
                    ship.setAngularVelocity(t.angVel);
                }
                w.nudge.left(clock, ship.getVelocity().x, ship.getVelocity().y);
            }
            for (Wreck w : deadParts.values()) if (!w.sealed && engine.isEntityInPlay(w.ship) && w.ship.isHulk()) seal(w);
            passGhostWrecks();
        } catch (Throwable t) {
            wrecksBroken = true;
            Global.getLogger(WingmanClientPlugin.class).error("Wingman: following the host's wrecks failed; wrecks drift on their own for the rest of this battle", t);
        }
    }

    private int wrecksRebuilt;

    /** The missile or asteroid nearest a point, within reach of it; null if there is none. */
    private CombatEntityAPI nearestSmallThing(float x, float y, float reach) {
        CombatEntityAPI best = null;
        float bestD = reach * reach;
        for (MissileAPI m : engine.getMissiles()) {
            float dx = m.getLocation().x - x, dy = m.getLocation().y - y, d = dx * dx + dy * dy;
            if (d < bestD) { bestD = d; best = m; }
        }
        for (CombatEntityAPI a : engine.getAsteroids()) {
            float dx = a.getLocation().x - x, dy = a.getLocation().y - y, d = dx * dx + dy * dy;
            if (d < bestD) { bestD = d; best = a; }
        }
        return best;
    }

    private void rebuildWreck(int id, Wreck w) {
        if (puppets.containsKey(id)) return; // can't be: a wreck's number is never a live ship's
        if (w.target != null) { w.info.x = w.target.x; w.info.y = w.target.y; w.info.facing = w.target.facing; }
        int skippedBefore = skippedShips;
        spawn(w.info);
        Puppet pp = puppets.remove(id);
        if (pp == null) { // could not be built: it stays a wreck we know of and can't show
            skippedIds.remove(id);
            skippedShips = skippedBefore;
            return;
        }
        byShip.remove(pp.ship);
        pp.guard.standAside = true;
        try { pp.ship.setHulkChanceOverride(1f); } catch (Throwable t) { /* the game decides */ }
        try { pp.ship.setExplosionScale(0f); } catch (Throwable t) { /* it goes off once */ }
        destroy(pp.ship);
        w.ship = pp.ship;
        w.guard = pp.guard;
        w.sealed = false;
        w.goneAt = 0f;
        if (wrecksRebuilt++ < 5) Global.getLogger(WingmanClientPlugin.class).warn("Wingman guard: the wreck of " + w.info.hullId
                + " was lost here but is still there on the host; put back");
    }

    /** Missiles playing out a hit the host reported. */
    private final List<MissilePuppet> striking = new ArrayList<MissilePuppet>();
    private int hitsNatural, hitsForced;
    private boolean hitScriptWarned;

    /**
     * The host says this missile has struck something. Our copy is put a hair short of the host's point of
     * impact, flying at it, with its collisions switched back on, so that the game itself makes the hit on the
     * next frame: the proper explosion, the proper sound, and the weapon's own on-hit script, all at the place
     * and moment the host's happened. If the game has not made the hit a moment later (the two copies of the
     * target never line up to the pixel), it is carried out by hand at the host's exact point.
     */
    private void strike(MissilePuppet mp, int targetId, float x, float y, float facing, float vx, float vy, boolean onShield) {
        MissileAPI m = mp.missile;
        Puppet target = puppets.get(targetId);
        float dx = vx, dy = vy;
        float len = (float) Math.sqrt(dx * dx + dy * dy);
        if (len < 1f && target != null) { // hardly moving: head for the target itself
            dx = target.ship.getLocation().x - x;
            dy = target.ship.getLocation().y - y;
            len = (float) Math.sqrt(dx * dx + dy * dy);
        }
        if (len < 1f) { dx = (float) Math.cos(Math.toRadians(facing)); dy = (float) Math.sin(Math.toRadians(facing)); len = 1f; }
        dx /= len; dy /= len;
        float speed = Math.max(300f, (float) Math.sqrt(vx * vx + vy * vy));
        m.getLocation().set(x - dx * 6f, y - dy * 6f);
        m.getVelocity().set(dx * speed, dy * speed);
        m.setFacing(facing);
        // Built with a launcher that isn't the weapon the host's was fired from (none of that name is anywhere
        // here): the game's own hit would hand the mod's on-hit script that wrong launcher, and a script that goes
        // by its name stops the game. So that hit is carried out by hand at once, where a failing script is caught.
        boolean byHand = mp.launch != null && mp.launch.wrongLauncher;
        if (!byHand) {
            try {
                m.setCollisionClass(mp.collision != null && mp.collision != CollisionClass.NONE ? mp.collision : CollisionClass.MISSILE_NO_FF);
                m.setArmingTime(0f);
            } catch (Throwable t) { /* the hit is then carried out by hand */ }
        }
        mp.target = null; // no more steering from the host
        mp.hitX = x; mp.hitY = y; mp.hitShield = onShield;
        mp.hitTarget = target == null ? null : target.ship;
        mp.hitBy = byHand ? clock : clock + 0.1f;
        striking.add(mp);
    }

    /** Each frame: hits the game has made are done; ones it has not made in time are carried out by hand. */
    private void finishStrikes() {
        for (Iterator<MissilePuppet> it = striking.iterator(); it.hasNext();) {
            MissilePuppet mp = it.next();
            MissileAPI m = mp.missile;
            if (!engine.isEntityInPlay(m)) { // the game made the hit
                it.remove();
                byMissile.remove(m);
                hitsNatural++;
                if (mp.launch != null) compat.good("missile:" + mp.launch.projId);
                continue;
            }
            if (clock < mp.hitBy) continue;
            it.remove();
            byMissile.remove(m);
            hitsForced++;
            if (mp.launch != null) compat.odd("missile:" + mp.launch.projId);
            Vector2f point = new Vector2f(mp.hitX, mp.hitY);
            try {
                m.getLocation().set(point.x, point.y);
                com.fs.starfarer.api.loading.MissileSpecAPI spec = m.getSpec();
                com.fs.starfarer.api.combat.OnHitEffectPlugin script = spec == null ? null : spec.getOnHitEffect();
                // As for shots: the host only names ships. Something else (a missile, an asteroid, a ship not
                // shown here) is whatever of that sort is at the spot; with nothing there, on-hit scripts (which
                // expect a target) are not run.
                CombatEntityAPI struck = mp.hitTarget != null ? mp.hitTarget : nearestSmallThing(point.x, point.y, 90f);
                if (script != null && struck != null) {
                    try {
                        script.onHit(m, struck, point, mp.hitShield, new NoDamage(), engine);
                    } catch (Throwable t) {
                        if (!hitScriptWarned) {
                            hitScriptWarned = true;
                            Global.getLogger(WingmanClientPlugin.class).warn("Wingman: an on-hit script failed when run for a hit the host reported: "
                                    + script.getClass().getName(), t);
                        }
                    }
                }
                com.fs.starfarer.api.loading.DamagingExplosionSpec blast = spec == null ? null : spec.getExplosionSpec();
                if (blast != null) engine.spawnDamagingExplosion(blast, m.getSource(), point);
                else if (spec != null && spec.getExplosionColor() != null) {
                    engine.spawnExplosion(point, new Vector2f(0f, 0f), spec.getExplosionColor(), Math.max(20f, spec.getExplosionRadius()), 0.6f);
                }
            } catch (Throwable t) {
                Global.getLogger(WingmanClientPlugin.class).warn("Wingman: could not show a missile hit the host reported", t);
            }
            engine.removeEntity(m);
        }
    }
    /** How long a missile made here waits for the host to confirm it, and how long a host missile waits for ours. */
    private static final float LOCAL_GRACE = 0.5f, PENDING_WAIT = 0.25f;

    /**
     * The host has launched a missile. On this side the same launch normally happens by itself a moment
     * earlier or later: our copy of the weapon fires, or our copy of a missile's script releases its next
     * stage. That locally made missile is the one to keep, because everything the mod's scripts did at launch
     * (its on-fire effect, the brain a script gave it, effects that follow it) belongs to it. So the host's
     * missile is first matched to one made here; only if none turns up in time is a plain copy built instead.
     */
    private void spawnMissile(In in) throws Exception {
        PendingMissile p = new PendingMissile();
        p.id = in.readInt();
        p.weaponId = in.readUTF();
        p.sourceId = in.readInt();
        p.weaponIndex = in.readShort();
        p.projId = in.readUTF();
        p.scripted = in.readBoolean();
        p.owner = Pvp.view(in.readByte());
        p.x = in.readFloat(); p.y = in.readFloat(); p.facing = in.readFloat();
        p.vx = in.readFloat(); p.vy = in.readFloat();
        p.flown = in.readFloat(); p.maxFlight = in.readFloat(); p.arming = in.readFloat();
        p.at = clock;
        if (missiles.containsKey(p.id)) return;
        for (PendingMissile q : pending) if (q.id == p.id) return;
        if (missiles.size() + pending.size() >= MAX_MISSILES) { // guard rail, as for fighters
            if (capDrops++ == 0) Global.getLogger(WingmanClientPlugin.class).warn("Wingman guard: over " + MAX_MISSILES + " missiles; further ones are not shown");
            return;
        }
        try {
            if (Global.getSettings().getWeaponSpec(p.weaponId) == null) throw new IllegalStateException();
        } catch (Throwable t) {
            reportMissing("weapon", p.weaponId);
            return;
        }
        if (!adopt(p)) pending.add(p);
    }

    private static String makeOf(MissileAPI m) {
        try {
            String id = m.getProjectileSpecId();
            return id == null ? "" : id;
        } catch (Throwable t) {
            return "";
        }
    }

    /** Is this locally made missile the same launch as that host missile? Returns how far apart they are, or -1. */
    private float sameLaunch(MissileAPI m, PendingMissile p, float px, float py) {
        if (byMissile.containsKey(m) || !engine.isEntityInPlay(m)) return -1f;
        if (!p.projId.isEmpty() && !p.projId.equals(makeOf(m))) return -1f;
        Puppet source = launcherShip(p.sourceId);
        if (m.getSource() != (source == null ? null : source.ship)) return -1f;
        float dx = m.getLocation().x - px, dy = m.getLocation().y - py;
        float d = (float) Math.sqrt(dx * dx + dy * dy);
        return d > 700f ? -1f : d;
    }

    private boolean adopt(PendingMissile p) {
        float age = clock - p.at;
        float px = p.x + p.vx * age, py = p.y + p.vy * age;
        MissileAPI best = null;
        float bestDist = 0f;
        for (MissileAPI m : localMissiles.keySet()) {
            float d = sameLaunch(m, p, px, py);
            if (d < 0f || (best != null && d >= bestDist)) continue;
            best = m;
            bestDist = d;
        }
        if (best == null) return false;
        localMissiles.remove(best);
        launchSettled(best, true);
        adopted++;
        settle(p, best, false);
        return true;
    }

    /** Each frame: confirm locally made missiles against the host's, build the ones nobody made, drop the unconfirmed. */
    private void matchMissiles() {
        // Newly seen local missiles. One that shows up after a plain copy was already built for the same launch
        // takes that copy's place: it is the one the mod's scripts actually worked on.
        for (int i = recentBuilt.size() - 1; i >= 0; i--) {
            MissilePuppet mp = recentBuilt.get(i);
            if (!mp.builtHere || clock - mp.builtAt > 1f) recentBuilt.remove(i);
        }
        List<MissileAPI> all = engine.getMissiles();
        List<MissilePuppet> swapOut = null; // applied after the loop: the game's list must not change while we walk it
        List<MissileAPI> swapIn = null;
        for (int mi = 0, count = all.size(); mi < count; mi++) {
            MissileAPI m = all.get(mi);
            if (byMissile.containsKey(m) || localMissiles.containsKey(m)) continue;
            MissilePuppet late = null;
            for (MissilePuppet mp : recentBuilt) { // only copies built in the last second can be swapped
                if (!mp.builtHere || clock - mp.builtAt > 1f || mp.launch == null) continue;
                if (!engine.isEntityInPlay(mp.missile)) continue;
                if (sameLaunchAs(m, mp)) { late = mp; break; }
            }
            if (late != null) {
                if (swapOut == null) { swapOut = new ArrayList<MissilePuppet>(); swapIn = new ArrayList<MissileAPI>(); }
                late.builtHere = false; // spoken for: not offered to another missile in this pass
                swapOut.add(late);
                swapIn.add(m);
                continue;
            }
            localMissiles.put(m, clock);
            noteLaunch(m);
            try { // not yet confirmed by the host: it must not hit anything in the meantime either
                untouchable.put(m, m.getCollisionClass());
                m.setCollisionClass(CollisionClass.NONE);
            } catch (Throwable t) { /* see takeOver */ }
        }
        for (int i = 0; swapOut != null && i < swapOut.size(); i++) {
            MissilePuppet late = swapOut.get(i);
            byMissile.remove(late.missile);
            engine.removeEntity(late.missile);
            swapped++;
            takeOver(late, swapIn.get(i), late.launch);
        }
        int builtThisFrame = 0;
        for (Iterator<PendingMissile> it = pending.iterator(); it.hasNext();) {
            PendingMissile p = it.next();
            if (adopt(p)) { it.remove(); continue; }
            if (clock - p.at < PENDING_WAIT) continue;
            if (++builtThisFrame > 30) continue; // guard rail: a flood of copies is spread over a few frames
            it.remove();
            build(p);
        }
        List<MissileAPI> drop = null;
        for (Map.Entry<MissileAPI, Float> e : localMissiles.entrySet()) {
            MissileAPI m = e.getKey();
            boolean gone = !engine.isEntityInPlay(m);
            if (!gone && clock - e.getValue() < LOCAL_GRACE) continue;
            if (drop == null) drop = new ArrayList<MissileAPI>();
            drop.add(m);
            if (!gone) { engine.removeEntity(m); straysRemoved++; } // the host never launched this one
        }
        if (drop != null) for (MissileAPI m : drop) { localMissiles.remove(m); untouchable.remove(m); launchSettled(m, false); }
    }

    /**
     * Guard rail against a launcher here firing a missile the host's never fired. A copy of a ship fires when
     * the host says its weapon is firing, but "is firing" lasts a little longer than one shot, and a launcher
     * that can fire again within that time lets a second missile go. That one has no counterpart on the host:
     * it flies out, is cleared away as a stray, and the ammo count jumps back. So each launcher is only
     * allowed a missile or two that the host has not yet confirmed, and one whose missile turned out to be a
     * stray stays quiet until the host's weapon has stopped firing.
     */
    private final Map<MissileAPI, WeaponAPI> launchedBy = new IdentityHashMap<MissileAPI, WeaponAPI>();
    private final Map<WeaponAPI, int[]> unconfirmed = new IdentityHashMap<WeaponAPI, int[]>();
    private final Map<WeaponAPI, Boolean> silenced = new IdentityHashMap<WeaponAPI, Boolean>();
    private int launchesHeld, launchesRefuted;

    /**
     * Point defense aims from the host (Msg.AIMS): for a weapon (key: ship id << 8 | weapon index), what its AI aims
     * at there: 1 << 32 | a missile's id or 2 << 32 | a fighter's id. The copy points at that target itself, when
     * it is within a few degrees of the host's angle, so its shots meet what they were fired at.
     */
    private final Map<Long, Long> pdAims = new HashMap<Long, Long>();
    private int aimsUsed, aimsDeclined;

    private void noteLaunch(MissileAPI m) {
        try {
            WeaponAPI w = m.getWeapon();
            if (w == null) return;
            launchedBy.put(m, w);
            int[] n = unconfirmed.get(w);
            if (n == null) { n = new int[1]; unconfirmed.put(w, n); }
            n[0]++;
            if (launchedBy.size() > 4000) { launchedBy.clear(); unconfirmed.clear(); } // never expected; start clean
        } catch (Throwable t) { /* this launch is simply not counted */ }
    }

    private void launchSettled(MissileAPI m, boolean confirmed) {
        WeaponAPI w = launchedBy.remove(m);
        if (w == null) return;
        int[] n = unconfirmed.get(w);
        if (n != null && --n[0] <= 0) unconfirmed.remove(w);
        if (!confirmed) { silenced.put(w, Boolean.TRUE); launchesRefuted++; }
    }

    /** May this launcher on a copy of a ship fire now, given that the host says its weapon is firing? */
    private boolean mayLaunch(WeaponAPI w) {
        if (silenced.containsKey(w)) { launchesHeld++; return false; }
        int[] n = unconfirmed.get(w);
        if (n == null) return true;
        int allowed = 3;
        try { if (w.usesAmmo() && w.getMaxAmmo() <= 12) allowed = 1; } catch (Throwable t) { /* three */ }
        if (n[0] < allowed) return true;
        launchesHeld++;
        return false;
    }

    private boolean sameLaunchAs(MissileAPI m, MissilePuppet mp) {
        PendingMissile p = mp.launch;
        if (!p.projId.isEmpty() && !p.projId.equals(makeOf(m))) return false;
        Puppet source = launcherShip(p.sourceId);
        if (m.getSource() != (source == null ? null : source.ship)) return false;
        float dx = m.getLocation().x - mp.missile.getLocation().x, dy = m.getLocation().y - mp.missile.getLocation().y;
        return dx * dx + dy * dy < 700f * 700f;
    }

    /** Nobody on this side made the missile: build a copy of the host's, as if fired by the same weapon. */
    private void build(PendingMissile p) {
        // Some missiles (two-stage ones for a start) ask "which weapon launched me?" as they are created, and
        // the game stops with an error if the answer is "none".
        Puppet source = launcherShip(p.sourceId);
        WeaponAPI weapon = null;
        // Which weapon the host's missile was fired from: what the host's ship has in that place (a second stage
        // is a different missile from the one its launcher is loaded with), or else the weapon the host named.
        // Mods' on-hit scripts ask the missile for its launcher and go by its name (UAF's Swaras rockets look
        // their strength up by it), so a copy is only ever given a launcher of that name if there is one anywhere.
        String launcherId = p.weaponId;
        if (source != null && source.info != null && p.weaponIndex >= 0 && p.weaponIndex < source.info.weaponOrderIds.size()) {
            String there = source.info.weaponOrderIds.get(p.weaponIndex);
            if (there != null && !there.isEmpty()) launcherId = there;
        }
        if (source != null) {
            WeaponAPI placed = p.weaponIndex >= 0 && p.weaponIndex < source.weapons.length ? source.weapons[p.weaponIndex] : null;
            if (placed != null && launcherId.equals(placed.getId())) weapon = placed;
            if (weapon == null) weapon = named(source.ship, launcherId);
            if (weapon == null && !launcherId.equals(p.weaponId)) weapon = named(source.ship, p.weaponId);
        }
        // Not on its own ship here (it died before we joined, our copy's loadout differs, say), but some missiles
        // cannot be made without naming a launcher. Borrow one of the same name from another ship, of that side
        // first; only if there is none anywhere, any weapon of that side, and then the copy must never be left to
        // make its hit by itself (see strike): the mod's script would be told the wrong launcher.
        if (weapon == null) {
            WeaponAPI any = null;
            Puppet anyShip = null;
            for (int pass = 0; pass < 2 && weapon == null; pass++) {
                for (Puppet pp : puppets.values()) {
                    if (pp.fighter || (pass == 0) != (pp.owner == p.owner)) continue;
                    WeaponAPI w = named(pp.ship, launcherId);
                    if (w == null && !launcherId.equals(p.weaponId)) w = named(pp.ship, p.weaponId);
                    if (w != null) { weapon = w; source = pp; break; }
                    if (pass == 0 && any == null && pp.ship != null && !pp.ship.getAllWeapons().isEmpty()) { any = pp.ship.getAllWeapons().get(0); anyShip = pp; }
                }
            }
            if (weapon == null && source != null && !source.ship.getAllWeapons().isEmpty()) { any = source.ship.getAllWeapons().get(0); anyShip = source; }
            if (weapon == null && any != null) { weapon = any; source = anyShip; p.wrongLauncher = true; wrongLaunchers++; }
            if (weapon != null) { p.standIn = true; standIns++; }
        }
        // Built by its exact make where the host named one: a warhead released by another missile is its own
        // kind of missile, and going by the launcher alone would rebuild the missile that carried it.
        float age = clock - p.at;
        Vector2f at = new Vector2f(p.x + p.vx * age, p.y + p.vy * age);
        CombatEntityAPI e = null;
        ShipAPI ship = source == null ? null : source.ship;
        Throwable failure = null;
        if (!p.projId.isEmpty()) {
            try {
                e = engine.spawnProjectile(ship, weapon, p.weaponId, p.projId, at, p.facing, new Vector2f(0f, 0f));
            } catch (Throwable t) {
                failure = t;
            }
            if (e != null && !(e instanceof MissileAPI)) { engine.removeEntity(e); e = null; }
        }
        if (e == null) {
            try {
                e = engine.spawnProjectile(ship, weapon, p.weaponId, at, p.facing, new Vector2f(0f, 0f));
            } catch (Throwable t) {
                failure = t;
            }
        }
        if (e == null && failure != null) {
            // No launcher to name (its ship is not on our side of the link) and this missile insists on one.
            missilesUnbuilt++;
            compat.odd("missile:" + p.projId);
            if (!missing.contains("missile:" + p.weaponId + p.projId)) {
                missing.add("missile:" + p.weaponId + p.projId);
                Global.getLogger(WingmanClientPlugin.class).warn("Wingman: could not build a '" + p.projId + "' missile of weapon '" + p.weaponId + "' here (launcher "
                        + (weapon == null ? "not found" : "found") + ", ship " + (source == null ? "not found" : "found") + "): " + failure);
            }
            return;
        }
        if (!(e instanceof MissileAPI)) { // the weapon fires something that isn't a missile here
            if (e != null) engine.removeEntity(e);
            return;
        }
        builtHere++;
        settle(p, (MissileAPI) e, true);
    }

    private void settle(PendingMissile p, MissileAPI missile, boolean built) {
        MissilePuppet mp = new MissilePuppet();
        mp.launch = p;
        mp.builtHere = built;
        mp.builtAt = clock;
        mp.wantTarget = p.wantTarget;
        if (built) recentBuilt.add(mp);
        missiles.put(p.id, mp);
        takeOver(mp, missile, p);
    }

    /** Make this missile the stand-in for the host's: the host says where it is, its own script (if any) does the rest. */
    private void takeOver(MissilePuppet mp, MissileAPI missile, PendingMissile p) {
        mp.missile = missile;
        missile.setOwner(p.owner);
        // On this side a missile never hits anything by itself. Whether it hits, what, and exactly where is the
        // host's to say (see MISSILE_HIT); until then it passes through everything.
        CollisionClass was = untouchable.remove(missile);
        try {
            mp.collision = was != null ? was : missile.getCollisionClass();
            missile.setCollisionClass(CollisionClass.NONE);
        } catch (Throwable t) { /* it may then go off early on our screen; the host's version is put back */ }
        // A missile with a script of its own (a mod's, or the game's splitting warheads) keeps that script
        // running here, so the flash, sound and debris the script makes are the real ones. It needs the ship
        // and launcher it was fired from; without them it is a plain puppet like any other missile.
        boolean own = false;
        if (p.scripted && !p.standIn && missile.getSource() != null && missile.getWeapon() != null) {
            try {
                MissileAIPlugin ai = missile.getUnwrappedMissileAI();
                if (ai == null) ai = missile.getMissileAI();
                if (ai != null && !(ai instanceof GuardedMissileAI)) {
                    String cn = ai.getClass().getName();
                    boolean plain = cn.startsWith("com.fs.starfarer.combat.ai.") && !cn.contains("Mirv");
                    if (plain) throw new IllegalStateException(); // nothing special is steering this copy
                    // The game's own missile brains are left exactly as they are; a mod's is wrapped so that an
                    // error inside it switches that one script off instead of stopping the game.
                    if (!cn.startsWith("com.fs.starfarer.combat.")) missile.setMissileAI(new GuardedMissileAI(missile, ai));
                    own = true;
                    if (!missing.contains("script:" + cn)) {
                        missing.add("script:" + cn);
                        Dbg.info(WingmanClientPlugin.class, "Wingman missiles: '" + p.projId + "' runs its own script here (" + cn + ")");
                    }
                }
            } catch (Throwable t) {
                own = false;
            }
        }
        mp.scripted = own;
        // A launcher with a mod's script on it usually looks after its own shots: it lists each one as it is
        // fired and decides how it ends (a timed fuse, sticking to a hull, a special burst). Such a missile is
        // "tended": its flight clock is kept exactly on the host's so the script's timing comes out the same,
        // and when the host's copy is ended by that script, ours is left to its own copy of the script.
        mp.hostMaxFlight = p.maxFlight;
        mp.tended = false;
        try {
            WeaponAPI launcher = p.standIn ? null : missile.getWeapon();
            Object tender = launcher == null ? null : launcher.getEffectPlugin();
            if (tender != null && !tender.getClass().getName().startsWith("com.fs.starfarer.")) {
                mp.tended = true;
                // A copy we built was never "fired", so the script has not been told about it. Tell it.
                if (mp.builtHere && tender instanceof com.fs.starfarer.api.combat.OnFireEffectPlugin) {
                    ((com.fs.starfarer.api.combat.OnFireEffectPlugin) tender).onFire(missile, launcher, engine);
                    tendedTold++;
                }
                if (!missing.contains("tended:" + p.projId)) {
                    missing.add("tended:" + p.projId);
                    Dbg.info(WingmanClientPlugin.class, "Wingman missiles: '" + p.projId + "' is looked after by its launcher's script ("
                            + tender.getClass().getName() + "); its ending is left to that script");
                }
            }
        } catch (Throwable t) {
            compat.odd("script:" + p.projId);
        }
        if (!own) {
            try {
                missile.setMissileAI(new PuppetMissileAI(missile)); // the host steers; see PuppetMissileAI
            } catch (Throwable t) { /* falls back to easing against the local guidance */ }
        }
        if (mp.builtHere) missile.getVelocity().set(p.vx, p.vy);
        // Lifetime is the host's: how long it can fly, how long it has flown, and when it arms.
        try {
            if (p.maxFlight > 0f && Math.abs(missile.getMaxFlightTime() - p.maxFlight) > 0.05f) missile.setMaxFlightTime(p.maxFlight);
            missile.setFlightTime(Math.max(0f, p.flown + (clock - p.at)));
            if (p.arming >= 0f && mp.builtHere) missile.setArmingTime(p.arming);
        } catch (Throwable t) { /* older game: its own clock runs */ }
        byMissile.put(missile, mp);
    }

    /**
     * Armor and EMP damage. Local hits can't cause either (see makeInvulnerable), so what the ship shows is
     * exactly what the host reports: armor cell by cell, and which weapons and engines are knocked out.
     */
    private void applyDamage(Puppet pp, boolean withArmor) {
        if (damageBroken) return;
        try {
            DamageState.Ship d = pp.damage;
            ShipAPI ship = pp.ship;
            for (int i = 0; i < pp.weapons.length && i < 64; i++) {
                WeaponAPI w = pp.weapons[i];
                if (w == null) continue;
                boolean want = (d.weaponsDisabled & (1L << i)) != 0;
                if (want && !w.isDisabled()) w.disable();
                else if (!want && w.isDisabled()) w.repair();
                // Ammo is the host's count. Our own shots only look like they use ammo; the real ones are fired there.
                // On the ship in our hands (hideLatency) a count above ours is the host not yet having fired what we
                // have: taken only if it stays above for a second (a reload, a refill).
                if (i < d.ammo.length && d.ammo[i] >= 0 && w.usesAmmo() && w.getAmmo() != d.ammo[i]) {
                    boolean mine = pp.netId == ownId && cfg != null && cfg.hideLatency && cfg.predictOwnShip;
                    if (!mine || d.ammo[i] < w.getAmmo()) { w.setAmmo(d.ammo[i]); if (mine) ammoAbove.remove(w); }
                    else {
                        Float since = ammoAbove.get(w);
                        if (since == null) ammoAbove.put(w, clock);
                        else if (clock - since > 1f) { w.setAmmo(d.ammo[i]); ammoAbove.remove(w); }
                    }
                } else if (pp.netId == ownId) ammoAbove.remove(w);
            }
            ShipEngineControllerAPI ec = ship.getEngineController();
            List<ShipEngineControllerAPI.ShipEngineAPI> engines = ec == null ? null : ec.getShipEngines();
            if (engines != null) {
                if (d.flamedOut && !ec.isFlamedOut()) ec.forceFlameout(true);
                for (int i = 0; i < engines.size() && i < 32; i++) {
                    ShipEngineControllerAPI.ShipEngineAPI e = engines.get(i);
                    boolean want = d.flamedOut || (d.enginesDisabled & (1 << i)) != 0;
                    if (want && !e.isDisabled()) e.disable();
                    else if (!want && e.isDisabled()) e.repair();
                }
            }
            if (!withArmor) return;
            ArmorGridAPI grid = ship.getArmorGrid();
            float[][] cells = grid == null ? null : grid.getGrid();
            if (cells == null || cells.length != d.gridWidth || cells.length == 0 || cells[0].length != d.gridHeight) return;
            float max = grid.getMaxArmorInCell();
            boolean changed = false;
            for (int x = 0; x < d.gridWidth; x++) {
                for (int y = 0; y < d.gridHeight; y++) {
                    float want = (d.armor[x * d.gridHeight + y] & 0xFF) / 255f * max;
                    if (Math.abs(cells[x][y] - want) <= max / 255f) continue;
                    grid.setArmorValue(x, y, want);
                    changed = true;
                }
            }
            if (changed) {
                ship.syncWithArmorGridState();
                ship.syncWeaponDecalsWithArmorDamage();
            }
        } catch (Throwable t) {
            damageBroken = true;
            Global.getLogger(WingmanClientPlugin.class).error("Wingman: showing armor/EMP damage failed, that sync is off for this battle", t);
        }
    }

    /**
     * Guard rail: a ship the host still has must exist here, alive. If the local game has destroyed or dropped
     * one anyway (some script, an explosion that slipped through), it is built again from the host's
     * description and, if it was ours, we are put back at its helm. Checked twice a second.
     */
    /**
     * The host's ship is retreating: so is the copy. This game keeps a ship that isn't retreating inside the map,
     * so a copy leaving by the edge was held back (Dec 6 timelines: enemies fleeing off the top at 600 units a
     * second shown up to 1,100 units short, put forward by each update and pulled back again; everywhere else
     * copies were within 15 units of the host's ships nine times in ten).
     */
    private void retreatLikeHost(Puppet pp) {
        try {
            if (pp.ship != null && !pp.ship.isRetreating()) {
                pp.ship.setRetreating(true, false);
                retreatsMirrored++;
                Dbg.info(WingmanClientPlugin.class, "Wingman: " + pp.ship.getHullSpec().getHullId() + " retreats on the host; retreating here too");
            }
        } catch (Throwable t) { /* held inside the map as before */ }
    }
    private int retreatsMirrored;

    private void rescueLostShips() {
        if (hostEnded) return; // the battle is over and being left: ships the game clears away now stay gone
        long now = System.currentTimeMillis();
        if (now - lastRescueMillis < 500) return;
        lastRescueMillis = now;
        List<Puppet> lost = null;
        for (Puppet pp : puppets.values()) {
            if (pp.info == null || pp.module) continue; // (a module can't be built by itself)
            if (!pp.ship.isHulk() && pp.ship.isAlive() && engine.isEntityInPlay(pp.ship)) continue;
            if (pp.leftByRetreat()) continue; // gone off the edge here a moment before the host says so: not rebuilt
            if (lost == null) lost = new ArrayList<Puppet>();
            if (lost.size() >= 8) break; // a few per pass; the rest on the next one
            lost.add(pp);
        }
        if (lost == null) return;
        for (Puppet old : lost) {
            if (old.rebuilds >= 3) continue; // something keeps killing it; don't fight forever
            boolean wasOurs = old.netId == ownId && (engine.getPlayerShip() == old.ship || engine.getPlayerShip() == placeholder);
            puppets.remove(old.netId);
            byShip.remove(old.ship);
            if (engine.getPlayerShip() == old.ship) toPlaceholder();
            if (engine.isEntityInPlay(old.ship)) engine.removeEntity(old.ship);
            if (old.target != null) { old.info.x = old.target.x; old.info.y = old.target.y; old.info.facing = old.target.facing; }
            spawn(old.info);
            Puppet fresh = puppets.get(old.netId);
            Global.getLogger(WingmanClientPlugin.class).warn("Wingman guard: " + old.info.hullId + " '" + old.info.name
                    + "' was lost or destroyed here but is alive on the host; " + (fresh != null ? "rebuilt" : "could not be rebuilt"));
            if (fresh == null) { // could not be rebuilt: keep the old record and stop trying
                old.rebuilds = 3;
                skippedIds.remove(old.netId); // it is still counted as a ship we have, not one we never built
                puppets.put(old.netId, old);
                byShip.put(old.ship, old);
                continue;
            }
            fresh.rebuilds = old.rebuilds + 1;
            fresh.target = old.target;
            fresh.targetAt = old.targetAt;
            fresh.angles = old.angles;
            fresh.damage = old.damage;
            if (fresh.damage != null) applyDamage(fresh, true);
            if (wasOurs) {
                engine.setPlayerShipExternal(fresh.ship);
                lastPlayerShip = fresh.ship; // same ship as far as the host is concerned: no new claim needed
            }
        }
    }

    /** Put a puppet on the side the host says it is on (0 = the players, 1 = the enemy). */
    private static void setSide(ShipAPI ship, int owner) {
        if (ship.getOwner() != owner) ship.setOwner(owner);
        if (ship.getOriginalOwner() != owner) ship.setOriginalOwner(owner);
        try {
            if (ship.getWing() != null && ship.getWing().getWingOwner() != owner) ship.getWing().setWingOwner(owner);
        } catch (Throwable t) { /* wing bookkeeping is a nicety */ }
    }

    /**
     * Local hits must never change anything: only the host decides damage. Armor and EMP damage are switched
     * off outright. Hull damage is cut to one ten-thousandth instead of zero, because the game treats a ship
     * that takes exactly zero hull damage as "not targetable": no hover info, no R targeting, and autofire
     * ignores it. What little gets through is overwritten by the host's hull value every frame anyway.
     */
    private static void makeInvulnerable(ShipAPI ship) {
        MutableShipStatsAPI stats = ship.getMutableStats();
        stats.getHullDamageTakenMult().modifyMult(NO_DAMAGE, HULL_TRICKLE);
        stats.getArmorDamageTakenMult().modifyMult(NO_DAMAGE, 0f);
        stats.getEmpDamageTakenMult().modifyMult(NO_DAMAGE, 0f);
        try { // a wreck here breaks up when the host's does, never by itself
            stats.getBreakProb().modifyMult(NO_DAMAGE, 0f);
        } catch (Throwable t) { /* older game: wrecks may break up on their own */ }
        try {
            stats.getFighterRefitTimeMult().modifyMult(NO_DAMAGE, 100000f);
        } catch (Throwable t) { /* only reduces flicker at the launch bays */ }
    }

    private void destroy(ShipAPI ship) {
        MutableShipStatsAPI stats = ship.getMutableStats();
        stats.getHullDamageTakenMult().unmodify(NO_DAMAGE);
        stats.getArmorDamageTakenMult().unmodify(NO_DAMAGE);
        // A small hit on a hull at almost nothing: it dies as from any hit, without a huge one's effects (and scripts
        // that react to the damage done); the big one only if that didn't do it.
        try {
            ship.setHitpoints(Math.min(ship.getHitpoints(), 0.01f));
            engine.applyDamage(ship, ship.getLocation(), 10f, DamageType.HIGH_EXPLOSIVE, 0f, true, false, null);
        } catch (Throwable t) { /* the big one below */ }
        if (ship.getHitpoints() > 0f) engine.applyDamage(ship, ship.getLocation(), 10000000f, DamageType.HIGH_EXPLOSIVE, 0f, true, false, null);
    }

    /** The placeholder is the ship in our hands (drawn, if unseen) rather than parked (not drawn). */
    private boolean placeholderShown = true;

    // ---- the teammate camera: with no ship of our own, whom the camera rides along with ----------------------------

    /** Watching: whose ship the camera follows (a ship id; -1: the host's), or a free camera moved with W A S D. */
    private int watchId = -1;
    private boolean freeCam, watchHinted;
    private static final int KEY_LBRACKET = 26, KEY_RBRACKET = 27, KEY_W = 17, KEY_A = 30, KEY_S = 31, KEY_D = 32;
    /** How fast the free camera moves, map units a second at normal zoom. */
    private static final float FREE_CAM_SPEED = 1500f;

    /** Who can be watched, in order: the host, then the other players flying a ship (ship ids); names alongside. */
    private List<int[]> watchable(List<String> names) {
        List<int[]> out = new ArrayList<int[]>();
        Puppet host = puppets.get(hostFlagship);
        if (host != null) { out.add(new int[] { hostFlagship, 1 }); names.add(lobby != null && lobby.hostName != null && !lobby.hostName.isEmpty() ? lobby.hostName : "the host"); }
        if (lobby != null) {
            for (Lobby.Entry e : lobby.players) {
                if (e.shipNetId < 0 || e.shipNetId == ownId || e.shipNetId == hostFlagship || !puppets.containsKey(e.shipNetId)) continue;
                out.add(new int[] { e.shipNetId, e.slot });
                names.add(e.name);
            }
        }
        return out;
    }

    /** [ and ] while watching: the previous or next player, with a free camera between the last and the first. */
    private void watchCameraKeys(List<InputEventAPI> events) {
        if (placeholder == null || engine.getPlayerShip() != placeholder || joinScreen) return;
        for (InputEventAPI e : events) {
            if (e.isConsumed() || !e.isKeyDownEvent() || e.isRepeat() || e.isCtrlDown() || e.isAltDown()) continue;
            int key = e.getEventValue();
            if (key != KEY_LBRACKET && key != KEY_RBRACKET) continue;
            e.consume();
            List<String> names = new ArrayList<String>();
            List<int[]> who = watchable(names);
            // positions in the cycle: 0..n-1 the players, n the free camera
            int n = who.size(), at = n;
            if (!freeCam) {
                at = 0;
                for (int i = 0; i < n; i++) if (who.get(i)[0] == (watchId < 0 ? hostFlagship : watchId)) at = i;
            }
            at = (at + (key == KEY_RBRACKET ? 1 : n)) % (n + 1);
            freeCam = at == n;
            if (freeCam) {
                Ui.say(engine, "Co-op: free camera. W A S D move it; [ and ] go back to the players.");
            } else {
                watchId = who.get(at)[0];
                Ui.say(engine, "Co-op: watching " + names.get(at) + ".");
            }
        }
    }

    private void keepPlaceholderOutOfTheWay() {
        if (placeholder == null) return;
        boolean inUse = engine.getPlayerShip() == placeholder;
        if (inUse && !watchHinted && !joinScreen && !puppets.isEmpty() && clock > 3f && !(lobby != null && lobby.readyCheck)) {
            watchHinted = true;
            Ui.say(engine, "Co-op: no ship of your own: the camera follows the host. [ and ] switch to other players, or a free camera.");
        }
        Puppet follow = watchId >= 0 ? puppets.get(watchId) : null;
        if (follow == null || follow.ship.isHulk() || !engine.isEntityInPlay(follow.ship)) { follow = puppets.get(hostFlagship); if (watchId >= 0 && !freeCam) watchId = -1; }
        Vector2f loc = placeholder.getLocation();
        if (inUse && freeCam) { // a camera of its own, moved with W A S D (faster zoomed out)
            float amount = 0f, zoom = 1f;
            try { amount = engine.getElapsedInLastFrame(); zoom = Math.max(0.5f, engine.getViewport().getViewMult()); } catch (Throwable t) { /* stays */ }
            if (engine.isPaused()) amount = 0f;
            float dx = 0f, dy = 0f;
            if (org.lwjgl.input.Keyboard.isKeyDown(KEY_W)) dy += 1f;
            if (org.lwjgl.input.Keyboard.isKeyDown(KEY_S)) dy -= 1f;
            if (org.lwjgl.input.Keyboard.isKeyDown(KEY_A)) dx -= 1f;
            if (org.lwjgl.input.Keyboard.isKeyDown(KEY_D)) dx += 1f;
            float step = FREE_CAM_SPEED * zoom * amount;
            float mw = 0f, mh = 0f;
            try { mw = engine.getMapWidth(); mh = engine.getMapHeight(); } catch (Throwable t) { /* no bounds known */ }
            float nx = loc.x + dx * step, ny = loc.y + dy * step;
            if (mw > 0f && mh > 0f) { nx = Math.max(-mw / 2f, Math.min(mw / 2f, nx)); ny = Math.max(-mh / 2f, Math.min(mh / 2f, ny)); }
            loc.set(nx, ny);
        } else if (inUse && follow != null) { // watching: ride along with them so the camera shows the fight and ships are in reach
            loc.set(follow.ship.getLocation().x, follow.ship.getLocation().y);
        } else if (!inUse) {
            // Flying a ship of our own: parked in a far corner. Unseen as it is, the game still draws its flux, hull and
            // CR bars, which sat on the host's ship as a second set (with this ship's CR) while it rode along.
            float mw = 0f, mh = 0f;
            try { mw = engine.getMapWidth(); mh = engine.getMapHeight(); } catch (Throwable t) { /* unknown: stays where it is */ }
            if (mw > 0f && mh > 0f) loc.set(-mw / 2f + mw * 0.04f, -mh / 2f + mh * 0.06f); // (well inside the edge: nothing there counts as retreating)
        }
        if (inUse != placeholderShown) {
            placeholderShown = inUse;
            try { placeholder.setDoNotRender(!inUse); } catch (Throwable t) { /* invisible all the same */ }
        }
        placeholder.getVelocity().set(0f, 0f);
        placeholder.setAlphaMult(0f);
        placeholder.setHoldFireOneFrame(true);
        placeholder.blockCommandForOneFrame(ShipCommand.FIRE);
        placeholder.blockCommandForOneFrame(ShipCommand.ACCELERATE);
        placeholder.blockCommandForOneFrame(ShipCommand.ACCELERATE_BACKWARDS);
        placeholder.blockCommandForOneFrame(ShipCommand.STRAFE_LEFT);
        placeholder.blockCommandForOneFrame(ShipCommand.STRAFE_RIGHT);
    }

    private boolean systemsBroken;
    private static final ShipSystemAPI.SystemState[] STAGES = ShipSystemAPI.SystemState.values();

    private static boolean running(ShipSystemAPI.SystemState s) {
        return s == ShipSystemAPI.SystemState.IN || s == ShipSystemAPI.SystemState.ACTIVE;
    }

    /**
     * Bring one system on our copy of a ship into the stage the host's is in. Left alone while the two agree,
     * so the system runs through its stages by its own clock. A copy that is running while the host's is not
     * (or the reverse) is corrected at once; smaller differences (charging up here, already active there) are
     * given a quarter of a second to sort themselves out first. On the ship in our own hands the system answers
     * to our own keys, and is only corrected if the host still disagrees after most of a second, which is what
     * happens when the real ship could not do what we asked. Returns how long the two have disagreed.
     */
    private float followSystem(ShipAPI ship, ShipSystemAPI sys, int hostStage, float hostLevel, boolean own, float apart, float amount) {
        if (sys == null) return 0f;
        ShipSystemAPI.SystemState want = STAGES[Math.max(0, Math.min(STAGES.length - 1, hostStage))];
        ShipSystemAPI.SystemState have = sys.getState();
        if (have == want) return 0f;
        // Idle and cooling down both mean "at rest". Our copy runs its own cooldown, which need not end on the
        // same frame as the host's, and forcing one into the other only makes them trade places again.
        boolean restHave = have == ShipSystemAPI.SystemState.IDLE || have == ShipSystemAPI.SystemState.COOLDOWN;
        boolean restWant = want == ShipSystemAPI.SystemState.IDLE || want == ShipSystemAPI.SystemState.COOLDOWN;
        if (restHave && restWant) return 0f;
        apart += amount;
        boolean opposite = running(have) != running(want);
        // (On ours, at least a round trip and a little: on a slow link the host's answer to our key takes longer
        // than 0.8 s, and the system was switched off here before the host had even started it.)
        float patience = own ? Math.max(0.8f, roundTrip > 0f ? Math.min(2f, roundTrip + 0.3f) : 0.8f) : opposite ? 0f : 0.25f;
        if (apart < patience) return apart;
        float progress = want == ShipSystemAPI.SystemState.IN ? hostLevel
                : want == ShipSystemAPI.SystemState.OUT ? 1f - hostLevel : 0f;
        // A mod's system that has not proved itself here yet is noted before it is switched on; one that took
        // the game down before is left off (see SystemWatch).
        if (running(want) && !watch.allow(sys, cfg == null ? null : cfg.neverMirrorSystems)) return 0f;
        if (ship != null && restHave) {
            // Starting a ship system from rest. Pushing it straight into "running" skips whatever the system
            // does when it is really switched on, and some need that: a teleporter works out where it is going
            // at that moment, and without it the game itself fails a frame later. So the system is switched on
            // the proper way first. If it still has not started a moment later (this copy's flux or cooldown
            // stood in the way), it is pushed, so that whatever the host's ship is doing always shows here,
            // stage by stage. Only a teleporter is never pushed.
            if (!running(want)) return 0f; // the host's is already winding down: nothing worth starting here
            // A teleporter on someone else's ship is not run here at all: this copy can't know where the real
            // one is going, and would jump somewhere else first. It simply appears where the host's does.
            if (!own && teleports(sys)) return 0f;
            // Drones are the host's, like fighters: its drones are shown here as copies, so a drone system on
            // someone else's ship is not run here at all and launches nothing of its own.
            if (!own && sys instanceof com.fs.starfarer.api.combat.DroneLauncherShipSystemAPI) return 0f;
            boolean tryNow = apart - amount < patience || (int) (apart * 2f) != (int) ((apart - amount) * 2f); // at once, then twice a second
            if (!own && tryNow) {
                try {
                    if (sys.getCooldownRemaining() > 0f) sys.setCooldownRemaining(0f);
                    if (sys.getMaxAmmo() > 0 && sys.getAmmo() < 1) sys.setAmmo(1);
                    ship.useSystem();
                    systemsStarted++;
                } catch (Throwable th) { /* it stays off here */ }
            }
            if (teleports(sys) || apart < patience + 0.3f) return apart;
        }
        if (running(have) && restWant) {
            // Stopping one that runs here while the host's has stopped: switched off the proper way first, so it
            // winds down and starts its real cooldown, as on the host. Some mods count on that cooldown: UAF's
            // Isenoria keeps its pilot in a Rafflesya only while Rafflesya Control is on or cooling down.
            boolean tryNow = apart - amount < patience || (int) (apart * 2f) != (int) ((apart - amount) * 2f);
            if (tryNow) {
                try { sys.deactivate(); systemsStopped++; } catch (Throwable th) { /* pushed below */ }
            }
            if (apart < patience + 0.3f) return apart;
        }
        sys.forceState(want, Math.max(0f, Math.min(1f, progress)));
        // Pushed into running from rest (this copy couldn't start it itself): the system's own sound, which only
        // a proper start plays, so the host's ship is heard switching it on here as well.
        if (restHave && running(want)) {
            try {
                String sound = sys.getSpecAPI() == null ? null : sys.getSpecAPI().getUseSound();
                if (sound != null && !sound.isEmpty() && ship != null) { Global.getSoundPlayer().playSound(sound, 1f, 1f, ship.getLocation(), ship.getVelocity()); systemSoundsPlayed++; }
            } catch (Throwable th) { /* silent, as before */ }
        }
        // A cooldown pushed in from outside may start with nothing left of it, which reads as idle at once. The
        // host's has only just begun: give this copy its full length, which then runs down by its own clock.
        if (want == ShipSystemAPI.SystemState.COOLDOWN) {
            try { if (sys.getCooldownRemaining() <= 0f && sys.getCooldown() > 0f) sys.setCooldownRemaining(sys.getCooldown()); }
            catch (Throwable th) { /* left as the game made it */ }
        }
        if (own) sysForcedAt = clock; // our doing, not the player's: not to be counted as a use
        systemsForced++;
        return 0f;
    }
    private int systemsForced, systemsStarted, systemsStopped, systemSoundsPlayed, overloadsHeard;
    private int statsHeldBack;

    /** On the ship we fly: each script value as we last left it, and when this game's scripts last changed one. */
    private final Map<String, Object> ownNoteLeft = new HashMap<String, Object>();
    private final Map<String, Float> ownNoteChanged = new HashMap<String, Float>();
    private int ownNoteShip = -1, ownNotesKept;

    /** Has this game's own script changed this value on our ship lately (since we last left it)? */
    /** Script values holding a ship or missile not built here yet, tried again for 5 s (with when they came). */
    private final List<wingman.net.Extras.Note> refsWaiting = new ArrayList<wingman.net.Extras.Note>();
    private final List<Float> refsWaitingSince = new ArrayList<Float>();
    private float refsTriedAt;

    /** The waiting script values, twice a second: put once their ship or missile is here, dropped after 5 s. */
    private void retryRefs() {
        if (refsWaiting.isEmpty() || clock - refsTriedAt < 0.5f) return;
        refsTriedAt = clock;
        for (int i = refsWaiting.size() - 1; i >= 0; i--) {
            int r = putRefNote(refsWaiting.get(i));
            if (r > 0) notesApplied++;
            if (r >= 0 || clock - refsWaitingSince.get(i) > 5f) { refsWaiting.remove(i); refsWaitingSince.remove(i); }
        }
    }

    /**
     * Put a script value that is one of the host's ships or missiles (as our copy of it) or a point, into the store
     * of the ship, missile or battle it belongs to here. Left alone where the value here is of another sort (then it
     * isn't the same script's). Returns 1 if put, 0 if nothing to do, -1 if its ship or missile isn't here yet.
     */
    private int putRefNote(wingman.net.Extras.Note n) {
        Map<String, Object> data;
        if (n.onMissile) {
            MissilePuppet holder = missiles.get(n.ship);
            if (holder == null || holder.missile == null) return -1;
            data = holder.missile.getCustomData();
        } else if (n.ship < 0) {
            data = engine == null ? null : engine.getCustomData();
        } else {
            Puppet holder = puppets.get(n.ship);
            if (holder == null || holder.ship == null) return -1;
            if (n.ship == ownId && ownNoteLocal(holder.ship, n.key)) { ownNotesKept++; return 0; }
            data = holder.ship.getCustomData();
        }
        if (data == null) return 0;
        Object cur = data.get(n.key);
        switch (n.kind) {
            case wingman.net.Extras.SHIP_REF: {
                if (cur != null && !(cur instanceof ShipAPI)) return 0;
                Puppet t = n.whole < 0 ? null : puppets.get((int) n.whole);
                if (t == null || t.ship == null) return n.whole < 0 ? 0 : -1;
                if (cur == t.ship) return 0;
                data.put(n.key, t.ship);
                return 1;
            }
            case wingman.net.Extras.MISSILE_REF: {
                if (cur != null && !(cur instanceof MissileAPI)) return 0;
                MissilePuppet t = n.whole < 0 ? null : missiles.get((int) n.whole);
                if (t == null || t.missile == null) return n.whole < 0 ? 0 : -1;
                if (cur == t.missile) return 0;
                data.put(n.key, t.missile);
                return 1;
            }
            case wingman.net.Extras.POINT: {
                float x = (float) n.number;
                if (cur instanceof Vector2f) { // the same object scripts may hold on to: moved, not replaced
                    Vector2f at = (Vector2f) cur;
                    if (Math.abs(at.x - x) < 0.5f && Math.abs(at.y - n.y) < 0.5f) return 0;
                    at.set(x, n.y);
                    return 1;
                }
                if (cur != null) return 0;
                data.put(n.key, new Vector2f(x, n.y));
                return 1;
            }
            default:
                return 0;
        }
    }

    /** A bonus's value at base 0 on the host (its "#0" partner), NaN if not told. */
    private float hostAt0(Puppet pp, String name) {
        if (pp.hostMore == null) return Float.NaN;
        Integer k = statByName.get(name);
        Float v = k == null ? null : pp.hostMore.get(k);
        return v == null ? Float.NaN : v;
    }

    /**
     * The ship's other stats (MoreStats) made the host's, bonuses with their value at base 0 ("#0") so they are right
     * at every base; a stat the host let go of is let go of here, once. "s:" entries belong to ShipStats' list.
     */
    private void forceMore(Puppet pp, MutableShipStatsAPI stats) {
        if (pp.hostMore == null || pp.hostMore.isEmpty()) return;
        for (Iterator<Map.Entry<Integer, Float>> it = pp.hostMore.entrySet().iterator(); it.hasNext();) {
            Map.Entry<Integer, Float> e = it.next();
            String name = hostStatNames.get(e.getKey());
            if (name == null) continue; // its name hasn't come yet
            float v = e.getValue();
            if (name.endsWith("#0") || name.startsWith("s:")) { if (v != v) it.remove(); continue; } // used with their partners
            Object stat = MoreStats.resolve(stats, name);
            if (stat != null && MoreStats.force(stat, v, hostAt0(pp, name + "#0"))) moreFixes++;
            if (v != v) it.remove();
        }
    }

    private boolean ownNoteLocal(ShipAPI ship, String key) {
        if (ownNoteShip != ownId) { ownNoteShip = ownId; ownNoteLeft.clear(); ownNoteChanged.clear(); }
        Object cur = ship.getCustomData() == null ? null : ship.getCustomData().get(key);
        if (ownNoteLeft.containsKey(key) && !eqNote(cur, ownNoteLeft.get(key))) {
            ownNoteChanged.put(key, clock);
            ownNoteLeft.put(key, cur);
        }
        Float at = ownNoteChanged.get(key);
        float window = Math.max(0.5f, roundTrip > 0f ? Math.min(1.5f, roundTrip + 0.3f) : 0.5f);
        return at != null && clock - at < window;
    }

    private static boolean eqNote(Object a, Object b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        if (a instanceof Number && b instanceof Number) return ((Number) a).doubleValue() == ((Number) b).doubleValue();
        return a.equals(b);
    }

    /**
     * Can a ship's stats be compared with the host's now? Not while its system or phase cloak is starting or
     * ending on either side, or runs on one side only, nor for a moment after (figures from before the change
     * are still on their way). Both sides put the system's own changes on the stats (a burn drive's speed, an ammo
     * feeder's rate of fire, a phase cloak's time flow), a moment apart: a correction worked out across that moment
     * doubled them or took them away until the next one. On the ship you fly, whose system starts a round trip
     * before the host's, that was every use: an ammo feeder fired at its normal rate at first, and at double rate
     * for a moment after it had ended. A system this copy doesn't run at all (a teleporter, drones, one held back
     * by SystemWatch) puts nothing on the stats here, so the host's are taken as they are.
     */
    private boolean statsSettled(Puppet pp, Snapshot.ShipState t, boolean own) {
        boolean agree;
        try {
            agree = stagesAgree(pp.ship.getSystem(), t.system, !own && notRunHere(pp.ship.getSystem()))
                    && stagesAgree(pp.ship.getPhaseCloak(), t.cloak, false);
        } catch (Throwable th) {
            return true;
        }
        if (!agree) {
            pp.statsHoldUntil = clock + Math.max(0.25f, roundTrip > 0f ? Math.min(1f, roundTrip + 0.1f) : 0.25f);
            statsHeldBack++;
            return false;
        }
        return clock >= pp.statsHoldUntil;
    }

    /** Both at rest (idle or cooling down) or both fully on; a stage between (charging up or down) never agrees. */
    private static boolean stagesAgree(ShipSystemAPI sys, int hostStage, boolean notRunHere) {
        if (sys == null || notRunHere) return true;
        int here = stageClass(sys.getState().ordinal()), there = stageClass(hostStage);
        return here == there && here != 1;
    }

    /** 0 at rest (idle, cooldown), 1 changing (charging up or down), 2 on. */
    private static int stageClass(int stage) {
        return stage == 2 ? 2 : stage == 1 || stage == 3 ? 1 : 0;
    }

    /** A system that followSystem never runs on a copy of someone else's ship. */
    private boolean notRunHere(ShipSystemAPI sys) {
        if (sys == null) return false;
        try {
            if (teleports(sys) || sys instanceof com.fs.starfarer.api.combat.DroneLauncherShipSystemAPI) return true;
            return watch.blocked(sys, cfg == null ? null : cfg.neverMirrorSystems);
        } catch (Throwable th) {
            return false;
        }
    }

    // ---- How a teleport looks on someone else's ship ----
    // A teleporter (vanilla Phase Skimmer, mods' blinks) is never run on a copy of someone else's ship: the copy
    // can't know where the real one is going, and the game fails if one is pushed into its stages. So none of its
    // look appeared either: the copy simply turned up where the host's was. It is drawn here instead, from the
    // system's own description: its shimmer while the host's system runs, its sound when it starts, and a fading
    // image left where the ship jumped from.
    private static final Object BLINK = new Object();
    private static final java.awt.Color BLINK_COLOR = new java.awt.Color(150, 110, 255, 170);
    private boolean blinkBroken;

    private void teleportLook(Puppet pp, Snapshot.ShipState t) {
        if (blinkBroken) return;
        try {
            ShipSystemAPI sys = pp.ship.getSystem();
            if (sys == null || !teleports(sys)) return;
            boolean on = t.system >= 1 && t.system <= 3; // charging up, on, or charging down on the host
            com.fs.starfarer.api.combat.ShipSystemSpecAPI spec = sys.getSpecAPI();
            if (on) {
                if (!pp.blinking) {
                    String sound = spec == null ? null : spec.getUseSound();
                    if (sound != null && !sound.isEmpty()) Global.getSoundPlayer().playSound(sound, 1f, 1f, pp.ship.getLocation(), pp.ship.getVelocity());
                }
                java.awt.Color c = spec == null ? null : spec.getJitterEffectColor();
                if (c == null && spec != null) c = spec.getEffectColor1();
                if (c == null) c = BLINK_COLOR;
                int copies = spec == null || spec.getJitterCopies() <= 0 ? 5 : spec.getJitterCopies();
                float range = spec == null || spec.getJitterRange() <= 0f ? 10f : spec.getJitterRange();
                float level = t.system == 2 ? 1f : Math.max(0.2f, t.systemLevel);
                pp.ship.setJitter(BLINK, c, level, copies, range);
                pp.blinkSeen = clock;
            }
            pp.blinking = on;
        } catch (Throwable th) {
            blinkBroken = true;
            Global.getLogger(WingmanClientPlugin.class).warn("Wingman: teleport effects on other ships can't be drawn here", th);
        }
    }

    /** The copy of a teleporting ship has just been moved to where the host's arrived: leave an image where it was. */
    private void teleportTrail(Puppet pp, float offX, float offY) {
        if (blinkBroken || offX * offX + offY * offY < 100f * 100f) return;
        try {
            ShipSystemAPI sys = pp.ship.getSystem();
            if (sys == null || !teleports(sys)) return; // some other jump (a script moved it): nothing to draw
            com.fs.starfarer.api.combat.ShipSystemSpecAPI spec = sys.getSpecAPI();
            java.awt.Color c = spec == null ? null : spec.getJitterEffectColor();
            if (c == null && spec != null) c = spec.getEffectColor1();
            if (c == null) c = BLINK_COLOR;
            // offset from where the ship now is, standing still, fading out over half a second
            pp.ship.addAfterimage(c, offX, offY, 0f, 0f, 5f, 0f, 0.1f, 0.5f, true, true, false);
            if (clock - pp.blinkSeen > 1f) { // its system's stages were missed (a short one): its sound at least
                String sound = spec == null ? null : spec.getUseSound();
                if (sound != null && !sound.isEmpty()) Global.getSoundPlayer().playSound(sound, 1f, 1f, pp.ship.getLocation(), pp.ship.getVelocity());
            }
            blinksDrawn++;
        } catch (Throwable th) {
            blinkBroken = true;
            Global.getLogger(WingmanClientPlugin.class).warn("Wingman: teleport effects on other ships can't be drawn here", th);
        }
    }
    private int blinksDrawn;
    private final LocalDamage localDamage = new LocalDamage();
    private boolean statsBroken, hurtsBroken, damageListening;
    private int frame, statFixes, notesApplied, hurtsSeen, hurtsPlayed, shotsMadeUp, shotsHeld;
    private long statFixedMask;
    private int scriptEndsSeen, scriptEndsLocal, scriptEndsPlain, tendedTold;
    private final Set<String> plainEndWarned = new HashSet<String>();
    /**
     * Does this system move the ship by teleporting it? Such a system works out where it is going at the moment it
     * is really switched on, so it must never be pushed into a stage (the game fails if it is), and is never run on
     * a copy of someone else's ship. Told from its description and learned by watching: see Movers.
     */
    private boolean teleports(ShipSystemAPI sys) {
        return Movers.jumps(sys);
    }
    /**
     * How fast the host's battle is really running compared with ours, 1 = the same. A host whose frame rate is
     * low runs its battle slower than the clock (the game slows down rather than skip ahead); if ours kept
     * running at full speed, everything here would race ahead of the host between updates and be hauled back
     * at each one, the faster the thing the worse. So our battle is run at the host's real pace.
     */
    private float pace = 1f, loggedPace = 1f, hostRate = 1f;
    private long hostRateWall;
    private int paceLogs;
    private long paceWall;
    private float paceHost, paceClock, paceMult;
    private boolean paceBroken;

    private void keepPace(Snapshot snap) {
        if (paceBroken) return;
        try {
            long wall = System.nanoTime();
            boolean restart = paceWall == 0 || snap.paused || engine.isPaused() || Math.abs(hostTimeMult - paceMult) > 0.001f
                    || wall - paceWall > 3000000000L || snap.hostTime < paceHost;
            if (restart) { paceWall = wall; paceHost = snap.hostTime; paceClock = clock; paceMult = hostTimeMult; return; }
            boolean toldNow = hostRateWall != 0L && wall - hostRateWall < 3000000000L;
            // judged over half a second at a time when the host tells its pace, two seconds when judged from arrivals
            // (their timing wobbles with the link: over half a second ours swung 83% to 110% and back every second)
            if (wall - paceWall < (toldNow ? 500000000L : 2000000000L)) return;
            // How far the host's battle ran meanwhile: from the pace it tells (its battle time against its own wall
            // clock), else from its clock in the updates. Until 0.9.4 always the latter, so a link whose delay grew
            // (the updates coming later and later) looked like the host's battle slowing, and one draining like it
            // speeding: ours was slowed (to as little as a quarter) and sped up by turns, everything pulled to and fro.
            boolean told = hostRateWall != 0L && wall - hostRateWall < 3000000000L;
            float hostRan = told ? hostRate * (wall - paceWall) / 1e9f : snap.hostTime - paceHost, weRan = clock - paceClock;
            paceWall = wall; paceHost = snap.hostTime; paceClock = clock;
            if (weRan < 0.05f || hostRan < 0.02f) return;
            float ratio = hostRan / weRan;                 // below 1: the host's battle is running slower than ours
            if (Math.abs(ratio - 1f) < 0.03f) return;      // near enough; don't fidget
            // Told: moved a third of the way (the host's figure is smoothed and a moment old; 70% overshot, 69% to
            // 110% and back within seconds). Judged from arrivals: as ever.
            pace = Math.max(0.25f, Math.min(1.1f, pace * (1f + (ratio - 1f) * 0.35f))); // (a third of the way: 70% overshot either way)
            if (Timeline.on(this)) timelineEvent("pace " + Math.round(pace * 100f) + " " + (told ? "told" : "judged"));
            if (Math.abs(pace - loggedPace) > 0.1f) {
                loggedPace = pace;
                Dbg.info(WingmanClientPlugin.class, "Wingman pace: this battle is now run at " + Math.round(pace * 100f) + "% speed to keep time with the host's ("
                        + (pace < 1f ? "the host's battle is running slow, usually a low frame rate there" : "this PC's battle was falling behind the host's") + ")");
                if (pace < 0.85f && paceLogs++ < 3) Global.getLogger(WingmanClientPlugin.class).info("Wingman pace: this battle slowed to "
                        + Math.round(pace * 100f) + "% to keep time with the host's (" + (told ? "the host says its battle runs at " + Math.round(hostRate * 100f)
                        + "% of real time, usually a low frame rate there" : "judged from when updates arrive: the host's Wingman is older") + ")");
            }
        } catch (Throwable t) {
            paceBroken = true;
            pace = 1f;
        }
    }

    // How late each of the last few updates was (see SNAPSHOT).
    private final float[] gaps = new float[8];
    private int gapNext, gapCount, lateN;
    private float gapMin, lateSum;
    /** How late updates arrive lately, on average (s, uncapped up to half a second): the link's unevenness (see Motion.Knocks.hold). */
    private float lateEma;
    private int bufferLogs;
    /** The jitter buffer's clock (see Smoother.Delay); fed every update, advanced every frame. */
    private final Smoother.Delay bufferClock = new Smoother.Delay();
    private int bufferedFrames, bufferedBetween;

    /** Smooth corrections are in use (on by themselves, or because the jitter buffer needs them), and the clocks are known. */
    /** The host time of the newest update taken in (-1: none yet); updates older than it are passed over. */
    private float newestHostTime = -1f;
    /** Updates passed over as older than one already taken in (this battle; since the last log line). */
    private int staleUpdates, staleWindow;

    private long lastSnapWall;
    private float tlLast = -1f;
    private boolean tlBegun;

    /** The host time this PC is showing other ships at (what the buffer or the plain guess-on aims for). */
    float showingHostTime() { return shipShow(); }

    /** The plain aim before ShowClock: the jitter buffer's moment, or the newest updates' time. */
    private float showAim() { return cfg != null && cfg.jitterBuffer ? bufferClock.showing(clock) : clock - gapMin; }

    private final Smoother.ShowClock shipClock = new Smoother.ShowClock(), missileClock = new Smoother.ShowClock();
    private float frameAmount, shipClockAt = Float.NaN, missileClockAt = Float.NaN;

    /** The host moment others' ships are shown at this frame (see Smoother.ShowClock), worked out once a frame. */
    private float shipShow() {
        if (shipClockAt != clock) { shipClockAt = clock; shipClock.step(showAim(), newestHostTime, frameAmount); }
        return shipClock.shown();
    }

    /** As shipShow, for missiles (never the jitter buffer's moment: a missile's end is the host's hit, not delayed). */
    private float missileShow() {
        if (missileClockAt != clock) { missileClockAt = clock; missileClock.step(clock - gapMin, newestHostTime, frameAmount); }
        return missileClock.shown();
    }

    /** The battle timeline (setting recordTimeline), joiner side: where each ship was shown, 10 a second. */
    private void recordTimeline() {
        if (!Timeline.on(this)) {
            if (tlBegun || cfg == null || !cfg.recordTimeline || !everUpdated) return;
            tlBegun = true;
            Timeline.begin("joiner", cfg, this);
            if (!Timeline.on(this)) return;
        }
        float show = showingHostTime();
        if (tlLast >= 0f && show - tlLast < 0.1f && show >= tlLast) { Timeline.tick(); return; }
        tlLast = show;
        long t = Timeline.ms(show);
        Timeline.line().append("J ").append(t).append(' ').append(System.currentTimeMillis()).append(' ').append(Timeline.ms(newestHostTime))
                .append(' ').append(Math.round(pace * 100f)).append(' ').append(driftMoved).append(' ').append(driftFrames).append('\n');
        driftMoved = 0; driftFrames = 0;
        for (Puppet pp : puppets.values()) {
            if (pp.ship == null || !engine.isEntityInPlay(pp.ship) || pp.ship.isHulk()) continue;
            float newest = pp.track.empty() ? -1f : pp.track.newestTime();
            char state = pp.target != null && pp.target.carried ? 'c' : newest >= 0f && show > newest + 0.001f ? 'e' : 'i';
            StringBuilder b = Timeline.line();
            b.append("S ").append(t).append(' ').append(pp.netId).append(' ');
            Timeline.num(b, pp.ship.getLocation().x).append(' ');
            Timeline.num(b, pp.ship.getLocation().y).append(' ');
            Timeline.num(b, pp.ship.getFacing()).append(' ');
            b.append(Timeline.ms(newest)).append(' ').append(state).append('\n');
        }
        Timeline.tick();
    }

    /**
     * The timeline's frame-by-frame record of what the game did to a copy between Wingman placing it and the next
     * frame (that is where it was drawn): Wingman's own placement is right (S lines), yet players saw every ship
     * flicker, so whatever moves copies after it must be caught in the act. A "D" line for each copy the game
     * moved over 3 units from where it was left (all of them for one frame in ten, the worst 40 otherwise):
     *   D showMs id dx dy frameMs | speed set, speed now, its top speed here | ship time mult, the battle's time
     *   mult | AI here (1/0), system on, phased, retreating, collision class
     */
    private void drift(Puppet pp, ShipAPI ship, Vector2f loc, float since) {
        if (driftClock != clock) { driftClock = clock; driftLines = 0; driftBudget = (++driftFrameNo % 10) == 0 ? 40 : 5; }
        float ex = loc.x - (pp.setX + pp.setVx * since), ey = loc.y - (pp.setY + pp.setVy * since);
        float e2 = ex * ex + ey * ey;
        driftFrames++;
        vizDriftN++;
        if (e2 > 9f) { driftMoved++; vizDriftMoved++; if (e2 > vizDriftWorst) vizDriftWorst = e2; }
        if (e2 <= 9f || driftLines >= driftBudget || !Timeline.on(this)) return;
        driftLines++;
        try {
            Vector2f v = ship.getVelocity();
            StringBuilder b = Timeline.line();
            b.append("D ").append(Timeline.ms(showingHostTime())).append(' ').append(pp.netId).append(' ');
            Timeline.num(b, ex).append(' ');
            Timeline.num(b, ey).append(' ').append(Math.round(since * 1000f)).append(" | ");
            Timeline.num(b, (float) Math.hypot(pp.setVx, pp.setVy)).append(' ');
            Timeline.num(b, v.length()).append(' ');
            Timeline.num(b, ship.getMaxSpeed()).append(" | ");
            Timeline.num(b, ship.getMutableStats().getTimeMult().getModifiedValue()).append(' ');
            Timeline.num(b, engine.getTimeMult().getModifiedValue()).append(" | ");
            b.append(ship.getShipAI() != null ? 1 : 0).append(' ')
                    .append(ship.getSystem() != null && ship.getSystem().isActive() ? 1 : 0).append(' ')
                    .append(ship.isPhased() ? 1 : 0).append(' ')
                    .append(ship.isRetreating() ? 1 : 0).append(' ')
                    .append(ship.getCollisionClass()).append(' ').append(ship.getHullSpec().getHullId()).append('\n');
        } catch (Throwable t) { /* a line short */ }
    }
    private int driftLines, driftFrames, driftMoved, driftBudget = 5, driftFrameNo;
    /** For the sync view, over the last second: copy-frames, of them moved by the game after placing, the worst (squared). */
    private int vizDriftN, vizDriftMoved;
    private float driftClock = -1f;
    private float vizDriftWorst, vizDriftShare = -1f, vizDriftShown;
    private long vizDriftAt;

    /** An event in the timeline (a snap, a pace change, a gap in updates), at the host time shown. */
    void timelineEvent(String what) {
        if (Timeline.on(this)) Timeline.line().append("E ").append(Timeline.ms(showingHostTime())).append(' ').append(what).append('\n');
    }

    /** For the log: what the shown-moment clock did since last asked (see Smoother.ShowClock). */
    private String stallReport() {
        Smoother.ShowClock c = shipClock;
        if (c.heldFrames + c.catchFrames + c.resets == 0) return "";
        String r = "; other ships held at most a quarter second past the newest update for " + c.heldFrames + " frames (updates late), caught up smoothly over "
                + c.catchFrames + " frames (furthest behind " + Math.round(c.worstBehind * 1000f) + " ms)" + (c.resets > 0 ? ", " + c.resets + " steps too large to smooth made at once" : "");
        c.heldFrames = 0; c.catchFrames = 0; c.resets = 0; c.worstBehind = 0f;
        return r;
    }

    private int takeSkipped() { int n = oldGuessesSkipped; oldGuessesSkipped = 0; return n; }
    private int takeStale() { int n = staleWindow; staleWindow = 0; return n; }

    private boolean smoothing() { return cfg != null && (cfg.smoothCorrections || cfg.jitterBuffer) && gapCount > 0; }
    // Lining our own ship up with the real one (see reconcile()).
    private int ownSeq, ackSeq;
    private float ackAge;
    private boolean ackFresh, reconReady;
    private final float[] seqClock = new float[256];
    private final int[] seqNumber = new int[256];
    private final float[] pastT = new float[256], pastX = new float[256], pastY = new float[256];
    /** Our copy's speed at each record (see reconcile: the host's speed is compared with ours at the same moment). */
    private final float[] pastVx = new float[256], pastVy = new float[256];
    /** The host's ship's speed minus ours at the moment of the latest comparison; fresh until used. */
    private float reconVx, reconVy;
    private boolean reconVelFresh;
    private final wingman.net.Motion.Knocks ownHostKnocks = new wingman.net.Motion.Knocks();
    /** Our ship's flux and hard flux each frame, beside its position, for hiding the delay on the flux bar (see ownFlux). */
    private final float[] pastFlux = new float[256], pastHard = new float[256];
    /** The host's flux and hard flux minus ours at the same moment (delay taken out), when reconReady. */
    private float reconFlux, reconHard;
    private boolean reconFluxReady;
    /** When our own ship's flux jumped in a frame (a shot, a vent ending): comparisons right then are left out. */
    private final wingman.net.Steps fluxSteps = new wingman.net.Steps();
    private int fluxSnaps;
    private int pastNext, pastCount;
    private float reconX, reconY;
    private Puppet reconShip;
    private int reconChecks, reconMisses;
    /** Jumps of the ship in our hands (a Phase Skimmer, a blink), here and on the host: see OwnJumps. */
    private final OwnJumps ownJumps = new OwnJumps();
    private int jumpSnaps;
    /** Our round trip to the host (seconds, smoothed; -1 until measured): from our controls' number coming back. */
    private float roundTrip = -1f;

    /** Our round trip, from a snapshot that says which of our controls the host last acted on (ackSeq, ackAge). */
    private void noteRoundTrip(float now) {
        int slot = ackSeq & 0xFF;
        if ((seqNumber[slot] & 0xFFFF) != ackSeq) return;
        float rt = now - seqClock[slot] - ackAge;
        if (rt < 0f || rt > 3f) return;
        roundTrip = roundTrip < 0f ? rt : roundTrip + (rt - roundTrip) * 0.1f;
        input.rttMs = Math.round(roundTrip * 1000f);
    }

    /**
     * The angle for a copy's weapon that the host's AI is aiming at a missile or fighter (pdAims): at that target
     * here, led for the shot's flight, if within 25 degrees of the host's angle; else the host's angle.
     */
    private float aimAt(Puppet pp, int index, WeaponAPI w, float hostAngle) {
        Long aim = pdAims.get(((long) pp.netId << 8) | index);
        if (aim == null) return hostAngle;
        try {
            int kind = (int) (aim >>> 32), id = (int) aim.longValue();
            CombatEntityAPI target = null;
            if (kind == 1) { MissilePuppet mp = missiles.get(id); if (mp != null) target = mp.missile; }
            else if (kind == 2) { Puppet f = puppets.get(id); if (f != null) target = f.ship; }
            if (target == null || !engine.isEntityInPlay(target)) { aimsDeclined++; return hostAngle; }
            Vector2f from = w.getLocation(), to = target.getLocation();
            float dx = to.x - from.x, dy = to.y - from.y;
            if (!w.isBeam()) {
                float speed = w.getProjectileSpeed();
                if (speed > 1f) {
                    Vector2f tv = target.getVelocity(), sv = pp.ship.getVelocity();
                    float t = Math.min(3f, (float) Math.sqrt(dx * dx + dy * dy) / speed);
                    dx += (tv.x - sv.x) * t;
                    dy += (tv.y - sv.y) * t;
                }
            }
            float angle = (float) Math.toDegrees(Math.atan2(dy, dx));
            float off = ((angle - hostAngle) % 360f + 540f) % 360f - 180f;
            if (Math.abs(off) > 25f) { aimsDeclined++; return hostAngle; }
            aimsUsed++;
            return angle;
        } catch (Throwable t) {
            return hostAngle;
        }
    }

    // PvP: a joiner on side 1 sees the battle the other way round (their side is 0 here); see Pvp.view.
    private static ShipSpawn viewed(ShipSpawn s) {
        s.owner = Pvp.view(s.owner);
        return s;
    }

    private static wingman.net.FleetInfo viewed(wingman.net.FleetInfo f) {
        f.owner = Pvp.view(f.owner);
        return f;
    }

    private static wingman.net.Orders viewed(wingman.net.Orders o) {
        for (int i = 0; i < o.objectiveOwners.length; i++) {
            int flag = o.objectiveOwners[i] & 0x80; // (the top bit isn't the side)
            o.objectiveOwners[i] = Pvp.view(o.objectiveOwners[i] & 0x7F) | flag;
        }
        return o;
    }

    /**
     * Where the ship in our hands really is, compared like with like. The host says which of our controls the
     * real ship last acted on and for how long. Our copy acted on those same controls from the moment we sent
     * them, so the real ship's position is compared with where our copy was that long after sending them, not
     * with where it is now. What is left is the true difference between the two (a collision that went
     * differently, a speed that isn't quite the same), with the delay of the link taken out of it.
     * Returns false if there is nothing to compare yet.
     */
    private boolean reconcile(Puppet pp, Snapshot.ShipState t) {
        if (pp != reconShip) { reconShip = pp; pastCount = 0; pastNext = 0; reconReady = false; reconFluxReady = false; ackFresh = false; ownJumps.reset(); fluxSteps.reset(); reconVelFresh = false; ownHostKnocks.reset(); }
        Vector2f loc = pp.ship.getLocation();
        if (pastCount > 0) { // did our copy jump since the last record (its system, or a script)? (our own corrections move the record with it)
            int prev = (pastNext - 1) & 255;
            Vector2f v = pp.ship.getVelocity();
            ownJumps.noteMove(pastT[prev], pastX[prev], pastY[prev], clock, loc.x, loc.y, (float) Math.sqrt(v.x * v.x + v.y * v.y));
        }
        pastT[pastNext] = clock; pastX[pastNext] = loc.x; pastY[pastNext] = loc.y;
        { Vector2f v = pp.ship.getVelocity(); pastVx[pastNext] = v.x; pastVy[pastNext] = v.y; }
        FluxTrackerAPI ft = pp.ship.getFluxTracker();
        if (pastCount > 0) { // a step in our flux since the last record? (our own corrections move the record with it)
            int prev = (pastNext - 1) & 255;
            float step = Math.max(20f, pp.ship.getMaxFlux() * 0.005f);
            if (Math.abs(ft.getCurrFlux() - pastFlux[prev]) > step || Math.abs(ft.getHardFlux() - pastHard[prev]) > step)
                fluxSteps.note(0.5f * (pastT[prev] + clock));
        }
        pastFlux[pastNext] = ft.getCurrFlux(); pastHard[pastNext] = ft.getHardFlux();
        pastNext = (pastNext + 1) & 255;
        if (pastCount < 256) pastCount++;
        if (!ackFresh) return reconReady;
        ackFresh = false;
        int slot = ackSeq & 255;
        if ((seqNumber[slot] & 0xFFFF) != ackSeq) { reconMisses++; return reconReady; }
        float when = seqClock[slot] + ackAge;
        // our copy's position at that moment, from the record of the last few seconds
        int newest = (pastNext - 1) & 255, oldest = (pastNext - pastCount) & 255;
        if (when < pastT[oldest]) { reconMisses++; return reconReady; }
        float x = pastX[newest], y = pastY[newest], fl = pastFlux[newest], hf = pastHard[newest];
        float vx = pastVx[newest], vy = pastVy[newest];
        for (int n = 0; n < pastCount - 1; n++) {
            int b = (newest - n) & 255, a = (b - 1) & 255;
            if (when > pastT[b]) break;       // later than the newest record: use the newest
            if (when < pastT[a]) continue;
            float span = pastT[b] - pastT[a], f = span <= 0f ? 1f : (when - pastT[a]) / span;
            x = pastX[a] + (pastX[b] - pastX[a]) * f;
            y = pastY[a] + (pastY[b] - pastY[a]) * f;
            vx = pastVx[a] + (pastVx[b] - pastVx[a]) * f;
            vy = pastVy[a] + (pastVy[b] - pastVy[a]) * f;
            fl = pastFlux[a] + (pastFlux[b] - pastFlux[a]) * f;
            hf = pastHard[a] + (pastHard[b] - pastHard[a]) * f;
            break;
        }
        // Around a jump (ours or the host's still to come) the positions can't be compared: held still meanwhile.
        float ex = t.x - x, ey = t.y - y;
        boolean comparable = !ownChecks() || ownJumps.comparable(when, clock, roundTrip, (float) Math.sqrt(ex * ex + ey * ey));
        reconX = comparable ? ex : 0f;
        reconY = comparable ? ey : 0f;
        reconVx = t.vx - vx; reconVy = t.vy - vy;
        reconVelFresh = comparable;
        // Flux the same way: right by a step (a shot, a vent ending) a frame's timing is the whole step, so left out.
        boolean fluxComparable = !fluxSteps.near(when, 0.06f);
        reconFlux = fluxComparable ? t.flux - fl : 0f;
        reconHard = fluxComparable ? t.hardFlux - hf : 0f;
        reconFluxReady = true;
        reconReady = true;
        reconChecks++;
        return true;
    }

    /**
     * Latency hiding for the flux bar of the ship in our hands ({@code hideLatency}): our guns, shield and vent
     * change its flux here at once, as they do on the host a moment later. The host's figure is compared with
     * ours at the moment the host's was true (the delay taken out, as for its position, see reconcile), and only
     * that difference is closed, quickly once it is more than a little. Without it the bar showed the host's
     * figure, a round trip late: firing, it rose only after the shots, and fell back after a vent ended.
     * Returns false if the host's figure should simply be taken (not ready, or switched off).
     */
    private boolean ownFlux(FluxTrackerAPI flux, float room, float amount) {
        if (cfg == null || !cfg.hideLatency || !cfg.predictOwnShip || !reconFluxReady || amount <= 0f) return false;
        // Held to the host's within a quarter of a percent of the bar (until 0.9.4: a whole percent, closed slowly);
        // a tenth of the bar or more apart (a vent or a shot one side didn't have) is put right at once.
        float slack = Math.max(3f, room * 0.0025f);
        boolean far = Math.abs(reconFlux) > room * 0.1f || Math.abs(reconHard) > room * 0.1f;
        float k = far ? 1f : Math.min(1f, amount * 10f);
        if (far) fluxSnaps++;
        float cf = Math.abs(reconFlux) > slack ? reconFlux * k : 0f, ch = Math.abs(reconHard) > slack ? reconHard * k : 0f;
        if (cf != 0f || ch != 0f) {
            float f = Math.max(0f, Math.min(room, flux.getCurrFlux() + cf));
            flux.setCurrFlux(f);
            flux.setHardFlux(Math.max(0f, Math.min(f, flux.getHardFlux() + ch)));
            for (int i = 0; i < 256; i++) { pastFlux[i] += cf; pastHard[i] += ch; }
            reconFlux -= cf;
            reconHard -= ch;
            fluxFixes++;
        }
        return true;
    }

    private int fluxFixes;
    /** Weapons on our ship whose host ammo count has been above ours since this battle time (see applyDamage). */
    private final Map<WeaponAPI, Float> ammoAbove = new IdentityHashMap<WeaponAPI, Float>();

    /** Our copy has been moved by this much to follow the real ship: the record of where it was moves with it. */
    private void shiftPast(float sx, float sy) {
        for (int i = 0; i < 256; i++) { pastX[i] += sx; pastY[i] += sy; }
        reconX -= sx;
        reconY -= sy;
    }
    /** "syncTolerance" from the settings: 1 is normal, 0 follows the host's figures exactly, more is looser. */
    private float slack = 1f;

    /**
     * How much of a gap to the host's figure to close this frame. Within the tolerance: next to nothing (the
     * gap just fades over a second or so), so small differences never show as shaking. Beyond it: the excess is
     * closed quickly. While paused nothing moves, so a gap beyond the tolerance is simply closed.
     */
    /** How long a copy is carried on along its acceleration before going on in a straight line, in seconds. */
    private static final float ACC_REACH = 0.25f;

    /**
     * An acceleration to carry a copy on by, kept to what a ship can do: at most enough to double or halve its
     * speed in a quarter of a second (plus a little for one starting from rest).
     */
    private static float clampAcc(float a, float vx, float vy) {
        float cap = 400f + 4f * (float) Math.sqrt(vx * vx + vy * vy);
        return a > cap ? cap : a < -cap ? -cap : a;
    }

    private static float closing(float err, float tol, float amount, float rate) {
        if (err <= 0.001f) return 0f;
        // Paused: until 0.9.4 a copy beyond its tolerance was put on the host's figure at once (the host had paused a
        // moment before us, so everything jumped back by that moment), and one within it stayed off until the battle
        // ran on and then drifted over. Now, while the host's pause lasts, every copy glides onto the host's figure in
        // a quarter of a second of real time (pauseGlide), so the battle starts again from exactly the host's.
        if (amount <= 0f) return glide > 0f ? glide : err > tol ? 1f : 0f;
        float fade = Math.min(1f, amount);
        if (err <= tol) return fade;
        return Math.min(1f, fade + Math.min(1f, amount * rate) * ((err - tol) / err));
    }
    /** How far the ship in our hands is from the real one on the host: for the log. */
    private float ownWorst, ownErrSum;
    private int ownErrN, ownSnaps, ownFrames, ownEasedFrames, briefKnocks;

    /** The checks added to the ship in our hands after 0.9.4-beta are on (see WingmanConfig.ownShipChecks). */
    private boolean ownChecks() { return cfg == null || cfg.ownShipChecks; }

    /**
     * As in 0.9.4-beta (with ownShipChecks off): in a burst only while a system or phase cloak runs on either side
     * and the ship really is going faster than it normally can.
     */
    private static boolean ownBurst(ShipAPI ship, Snapshot.ShipState t) {
        try {
            ShipSystemAPI sys = ship.getSystem(), cloak = ship.getPhaseCloak();
            boolean here = sys != null && sys.isActive() || cloak != null && cloak.isActive();
            boolean there = t.system >= 1 && t.system <= 3 || t.cloak >= 1 && t.cloak <= 3;
            if (!here && !there) return false;
            float top = ship.getMutableStats().getMaxSpeed().getBaseValue();
            float v = (float) Math.sqrt(ship.getVelocity().x * ship.getVelocity().x + ship.getVelocity().y * ship.getVelocity().y), hv = (float) Math.sqrt(t.vx * t.vx + t.vy * t.vy);
            return Math.max(v, hv) > top * 1.25f + 20f;
        } catch (Throwable th) {
            return false;
        }
    }

    private static float shortestTurn(float from, float to) {
        float d = (to - from) % 360f;
        if (d > 180f) d -= 360f;
        if (d < -180f) d += 360f;
        return d;
    }

    /** While the host's pause lasts: how much of a copy's gap to the host's figure to close this frame (see closing). */
    private static float glide;
    private float pauseGlide;
    private long pauseWall;

    /** Once a frame: pauseGlide from the real time passing while the host has paused (0 otherwise). */
    private void notePause() {
        long now = System.nanoTime();
        float dt = pauseWall == 0L ? 0f : Math.min(0.1f, (now - pauseWall) / 1e9f);
        pauseWall = now;
        pauseGlide = hostPaused && engine.isPaused() ? Math.min(1f, dt * 12f) : 0f;
    }

    private void apply(Puppet pp, boolean own, float amount) {
        // (our own ship keeps its place: it is a moment ahead of the host's, as it will be again when both run on)
        glide = own ? 0f : pauseGlide;
        Snapshot.ShipState t = pp.target;
        if (t == null) return;
        ShipAPI ship = pp.ship;
        if (pp.probing) return;
        if (ship.getOwner() != pp.owner) setSide(ship, pp.owner);
        // The host only repeats a ship that is doing nothing new twice a second, so the last state can be up to
        // half a second old. Battle time, not wall-clock time: it stops with a pause and follows the battle speed.
        float age = Math.max(0f, Math.min(1f, clock - pp.targetAt));

        // Predict where the host's ship is by now, and ease toward it (snap if far off). A fighter turns and
        // darts far more sharply than a ship, so it is held much closer to the host's position. It is carried
        // on along the curve it is on (its acceleration, as the update format works it out), for a quarter of a
        // second at most; beyond that in a straight line.
        // While a system runs on it (a speed burst, a dash) its speed changes too sharply to be carried on along
        // a curve: straight on from the host's latest figures, and it is held close (see below).
        // Whatever moves it so (see Motion and Movers): a burst seen in the host's figures lately, a phase cloak, or a
        // system known to move its ship sharply running on the host. A system that doesn't (a shield, a damper) no
        // longer counts: holding its ship closer only made it shake.
        boolean surging = pp.motion.surging(clock) || t.cloak >= 1 && t.cloak <= 3
                || t.system >= 1 && t.system <= 3 && Movers.moves(ship.getSystem());
        float aa = surging ? 0f : Math.min(age, ACC_REACH);
        // Turning the same way (see Motion): in a spin (turning faster than the hull can by itself: maneuvering
        // jets, a mod's spin, a hit), its turn rate changes too sharply to carry on along a curve: straight on, close.
        boolean spinning = surging || pp.motion.spinning(clock);
        float ta = spinning ? 0f : Math.min(age, ACC_REACH);
        // (and never more than a sensible change of speed, whatever the figures say)
        float ax = clampAcc(t.ax, t.vx, t.vy), ay = clampAcc(t.ay, t.vx, t.vy);
        float tx = t.x + (t.vx + 0.5f * ax * aa) * age, ty = t.y + (t.vy + 0.5f * ay * aa) * age;
        Vector2f loc = ship.getLocation();
        if (!own && !pp.module && amount > 0f && clock - pp.setAt < 0.1f) drift(pp, ship, loc, clock - pp.setAt);
        // Pushed by this game since last frame (a collision with another copy, our ship or an asteroid, an
        // explosion here, its speed clamped here)? Taken back: the host's collisions decide where the real ship
        // goes, and arrive with the updates; one made here only fought them, and ships touching shook.
        if (!own && !pp.module && amount > 0f && clock - pp.setAt < 0.1f
                && wingman.net.Motion.shoved(pp.setX, pp.setY, pp.setVx, pp.setVy, clock - pp.setAt, loc.x, loc.y, engineAcc(ship))) {
            float since = clock - pp.setAt;
            loc.set(pp.setX + pp.setVx * since, pp.setY + pp.setVy * since);
            ship.getVelocity().set(pp.setVx, pp.setVy);
            localShoves++;
        }
        float dx = tx - loc.x, dy = ty - loc.y;
        float k = Math.min(1f, amount * (pp.fighter ? 30f : 12f));
        boolean smoothed = false;
        if (pp.module) {
            // carried by the ship it is part of: this game puts it where its slot is
        } else if (own && cfg != null && cfg.predictOwnShip) {
            // The ship in our hands moves under our own controls, here and now, by this game's own physics:
            // thrust, strafing and the ship system all answer at once. The real ship on the host does the same
            // a moment later, and what comes back from it is used only to keep the two together. A gap that
            // the delay alone explains is left alone; beyond that our copy is drawn toward the real one, gently
            // for a small gap and firmly for a large one (the real ship was blocked, shoved or stopped).
            float err = (float) Math.sqrt(dx * dx + dy * dy);
            float hostSpeed = (float) Math.sqrt(t.vx * t.vx + t.vy * t.vy);
            float slack = 15f + hostSpeed * 0.12f;
            Vector2f vel = ship.getVelocity();
            // During a burst of speed from a system (here or on the host) and a moment after, a few milliseconds
            // between the two ships' timing is tens of units apart: pulling on that mid-burst feels like rubber.
            // So the gap is left alone then unless it is large, and closed smoothly once the burst is over.
            if (pp.jumped) { pp.jumped = false; ownJumps.hostJumped(clock); } // the real ship jumped (its system, or a script)
            boolean checks = ownChecks();
            boolean bursting = checks ? ownFast(pp, ship, t) || ownJumps.within(clock, 0.3f) : ownBurst(ship, t);
            if (bursting) ownBurstUntil = clock + 0.4f;
            boolean easing = bursting || clock < ownBurstUntil;
            ownFrames++;
            if (easing) ownEasedFrames++;
            if (reconcile(pp, t)) {
                // Knocked on the host but not here (a mod's pull or blast, UAF's Lion's Roar; a collision that went
                // differently): taken up at once, so our ship flies as the real one does from now on, a round trip
                // late, instead of being drawn after it slowly; and one here the host didn't have is taken back.
                if (reconVelFresh && checks) {
                    reconVelFresh = false;
                    boolean ownSystem = ownSystemMoving(ship, t) || clock < ownSystemUntil;
                    if (ownSystem) ownSystemUntil = Math.max(ownSystemUntil, clock + 0.5f);
                    boolean busy = ownSystem || t.cloak != 0 || ship.isPhased() || ownJumps.within(clock, 0.5f);
                    // Plain (seen sharply in the host's figures, or ours knocked here a moment ago): from the second
                    // comparison. Otherwise it must last as long as late controls could explain (see Motion.Knocks).
                    boolean plain = pp.motion.surging(clock) || clock - ownKnockAt < Math.max(0f, roundTrip) + 0.5f;
                    float hold = plain ? 0f : wingman.net.Motion.Knocks.hold(lateEma);
                    if (ownHostKnocks.check(reconVx, reconVy, engineAcc(ship), busy, clock, hold)) {
                        vel.set(vel.x + ownHostKnocks.dx, vel.y + ownHostKnocks.dy);
                        briefKnocks++;
                        for (int i = 0; i < 256; i++) { pastVx[i] += ownHostKnocks.dx; pastVy[i] += ownHostKnocks.dy; }
                    }
                }
                // The true difference is known: follow that, and only that.
                dx = reconX; dy = reconY;
                err = (float) Math.sqrt(dx * dx + dy * dy);
                slack = (3f + hostSpeed * 0.02f) * this.slack;
                if (easing) slack = Math.max(slack, 40f + hostSpeed * 0.15f);
                // Just after a jump on either side, a large difference means one of the two jumped and the other
                // didn't (or not as far): put right at once, which looks like part of the jump, rather than slid.
                boolean jumpGap = checks && err <= 700f && ownJumps.recent(clock) && err > Math.max(120f, slack * 2f);
                if (err > 700f || jumpGap) {
                    loc.set(loc.x + dx, loc.y + dy);
                    vel.set(t.vx, t.vy);
                    shiftPast(dx, dy);
                    ownSnaps++;
                    if (jumpGap) jumpSnaps++;
                } else if (amount > 0f && err > slack) {
                    float over = err - slack;
                    float pull = Math.min(1f, amount * (4f + Math.min(8f, over / 25f))) * (over / err);
                    float sx = dx * pull, sy = dy * pull;
                    loc.set(loc.x + sx, loc.y + sy);
                    shiftPast(sx, sy);
                    if (over > 60f) {
                        float b = Math.min(1f, amount * 5f);
                        vel.set(vel.x + (t.vx - vel.x) * b, vel.y + (t.vy - vel.y) * b);
                    }
                }
            } else if (err > 700f) {
                loc.set(tx, ty);
                vel.set(t.vx, t.vy);
                ownSnaps++;
            } else if (amount > 0f && err > slack) {
                float over = err - slack;
                float pull = Math.min(1f, amount * (3f + Math.min(9f, over / 25f))) * (over / err);
                loc.set(loc.x + dx * pull, loc.y + dy * pull);
                if (over > 60f) { // well apart: our speed is not the real ship's, so stop adding to the gap
                    float b = Math.min(1f, amount * 5f);
                    vel.set(vel.x + (t.vx - vel.x) * b, vel.y + (t.vy - vel.y) * b);
                }
            }
            if (err > ownWorst) ownWorst = err;
            ownErrSum += err;
            ownErrN++;
            ownLeftVx = vel.x; ownLeftVy = vel.y; ownLeftAt = clock;
        } else if (smoothing() && !pp.track.empty()) {
            // Smooth corrections (and the jitter buffer): shown = the model of the host's ship + an offset that
            // fades (see Smoother). The game moves it at the model's speed in between.
            boolean buffered = cfg.jitterBuffer;
            Smoother.Track tr = pp.track;
            // (interpolating always: the shown moment may be behind the newest update, catching up after a stall)
            tr.sample(shipShow(), true, 1f, ACC_REACH, surging, spinning);
            float fromX = loc.x, fromY = loc.y;
            tr.quickTurn = spinning;
            boolean leapt = tr.follow(loc.x, loc.y, ship.getFacing(), amount, tr.jumpedNow);
            pp.jumped = false;
            loc.set(tr.sx, tr.sy);
            if (leapt && tr.jumpedNow) teleportTrail(pp, fromX - loc.x, fromY - loc.y);
            if (leapt && Timeline.on(this)) timelineEvent("snap " + pp.netId + " " + Math.round(Math.hypot(fromX - loc.x, fromY - loc.y)));
            ship.getVelocity().set(tr.mvx * shipClock.slope(), tr.mvy * shipClock.slope());
            smoothed = true;
            if (buffered) { bufferedFrames++; if (tr.between) bufferedBetween++; }
        } else {
            // Every other ship and fighter is carried along by this game's own physics at the speed the host
            // gave, and its position is only corrected for what lies beyond a tolerance (see closing()).
            // Following the host's every figure exactly makes things shake, because updates never arrive
            // perfectly evenly: a fast fighter is then a little ahead one moment and a little behind the next.
            float err = (float) Math.sqrt(dx * dx + dy * dy);
            float speed = (float) Math.sqrt(t.vx * t.vx + t.vy * t.vy);
            float tol = pp.fighter ? 5f + speed * 0.06f : 3f + speed * 0.05f;
            // A ship in a burst covers its tolerance in a few frames: it is held much closer meanwhile, or it
            // visibly trails and then catches up.
            if (surging) tol = Math.min(tol, 3f + speed * 0.01f);
            k = err > 500f || pp.jumped ? 1f : closing(err, tol * slack, amount, surging ? 25f : pp.fighter ? 14f : 10f);
            boolean leapt = pp.jumped && k >= 1f;
            pp.jumped = false;
            float fromX = loc.x, fromY = loc.y;
            if (k > 0f) loc.set(loc.x + dx * k, loc.y + dy * k);
            if (leapt) teleportTrail(pp, fromX - loc.x, fromY - loc.y);
            Vector2f vel = ship.getVelocity();
            float vb = amount <= 0f ? 1f : Math.min(1f, amount * (surging ? 60f : 25f)); // speed changes are taken up over a few frames
            float wvx = t.vx + ax * aa, wvy = t.vy + ay * aa;
            vel.set(vel.x + (wvx - vel.x) * vb, vel.y + (wvy - vel.y) * vb);
        }
        if (!own && !pp.module) { // as we leave it: what this game does to it before next frame is its own doing
            Vector2f lv = ship.getVelocity();
            pp.setX = loc.x; pp.setY = loc.y; pp.setVx = lv.x; pp.setVy = lv.y; pp.setAt = clock;
        }
        float tf = t.facing + (t.angVel + 0.5f * t.angAcc * ta) * age;
        if (pp.module) {
            // turns with its ship
        } else if (smoothed) {
            ship.setFacing(pp.track.sf);
            ship.setAngularVelocity(pp.track.mw * shipClock.slope());
        } else if (!own) {
            float turn = shortestTurn(ship.getFacing(), tf);
            float turnTol = (1.5f + Math.abs(t.angVel) * 0.05f) * slack;
            if (spinning) turnTol = Math.min(turnTol, 1f + Math.abs(t.angVel) * 0.02f);
            float tk = closing(Math.abs(turn), turnTol, amount, spinning ? 25f : pp.fighter ? 20f : 12f);
            if (tk > 0f) ship.setFacing(ship.getFacing() + turn * tk);
            ship.setAngularVelocity(t.angVel + t.angAcc * ta);
        } else {
            // Our own ship turns under our own hands and the host follows (see RemotePilotAI.steerToHeading).
            // Only if the two drift far apart, because the real ship can't turn right now (overloaded, engines
            // out, shoved by a collision), is our copy pulled back to where the real one is pointing.
            float apart = shortestTurn(ship.getFacing(), tf);
            if (Math.abs(apart) > 40f) ship.setFacing(ship.getFacing() + apart * Math.min(1f, amount * 4f));
        }

        // Its stats, kept equal to the real ship's. Corrected when new figures arrive; looked at ten times a
        // second while a system is running on it or it is the ship in our hands (that is when this game's own
        // scripts keep changing them); otherwise once a second is plenty.
        boolean lively = own || t.system != 0 || t.cloak != 0;
        if ((pp.hostStats != null || pp.hostMore != null) && cfg != null && cfg.syncStats && !statsBroken && statsSettled(pp, t, own)
                && (pp.statsDue || ((frame + pp.netId) % (lively ? 6 : 60)) == 0)) {
            pp.statsDue = false;
            try {
                MutableShipStatsAPI stats = ship.getMutableStats();
                if (pp.hostStats != null) for (int i = 0; i < ShipStats.COUNT; i++) {
                    if (ShipStats.force(stats, i, pp.hostStats[i], hostAt0(pp, "s:" + i + "#0"))) { statFixes++; statFixedMask |= 1L << i; }
                }
                forceMore(pp, stats);
            } catch (Throwable th) {
                statsBroken = true;
                Global.getLogger(WingmanClientPlugin.class).error("Wingman: keeping ship stats equal to the host's failed; off for this battle", th);
            }
        }
        ship.setHitpoints(Math.max(1f, t.hull * ship.getMaxHitpoints()));
        // The host's readiness, not ours. A fighter's own figure on the host is often nothing at all (fighters run
        // on their carrier's), and a fighter at zero is "not combat ready" with its controls locked when a player
        // flies it (Isenoria's Manual Override): such a figure is not copied onto a fighter.
        if (!(pp.fighter && t.cr <= 0.01f) && Math.abs(ship.getCurrentCR() - t.cr) > 0.004f) ship.setCurrentCR(t.cr);
        FluxTrackerAPI flux = ship.getFluxTracker();
        // Guard rail: never more flux than this copy of the ship can hold, whatever arrives.
        float room = Math.max(1f, ship.getMaxFlux());
        if (!(own && ownFlux(flux, room, amount))) {
            flux.setCurrFlux(Math.min(t.flux, room));
            flux.setHardFlux(Math.min(t.hardFlux, Math.min(t.flux, room)));
        }

        if (amount <= 0f) return;

        // Overload is the host's verdict for every ship, ours included. Venting we only copy for other ships.
        // The game can refuse either on a ship it has only just made (its vent glow isn't set up until the ship
        // has been drawn once, as after a refresh from the host): then it is simply tried again next frame.
        try {
            boolean overloaded = (t.flags & Snapshot.F_OVERLOADED) != 0;
            boolean overHere = flux.isOverloaded();
            if (overHere && !pp.overloadedHere) pp.overloadHereAt = clock;
            pp.overloadedHere = overHere;
            if (overloaded && !flux.isOverloaded()) {
                flux.forceOverload(0f);
                // Pushed into an overload, the game's copy is silent: its sound and "OVERLOADED" come only with an
                // overload it reaches itself. One that has just begun on the host is heard and shown here too
                // (not one already under way when this ship was first seen or made afresh).
                if (pp.overloadKnown && !pp.hostOverloaded) {
                    try { flux.playOverloadSound(); flux.showOverloadFloatyIfNeeded(); overloadsHeard++; } catch (Throwable th) { /* silent, as before */ }
                }
            }
            else if (!overloaded && flux.isOverloaded()) {
                // On the ship we fly, our own guns and shield put flux on it here a round trip before they do on
                // the host (see ownFlux), so it can overload here first: the host's "not overloaded" may be from
                // before that. It is given that long to say so too, rather than stopped and started again.
                float grace = Math.max(0.3f, roundTrip > 0f ? Math.min(1f, roundTrip + 0.2f) : 0.3f);
                if (!own || clock - pp.overloadHereAt >= grace) flux.stopOverload();
            }
            pp.hostOverloaded = overloaded;
            pp.overloadKnown = true;
            if (!own) {
                boolean venting = (t.flags & Snapshot.F_VENTING) != 0;
                if (venting && !flux.isVenting() && !flux.isOverloaded()) flux.ventFlux();
                else if (!venting && flux.isVenting()) flux.stopVenting();
            }
        } catch (Throwable th) {
            if (ventFailures++ == 0) {
                Global.getLogger(WingmanClientPlugin.class).warn("Wingman: venting or overloading " + describe(pp)
                        + " failed here (tried again next frame; further failures not logged)", th);
            }
        }

        // On the ship we fly, the shield and the weapon group in our hand answer to our own controls so they
        // feel instant. Every other gun on it (autofire groups) shows what the real ship on the host is doing.
        List<WeaponAPI> inHand = null;
        if (own) {
            try {
                if (ship.getSelectedGroupAPI() != null) inHand = ship.getSelectedGroupAPI().getWeaponsCopy();
            } catch (Throwable th) { /* treat as nothing in hand */ }
        }

        ShieldAPI shield = ship.getShield();
        if (own) {
            // leave the shield alone
        } else if (shield != null) {
            boolean want = (t.flags & Snapshot.F_DEFENSE) != 0;
            if (want && !shield.isOn()) shield.toggleOn();
            else if (!want && shield.isOn()) shield.toggleOff();
            // carried on at the rate it was turning, for at most a little more than the time between two updates
            if (want) shield.forceFacing(t.shieldFacing + pp.shieldRate * Math.min(age, 0.06f));
        }
        // The ship system and the right-click system (phase cloak, damper field and the like) are switched on
        // and off on this copy when the host's are. Their own scripts, vanilla or a mod's, then run here as
        // written: a phase ship fades out, a fortress shield changes colour, a mod's system does its thing.
        if (!systemsBroken) {
            try {
                pp.systemOff = followSystem(ship, ship.getSystem(), t.system, t.systemLevel, own, pp.systemOff, amount);
                if (!own && !pp.module) teleportLook(pp, t);
                if (!pp.fighter) BayQuiet.quiet(ship); // no "fighter being built" sparks on bays that build nothing here
                if (own && pp.fighter) FighterUnlock.unlock(ship); // a fighter handed to us must answer our controls
                pp.cloakOff = followSystem(null, ship.getPhaseCloak(), t.cloak, t.cloakLevel, own, pp.cloakOff, amount);
                // Backstop for "can it be hit": phased or not is the host's call for every ship but the one in our hands.
                boolean phased = (t.flags & Snapshot.F_PHASED) != 0;
                if (own || ship.getPhaseCloak() == null || ship.isPhased() == phased) pp.phaseOff = 0f;
                else if ((pp.phaseOff += amount) > 0.3f) { ship.setPhased(phased); pp.phaseOff = 0f; }
            } catch (Throwable th) {
                systemsBroken = true;
                Global.getLogger(WingmanClientPlugin.class).error("Wingman: following the host's ship systems failed; systems are not mirrored for the rest of this battle", th);
            }
        }
        short[] angles = pp.angles;
        float[] rates = pp.turretRate;
        // carried on at the rate it was turning since its angles arrived, by at most what the host lets one drift (1.4°)
        float turretSince = Math.max(0f, Math.min(0.5f, clock - pp.anglesClock));
        final float turretDrift = 360f * WingmanHostPlugin.TURRET_STEP / 65536f;
        float hull = ship.getFacing();
        for (int i = 0; i < pp.weapons.length; i++) {
            WeaponAPI w = pp.weapons[i];
            if (w == null || (inHand != null && inHand.contains(w))) continue;
            if (angles != null && i < angles.length) {
                float ahead = rates != null && i < rates.length ? Math.max(-turretDrift, Math.min(turretDrift, rates[i] * turretSince)) : 0f;
                float angle = hull + Snapshot.unpackTurret(angles[i]) + ahead;
                w.setCurrAngle(pdAims.isEmpty() ? angle : aimAt(pp, i, w, angle));
            }
            boolean firing = i < 64 && ((t.firing >>> i) & 1L) != 0;
            if (!firing && !silenced.isEmpty()) silenced.remove(w); // the host's weapon has stopped: a clean slate
            // Shot for shot. "Is firing" lasts longer than one shot and says nothing of how many, so a copy
            // following it alone fires a little too often or not quite often enough. The host also counts its
            // shots; ours are counted the same way, and the weapon is made to fire while it is behind and held
            // while it is level and has just fired. (Beams have no shots to count and follow "is firing".)
            if (i < 64 && pp.ahead != null && i < pp.ahead.length && cfg != null && cfg.shotCounts) {
                float cd = w.getCooldownRemaining();
                if (cd > pp.lastCooldown[i] + 0.02f) { // a shot of ours
                    pp.ahead[i] = Math.min(6, pp.ahead[i] + 1);
                    pp.lastShotAt[i] = clock;
                    pp.aheadSince[i] = clock;
                }
                pp.lastCooldown[i] = cd;
                if (pp.ahead[i] != 0 && clock - pp.aheadSince[i] > 1.5f) pp.ahead[i] = 0; // could not be made up: let it go
                if (pp.counted[i] && !w.isBeam()) {
                    boolean before = firing;
                    firing = pp.ahead[i] < 0 || (firing && pp.ahead[i] == 0 && clock - pp.lastShotAt[i] > 0.12f);
                    if (firing && !before) shotsMadeUp++;
                    if (!firing && before) shotsHeld++;
                }
            }
            if (firing && (unconfirmed.isEmpty() && silenced.isEmpty() || mayLaunch(w))) w.setForceFireOneFrame(true);
            else w.setForceNoFireOneFrame(true);
        }
    }

    private void applyMissile(MissilePuppet mp, float amount) {
        glide = pauseGlide;
        if (mp.wantTarget != -2) { // aim its script at the ship the host's copy is aimed at
            Puppet aim = puppets.get(mp.wantTarget);
            if (mp.wantTarget < 0 || aim != null) {
                try {
                    MissileAIPlugin ai = mp.missile.getUnwrappedMissileAI();
                    if (!(ai instanceof GuidedMissileAI)) ai = mp.missile.getMissileAI();
                    if (ai instanceof GuidedMissileAI) ((GuidedMissileAI) ai).setTarget(aim == null ? null : aim.ship);
                } catch (Throwable th) { /* it keeps whatever it picked itself */ }
                mp.wantTarget = -2;
            }
        }
        Snapshot.MissileState t = mp.target;
        if (t == null) return;
        MissileAPI m = mp.missile;
        // A missile flying straight is not repeated by the host for up to a second: carry it on from where it was.
        float age = Math.max(0f, Math.min(2f, clock - mp.targetAt));
        // Along its acceleration for a moment, as for ships; straight on from the host's figures, and held close, in
        // a burst (a split, a dash) or a spin, which bend it too sharply for a curve (see Motion).
        boolean surging = mp.motion.surging(clock), spinning = surging || mp.motion.spinning(clock);
        float aa = surging ? 0f : Math.min(age, ACC_REACH);
        float ta = spinning ? 0f : Math.min(age, ACC_REACH);
        float tx = t.x + (t.vx + 0.5f * t.ax * aa) * age, ty = t.y + (t.vy + 0.5f * t.ay * aa) * age;
        Vector2f loc = m.getLocation();
        if (smoothing() && !mp.track.empty()) {
            // Smooth corrections (see Smoother). Never the jitter buffer: a missile's end is the host's hit, which
            // is not delayed, so a delayed missile would vanish short of its target.
            Smoother.Track tr = mp.track;
            tr.sample(missileShow(), true, 2f, ACC_REACH, surging, spinning);
            tr.quickTurn = spinning;
            tr.follow(loc.x, loc.y, m.getFacing(), amount, tr.jumpedNow);
            mp.jumped = false;
            loc.set(tr.sx, tr.sy);
            m.getVelocity().set(tr.mvx * missileClock.slope(), tr.mvy * missileClock.slope());
            m.setFacing(tr.sf);
            m.setAngularVelocity(tr.mw * missileClock.slope());
        } else {
            float dx = tx - loc.x, dy = ty - loc.y;
            // Carried by its own flight at the host's speed; position corrected only beyond a tolerance, as for ships.
            float err = (float) Math.sqrt(dx * dx + dy * dy);
            float speed = (float) Math.sqrt(t.vx * t.vx + t.vy * t.vy);
            float tol = (6f + speed * 0.06f) * slack;
            if (surging) tol = Math.min(tol, 4f + speed * 0.02f);
            float k = err > 300f || mp.jumped ? 1f : closing(err, tol, amount, surging ? 25f : 12f);
            mp.jumped = false;
            if (k > 0f) loc.set(loc.x + dx * k, loc.y + dy * k);
            m.getVelocity().set(t.vx + t.ax * aa, t.vy + t.ay * aa);
            // Heading: where the host had it, turned on by its turn rate for the time since. Then let it keep turning
            // at that rate until the next update, instead of jumping from one heading to the next.
            float heading = t.facing + (t.angVel + 0.5f * t.angAcc * ta) * age;
            float swing = shortestTurn(m.getFacing(), heading);
            float sk = closing(Math.abs(swing), (spinning ? 1.5f + Math.abs(t.angVel) * 0.02f : 3f + Math.abs(t.angVel) * 0.05f) * slack, amount, spinning ? 45f : 30f);
            if (sk > 0f) m.setFacing(m.getFacing() + swing * sk);
            m.setAngularVelocity(t.angVel + t.angAcc * ta);
        }
        m.setHitpoints(100000f); // only the host decides when point defense kills it
        boolean hostOut = (t.flags & Snapshot.M_FIZZLING) != 0;
        if (hostOut && !mp.flamedOut) {
            mp.flamedOut = true;
            m.flameOut();
        }
        // Fuel runs by the host's clock. Our copy's own count is overwritten with the host's, and as long as the
        // host's missile is still burning ours is never allowed to reach the end of its fuel first.
        if (!hostOut && !lifetimeBroken) {
            try {
                float flown = t.flightTime + age;
                if (Math.abs(m.getFlightTime() - flown) > 0.1f) { m.setFlightTime(flown); lifetimesSet++; }
                if (mp.tended) {
                    // exactly the host's, so a fuse measured against it goes off when the host's does
                    if (mp.hostMaxFlight > 0f && Math.abs(m.getMaxFlightTime() - mp.hostMaxFlight) > 0.05f) m.setMaxFlightTime(mp.hostMaxFlight);
                } else if (m.getMaxFlightTime() < flown + 1.5f) {
                    m.setMaxFlightTime(flown + 3f);
                }
                mp.lifeFrac = m.getMaxFlightTime() > 0f ? flown / m.getMaxFlightTime() : 0f;
            } catch (Throwable th) {
                lifetimeBroken = true;
                Global.getLogger(WingmanClientPlugin.class).warn("Wingman: could not set missile flight times; missiles keep their own clocks", th);
            }
        }
    }

    private boolean lifetimeBroken;
    private int lifetimesSet, missilesRevived;

    /**
     * The host has the last word on whether a missile exists. If our copy burned out or vanished by itself (ran
     * out of fuel by its own count, flew into something that isn't there on the host) while the host's is
     * still flying, it is put back. Half a second is allowed first: when a missile really did hit, the host's
     * word that it is gone arrives well within that.
     */
    private void reviveMissiles(float amount) {
        List<MissilePuppet> back = null;
        for (MissilePuppet mp : missiles.values()) {
            Snapshot.MissileState t = mp.target;
            if (t == null || mp.launch == null) continue;
            boolean hostOut = (t.flags & Snapshot.M_FIZZLING) != 0;
            boolean here = engine.isEntityInPlay(mp.missile);
            boolean wrong = !here || (!hostOut && !mp.flamedOut && (mp.missile.isFizzling() || mp.missile.isFading()));
            if (!wrong) { mp.goneFor = 0f; continue; }
            mp.goneFor += amount;
            if (mp.goneFor < 0.5f || mp.revived >= 2 || hostOut) continue;
            // Its own script has most likely just ended it, a moment before word of the same comes from the host.
            if (mp.tended && mp.lifeFrac > 0.6f && mp.goneFor < 2.5f) continue;
            if (back == null) back = new ArrayList<MissilePuppet>();
            if (back.size() >= 3) break; // guard rail: at most a few put back per frame
            back.add(mp);
        }
        if (back == null) return;
        for (MissilePuppet old : back) {
            PendingMissile p = old.launch;
            Snapshot.MissileState t = old.target;
            float age = Math.max(0f, Math.min(2f, clock - old.targetAt));
            p.x = t.x + t.vx * age; p.y = t.y + t.vy * age; p.vx = t.vx; p.vy = t.vy; p.facing = t.facing;
            p.flown = t.flightTime + age;
            p.at = clock;
            byMissile.remove(old.missile);
            if (engine.isEntityInPlay(old.missile)) engine.removeEntity(old.missile);
            missiles.remove(p.id);
            build(p);
            MissilePuppet fresh = missiles.get(p.id);
            if (fresh == null) { old.revived = 2; missiles.put(p.id, old); continue; } // could not be rebuilt: stop trying
            fresh.target = t;
            fresh.targetAt = old.targetAt;
            fresh.revived = old.revived + 1;
            fresh.wantTarget = old.wantTarget;
            // It already went off once on our screen; the host decides what it hits from here on.
            try { fresh.missile.setCollisionClass(CollisionClass.NONE); } catch (Throwable th) { /* it may go off again */ }
            missilesRevived++;
            compat.odd("missile:" + p.projId);
        }
    }

    // Counting our own uses of the ship system (see InputState.sysUses).
    private ShipAPI sysShip;
    private ShipSystemAPI.SystemState sysState;
    private int sysAmmo, sysUsesSent;
    private float sysCooldown, sysForcedAt = -10f, sysAmmoOffFor;
    private int hostSysAmmo = 255;

    /**
     * Has the player just used the ship system? There is no asking the game which key was pressed, but the
     * system itself shows it: a charge is gone, or it has left its resting state, or (for one that is over
     * in an instant and has no charges) its cooldown has started afresh. Each use is counted once and the
     * count is sent with the controls; the host carries out as many uses as it has not yet seen.
     */
    private void noteSystemUse(ShipAPI s) {
        input.sysUses = sysUsesSent;
        input.sysOrders = 0;
        try {
            ShipSystemAPI sys = s.getSystem();
            if (sys == null) { sysShip = null; return; }
            ShipSystemAPI.SystemState st = sys.getState();
            int ammo = sys.getAmmo();
            float cd = sys.getCooldownRemaining();
            if (sys instanceof com.fs.starfarer.api.combat.DroneLauncherShipSystemAPI) {
                com.fs.starfarer.api.combat.DroneLauncherShipSystemAPI.DroneOrders o =
                        ((com.fs.starfarer.api.combat.DroneLauncherShipSystemAPI) sys).getDroneOrders();
                if (o != null) input.sysOrders = o.ordinal() + 1;
            } else if (sysShip == s && clock - sysForcedAt > 0.15f) {
                boolean wasResting = sysState == ShipSystemAPI.SystemState.IDLE || sysState == ShipSystemAPI.SystemState.COOLDOWN;
                boolean resting = st == ShipSystemAPI.SystemState.IDLE || st == ShipSystemAPI.SystemState.COOLDOWN;
                boolean charges = sys.getMaxAmmo() > 0 && sys.getMaxAmmo() < 1000;
                boolean used = charges ? ammo < sysAmmo && clock - sysAmmoSetAt > 0.15f
                        : (wasResting && !resting) || (wasResting && resting && cd > sysCooldown + 0.2f);
                if (used) {
                    sysUsesSent = (sysUsesSent + 1) & 0xFF;
                    input.sysUses = sysUsesSent;
                    sysUsesTotal++;
                    // ...and then watched until the host's ship is seen to have acted on it (see confirmSystemUse)
                    boolean stays = false;
                    try { stays = sys.getSpecAPI().isToggle(); } catch (Throwable th) { /* treated as a one-off */ }
                    if (!stays) { sysAwaiting = clock; sysAwaitAmmo = hostSysAmmo; sysRetries = 0; }
                    if (Dbg.on && sysLogs++ < 60) Dbg.info(WingmanClientPlugin.class, "Wingman system: used " + sys.getId() + " (use " + sysUsesTotal
                            + "; " + (charges ? "a charge went" : "it left its resting state") + ")");
                }
            }
            sysShip = s;
            sysState = st;
            sysAmmo = ammo;
            sysCooldown = cd;
        } catch (Throwable t) { /* this frame's look is skipped */ }
    }
    private float sysAmmoSetAt = -10f, sysAwaiting = -1f;
    private int sysUsesTotal, sysAwaitAmmo, sysRetries, sysLogs, sysConfirmed, sysResent, sysUnconfirmed;
    private final Set<String> sysWarned = new HashSet<String>();

    /**
     * Guard rail: every use of our ship system must be seen to happen on the real ship. The host reports its
     * system's stage and charges with every update; after a use here, one of them has to change. If neither
     * has after most of a second, the use is sent once more. If that does nothing either, it is written to
     * the log and counted in the compatibility report under the system's name, so a system that cannot be
     * started from another PC shows up by name instead of just "not working".
     */
    private void confirmSystemUse(Puppet own) {
        if (sysAwaiting < 0f) return;
        if (own == null || own.target == null || own.ship != sysShip) { sysAwaiting = -1f; return; }
        try {
            ShipSystemAPI sys = own.ship.getSystem();
            if (sys == null) { sysAwaiting = -1f; return; }
            boolean acted = own.target.system != ShipSystemAPI.SystemState.IDLE.ordinal()
                    || (hostSysAmmo < 254 && sysAwaitAmmo < 254 && hostSysAmmo < sysAwaitAmmo);
            if (acted) {
                sysConfirmed++;
                compat.good("system:" + sys.getId());
                sysAwaiting = -1f;
                return;
            }
            // how long the host's answer can take: our round trip and a little more (0.8 s until it is known). Until
            // 0.9.4 at most 0.8 s: on a slower link a use the host did make was taken for one it didn't, and undone here
            // while the real ship went on with it (a dash or a drift: our ship then hauled to where the real one went).
            float wait = roundTrip < 0f ? 0.8f : Math.max(0.35f, Math.min(3f, roundTrip * 1.3f + 0.25f));
            if (clock - sysAwaiting < wait) return;
            if (sysRetries == 0) {
                sysRetries = 1;
                sysResent++;
                sysAwaiting = clock;
                sysUsesSent = (sysUsesSent + 1) & 0xFF;
                if (Dbg.on && sysLogs++ < 60) Dbg.info(WingmanClientPlugin.class, "Wingman system: " + sys.getId()
                        + " was used here but the host's ship has not acted on it; sent again");
                return;
            }
            sysAwaiting = -1f;
            sysUnconfirmed++;
            compat.odd("system:" + sys.getId());
            undoSystemUse(sys, own);
            if (sysWarned.add(sys.getId())) {
                Global.getLogger(WingmanClientPlugin.class).warn("Wingman guard: ship system '" + sys.getId() + "' on " + own.ship.getHullSpec().getHullId()
                        + " was used here twice over but never started on the host's ship (host stage " + own.target.system + ", host charges "
                        + hostSysAmmo + ", flux here " + Math.round(own.ship.getFluxTracker().getCurrFlux()) + "). Please report this system.");
            }
        } catch (Throwable t) {
            sysAwaiting = -1f;
        }
    }

    /** A use the host never acted on: our system back as the real one is (its charges, not cooling down if it is ready). */
    private void undoSystemUse(ShipSystemAPI sys, Puppet own) {
        try {
            if (hostSysAmmo < 254 && sys.getMaxAmmo() > 0 && sys.getAmmo() != hostSysAmmo) {
                sys.setAmmo(Math.min(hostSysAmmo, sys.getMaxAmmo()));
                sysAmmoSetAt = clock;
            }
            if (own.target.system == ShipSystemAPI.SystemState.IDLE.ordinal()) {
                if (sys.isActive() || sys.isOn()) sys.deactivate();
                sys.setCooldownRemaining(0f);
            }
            sysAmmoOffFor = 0f;
            sysCoolOffFor = 0f;
            sysForcedAt = clock;
            sysUndone++;
        } catch (Throwable t) { /* it keeps its own state */ }
    }

    /**
     * Keep our own ship's system as ready as the real one: the same charges, and not still cooling down here
     * when the host's is ready. Otherwise a press here could do nothing while the real ship could have acted.
     */
    // ---- the combat panel: what it shows of our ship kept to the host's figures (Msg.HUD) -----------------------

    /** The host's newest figures for our ship's combat panel, and when they came. */
    private wingman.net.Extras.Hud hud;
    private float hudAt = -100f;
    /** How long each figure has been off from the host's (by weapon / system / hangar), for the rules below. */
    private final Map<Object, Float> panelOffSince = new HashMap<Object, Float>();
    private int panelReloads, panelCharges, panelRecharges, panelCooldowns, panelOverloads, panelWingOff, panelHudSeen;
    private float panelWingOffSec;
    private String panelWingExample;

    /**
     * Each frame, with the host's figures for the ship we fly (at most a second old): what the game's combat panel
     * shows that our copy works out for itself is put to the host's, where it differs for longer than a figure on
     * its way can explain.
     *  - a weapon's reload bar (ammo weapons that reload), when the counts agree and the bars differ by over 15%;
     *  - the phase cloak's charges (the ship system's are matchSystemReadiness's), after a round trip + 0.5 s;
     *  - the system's and cloak's recharge bar, when the charges agree and the bars differ by over 15%;
     *  - the system's and cloak's cooldown left, when both are cooling down and differ by over 0.3 s + half a round trip;
     *  - a hangar's fighters: only measured (logged), see keepLandedInWing for what is kept.
     * Ammo counts themselves come with the damage news (applyDamage), by the hideLatency rules.
     */
    private void matchPanel(Puppet own, float amount) {
        if (own == null || hud == null || hud.ship != own.netId || clock - hudAt > 1f) return;
        float rt = roundTrip < 0f ? 0.2f : Math.min(1f, roundTrip);
        float age = clock - hudAt + rt / 2f;
        try {
            for (int i = 0; i < own.weapons.length && i < hud.ammo.length; i++) {
                WeaponAPI w = own.weapons[i];
                if (w == null || hud.ammo[i] < 0 || !w.usesAmmo() || w.getAmmoTracker() == null) continue;
                com.fs.starfarer.api.combat.AmmoTrackerAPI at = w.getAmmoTracker();
                if (at.getAmmoPerSecond() <= 0f || w.getAmmo() != hud.ammo[i] || w.getAmmo() >= w.getMaxAmmo()) { panelOffSince.remove(w); continue; }
                if (Math.abs(at.getReloadProgress() - hud.reload[i]) > 0.15f) {
                    if (offFor(w) > rt + 0.3f) { at.setReloadProgress(hud.reload[i]); panelReloads++; panelOffSince.remove(w); }
                } else panelOffSince.remove(w);
            }
            ShipSystemAPI[] systems = { own.ship.getSystem(), own.ship.getPhaseCloak() };
            for (int k = 0; k < 2; k++) {
                ShipSystemAPI sys = systems[k];
                if (sys == null || !hud.sysThere[k]) continue;
                String key = k == 0 ? "system" : "cloak";
                // charges (the cloak's; the system's are matched by matchSystemReadiness)
                if (k == 1 && hud.sysAmmo[k] >= 0 && sys.getMaxAmmo() > 0 && sys.getAmmo() != hud.sysAmmo[k]) {
                    if (offFor(key + " charges") > Math.max(1f, rt * 1.3f + 0.5f)) { sys.setAmmo(Math.min(hud.sysAmmo[k], sys.getMaxAmmo())); panelCharges++; panelOffSince.remove(key + " charges"); }
                } else panelOffSince.remove(key + " charges");
                // recharge bar
                if (hud.sysAmmo[k] >= 0 && sys.getAmmo() == hud.sysAmmo[k] && sys.getAmmo() < sys.getMaxAmmo() && sys.getAmmoPerSecond() > 0f
                        && Math.abs(sys.getAmmoReloadProgress() - hud.sysReload[k]) > 0.15f) {
                    if (offFor(key + " recharge") > rt + 0.3f) { sys.setAmmoReloadProgress(hud.sysReload[k]); panelRecharges++; panelOffSince.remove(key + " recharge"); }
                } else panelOffSince.remove(key + " recharge");
                // cooldown left, both cooling down
                boolean hostCooling = hud.sysState[k] == ShipSystemAPI.SystemState.COOLDOWN.ordinal();
                float want = Math.max(0f, hud.sysCool[k] - age);
                if (hostCooling && sys.getState() == ShipSystemAPI.SystemState.COOLDOWN && want > 0.05f
                        && Math.abs(sys.getCooldownRemaining() - want) > 0.3f + rt / 2f) {
                    if (offFor(key + " cooldown") > rt + 0.3f) { sys.setCooldownRemaining(want); panelCooldowns++; panelOffSince.remove(key + " cooldown"); }
                } else panelOffSince.remove(key + " cooldown");
            }
            // overload time left: our copy is put into overload with no length of its own (applyFlux: forceOverload),
            // so its countdown showed nothing like the host's; its length is set so what is left matches
            com.fs.starfarer.api.combat.FluxTrackerAPI flux = own.ship.getFluxTracker();
            if (flux != null && flux.isOverloaded() && hud.overloadLeft > 0f) {
                float want = Math.max(0.05f, hud.overloadLeft - age);
                if (Math.abs(flux.getOverloadTimeRemaining() - want) > 0.25f + rt / 2f) {
                    // (remaining = duration - time overloaded so far: start the count afresh at the host's time left)
                    flux.setOverloadProgress(0f);
                    flux.setOverloadDuration(want);
                    panelOverloads++;
                }
            }
            // hangars: fighters in each wing here against the host's
            List<com.fs.starfarer.api.combat.FighterLaunchBayAPI> bays = own.ship.getLaunchBaysCopy();
            boolean off = false;
            for (int i = 0; bays != null && i < bays.size() && i < hud.wingSize.length; i++) {
                FighterWingAPI wing = bays.get(i).getWing();
                int here = wing == null ? -1 : wing.getWingMembers().size(), there = hud.wingSize[i];
                if (there >= 0 && here != there) {
                    off = true;
                    if (panelWingExample == null) panelWingExample = "hangar " + (i + 1) + ": " + Math.max(0, here) + " here, " + there + " on the host";
                    dropStandIns(wing, there);
                }
            }
            if (off) { panelWingOffSec += amount; panelWingOff++; }
            panelHudSeen++;
        } catch (Throwable t) { /* the panel works its own figures out */ }
    }

    private float offFor(Object key) {
        Float since = panelOffSince.get(key);
        if (since == null) { panelOffSince.put(key, clock); return 0f; }
        return clock - since;
    }

    /** One line for the log every 30 s: what the combat panel needed putting right (null: nothing to say). */
    private String panelReport() {
        if (panelHudSeen == 0) return null;
        String r = "reload bars put to the host's " + panelReloads + " times, cloak charges " + panelCharges + ", recharge bars " + panelRecharges
                + ", cooldowns " + panelCooldowns + ", overload time left " + panelOverloads + "; hangars' fighter counts differed from the host's for " + Math.round(panelWingOffSec * 10f) / 10f + " s"
                + (panelWingExample != null ? " (e.g. " + panelWingExample + ")" : "");
        panelReloads = 0; panelCharges = 0; panelRecharges = 0; panelCooldowns = 0; panelOverloads = 0; panelWingOff = 0; panelWingOffSec = 0f; panelWingExample = null; panelHudSeen = 0;
        return r;
    }

    // ---- fighters landed on their carrier: still in their wing until they fly again --------------------------

    /** Fighters that landed on their carrier (taken off the field here), kept in their wing as on the host. */
    private final Map<FighterWingAPI, List<ShipAPI>> landedInWing = new HashMap<FighterWingAPI, List<ShipAPI>>();

    /**
     * A fighter the host took off the field (landed to rearm): left in its wing, so the carrier's panel still counts
     * it, as the host's does. It leaves the wing when a fighter (it, relaunched, or a replacement) joins that wing,
     * or when the host's figures say the wing is smaller (dropStandIns).
     */
    private void keepLandedInWing(ShipAPI fighter) {
        FighterWingAPI wing = fighter.getWing();
        if (wing == null) return;
        List<ShipAPI> list = landedInWing.get(wing);
        if (list == null) { list = new ArrayList<ShipAPI>(); landedInWing.put(wing, list); }
        if (!list.contains(fighter)) list.add(fighter);
        if (landedInWing.size() > 200) landedInWing.clear();
    }

    /** A fighter joined this wing: one landed stand-in (the oldest) leaves it. */
    private void standInRelieved(FighterWingAPI wing) {
        List<ShipAPI> list = wing == null ? null : landedInWing.get(wing);
        if (list == null || list.isEmpty()) return;
        ShipAPI old = list.remove(0);
        try { wing.removeMember(old); } catch (Throwable t) { /* gone either way */ }
    }

    /** The host's wing is smaller than ours: landed stand-ins leave until it isn't (or none are left). */
    private void dropStandIns(FighterWingAPI wing, int hostSize) {
        List<ShipAPI> list = wing == null ? null : landedInWing.get(wing);
        while (list != null && !list.isEmpty() && wing.getWingMembers().size() > hostSize) {
            ShipAPI old = list.remove(0);
            try { wing.removeMember(old); } catch (Throwable t) { break; }
        }
    }

    /**
     * The game's Automated hullmod marks an automated ship as no Transfer Command target, so our own game refused it
     * before the host was asked. While the host allows them (automatedShips), our copies of automated ships are made
     * valid targets; when it stops, they are marked again. Once a second, and at once when the rule changes; only
     * automated ships are touched (a mod may mark others for its own reasons). The host still decides (refusal).
     */
    private void allowAutomated() {
        if (clock < automatedCheckAt || engine == null) return;
        automatedCheckAt = clock + 1f;
        try {
            for (ShipAPI s : engine.getShips()) {
                if (s == null || s.isFighter() || s.isStation() || s.isStationModule() || !s.isAlive()) continue;
                boolean auto;
                try { auto = com.fs.starfarer.api.util.Misc.isAutomated(s); } catch (Throwable t) { continue; }
                if (auto) s.setInvalidTransferCommandTarget(!automatedShips);
            }
        } catch (Throwable t) { /* stays as the game set it */ }
    }

    private float divisionsAt = -100f;

    /**
     * Divisions (another mod), if it runs here: every ship is kept out of its divisions, as the copies follow the
     * host (whose Divisions commands); one it had already taken gets a puppet's AI back. Our own ship is left its
     * AI (none, flown by hand). See DivisionsCompat.
     */
    private void keepCopiesOutOfDivisions() {
        if (clock - divisionsAt < 0.25f || engine == null) return;
        divisionsAt = clock;
        Object divisions = DivisionsCompat.plugin(engine);
        if (divisions == null) return;
        ShipAPI mine = engine.getPlayerShip();
        try {
            for (ShipAPI s : engine.getShips()) {
                if (s == null || s.isFighter() || s.isHulk()) continue;
                if (DivisionsCompat.keepOut(engine, divisions, s) && s != mine) s.setShipAI(new PuppetAI());
            }
        } catch (Throwable t) { /* next time */ }
    }

    private void matchSystemReadiness(Puppet own, float amount) {
        if (own == null || own.target == null) return;
        try {
            ShipSystemAPI sys = own.ship.getSystem();
            if (sys == null) return;
            if (hostSysAmmo < 254 && sys.getMaxAmmo() > 0 && sys.getAmmo() != hostSysAmmo) {
                sysAmmoOffFor += amount;
                if (sysAmmoOffFor > Math.max(1.5f, roundTrip * 1.3f + 0.5f)) { // not just a use on its way to the host or back
                    sys.setAmmo(Math.min(hostSysAmmo, sys.getMaxAmmo()));
                    sysAmmoSetAt = clock;
                    sysAmmoOffFor = 0f;
                }
            } else {
                sysAmmoOffFor = 0f;
            }
            boolean hostReady = own.target.system == ShipSystemAPI.SystemState.IDLE.ordinal();
            if (hostReady && sys.getState() == ShipSystemAPI.SystemState.COOLDOWN) {
                sysCoolOffFor += amount;
                // (for longer than an answer can take: the host's figure is a round trip behind ours)
                if (sysCoolOffFor > Math.max(1f, roundTrip * 1.3f + 0.5f)) { sys.setCooldownRemaining(0f); sysCoolOffFor = 0f; }
            } else {
                sysCoolOffFor = 0f;
            }
        } catch (Throwable t) { /* it keeps its own count */ }
    }
    private float sysCoolOffFor;
    /** System uses the host never acted on, undone here so our copy doesn't show a system the real ship didn't use. */
    private int sysUndone;

    private static final int[] NO_KEYS = new int[0];
    private int keysLogged;

    /**
     * Keys held right now that mods' scripts here have asked about (a hullmod's ability on a hotkey, say; see
     * the agent's Hooks.isKeyDown), at most InputState.MAX_KEYS. Sent with our controls: on the host the same
     * scripts run for our ship and hear these. None while we have no ship, or with the game window in the
     * background. Mods' LunaLib keys count as asked about even before their script has asked (or without the
     * agent here).
     */
    private int[] heldModKeys(Puppet own) {
        if (own == null || autopilot) return NO_KEYS;
        try {
            if (!org.lwjgl.opengl.Display.isActive()) return NO_KEYS;
            long[] polled = AgentGate.polledKeys();
            if (polled == null) polled = new long[4];
            long[] bound = lunaKeyBits();
            for (int i = 0; i < 4; i++) polled[i] |= bound[i];
            int[] held = null;
            int n = 0;
            for (int k = 1; k < 256 && n < InputState.MAX_KEYS; k++) {
                if ((polled[k >> 6] & (1L << (k & 63))) == 0 || !org.lwjgl.input.Keyboard.isKeyDown(k)) continue;
                if (held == null) held = new int[InputState.MAX_KEYS];
                held[n++] = k;
            }
            if (n == 0) return NO_KEYS;
            if (keysLogged < 10 && held[0] != lastKeyLogged) {
                keysLogged++;
                lastKeyLogged = held[0];
                Dbg.info(WingmanClientPlugin.class, "Wingman keys: holding " + org.lwjgl.input.Keyboard.getKeyName(held[0])
                        + (n > 1 ? " and " + (n - 1) + " more" : "") + ", which a mod's script for our ship asks about; the host is told");
            }
            return java.util.Arrays.copyOf(held, n);
        } catch (Throwable t) {
            return NO_KEYS;
        }
    }
    private int lastKeyLogged;
    private long[] lunaBits;
    private long lunaBitsAt;

    /** This PC's keys for mods' LunaLib settings, as key bits (see LunaCopy.readKeys); read every half minute. */
    private long[] lunaKeyBits() {
        long now = System.currentTimeMillis();
        if (lunaBits == null || now - lunaBitsAt > 30000) {
            lunaBitsAt = now;
            long[] b = new long[4];
            try { for (Integer k : LunaCopy.readKeys().values()) if (k > 0 && k < 256) b[k >> 6] |= 1L << (k & 63); } catch (Throwable t) { /* none */ }
            lunaBits = b;
        }
        return lunaBits;
    }

    private final java.util.Set<String> slotsMissing = new java.util.HashSet<String>();

    /**
     * Does the hull have this weapon slot? The host's ship can carry a weapon in a slot its hull doesn't list (a
     * script put it there once the ship was made; UAF's ships have a "SYS_FAKE" one), and a variant naming such
     * a slot makes the game refuse to build the ship at all. Such a weapon is left out of our copy (noted once).
     */
    private boolean hasSlot(ShipVariantAPI v, String slot, String hullId, String weapon) {
        try {
            if (v.getSlot(slot) != null) return true;
        } catch (Throwable t) { return true; } // can't tell: as before
        if (slotsMissing.add(hullId + "/" + slot)) Global.getLogger(WingmanClientPlugin.class).info("Wingman: " + hullId + " has no slot " + slot
                + " here (the host's ship has " + weapon + " in it, put there by a script); built without it, the host's ship fires it");
        return false;
    }

    // ---- what changed in the controls sent at once (keys, buttons...), for the log: a control that flickers every
    // frame shows here, and so does a ship that the joiner's own keys don't account for ----

    private static final String[] FLAG_NAMES = { "accelerate", "back", "decelerate", "turn left", "turn right", "strafe left", "strafe right",
        "fire", "shield/phase", "system", "vent", "pull back", "autopilot", "retreat", "retreat now", "hold fire" };
    private final int[] changeCounts = new int[FLAG_NAMES.length + 7];
    private int sentFlags, sentGroup = -2, sentTarget = -2, sentAutofire = -1, sentSys = -1, sentOrders = -1, sentTaps = -1;
    private int[] sentKeys;

    private void noteChanges() {
        int d = input.flags ^ sentFlags;
        for (int b = 0; b < FLAG_NAMES.length; b++) if ((d & (1 << b)) != 0) changeCounts[b]++;
        int k = FLAG_NAMES.length;
        if (input.group != sentGroup) changeCounts[k]++;
        if (input.target != sentTarget) changeCounts[k + 1]++;
        if (input.autofire != sentAutofire) changeCounts[k + 2]++;
        if (input.sysUses != sentSys) changeCounts[k + 3]++;
        if (input.sysOrders != sentOrders) changeCounts[k + 4]++;
        if (input.fireTaps != sentTaps) changeCounts[k + 5]++;
        if (!java.util.Arrays.equals(input.keys, sentKeys)) changeCounts[k + 6]++;
        sentFlags = input.flags; sentGroup = input.group; sentTarget = input.target; sentAutofire = input.autofire;
        sentSys = input.sysUses; sentOrders = input.sysOrders; sentTaps = input.fireTaps; sentKeys = input.keys;
    }

    /** "; controls changed: accelerate 120, shield/phase 4000, ..." (the most first), and the counts reset. */
    /**
     * For the short traffic line (no debug logging): how close the ship in our hands kept to the real one, and how
     * often the checks after 0.9.4-beta stepped in, so a far-away player's ordinary log tells whether it was pulled about.
     */
    private String ownBrief() {
        if (Dbg.on || ownErrN == 0) return "";
        String r = "; own ship " + Math.round(ownErrSum / ownErrN) + " units from the host's on average (at most " + Math.round(ownWorst)
                + "), left alone after a knock or burst " + Math.round(100f * ownEasedFrames / Math.max(1, ownFrames)) + "% of the time, its speed put to the host's "
                + briefKnocks + " times, put straight " + ownSnaps + " times (" + jumpSnaps + " after a jump), knock and jump checks "
                + (ownChecks() ? "on" : "off") + ", the link's lateness " + Math.round(lateEma * 1000f) + " ms";
        ownErrSum = 0f; ownErrN = 0; ownWorst = 0f; ownSnaps = 0; ownFrames = 0; ownEasedFrames = 0; briefKnocks = 0; jumpSnaps = 0;
        return r;
    }

    private String controlChanges() {
        String[] other = { "weapon group", "target", "autofire", "system uses", "drone orders", "fire taps", "mods' keys" };
        java.util.List<int[]> l = new java.util.ArrayList<int[]>();
        for (int i = 0; i < changeCounts.length; i++) if (changeCounts[i] > 0) l.add(new int[] { i, changeCounts[i] });
        java.util.Collections.sort(l, new java.util.Comparator<int[]>() { public int compare(int[] a, int[] b) { return b[1] - a[1]; } });
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < l.size() && i < 8; i++) {
            int id = l.get(i)[0];
            b.append(b.length() == 0 ? "" : ", ").append(id < FLAG_NAMES.length ? FLAG_NAMES[id] : other[id - FLAG_NAMES.length]).append(' ').append(l.get(i)[1]);
        }
        java.util.Arrays.fill(changeCounts, 0);
        return b.length() == 0 ? "" : "; controls changed: " + b;
    }

    private void captureInput(Puppet own) {
        input.flags = 0;
        input.group = -1;
        input.target = -1;
        input.autofire = 0;
        input.keys = heldModKeys(own);
        if (own == null) return;
        if (autopilot) { input.flags = InputState.AUTOPILOT; return; } // hands off: the host's AI has the ship
        ShipAPI s = own.ship;
        int leave = 0;
        try { // the game's own Retreat order, given to the ship we are flying
            com.fs.starfarer.api.combat.CombatFleetManagerAPI.AssignmentInfo order = engine.getFleetManager(0).getTaskManager(false).getAssignmentFor(s);
            if (order != null && order.getType() != null && "RETREAT".equals(order.getType().name()) && !s.isFighter()) leave |= InputState.RETREAT; // (a fighter has no retreat of its own)
        } catch (Throwable t) { /* no order */ }
        if (System.currentTimeMillis() < retreatNowUntil) leave |= InputState.RETREAT_NOW;
        ShipEngineControllerAPI ec = s.getEngineController();
        int f = 0;
        if (ec.isAccelerating()) f |= InputState.ACCEL;
        if (ec.isAcceleratingBackwards()) f |= InputState.BACK;
        if (ec.isDecelerating()) f |= InputState.DECEL;
        if (ec.isTurningLeft()) f |= InputState.TURN_L;
        if (ec.isTurningRight()) f |= InputState.TURN_R;
        if (ec.isStrafingLeft()) f |= InputState.STRAFE_L;
        if (ec.isStrafingRight()) f |= InputState.STRAFE_R;
        boolean commandUi = false;
        try {
            commandUi = engine.getCombatUI() != null && engine.getCombatUI().isShowingCommandUI();
        } catch (Throwable t) { /* older API */ }
        CommandTap tap = CommandTap.on(s);
        if (tap != null && tap.live()) {
            // The game's own commands to our ship: the fire key wherever it is bound, and every press.
            if (tap.takeFire() && !commandUi) f |= InputState.FIRE;
            if (tap.takeVent()) f |= InputState.VENT;
        } else {
            boolean button = Mouse.isButtonDown(0);
            if (!commandUi && !engine.isPaused() && button) f |= InputState.FIRE;
        }
        ShieldAPI shield = s.getShield();
        if (shield != null ? shield.isOn() : s.isPhased()) f |= InputState.DEFENSE;
        if (s.getSystem() != null && (s.getSystem().isActive() || s.getSystem().isOn())) f |= InputState.SYSTEM;
        noteSystemUse(s);
        if (s.getFluxTracker().isVenting()) f |= InputState.VENT;
        try { if (s.isHoldFire()) f |= InputState.HOLD_FIRE; } catch (Throwable t) { /* no such switch */ }
        try {
            if (s.isPullBackFighters()) f |= InputState.PULL_BACK;
        } catch (Throwable t) { /* not a carrier */ }
        input.flags = f | leave;
        Vector2f m = s.getMouseTarget();
        if (m != null) { input.mouseX = m.x; input.mouseY = m.y; }
        Puppet targeted = s.getShipTarget() == null ? null : byShip.get(s.getShipTarget());
        if (targeted != null) input.target = targeted.netId;
        int mask = 0;
        try {
            List<WeaponGroupAPI> groups = s.getWeaponGroupsCopy();
            for (int i = 0; i < groups.size() && i < 16; i++) if (groups.get(i).isAutofiring()) mask |= 1 << i;
        } catch (Throwable t) { /* leave all off */ }
        input.autofire = mask;
        input.facing = s.getFacing();
        try {
            input.group = Groups.selectedIndex(s, s.getWeaponGroupsCopy());
        } catch (Throwable t) {
            input.group = -1;
        }
        // What we tell the host when the fire button goes down, so the two logs can be compared.
        boolean firing = (f & InputState.FIRE) != 0;
        if (firing && !wasFiring) input.fireTaps = (input.fireTaps + 1) & 0xFF; // each press counted, however short
        if (firing && !wasFiring && System.currentTimeMillis() - lastFireLog > 5000) {
            lastFireLog = System.currentTimeMillis();
            Dbg.info(WingmanClientPlugin.class, "Wingman fire: button down, sending group " + input.group
                    + ", autofire switches " + Integer.toBinaryString(mask));
        }
        wasFiring = firing;
    }
}
