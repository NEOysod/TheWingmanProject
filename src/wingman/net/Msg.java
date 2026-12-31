package wingman.net;

import java.io.IOException;

/** Message type ids and small helpers for building / reading payloads. */
public final class Msg {
    private Msg() {}

    public static final int PROTOCOL_VERSION = 70;

    // client -> host
    public static final byte HELLO = 1;     // int protocol, UTF name, ModList, UTF game version (the password is proven before this, see SecureIO)
    public static final byte INPUT = 2;     // InputState
    public static final byte SYNC_REQ = 3;  // (empty) client entered a fresh battle, resend everything
    public static final byte CLAIM = 4;     // int seq, int netId (-1 = I left my ship): sent when the player transfers command
    public static final byte BYE = 5;       // (empty)
    public static final byte READY = 6;     // boolean ready, int shipsBuilt, int shipsSkipped

    // host -> client
    public static final byte WELCOME = 10;  // int playerId, int maxPlayers, int snapshotRate, UTF hostName
    public static final byte REJECT = 11;   // UTF reason
    public static final byte SPAWN = 12;    // ShipSpawn
    public static final byte DESPAWN = 13;  // int netId, byte how
    public static final byte SNAPSHOT = 14; // Snapshot
    public static final byte ASSIGN = 15;   // int lastClaimSeqSeen, int netId (-1 = no ship)
    public static final byte MISSILE_SPAWN = 20;   // int id, UTF weaponId, int sourceNetId, byte owner, x, y, facing, vx, vy
    public static final byte MISSILE_DESPAWN = 21; // int id, byte how
    public static final byte RESET = 16;    // (empty) host started a new battle, drop all ships
    public static final byte NOTICE = 19;   // UTF text to show on screen

    public static final byte LOBBY = 22;    // Lobby
    public static final byte ALERT = 23;    // UTF title, UTF text: a pop-up the player dismisses

    public static final byte OBJECTIVES = 24; // count, then per objective: UTF type, x, y
    public static final byte ORDERS = 25;   // Orders

    public static final byte BATTLE_INFO = 26; // BattleInfo
    public static final byte ASTEROIDS = 27;  // count, then per asteroid: id, x, y, vx, vy, radius*10
    public static final byte NEBULA = 28;     // int tilesWide, int tilesHigh, boolean any, bits

    public static final byte PING = 31;       // sent by the network thread when a link is otherwise quiet; never reaches the game
    public static final byte BATTLE_END = 32; // host -> joiners: the battle is over, leave it (the connection stays)
    public static final byte CHECK = 33;      // host -> joiners: how many ships and fighters there should be, to catch a copy that has drifted
    public static final byte MISSILE_HIT = 34;  // a missile struck something: which one, what it hit, exactly where
    public static final byte SHOT_HIT = 35;     // a shot from a gun with an on-hit script struck something: which gun, what, exactly where
    public static final byte HURTS = 37;        // damage each ship took lately, by source and type (see Extras.Hurt)
    public static final byte STATS = 38;        // ship stats as they stand on the host (see Extras.Stats)
    public static final byte NOTES = 39;        // simple values scripts keep on ships and on the battle (see Extras.Note)
    public static final byte WRECK_SPLIT = 36;  // a wreck broke in two: the wreck's id, the id given to the piece that came off, the dice seed (long, 0 unknown), its place among that seed's cuts
    public static final byte MISSILE_TARGET = 30; // missile id, ship id: what a script-steered missile is aimed at
    public static final byte DAMAGE = 29;     // DamageState: armor grids and knocked-out weapons/engines, changed ships only

    public static final byte DESPAWN_REMOVED = 0;   // retreated / removed quietly
    public static final byte DESPAWN_DESTROYED = 1; // blew up
    public static final byte DESPAWN_WRECKED = 2;   // was destroyed before this player joined: make it a wreck, quietly
    public static final byte DESPAWN_NO_WRECK = 3;
    /** A missile that was neither shot down nor burnt out nor hit anything: a script took it away (a fuse went off, say). */
    public static final byte DESPAWN_SCRIPTED = 4;  // blew up, and the host is not keeping track of its wreck

    public static final byte SNAPSHOT_D = 40;   // a position update as changes since the one before (see SnapshotCodec)
    public static final byte NEED_KEY = 41;     // joiner -> host: I missed an update, send me the next one in full
    public static final byte ZIP_OK = 42;       // "you may send me a compressed stream"; handled by the connection, never reaches the game
    public static final byte ZIP_ON = 43;       // "everything after this message is compressed"; likewise
    public static final byte UDP_OFFER = 44;    // host -> joiner: long token, int port. "Updates and controls may also travel by UDP: say hello there"
    public static final byte UDP_READY = 45;    // joiner -> host: the host's answer came back by UDP, so that way works
    public static final byte UDP_MODE = 46;     // host -> joiner: byte 1 = send your controls by UDP from now on, 0 = by this connection again
    /** A ship changed sides mid-battle (boarded, hacked, a derelict captured): int net id, byte new side (0, 1 or neutral 100). */
    public static final byte SIDE = 47;
    /** host -> joiner: byte objective index (host's order), UTF tooltip text (at most 4,000 characters). Sent when it changes. */
    public static final byte OBJECTIVE_TEXT = 48;
    /** host -> joiner: a script's line in the battle's message feed (see MessageTap): byte indent, byte count, parts. */
    public static final byte COMBAT_MSG = 49;
    /** joiner -> host: int ship net id, UTF subsystem class: the player switched on a MagicLib subsystem (see Subsystems). */
    public static final byte SUBSYSTEM = 50;
    /** host -> joiner: int ship id, int carrier id (or -1), byte 1 = landing on that carrier, 2 = launched again. */
    public static final byte LANDING = 51;
    /** Either way: another mod's message carried for it (see ModChannel, wingman.api.WingmanAPI): UTF channel, int length, bytes. */
    public static final byte MOD = 52;
    /** host -> joiner: byte 1 = send controls as bundles with the joiner's clock and copies (see InputBuffer), 0 = plain. */
    public static final byte INPUT_MODE = 53;
    /** joiner -> host: a bundle of controls (see InputBuffer). */
    public static final byte INPUTS = 54;
    /** host -> joiners, outside battles: the host's fleet, who is connected and which ship each picked (see Roster). */
    public static final byte ROSTER = 55;
    /** joiner -> host: the fleet member (by id) this player wants to fly in the next battle; "" for none. */
    public static final byte PICK = 56;
    public static final byte CAMPAIGN = 57;     // host -> joiner: the larger campaign copy for the stand-in (CampaignCopy), before BATTLE_INFO
    public static final byte REPORT = 58;       // host -> joiners: the after-action report, just before BATTLE_END (BattleReport)
    public static final byte AFTERMATH = 59;    // host -> joiners: what the battle changed in the host's fleet, once back on the map (Aftermath)
    public static final byte LUNA = 61;         // host -> joiner: the host's LunaLib settings for the battle, keys left out (see LunaCopy)
    public static final byte LUNA_KEYS = 62;    // joiner -> host: the joiner's own keys for LunaLib settings ("mod/field" -> key code)
    /** joiner -> host: the fleet member (by id) whose refit screen the joiner opened; "" when they closed it (friend refit). */
    public static final byte REFIT_ASK = 63;
    /** host -> joiner: what the refit screen shows (RefitData); sent on REFIT_ASK and again when any of it changes. */
    public static final byte REFIT_DATA = 64;
    /** joiner -> host: a refit the joiner wants for their picked ship (RefitRequest); a new one replaces the last. */
    public static final byte REFIT_REQUEST = 65;
    /** host -> joiner: what became of the refit request (RefitResult): received, accepted, denied, refused, withdrawn. */
    public static final byte REFIT_RESULT = 66;
    /** host -> joiner: where the joiner's point defense guns aim, by the host's game (PD aims). */
    public static final byte AIMS = 67;
    /** joiner -> host: a change to the joiner's wish list (WishMessage). */
    public static final byte WISH = 68;
    /** host -> joiner: every player's wish list and what is set aside for them (WishMessage.List). */
    public static final byte WISH_LIST = 69;
    public static final byte HULL_SIZE = 70;
    public static final byte OFFICER_LEVEL = 71; // host -> joiner: their linked officer's level-up: UTF name, int level, byte n, n x UTF skill id (n 0: none)
    public static final byte OFFICER_PICK = 72;  // joiner -> host: UTF skill id, one of those offered    // host -> joiner: int ship, byte hull size (a mod changed it in battle: a mech landing or taking off)
    /** Either way, handled by the connection itself: long the sender's clock (ms); answered at once with ECHO_BACK. */
    public static final byte ECHO = 73;
    /** The answer to ECHO, the same long: the round trip is measured from it (see Conn.rttMs). */
    public static final byte ECHO_BACK = 74;
    /** host -> joiners, every 2 s: byte n, then n x (byte slot, short round trip ms, -1 unknown) (see Pings). */
    public static final byte PINGS = 75;
    /** joiner -> host: UTF text. host -> joiners: byte slot, UTF name, UTF text (see ChatLog). */
    public static final byte CHAT = 76;
    /** host -> joiner: what ships aim their systems and themselves at (Extras.Aim): R target, system / maneuver / carrier targets, system point. */
    public static final byte TARGETS = 77;
    /** host -> joiner: ships' bodies and switches (Extras.Body): collision class, mass, radius, shield arc and type, disabled shields or system, tags. */
    public static final byte BODY = 78;
    /** host -> joiner: a missile changed sides or launcher (Extras.MissileWho): hijacked, retargeted, handed over. */
    public static final byte MISSILE_WHO = 79;
    /** host -> joiner: names for stats beyond the fixed ones (Extras.StatName): index, name ("m:" getter, "d:" / "b:" a mod's named stat). */
    public static final byte STAT_NAMES = 80;
    /** host -> joiner: values of those named stats (Extras.MoreStats), by index, changes only. */
    public static final byte STATS_MORE = 81;
    /** host -> joiner, each second: ships' time deployed (peak performance) and carriers' replacement rates (Extras.Clock). */
    public static final byte CLOCKS = 82;
    /** host -> joiner: what became of ordinary shots that the joiner's copies may not repeat (Extras.ShotFate). */
    public static final byte SHOT_FATES = 83;
    /** host -> joiner: effects drawn by code that runs only on the host, or differently there (Extras.Visual). */
    public static final byte VISUALS = 84;
    /** host -> joiner, twice a second: how fast the host's battle runs against its wall clock (a float; 1 = real time). */
    public static final byte PACE = 85;
    /** Host to joiner after WELCOME: the host's Wingman build (its date), for the joiner's log. Older joiners pass it over. */
    public static final byte BUILD = 86;
    /** This PC's Wingman build, set when the game loads (for BUILD and the log). */
    public static volatile String ownBuild = "";
    /**
     * host -> joiner: the host's rules a joiner's own game must follow, at the start of a battle and when one changes:
     * byte flags (1: instant ship transfer, see InstantTransfer; 2: joiners may fly automated ships). Builds without it
     * ignore it (and keep the shuttle, and automated ships stay refused there).
     * (89: 87 and 88 are the radar's on the Stillwel/Shenannigans branch.)
     */
    public static final byte RULES = 89;
    public static final byte RULE_INSTANT_TRANSFER = 1;
    public static final byte RULE_AUTOMATED_SHIPS = 2;
    /**
     * host -> the joiner flying that ship, four times a second (droppable): the host's figures for what the combat
     * panel shows of it (Extras.Hud: ammo and reload bars, system and cloak charges, recharge, cooldown, stage,
     * fighters per hangar). Builds without it ignore it.
     */
    public static final byte HUD = 90;
    /**
     * Host -> joiners: a destroyed section (module) of a multi-part ship has come off it and drifts by itself: int its
     * number. Joiners cut theirs loose too, and from then on it is followed like a wreck. (Its DESPAWN carries one
     * more byte, which says the host keeps track of it; older builds read neither.)
     */
    public static final byte MODULE_LOOSE = 91;
    // ---- the host's campaign map on a joiner's PC (see MapShare); nothing is sent until the joiner asks ----
    /** joiner -> host: byte what (MapShare.ASK, STOP, OPENED, FAILED, NEVERMIND), UTF why. */
    public static final byte MAP_JOIN = 92;
    /** host -> joiner: how the map is coming along, or that it is over (MapShare.Offer). */
    public static final byte MAP_OFFER = 93;
    /** host -> joiner: int id, int index, a piece of the packed campaign (MapShare.PIECE bytes, the last one fewer). */
    public static final byte MAP_PIECE = 94;
    /** host -> joiner, only while they have the map open: where the host's fleet is and what it does (MapShare.Where). */
    public static final byte MAP_STATE = 95;
    /** host -> joiner on the host's map: the fleets the host sees, and where (MapLive.Fleets; droppable). */
    public static final byte MAP_FLEETS = 96;
    /** host -> joiner on the host's map: what one of those fleets is (MapLive.About). */
    public static final byte MAP_FLEET = 97;
    /** host -> joiner on the host's map: what else is in the place the host is in (MapLive.Things). */
    public static final byte MAP_THINGS = 98;
    public static final byte FLEET = 60;        // host -> joiner: one campaign fleet in the battle (FleetInfo), before the first SPAWN of a ship of it
    public static final byte[] EMPTY = new byte[0];

    /** Payload writer. */
    public static final class W {
        public final Out out = new Out();
        public byte[] done() { return out.toByteArray(); }
    }

    public static In reader(byte[] data) {
        return new In(data);
    }

    public static byte[] utf(String s) {
        W w = new W();
        try { w.out.writeUTF(s == null ? "" : s); } catch (IOException e) { throw new IllegalStateException(e); }
        return w.done();
    }

    public static String readUtf(byte[] data) {
        try { return reader(data).readUTF(); } catch (IOException e) { return ""; }
    }

    /**
     * ASSIGN when a mod's script on the host moved the player (see wingman.AgentLink): as twoInts, then a byte 1
     * meaning "sit down in it" (the player didn't ask; their game follows).
     */
    public static byte[] assignMoved(int seq, int id) {
        W w = new W();
        try { w.out.writeInt(seq); w.out.writeInt(id); w.out.writeByte(1); } catch (IOException e) { throw new IllegalStateException(e); }
        return w.done();
    }

    public static byte[] twoInts(int a, int b) {
        W w = new W();
        try { w.out.writeInt(a); w.out.writeInt(b); } catch (IOException e) { throw new IllegalStateException(e); }
        return w.done();
    }
}
