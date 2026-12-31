package wingman;

import wingman.net.RefitRequest;

import java.awt.Color;
import java.util.ArrayList;
import java.util.List;

import org.lwjgl.input.Mouse;

import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.BaseEveryFrameCombatPlugin;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.ViewportAPI;
import com.fs.starfarer.api.input.InputEventAPI;

import wingman.api.Pvp;
import wingman.net.BattleInfo;
import wingman.net.ClientLink;
import wingman.net.Conn;
import wingman.net.HostSession;
import wingman.net.In;
import wingman.net.Msg;

/**
 * The "Co-op" button on the title screen, the panel it opens, and the how-to pages.
 *
 * The title screen is itself a small battle playing in the background, so a combat plugin runs there too and
 * may draw on it. The button, the panel and the pages are drawn by hand and the mouse and keyboard are read
 * directly; nothing is added to the game's own menu.
 *
 * The panel takes the host's address, the player's name and a password if the host set one, remembers them,
 * and connects straight away so that a wrong address or a mod mismatch is found out here. Enter again starts
 * the join mission (see TitleLauncher). The first time the mod is run, the how-to pages open by themselves.
 */
public class WingmanTitlePlugin extends BaseEveryFrameCombatPlugin {
    private static final float W = 150f, H = 46f, MARGIN = 8f;
    /** Bumped when the how-to pages change enough that everyone should see them again. */
    private static final String HELP_VERSION = "2";
    private static final String SEEN_FILE = "wingman_seen";

    /** Set by the join mission when it leaves a battle only to come straight back (wrong map size). */
    static volatile boolean rejoinRequested;
    static volatile long lastAutoRejoin;
    /** Set by the join mission as it leaves: the host's battle had ended / we left one that was still going. */
    static volatile boolean hostBattleOver, leftOnPurpose;
    /** When to join the host's battle by ourselves (0: not counting down), and "not this battle". */
    private long autoJoinAt;
    private boolean autoJoinSkip;
    private String withHost = "";

    private final Panel panel = new Panel();
    { panel.mouse = true; } // clicks on it are acted on
    private final JoinForm form = new JoinForm();
    private final Settings.Menu settings = new Settings.Menu();
    private boolean open, wasDown, broken;
    private String hostLine = "";
    private String myAddresses;
    private ClientLink.State lastState = ClientLink.State.IDLE;
    private String connectedTo = "";
    /** The address box as it was when the current connection was made: Enter on the same address joins the battle. */
    private String connectedRaw;
    private boolean welcomed, launchFailed;
    /** -1: not showing. Otherwise the how-to page on screen. */
    private int helpPage = -1;
    private boolean firstRunChecked;
    /** -1: not showing. Otherwise the page of the compatibility report on screen. */
    private int reportPage = -1;
    private List<String> report;
    private static final int REPORT_LINES = 9;
    private long lastHostCheck, rejoinAt;
    private WingmanConfig cfg;

    // ---- the pre-battle lobby (see CampaignLobby): the host's fleet, and the ship we pick from it ----
    private wingman.net.Roster roster;
    private boolean lobbyOpen, lobbyShown, wasClickDown;
    /** What the corner window showed last frame (for clicks on it): one of the SHOWN_ values. */
    private int shown;
    private static final int SHOWN_NONE = 0, SHOWN_REPORT = 1, SHOWN_SETTINGS = 2, SHOWN_HELP = 3, SHOWN_LOBBY = 4, SHOWN_COOP = 5, SHOWN_MAP = 6;
    /** Keys made by clicks (key hints, close boxes), handed to the key handling with the next frame's input. */
    private final List<InputEventAPI> clicked = new ArrayList<InputEventAPI>();
    /** For a double click on a ship in the lobby's list: which, and when. */
    private int lastRowClicked = -1;
    private long lastRowClickAt;
    private int lobbyAt;
    private String lobbyNote = "";
    private java.awt.Color lobbyNoteColor = Panel.DIM;
    private static final int LOBBY_ROWS = 9;
    /** The lobby as a screen of its own (the game's menu moved aside); the corner box if that can't be done. */
    private final LobbyScreen lobby = new LobbyScreen();
    /** The co-op pages as a screen of their own (header with MAIN MENU / DISCONNECT), with the game's menu moved aside. */
    private final CoopScreen screen = new CoopScreen();
    /** Whether a co-op screen covered the title screen last frame (its clicks are ours alone). */
    private boolean screenUp;
    /** Friend refit: the refit screen is open on this member ("" closed), and what the host last sent for it. */
    private String refitMember = "";
    /** The ship whose refit we last sent: its saved plan is forgotten once the host accepts it. */
    private String sentMember = "";
    private wingman.net.RefitData refitData;

    private static final String[] HELP_TITLES = {
        "THE WINGMAN PROJECT: WHAT THIS IS", "HOSTING A BATTLE", "JOINING A BATTLE", "IN THE BATTLE", "BEFORE YOU PLAY",
    };
    private static final String[][] HELP = {
        {
            "Co-op for battles. One player hosts a battle; friends join it and each fly a ship from the host's fleet.",
            "Only the battle is shared. The campaign, the fleet and everything won or lost belong to the host.",
            "This is a BETA. It has been played mostly by two people. Expect rough edges, and please report them.",
            "These pages are always available: open the CO-OP panel (top right of the title screen) and press F1.",
        },
        {
            "You don't set anything up. Every battle you start (mission, simulator, campaign) can be joined, and friends can connect as soon as you load a save.",
            "Friends need to reach your PC on TCP port 24816: same network, a virtual LAN (Radmin, Tailscale, ZeroTier), or a port forward.",
            "Your addresses are listed in the CO-OP panel. Read one out to your friends.",
            "Connected friends see your fleet and pick their ships; your message feed shows who picked what. Deploy those ships if you want them flown.",
            "After you deploy, everyone chooses a ship, then the ready check. Enter starts once everyone is ready; Ctrl+Enter starts regardless.",
            "Players are numbered: you are P1, joiners P2, P3, P4. Ctrl+Shift+2 removes P2, and so on up to P9; Ctrl+Shift+K removes whoever flies the ship you have targeted. Ctrl+Shift+T takes back the ship you have targeted.",
            "Only you can give fleet orders, pause, or change the battle speed.",
        },
        {
            "Click CO-OP, type the host's address and your name, press Enter. You are connected.",
            "The LOBBY then fills the screen: the host's fleet (Up/Down, F picks the ship you want), who is here, and the last battle (Tab). F4 reopens it.",
            "When the host's battle begins you are taken into it (Enter goes at once). Deploy the one stand-in ship.",
            "Step 1: choose your ship (your lobby pick, if deployed, is already yours). Step 2: Enter for ready.",
            "In the battle, Transfer Command (see Settings > Controls) on a friendly ship changes ship.",
            "When the battle ends you are back in the lobby, still connected, with the host's report of the battle. Enter joins the next one.",
        },
        {
            "Transfer Command again changes ship. U gives your ship to the host's AI and takes it back.",
            "To leave with your ship: give it the Retreat order, or fly to the bottom edge of the map and press Enter.",
            "Your own controls respond at once. Everything else is the host's game arriving over the network, slightly late.",
            "If a player drops, the battle pauses with a notice. Their game tries to reconnect by itself and puts them back in.",
        },
        {
            "Everyone needs the same mods in the same versions as the host. A joiner who differs is refused and shown why.",
            "Without a join password, anyone who can reach the host's port can join. Set one in the settings: F3 in the CO-OP panel.",
            "Settings are in the CO-OP panel (F3), and on Ctrl+Shift+O in a battle or on the campaign map. No file needs editing.",
            "In a campaign battle, a ship lost while a friend flies it is lost for real. Choose who flies what.",
            "If something breaks: turn on the detailed log in the settings on both PCs, reproduce it, and send both starsector.log files.",
        },
    };

    @Override
    public void init(CombatEngineAPI engine) {
        TitleMenu.forget(); // a fresh title screen shows its own menu
        if (TitleLauncher.launched) { TitleLauncher.launched = false; missionListFrames = 1; } // back from the join mission
    }

    /** Back from the join mission: the game opens its missions list over everything; closed a few frames in (0: done). */
    private int missionListFrames;

    /**
     * Nothing of the game's own is open, so a battle can start. An open codex is closed first (it fades out, and this
     * says yes a moment later); any other window (settings, load game) is waited for, the player closes it. A battle
     * started over an open codex left the title screen unusable afterwards (see TitleMenu.staleCodexFlag).
     */
    private boolean titleClear() {
        if (!TitleMenu.gameBusy()) return true;
        long now = System.currentTimeMillis();
        if (now - codexCloseAt > 1500) {
            codexCloseAt = now;
            if (TitleMenu.closeCodex()) Global.getLogger(WingmanTitlePlugin.class).info("Wingman title screen: closing the codex to join the host's battle");
        }
        return false;
    }
    private long codexCloseAt;

    private static boolean onTitle() {
        return Global.getCurrentState() == GameState.TITLE;
    }

    private float bx() { return Style.sw() - W - MARGIN; }
    private float by() { return Style.sh() - H - MARGIN; }

    /**
     * How wide the panel under the button may be. The game draws its logo and main menu over anything of ours,
     * so the panel hangs from the button in the top right corner and is kept narrow enough to stay clear of
     * the menu, which sits a fixed distance right of the screen's centre. On a screen too narrow for that it
     * takes its normal width and the menu may cover its lower left corner.
     */
    private float boxWidth() {
        float clear = Style.sw() / 2f - 520f / Style.u() - MARGIN; // from the menu's right edge to ours (the menu is the game's, in real units)
        return clear >= 380f ? Math.min(560f, clear) : 560f;
    }

    /** The LOBBY button, left of the CO-OP button, while connected. */
    private boolean lobbyButtonShown, wasLobbyDown;
    private float lbx() { return bx() - W - 8f; }

    private boolean overLobbyButton() {
        if (!lobbyButtonShown) return false;
        float mx = Style.mx(), my = Style.my();
        return mx >= lbx() && mx <= lbx() + W && my >= by() && my <= by() + H;
    }

    private boolean overButton() {
        float mx = Style.mx(), my = Style.my();
        return mx >= bx() && mx <= bx() + W && my >= by() && my <= by() + H;
    }

    /**
     * Connected, but not from this plugin's form: back from a battle (the game makes a new plugin each time the title
     * screen loads) or joined by another mod. The form is filled in with what was used, which every way of joining
     * saves: left empty, it said "Connected to .", Enter in it saved an empty address over the real one, and a link
     * that dropped was not rejoined.
     */
    private void stillConnected() {
        if (cfg == null) cfg = WingmanConfig.load();
        form.load(cfg.playerName);
        connectedRaw = form.address.toString().trim();
        connectedTo = JoinForm.place(connectedRaw);
        connectedName = form.name().trim();
        if (lastState != ClientLink.State.CONNECTING) welcomed = true; // the host let us in before the battle
    }

    private boolean mapFailed;

    /** The host shares its map and this player has the setting on. */
    private boolean mapOffered() { return !mapFailed && roster != null && roster.mapShared && roster.hostState == 0 && cfg != null && cfg.mapJoin && ClientLink.get().verified(); }

    private void mapPress() {
        if (!mapOffered() && !MapJoin.asking) return;
        try { MapJoin.press(cfg, roster.hostName); }
        catch (Throwable t) {
            mapFailed = true;
            Global.getLogger(WingmanTitlePlugin.class).error("Wingman title screen: the host's map can't be asked for", t);
            note("The host's map can't be opened on this version of the game.", Panel.WARN);
        }
    }

    /** The name we last connected under (the host knows us by it). */
    private String connectedName;

    /** Our own keys for mods' LunaLib settings, for the host (see LunaCopy). */
    static void sendLunaKeys(Conn c) {
        try {
            byte[] keys = LunaCopy.encodeKeys();
            if (keys != null && c != null) c.send(Msg.LUNA_KEYS, keys);
        } catch (Throwable t) { /* the host then hears only the keys themselves */ }
    }

    @Override
    public void advance(float amount, List<InputEventAPI> events) {
        if (broken || !onTitle()) return;
        AgentGate.stopOutOfBattle(); // hooks left in by a battle that never ran its own end
        FriendRefit.forgetCampaign("The host left the campaign.");
        CampaignStandIn.removeIfLeft(); // back on the title screen however the battle was left
        LunaCopy.restoreIfLeft();
        wingman.api.WingmanAPI.deliver(); // other mods' messages, while we wait here between battles
        ObjectiveMirror.restoreIfLeft();
        try { // coming back from the host's map, or on the way to it: nothing else starts meanwhile
            MapHost.over("The host left the campaign.");
            boolean battle = autoJoinAt != 0 || rejoinAt != 0 || rejoinRequested || !hostLine.isEmpty() || (roster != null && roster.hostState == 1);
            if (MapJoin.title(ClientLink.get().getState() == ClientLink.State.CONNECTED, battle)) return;
        } catch (Throwable t) {
            if (!mapFailed) Global.getLogger(WingmanTitlePlugin.class).error("Wingman title screen: the host's map can't be offered", t);
            mapFailed = true;
        }
        gameRefit();
        if (missionListFrames > 0 && ++missionListFrames >= 3) { // (the list is shown as the title screen sets itself up)
            missionListFrames = 0;
            try {
                if (TitleLauncher.backToMenu()) TitleMenu.forget(); // the menu is shown again: the co-op screen hides it afresh
            } catch (Throwable t) {
                Global.getLogger(WingmanTitlePlugin.class).warn("Wingman: could not close the game's missions list after the battle", t);
            }
        }
        try {
            if (!firstRunChecked) { // the very first time: show the how-to pages without being asked
                firstRunChecked = true;
                boolean seen = false;
                try {
                    seen = Global.getSettings().fileExistsInCommon(SEEN_FILE)
                            && HELP_VERSION.equals(Global.getSettings().readTextFileFromCommon(SEEN_FILE).trim());
                } catch (Throwable t) { /* show them */ }
                if (!seen) helpPage = 0;
            }
            long now = System.currentTimeMillis();
            // We are back on the title screen. If a battle we were hosting was left without being decided,
            // nobody has told the joiners yet: do it now.
            if (now - lastHostCheck > 1000) {
                lastHostCheck = now;
                HostSession.endBattleIfOpen();
            }
            // Coming back from a battle that had the wrong map: go straight in again.
            if (rejoinRequested && rejoinAt == 0) rejoinAt = now + 1200;
            if (rejoinAt != 0 && now >= rejoinAt && titleClear()) {
                rejoinAt = 0;
                rejoinRequested = false;
                if (ClientLink.get().getState() == ClientLink.State.CONNECTED) { join(); if (launchFailed) open = true; }
            }

            if (hostBattleOver) { // back from a battle that ended: wait for word of the next
                hostBattleOver = false;
                hostLine = "";
                autoJoinSkip = false;
                leftOnPurpose = false;
            }
            ClientLink link = ClientLink.get();
            ClientLink.State state = link.getState();
            if (state == ClientLink.State.CONNECTED && connectedRaw == null) stillConnected();
            // Joining the host's battle by ourselves, a few seconds after hearing it has begun.
            if (autoJoinAt != 0 && (state != ClientLink.State.CONNECTED || autoJoinSkip)) autoJoinAt = 0;
            if (autoJoinAt != 0 && now >= autoJoinAt && helpPage < 0 && reportPage < 0 && !settings.open && titleClear()) {
                autoJoinAt = 0;
                Global.getLogger(WingmanTitlePlugin.class).info("Wingman title screen: joining the host's battle automatically");
                join();
                if (launchFailed) open = true;
            }
            if (state != lastState && lastState == ClientLink.State.CONNECTING) { // how connecting went, step by step (no addresses)
                String trail = link.takeTrail();
                Global.getLogger(WingmanTitlePlugin.class).info("Wingman title screen: connecting " + (state == ClientLink.State.CONNECTED ? "succeeded (" + link.how + ")"
                        : "ended: " + wingman.net.Redact.scrub(link.getError())) + (trail.isEmpty() ? "" : "; tried: " + trail));
            }
            if (state != lastState && state == ClientLink.State.FAILED && lastState == ClientLink.State.CONNECTED && !rejoining && connectedRaw != null
                    && link.refused == null && (cfg == null ? WingmanConfig.load() : cfg).autoRejoin) { // dropped: try to get back in by ourselves
                rejoining = true;
                rejoinStarted = now;
                rejoinTries = 0;
                nextRejoinAt = now + 3000;
                Global.getLogger(WingmanTitlePlugin.class).info("Wingman title screen: the link to the host dropped ("
                        + wingman.net.Redact.scrub(link.getError()) + "); rejoining by ourselves");
            }
            if (state != lastState) {
                if (state == ClientLink.State.FAILED && !connectedTo.isEmpty()) {
                    if (form.status.isEmpty() || form.statusColor != Panel.BAD) { form.status = link.getError(); form.statusColor = Panel.BAD; }
                    hostLine = "";
                }
                if (state == ClientLink.State.CONNECTED) { form.status = "Connected to " + connectedTo + ("UDP only".equals(ClientLink.get().how) ? " (by UDP only)." : "."); form.statusColor = Panel.GOOD; }
                if (state != ClientLink.State.CONNECTED) {
                    welcomed = false; withHost = ""; roster = null; lobbyOpen = false; lobbyShown = false; JoinSetup.lobbyPick = null;
                    lobby.refit.saveDraft(); refitMember = ""; refitData = null; if (lobby.page == LobbyScreen.REFIT) lobby.page = LobbyScreen.FLEET;
                    sentMember = "";
                    WishView.forget();
                }
                lastState = state;
            }
            if (rejoining) rejoin(link, state, now);
            if (state != ClientLink.State.CONNECTED) return;
            if (AfterAction.unseen && helpPage < 0) { // back from a battle (or told of one): the lobby opens on its report
                AfterAction.unseen = false;
                lobbyOpen = true;
                lobbyShown = true;
                open = true;
                closeRefit(null);
                lobby.page = LobbyScreen.REPORT;
            }
            // Nothing else reads the connection while we sit on the title screen, and a host in a battle keeps
            // talking. Read it all, keep the few things worth showing, let the rest go: the mission asks the
            // host for everything afresh when it starts.
            Conn out = link.getConn();
            if (out != null) for (byte[] w : WishView.takeOutgoing()) out.send(Msg.WISH, w); // wish list changes made here
            if (out != null) for (String sk : OfficerChoice.takeOutgoing()) out.send(Msg.OFFICER_PICK, Msg.utf(sk)); // our officer's skill picks
            Conn c = link.getConn();
            Conn.Packet p;
            int read = 0;
            while (c != null && read++ < 2000 && (p = c.poll()) != null) {
                if (p.type == Msg.WELCOME) {
                    sendLunaKeys(c);
                    In in = Msg.reader(p.data);
                    in.readInt(); in.readInt(); in.readInt();
                    form.status = "Connected to " + in.readUTF() + "'s game.";
                    form.statusColor = Panel.GOOD;
                    welcomed = true;
                    if (!lobbyShown && !Pvp.active()) { lobbyShown = true; lobbyOpen = true; open = true; } // the lobby is where joiners wait (not in a PvP match: its own lobby was that)
                } else if (p.type == Msg.REJECT) {
                    form.status = "The host refused the connection: " + Msg.readUtf(p.data).replace('\n', ' ');
                    form.statusColor = Panel.BAD;
                    welcomed = false;
                    JoinSetup.rejectReason = null;
                } else if (p.type == Msg.REPORT) {
                    AfterAction.onReport(p.data);
                } else if (p.type == Msg.AFTERMATH) {
                    AfterAction.onAftermath(p.data);
                } else if (p.type == Msg.LUNA) {
                    LunaCopy.remember(p.data); // put in place with the stand-in campaign, as the join mission is set up
                } else if (p.type == Msg.CAMPAIGN) {
                    JoinSetup.rememberCampaign(p.data); // the stand-in campaign is set up from it with the battlefield
                } else if (p.type == Msg.BATTLE_INFO) {
                    BattleInfo b = BattleInfo.decode(p.data);
                    JoinSetup.remember(b); // the join mission builds its map from this
                    closeRefit("The host went into a battle, so the refit screen closed. Your plan is kept.");
                    hostLine = "The host is in a battle right now (map " + Math.round(b.width) + " x " + Math.round(b.height) + ").";
                    if (cfg == null) cfg = WingmanConfig.load();
                    welcomed = true; // only a host that has let us in tells us about its battle
                    if (cfg.autoJoin && !autoJoinSkip && !leftOnPurpose && !launchFailed && autoJoinAt == 0) {
                        autoJoinAt = System.currentTimeMillis() + 3000;
                        open = true; // show the countdown
                    }
                } else if (p.type == Msg.BATTLE_END) {
                    JoinSetup.battleOver();
                    hostLine = "";
                    autoJoinAt = 0;
                    autoJoinSkip = false;
                    leftOnPurpose = false;
                } else if (p.type == Msg.ROSTER) { // the host's fleet and who picked what (pre-battle lobby)
                    roster = wingman.net.Roster.decode(p.data);
                    welcomed = true;
                    if (cfg == null) cfg = WingmanConfig.load();
                    wingman.net.Roster.Member mine = roster.pickOf(HostSession.cleanName(cfg.playerName));
                    JoinSetup.lobbyPick = mine == null ? null : new String[] { mine.shipName, mine.hullName };
                    withHost = inThisGame(roster);
                    if (!refitMember.isEmpty()) { // friend refit: the screen stays (docked or not) until a battle, or another pick
                        if (roster.hostState == 1) closeRefit("The host went into a battle, so the refit screen closed. Your plan is kept.");
                        else if (mine == null || !mine.id.equals(refitMember)) closeRefit("Your pick changed, so the refit screen closed. Your plan for that ship is kept.");
                    }
                    if (!lobbyShown && roster.hostState == 0 && !Pvp.active()) { // the first time on the campaign map: show the lobby by itself
                        lobbyShown = true;
                        lobbyOpen = true;
                        open = true;
                        if (mine != null) lobbyAt = roster.members.indexOf(mine);
                    }
                } else if (p.type == Msg.NOTICE) { // the host's answer to a pick (or a refit) it can't grant
                    lobbyNote = Msg.readUtf(p.data);
                    lobbyNoteColor = Panel.WARN;
                    if (lobbyNote.startsWith("Can't refit")) closeRefit(lobbyNote);
                } else if (p.type == Msg.REFIT_DATA) { // friend refit: what the refit screen shows
                    try {
                        wingman.net.RefitData d = wingman.net.RefitData.decode(p.data);
                        if (d.memberId.equals(refitMember)) refitData = d;
                    } catch (java.io.IOException e) { /* a garbled one is skipped: the next one replaces it */ }
                } else if (p.type == Msg.REFIT_RESULT) { // friend refit: what the host made of our request
                    try {
                        wingman.net.RefitResult r = wingman.net.RefitResult.decode(p.data);
                        lobby.refit.onResult(r);
                        if (r.status == wingman.net.RefitResult.ACCEPTED && !sentMember.isEmpty()) Drafts.forget(sentMember);
                        Global.getLogger(WingmanTitlePlugin.class).info("Wingman: the host on our refit: " + r.text.replace('\n', ' '));
                        if ((r.status == wingman.net.RefitResult.ACCEPTED || r.status == wingman.net.RefitResult.GROUPS_SET) && !refitMember.isEmpty()) {
                            // the ship has changed: what the screen shows is out of date until the host sends it afresh
                            refitData = null;
                            c.send(Msg.REFIT_ASK, Msg.utf(refitMember));
                        }
                        if (refitMember.isEmpty() || r.status == wingman.net.RefitResult.ACCEPTED) {
                            note(r.text.replace('\n', ' '), r.status == wingman.net.RefitResult.ACCEPTED || r.status == wingman.net.RefitResult.RECEIVED ? Panel.GOOD : Panel.WARN);
                        }
                    } catch (java.io.IOException e) { /* skipped */ }
                } else if (p.type == Msg.OFFICER_LEVEL) { // our linked officer can level up: the skills offered
                    OfficerChoice.onMessage(p.data);
                } else if (p.type == Msg.WISH_LIST) { // everyone's wish lists, for the wish list window
                    WishView.onList(p.data);
                } else if (p.type == Msg.LOBBY) { // who else is there
                    wingman.net.Lobby lobby = wingman.net.Lobby.decode(p.data);
                    List<String> names = new ArrayList<String>();
                    for (wingman.net.Lobby.Entry e : lobby.players) names.add(e.name);
                    withHost = inThisGame(lobby.hostName, names);
                }
            }
        } catch (Throwable t) {
            fail(t);
        }
    }

    // ---- rejoining by ourselves after a drop (setting autoRejoin): 3 s, 5 s, then every 10 s, for 10 minutes ----
    private boolean rejoining;
    private long rejoinStarted, nextRejoinAt;
    private int rejoinTries;
    static final long REJOIN_FOR_MS = 10 * 60 * 1000L;

    private void rejoin(ClientLink link, ClientLink.State state, long now) {
        if (state == ClientLink.State.CONNECTED) {
            rejoining = false;
            form.status = "Reconnected to " + connectedTo + ".";
            form.statusColor = Panel.GOOD;
            Global.getLogger(WingmanTitlePlugin.class).info("Wingman title screen: rejoined after " + rejoinTries + " attempt(s)");
            return;
        }
        if (link.refused != null) { // the host said no (removed us, full, a password): that stands
            rejoining = false;
            form.status = "The host refused the connection: " + link.refused.replace('\n', ' ');
            form.statusColor = Panel.BAD;
            return;
        }
        if (now - rejoinStarted > REJOIN_FOR_MS) {
            rejoining = false;
            form.status = "Couldn't reach the host for 10 minutes. CONNECT tries again.";
            form.statusColor = Panel.BAD;
            return;
        }
        if (state == ClientLink.State.CONNECTING) return;
        long wait = Math.max(0, nextRejoinAt - now);
        form.status = "The link to the host dropped. " + (wait > 0 ? "Trying again in " + (wait / 1000 + 1) + " s" : "Trying again now")
                + (rejoinTries > 0 ? " (try " + (rejoinTries + 1) + ")" : "") + ". DISCONNECT stops.";
        form.statusColor = Panel.WARN;
        if (now < nextRejoinAt) return;
        rejoinTries++;
        nextRejoinAt = now + (rejoinTries == 1 ? 5000 : 10000);
        WingmanConfig c = WingmanConfig.load();
        cfg = c;
        link.connect(c.hostAddress, c.port, c.playerName, Mods.enabled(), Mods.gameVersion(), c.joinPassword);
    }

    private void fail(Throwable t) {
        broken = true;
        try { TitleMenu.show(); } catch (Throwable ignored) { /* nothing more to be done */ } // never left with the game's menu hidden
        screenUp = false;
        Global.getLogger(WingmanTitlePlugin.class).error("Wingman: the title screen Co-op button failed and is switched off; "
                + "the join screen inside the Wingman: Join Game mission still works", t);
    }

    private void closeHelp() {
        helpPage = -1;
        try { Global.getSettings().writeTextFileToCommon(SEEN_FILE, HELP_VERSION); } catch (Throwable t) { /* shown again next time */ }
    }

    @Override
    public void processInputPreCoreControls(float amount, List<InputEventAPI> events) {
        if (broken || !onTitle() || events == null) return;
        if (TitleMenu.gameBusy()) return; // the game's own dialog or codex is open: its keys and clicks (see TitleMenu.gameBusy)
        try {
            if (!clicked.isEmpty()) { // clicks on key hints: as if those keys were pressed, before the real ones
                List<InputEventAPI> all = new ArrayList<InputEventAPI>(clicked);
                all.addAll(events);
                events = all;
                clicked.clear();
            }
            float mx0 = Style.mx(), my0 = Style.my();
            boolean over = overButton() || overLobbyButton() || (shown != SHOWN_NONE && panel.contains(mx0, my0))
                    || (open && lobbyOpen && TitleMenu.isHidden() && ClientLink.get().getState() == ClientLink.State.CONNECTED)
                    || screenUp;
            for (InputEventAPI e : events) {
                if (e.isConsumed()) continue;
                // A click on our button or windows must not also land on whatever the title screen has underneath.
                if (e.isMouseEvent() && (e.isMouseDownEvent() || e.isMouseUpEvent()) && over) { e.consume(); continue; }
                if (e.isMouseScrollEvent() && lobbyOpen && open && lobby.page == LobbyScreen.FLEET && lobby.listBox != null && roster != null && !roster.members.isEmpty()
                        && LobbyScreen.inside(lobby.listBox[0], lobby.listBox[1], lobby.listBox[2], lobby.listBox[3])) { // the wheel goes through the fleet
                    int n = roster.members.size();
                    lobbyAt = Math.max(0, Math.min(n - 1, lobbyAt + (e.getEventValue() > 0 ? -1 : 1)));
                    e.consume();
                    continue;
                }
                if (e.isMouseScrollEvent() && lobbyOpen && open && lobby.page == LobbyScreen.FLEET
                        && ChatBox.joiner.wheel(Style.mx(), Style.my(), e.getEventValue())) { // the wheel goes back through the chat
                    e.consume();
                    continue;
                }
                if (e.isMouseScrollEvent() && lobbyOpen && open && lobby.page == LobbyScreen.FLEET && lobby.playersBox != null
                        && LobbyScreen.inside(lobby.playersBox[0], lobby.playersBox[1], lobby.playersBox[2], lobby.playersBox[3])) { // the wheel goes through the players
                    lobby.playersScroll = Math.max(0, lobby.playersScroll + (e.getEventValue() > 0 ? -2 : 2));
                    e.consume();
                    continue;
                }
                if (e.isMouseScrollEvent() && lobbyOpen && open && lobby.page == LobbyScreen.REFIT) { // the wheel scrolls the refit screen's lists
                    int dir = e.getEventValue();
                    if (lobby.refit.scroll(Style.mx(), Style.my(), dir)) e.consume();
                    continue;
                }
                if (!e.isKeyboardEvent()) continue;
                if (settings.open) break; // the settings page takes every key, below
                if (MapJoin.agreeing && shown == SHOWN_MAP) { // so does the question whether this host is trusted
                    if (e.isKeyDownEvent() && roster != null) {
                        if (Panel.isEnter(e.getEventValue())) MapJoin.agree(cfg, roster.hostName);
                        else if (e.getEventValue() == 1) MapJoin.agreeing = false;
                    }
                    e.consume();
                    continue;
                }
                if (reportPage >= 0) { // so does the compatibility report
                    if (e.isKeyDownEvent()) {
                        int key = e.getEventValue();
                        int pages = Math.max(1, (report.size() + REPORT_LINES - 1) / REPORT_LINES);
                        if (key == 1) reportPage = -1;
                        else if (key == 203 || key == 14) reportPage = Math.max(0, reportPage - 1);
                        else if (key == 211) { Compat.get().reset(); report = Compat.get().report(cfg == null || cfg.hostDecidesScriptedShots); reportPage = 0; } // Delete: forget what was seen
                        else if (Panel.isEnter(key) || key == 205 || key == 57) { if (reportPage + 1 >= pages) reportPage = -1; else reportPage++; }
                    }
                    e.consume();
                    continue;
                }
                if (helpPage >= 0) { // the how-to pages take every key while they are up
                    if (e.isKeyDownEvent()) {
                        int key = e.getEventValue();
                        if (key == 1) closeHelp();
                        else if (key == 203 || key == 14) helpPage = Math.max(0, helpPage - 1); // left, backspace
                        else if (Panel.isEnter(key) || key == 205 || key == 57) { // enter, right, space
                            if (helpPage + 1 >= HELP.length) closeHelp(); else helpPage++;
                        }
                    }
                    e.consume();
                    continue;
                }
                if (lobbyOpen && open && ClientLink.get().getState() == ClientLink.State.CONNECTED) { // the lobby takes every key while it is up
                    if (e.isKeyDownEvent()) {
                        int key = e.getEventValue();
                        char ch = e.getEventChar();
                        boolean ctrl = e.isCtrlDown(), shift = e.isShiftDown(), alt = e.isAltDown();
                        if (lobby.page == LobbyScreen.REFIT || !ChatBox.joiner.key(key, ch, ctrl, shift, alt)) lobbyKey(key, ch, ctrl, shift); // the chat first, while typing
                    }
                    e.consume();
                    continue;
                }
                if (!open || !e.isKeyDownEvent()) continue;
                if (e.getEventValue() == 62 && ClientLink.get().getState() == ClientLink.State.CONNECTED) { lobbyOpen = true; e.consume(); continue; } // F4: the lobby
                if (e.getEventValue() == 1 && autoJoinAt != 0) {                      // Escape during the countdown: not this battle
                    autoJoinAt = 0;
                    autoJoinSkip = true;
                    form.status = "Not joining this battle by itself. Enter joins it after all.";
                    form.statusColor = Panel.WARN;
                    e.consume();
                }
                else if (e.getEventValue() == 1) { open = false; e.consume(); }       // Escape closes the panel
                else if (e.getEventValue() == 59) { helpPage = 0; e.consume(); }        // F1: how to use
                else if (e.getEventValue() == 64 && ClientLink.get().ownCode != null) { // F6: copy our join code, for the host
                    String where = Clip.copy(ClientLink.get().ownCode);
                    codeNote = where == null ? "Copied. Paste it to the host." : "Couldn't use the clipboard: written to " + where + ".";
                    e.consume();
                }
                else if (e.getEventValue() == 65 && ClientLink.get().getState() != ClientLink.State.CONNECTING) { // F7: clear the address
                    form.address.setLength(0);
                    form.field = 0;
                    form.status = "";
                    e.consume();
                }
                else if (e.getEventValue() == 66 && ClientLink.get().getState() != ClientLink.State.CONNECTING) { // F8: the clipboard in place of the address
                    String clip = Clip.paste();
                    form.address.setLength(0);
                    form.field = 0;
                    form.paste(clip);
                    form.status = clip.isEmpty() ? "Nothing on the clipboard to paste." : "";
                    form.statusColor = Panel.WARN;
                    e.consume();
                }
                else if (e.getEventValue() == 211 && ClientLink.get().getState() == ClientLink.State.CONNECTING) { // Delete (STOP): give up waiting
                    ClientLink.get().disconnect();
                    codeNote = "";
                    form.status = "Stopped.";
                    form.statusColor = Panel.DIM;
                    e.consume();
                }
                else if (e.getEventValue() == 61) { settings.open(null); e.consume(); } // F3: settings
                else if (e.getEventValue() == 60) {                                     // F2: compatibility report
                    if (cfg == null) cfg = WingmanConfig.load();
                    report = Compat.get().report(cfg.hostDecidesScriptedShots);
                    reportPage = 0;
                    Global.getLogger(WingmanTitlePlugin.class).info("Wingman compatibility report:");
                    for (String line : report) if (!line.isEmpty()) Global.getLogger(WingmanTitlePlugin.class).info("Wingman   " + line);
                    e.consume();
                }
                else if (e.getEventValue() == 63 && (!SystemWatch.get().blockedIds().isEmpty() || !SystemWatch.get().guardedIds().isEmpty())) { // F5: switch crashed-out systems back on, unguard scripts
                    int n = SystemWatch.get().blockedIds().size(), g = SystemWatch.get().guardedIds().size();
                    SystemWatch.get().reset();
                    form.status = (n > 0 ? n + " ship system" + (n == 1 ? " is" : "s are") + " mirrored again" : "")
                            + (n > 0 && g > 0 ? ", and " : "") + (g > 0 ? g + " mod battle script" + (g == 1 ? " runs" : "s run") + " as normal again" : "")
                            + ". If the game crashes on one, Wingman steps in again.";
                    form.statusColor = Panel.GOOD;
                    e.consume();
                }
            }
            if (settings.open) {
                try {
                    settings.keys(events);
                } catch (Throwable t) { // close the page, keep the CO-OP button
                    settings.open = false;
                    Global.getLogger(WingmanTitlePlugin.class).error("Wingman: the settings page failed and was closed", t);
                }
                settings.changed.clear();
                if (!settings.open) cfg = WingmanConfig.load(); // closed: the panel shows the new state of things
                return;
            }
            if (!open || helpPage >= 0 || reportPage >= 0 || (lobbyOpen && ClientLink.get().getState() == ClientLink.State.CONNECTED)) return;
            ClientLink link = ClientLink.get();
            if (!form.keys(events, link.getState() == ClientLink.State.CONNECTING, true)) return;
            String typed = form.address.toString().trim();
            if (typed.isEmpty()) { // no address: Enter just saves the name, which is also the name you host under
                form.save();
                cfg = WingmanConfig.load();
                form.status = "Name saved: you host and join as " + form.name() + ".";
                form.statusColor = Panel.GOOD;
                return;
            }
            if (link.getState() == ClientLink.State.CONNECTED && typed.equals(connectedRaw) && !welcomed) {
                // Connected, but the host has not let us in yet (its game may be busy, or slow in the background).
                form.status = "Waiting for the host to let you in... Your battle starts as soon as it does.";
                form.statusColor = Panel.WARN;
                return;
            }
            // Still connected to the same host, but under another name now: connect again, so the host hears it
            // (the name is only told on connecting; before, the old one stuck until the host started afresh).
            boolean renamed = link.getState() == ClientLink.State.CONNECTED && typed.equals(connectedRaw) && connectedName != null
                    && !connectedName.equals(form.name().trim());
            if (link.getState() == ClientLink.State.CONNECTED && typed.equals(connectedRaw) && !renamed) {
                form.save(); // the name may have been edited
                autoJoinAt = 0;
                leftOnPurpose = false;
                join();
                return;
            }
            connectedRaw = typed;
            welcomed = false;
            launchFailed = false;
            form.save();
            cfg = WingmanConfig.load(); // now carries what was just typed
            connectedTo = wingman.net.JoinCode.looksLikeCode(cfg.hostAddress) ? JoinForm.place(cfg.hostAddress) : cfg.hostAddress + (cfg.port == 24816 ? "" : ":" + cfg.port);
            hostLine = "";
            form.status = "";
            lastState = ClientLink.State.IDLE;
            JoinSetup.rejectReason = null;
            link.connect(cfg.hostAddress, cfg.port, cfg.playerName, Mods.enabled(), Mods.gameVersion(), cfg.joinPassword);
            connectedName = cfg.playerName.trim();
            Global.getLogger(WingmanTitlePlugin.class).info("Wingman title screen: connecting to the host as " + cfg.playerName);
        } catch (Throwable t) {
            fail(t);
        }
    }

    /** Keys on the lobby page: Up/Down choose, F (or Enter on the map) pick, Delete no pick, Enter join, Esc back. */
    private void lobbyKey(int key, char ch, boolean ctrl, boolean shift) {
        int n = roster == null ? 0 : roster.members.size();
        int page = TitleMenu.isHidden() ? lobby.rows : LOBBY_ROWS;
        if (lobby.page == LobbyScreen.REFIT) {                                         // the refit screen takes every key
            refitAction(lobby.refit.key(key, ch, ctrl, shift));
            return;
        }
        if (key >= 2 && key <= 9 && OfficerChoice.pending()) {                       // 1..8: our officer's skill (again: send it)
            if (key - 2 < OfficerChoice.skills.size()) { skillCard(OfficerChoice.chosen == key - 2 ? -1 : key - 2); return; }
        }
        if (key == 50 && (mapOffered() || MapJoin.asking)) { mapPress(); return; }        // M: the host's map
        if (key == 19) { openRefit(); return; }                                         // R: refit the ship we picked
        if (key == 1) { lobbyOpen = false; return; }                                   // Esc: back to the panel
        if (key == 59) { helpPage = 0; return; }                                       // F1
        if (key == 15) { lobby.page = lobby.page == LobbyScreen.FLEET ? LobbyScreen.REPORT : LobbyScreen.FLEET; return; } // Tab
        if (n > 0 && key == 200) lobbyAt = (lobbyAt + n - 1) % n;
        else if (n > 0 && key == 208) lobbyAt = (lobbyAt + 1) % n;
        else if (key == 201) lobbyAt = Math.max(0, lobbyAt - page);                   // Page Up
        else if (key == 209) lobbyAt = Math.min(Math.max(0, n - 1), lobbyAt + page);  // Page Down
        else if (key == 211 && roster != null) sendPick("");                           // Delete: no pick
        else if (Panel.isEnter(key) && ((roster != null && roster.hostState == 1) || !hostLine.isEmpty() || autoJoinAt != 0)) { // the host is in a battle: join it
            autoJoinAt = 0;
            leftOnPurpose = false;
            join();
        }
        else if ((key == 33 || Panel.isEnter(key)) && n > 0) {                          // F (or Enter): pick this ship
            wingman.net.Roster.Member m = roster.members.get(Math.max(0, Math.min(n - 1, lobbyAt)));
            if ((m.flags & wingman.net.Roster.FLAGSHIP) != 0) note("That is the host's flagship.", Panel.WARN);
            else if ((m.flags & wingman.net.Roster.MOTHBALLED) != 0) note("That ship is mothballed.", Panel.WARN);
            else if ((m.flags & wingman.net.Roster.CANT_FLY) != 0) note("Can't pick that ship: " + m.note + ".", Panel.WARN);
            else if (!m.pickedBy.isEmpty() && !m.pickedBy.equalsIgnoreCase(HostSession.cleanName(cfg == null ? "" : cfg.playerName))) note(m.pickedBy + " has picked that one.", Panel.WARN);
            else sendPick(m.id);
        }
    }

    private void note(String text, java.awt.Color color) { if (!MapJoin.asking) MapJoin.note = ""; lobbyNote = text; lobbyNoteColor = color; }

    /** What became of COPY MY CODE ("Copied."), shown under the code. */
    private String codeNote = "";

    /** A refit made in the game's own refit screen (the Wingman: Refit mission): onto the ship's refit page. */
    private void gameRefit() {
        RefitRequest r;
        try { r = GameRefit.poll(); } catch (Throwable t) { GameRefit.forget(); Global.getLogger(WingmanTitlePlugin.class).warn("Wingman: the refit from the game's screen couldn't be read", t); return; }
        if (r == null) return;
        boolean onPage = r.memberId.equals(refitMember) && refitData != null && refitData.memberId.equals(r.memberId);
        if (onPage && GameRefit.empty(r, refitData)) { lobby.refit.say("The game's refit screen saved the ship unchanged: nothing to send.", Panel.DIM); return; }
        if (onPage) {
            lobby.refit.load(r, "Loaded from the game's refit screen. Check what the host has and what it costs, then send it (Ctrl+Enter).");
            lobby.page = LobbyScreen.REFIT;
        } else {
            Drafts.put(r, false);
            note("Your refit from the game's screen is saved as the plan for that ship: open its refit page (R) to check and send it.", Panel.GOOD);
        }
        Global.getLogger(WingmanTitlePlugin.class).info("Wingman: a refit from the game's refit screen, " + r.changes.size() + " slot change(s)");
    }

    /** Friend refit: open the refit screen on the ship we picked, and ask the host for what it shows. */
    private void openRefit() {
        String me = HostSession.cleanName(cfg == null ? "" : cfg.playerName);
        wingman.net.Roster.Member mine = roster == null ? null : roster.pickOf(me);
        if (roster == null) { note("The host's fleet isn't here yet.", Panel.WARN); return; }
        if (roster.hostState == 1) { note("Refitting waits until the host's battle is over.", Panel.WARN); return; }
        if (mine == null) { note("Pick a ship first: you can refit the ship you picked.", Panel.WARN); return; }
        if ((mine.flags & (wingman.net.Roster.FLAGSHIP | wingman.net.Roster.MOTHBALLED)) != 0) { note("That ship can't be refitted.", Panel.WARN); return; }
        if (lobby.isBroken() || !TitleMenu.hide()) { note("The refit screen needs the full-screen lobby, which can't be shown here.", Panel.BAD); return; }
        Conn c = ClientLink.get().getConn();
        if (c == null || ClientLink.get().getState() != ClientLink.State.CONNECTED) { note("Not connected.", Panel.BAD); return; }
        c.send(Msg.REFIT_ASK, Msg.utf(mine.id));
        refitMember = mine.id;
        refitData = null;
        lobby.page = LobbyScreen.REFIT;
        note("", Panel.DIM);
    }

    /** What the refit screen asked for: close it, or send the refit to the host. */
    private void refitAction(int action) {
        if (action == RefitScreen.GAME_REFIT) {
            if (refitData == null) { lobby.refit.say("Wait for the host's description of the ship, then press G again.", Panel.WARN); return; }
            String name = "";
            wingman.net.Roster.Member mine = roster == null ? null : roster.pickOf(HostSession.cleanName(cfg == null ? "" : cfg.playerName));
            if (mine != null) name = mine.shipName;
            GameRefit.offer(refitData, name);
            lobby.refit.say("Ready: leave CO-OP (Esc), open Missions > Wingman: Refit, click the ship, then Refit. Come back here when done:"
                    + " your changes load on this page.", Panel.GOOD);
            return;
        }
        if (action == RefitScreen.GROUPS_NOW) {
            Conn c = ClientLink.get().getConn();
            if (c == null || ClientLink.get().getState() != ClientLink.State.CONNECTED) { note("Not connected.", Panel.BAD); return; }
            c.send(Msg.REFIT_REQUEST, lobby.refit.groupsNow().encode());
            return;
        }
        if (action == RefitScreen.CLOSE) closeRefit(null);
        else if (action == RefitScreen.SEND) {
            Conn c = ClientLink.get().getConn();
            if (c == null || ClientLink.get().getState() != ClientLink.State.CONNECTED) { note("Not connected.", Panel.BAD); return; }
            c.send(Msg.REFIT_REQUEST, lobby.refit.request().encode());
            sentMember = refitMember;
        }
    }

    /** Close the refit screen (telling the host), with a note why if it wasn't the player's doing. */
    private void closeRefit(String why) {
        if (refitMember.isEmpty()) return;
        lobby.refit.saveDraft();
        refitMember = "";
        refitData = null;
        if (lobby.page == LobbyScreen.REFIT) lobby.page = LobbyScreen.FLEET;
        Conn c = ClientLink.get().getConn();
        if (c != null && ClientLink.get().getState() == ClientLink.State.CONNECTED) c.send(Msg.REFIT_ASK, Msg.utf(""));
        if (why != null) note(why, Panel.WARN);
    }

    private void sendPick(String memberId) {
        Conn c = ClientLink.get().getConn();
        if (c == null || ClientLink.get().getState() != ClientLink.State.CONNECTED) { note("Not connected.", Panel.BAD); return; }
        c.send(Msg.PICK, Msg.utf(memberId));
        note(memberId.isEmpty() ? "No ship picked: you will choose one in the battle." : "Asked the host for it...", Panel.DIM);
    }

    private static String size(String hullSize) {
        return "CAPITAL_SHIP".equals(hullSize) ? "capital" : hullSize.toLowerCase();
    }

    /** What the lobby screen shows this frame. */
    private LobbyScreen.View lobbyView() {
        LobbyScreen.View v = new LobbyScreen.View();
        v.roster = roster;
        v.me = HostSession.cleanName(cfg == null ? "" : cfg.playerName);
        v.at = lobbyAt;
        if (roster != null) lobbyAt = Math.max(0, Math.min(Math.max(0, roster.members.size() - 1), lobbyAt));
        v.hostInBattle = (roster != null && roster.hostState == 1) || !hostLine.isEmpty();
        String host = roster != null ? roster.hostName : "The host";
        if (autoJoinAt != 0) {
            long left = Math.max(1, (autoJoinAt - System.currentTimeMillis() + 999) / 1000);
            v.hostLine = host + "'s battle has begun. Joining it in " + left + "...   (Esc closes the lobby; Esc again: not this battle.)";
            v.hostColor = Panel.GOOD;
        } else if (v.hostInBattle) {
            v.hostLine = host + " is in a battle. Enter joins it.";
            v.hostColor = Panel.GOOD;
        } else if (roster != null) {
            v.hostLine = host + " is on the campaign map. You go into their next battle when it starts" + (cfg != null && cfg.autoJoin ? "." : " (Enter, once it has).");
            if (roster.mapShared && cfg != null && cfg.mapJoin && !ClientLink.get().verified()) v.hostLine += " " + MapHost.NEEDS_PASSWORD;
        } else {
            v.hostLine = "Connected. The host is not in a battle yet.";
        }
        v.players = withHost.isEmpty() ? "" : "In this game: " + withHost;
        boolean mapNote = !MapJoin.note.isEmpty();
        v.note = mapNote ? MapJoin.note : lobbyNote;
        v.noteColor = mapNote ? MapJoin.noteColor : lobbyNoteColor;
        v.map = MapJoin.asking ? "STOP WAITING" : mapOffered() ? "SEE THE MAP" : "";
        v.refitMarket = roster == null ? "" : roster.refitMarket;
        v.refitOpen = !refitMember.isEmpty();
        v.refitData = refitData;
        return v;
    }

    /** The lobby page: who is there, the host's fleet, and our pick. */
    private void renderLobby(List<String> lines, List<java.awt.Color> colors) {
        String me = HostSession.cleanName(cfg == null ? "" : cfg.playerName);
        lines.add(roster.hostName + " (host) is " + (roster.hostState == 1 ? "in a battle. Enter joins it." : "on the campaign map. You go into their next battle when it starts."));
        colors.add(roster.hostState == 1 ? Panel.GOOD : Panel.TEXT);
        if (autoJoinAt != 0) {
            long left = Math.max(1, (autoJoinAt - System.currentTimeMillis() + 999) / 1000);
            lines.add("Joining the host's battle in " + left + "...   Esc: back (then Esc again: not this one).");
            colors.add(Panel.GOOD);
        }
        StringBuilder who = new StringBuilder("Here:  P1 " + roster.hostName);
        for (wingman.net.Roster.Player rp : roster.players) who.append(",  P").append(rp.slot).append(' ').append(rp.name);
        lines.add(who.toString());
        colors.add(Panel.DIM);
        wingman.net.Roster.Member mine = roster.pickOf(me);
        lines.add(mine == null ? "You have not picked a ship. Pick one below, or choose in the battle."
                : "Your ship for the next battle:  " + wingman.net.Roster.label(mine) + "  (if the host deploys it)");
        colors.add(mine == null ? Panel.WARN : Panel.GOOD);
        int n = roster.members.size();
        if (n == 0) {
            lines.add("The host's fleet isn't available (the host is not in a campaign).");
            colors.add(Panel.DIM);
        }
        lobbyAt = Math.max(0, Math.min(Math.max(0, n - 1), lobbyAt));
        int from = Math.max(0, Math.min(lobbyAt - LOBBY_ROWS / 2, n - LOBBY_ROWS)), to = Math.min(n, from + LOBBY_ROWS);
        for (int i = from; i < to; i++) {
            wingman.net.Roster.Member m = roster.members.get(i);
            String tag = (m.flags & wingman.net.Roster.FLAGSHIP) != 0 ? "host's flagship"
                    : (m.flags & wingman.net.Roster.MOTHBALLED) != 0 ? "mothballed"
                    : (m.flags & wingman.net.Roster.CANT_FLY) != 0 ? "can't be flown"
                    : m.pickedBy.equalsIgnoreCase(me) ? "YOURS" : m.pickedBy;
            lines.add((i == lobbyAt ? ">  " : "    ") + wingman.net.Roster.label(m) + "   " + size(m.hullSize)
                    + (m.cr >= 0 ? ",  CR " + m.cr + "%" : "") + (tag.isEmpty() ? "" : "   [" + tag + "]"));
            boolean blocked = (m.flags & (wingman.net.Roster.FLAGSHIP | wingman.net.Roster.MOTHBALLED | wingman.net.Roster.CANT_FLY)) != 0
                    || (!m.pickedBy.isEmpty() && !m.pickedBy.equalsIgnoreCase(me));
            colors.add(m.pickedBy.equalsIgnoreCase(me) ? Panel.GOOD : blocked ? Panel.DIM : Panel.TEXT);
        }
        if (n > LOBBY_ROWS) { lines.add("    ..." + (lobbyAt + 1) + " of " + n + " ships"); colors.add(Panel.DIM); }
        if (n > 0) { // the marked ship in more detail
            wingman.net.Roster.Member m = roster.members.get(lobbyAt);
            String detail = (m.designation.isEmpty() ? "" : m.designation + ".  ")
                    + (m.officer.isEmpty() ? "No officer." : "Officer: " + m.officer + (m.officerLevel > 0 ? ", level " + m.officerLevel : "") + ".")
                    + ((m.flags & wingman.net.Roster.CANT_FLY) != 0 && !m.note.isEmpty() ? "  Can't be flown: " + m.note + "." : "");
            lines.add(detail);
            colors.add(Panel.DIM);
        }
        if (!lobbyNote.isEmpty()) { lines.add(lobbyNote); colors.add(lobbyNoteColor); }
    }

    /**
     * Start the join mission from here, as the Missions screen's Play button would. This reaches into the
     * game's internals (see TitleLauncher); if that fails for any reason the player is told to start the
     * mission from the Missions screen, which always works.
     */
    private void join() {
        String problem;
        try {
            problem = TitleLauncher.start("wingman_join");
        } catch (Throwable t) { // includes "no such method": the game's internals differ from the version this was built for
            problem = String.valueOf(t);
            Global.getLogger(WingmanTitlePlugin.class).warn("Wingman title screen: could not start the join mission from here", t);
        }
        if (problem == null) {
            open = false;
            Global.getLogger(WingmanTitlePlugin.class).info("Wingman title screen: starting the join mission");
            return;
        }
        launchFailed = true;
        form.status = "Could not start the battle from here (" + problem + "). Open Missions and start Wingman: Join Game instead.";
        form.statusColor = Panel.WARN;
    }

    /** How far down the co-op screen's header reaches this frame (windows are kept below it). */
    private float headerBottom;

    private String screenTitle() {
        if (reportPage >= 0) return "CO-OP: MOD COMPATIBILITY";
        if (settings.open) return "CO-OP: SETTINGS";
        if (helpPage >= 0) return "CO-OP: HOW TO";
        return "CO-OP";
    }

    private String screenLine(ClientLink.State state) {
        if (state == ClientLink.State.CONNECTED) return "Connected to " + (roster != null ? roster.hostName + "'s game" : connectedTo.isEmpty() ? "the host" : connectedTo) + ".";
        if (state == ClientLink.State.CONNECTING) return "Connecting to " + connectedTo + "...";
        return "Not connected. Join a friend's game, or host one by starting any battle.";
    }

    /** MAIN MENU: every co-op window closed, the game's own title screen back. The connection stays. */
    private void toMainMenu() {
        if (lobby.page == LobbyScreen.REFIT) closeRefit(null);
        if (helpPage >= 0) closeHelp();
        reportPage = -1;
        settings.open = false;
        cfg = WingmanConfig.load();
        lobbyOpen = false;
        open = false;
        autoJoinAt = 0;
    }

    /** DISCONNECT: leave the host (or stop connecting); the connection page stays up to connect again. */
    private void disconnect() {
        rejoining = false;
        if (lobby.page == LobbyScreen.REFIT) closeRefit(null);
        ClientLink.get().disconnect();
        OfficerChoice.forget();
        Global.getLogger(WingmanTitlePlugin.class).info("Wingman title screen: disconnected from the host");
        connectedRaw = null;
        welcomed = false;
        autoJoinAt = 0;
        lobbyOpen = false;
        hostLine = "";
        form.status = "Disconnected. CONNECT joins again.";
        form.statusColor = Panel.WARN;
        open = true;
    }

    /** A click on the corner window: a key hint or close box acts as its key; settings rows and tabs; the form's boxes. */
    private void panelClick(Panel.Hit h) {
        if (h == null) return;
        sound();
        if (shown == SHOWN_SETTINGS || settings.open) {
            FakeKey k = settings.mouse(h);
            if (k != null) clicked.add(k);
            return;
        }
        if (h.kind == Panel.Hit.KEY) { clicked.add(new FakeKey(h.value, h.ctrl)); return; }
        if (h.kind == Panel.Hit.ROW && shown == SHOWN_COOP && h.value >= 0 && h.value <= 2) form.field = h.value; // the box clicked takes the typing
    }

    /** A click on the full-screen lobby: a ship in the list (twice: pick it), a page tab, a button or key hint. */
    private void lobbyClick(float[] h) {
        sound();
        int kind = (int) h[4], value = (int) h[5];
        if (kind == LobbyScreen.ROW) {
            long now = System.currentTimeMillis();
            boolean twice = value == lastRowClicked && now - lastRowClickAt < 450;
            lastRowClicked = value;
            lastRowClickAt = now;
            lobbyAt = value;
            if (twice) lobbyKey(33, (char) 0, false, false); // a double click picks it
        } else if (kind == LobbyScreen.SKILL) {
            skillCard(value);
        } else if (kind == LobbyScreen.TAB) {
            if (value == lobby.page) return;
            if (lobby.page == LobbyScreen.REFIT) closeRefit(null);
            if (value == LobbyScreen.REFIT) openRefit(); else lobby.page = value;
        } else {
            lobbyKey(value, (char) 0, h[6] > 0f, false);
        }
    }

    /** "NEOysod (host), Kyrizion, Cy" — in a big game the first few and how many more, so it stays one line. */
    static String inThisGame(String host, List<String> others) {
        StringBuilder b = new StringBuilder(host).append(" (host)");
        int shown = 0;
        for (String n : others) {
            if (shown == 7 && others.size() > 8) { b.append(" and ").append(others.size() - 7).append(" more"); break; }
            b.append(", ").append(n);
            shown++;
        }
        return b.toString();
    }

    private static String inThisGame(wingman.net.Roster r) {
        List<String> names = new ArrayList<String>();
        for (wingman.net.Roster.Player rp : r.players) names.add(rp.name);
        return inThisGame(r.hostName, names);
    }

    /** A level-up card picked (its index), or CONFIRM (-1): the one picked is sent to the host. */
    private void skillCard(int i) {
        if (i >= 0) { OfficerChoice.chosen = i; return; }
        int c = OfficerChoice.chosen;
        if (c < 0 || c >= OfficerChoice.skills.size()) return;
        String officer = OfficerChoice.officer, skill = OfficerChoice.skills.get(c);
        if (OfficerChoice.pick(c)) note("Sent to the host: " + OfficerChoice.name(skill) + " for " + officer + ".", Panel.GOOD);
    }

    private static void sound() {
        try { Global.getSoundPlayer().playUISound("ui_button_pressed", 1f, 1f); } catch (Throwable t) { /* silent is fine */ }
    }

    /** The CO-OP panel: joining, the host once connected, hosting from this PC, and anything to look at. */
    Panel.Doc coopDoc(ClientLink.State state, boolean canJoin) {
        String version = Mods.ownVersion();
        Panel.Doc d = new Panel.Doc("CONNECTION").note(version);
        boolean connected = state == ClientLink.State.CONNECTED;
        d.section(connected ? "Connection" : "Join a game");
        form.doc(d, state == ClientLink.State.CONNECTING);
        String own = state == ClientLink.State.CONNECTING ? ClientLink.get().ownCode : null;
        String noOwn = state == ClientLink.State.CONNECTING ? ClientLink.get().ownCodeProblem : null;
        if (own != null) {
            // The host's router didn't let us straight in: our code, for the host to paste (see JoinCode).
            d.callout("No answer yet. Send the host YOUR code below (COPY MY CODE, then paste it in Discord). They paste it in the CO-OP panel on their map: LET IN BY CODE. You are let in as soon as they do; this waits 3 minutes.", Panel.WARN);
            d.line("Your code:  " + own, Panel.TEXT);
            if (!codeNote.isEmpty()) d.line(codeNote, Panel.GOOD);
        } else if (noOwn != null) {
            d.callout("No answer yet, and " + noOwn + ".", Panel.WARN);
        }
        if (connected) {
            d.section("The host");
            if (!hostLine.isEmpty()) d.line(hostLine, Panel.GOOD);
            boolean auto = cfg != null && cfg.autoJoin;
            if (autoJoinAt != 0) {
                long left = Math.max(1, (autoJoinAt - System.currentTimeMillis() + 999) / 1000);
                d.callout("Joining the host's battle in " + left + "...   Enter: now.   Esc: not this one.", Panel.GOOD);
            } else if (canJoin && !launchFailed) {
                if (hostLine.isEmpty()) d.callout(auto ? "The host is not in a battle yet. You will be taken into the next one when it begins."
                        : "The host is not in a battle yet. Wait for them to start one, then press Enter to join it.", Panel.WARN);
                else d.callout("The battle is on: JOIN THE BATTLE below (or Enter).", Panel.GOOD);
            }
            if (!withHost.isEmpty()) d.line("In this game: " + withHost, Panel.DIM);
            if (roster != null) {
                wingman.net.Roster.Member mine = roster.pickOf(HostSession.cleanName(cfg == null ? "" : cfg.playerName));
                d.line(mine == null ? "LOBBY shows the host's fleet: pick your ship there before the battle." : "Your ship: " + wingman.net.Roster.label(mine) + ".",
                        mine == null ? Panel.TEXT : Panel.GOOD);
            }
        }
        d.section("Host a game");
        d.line("Start any battle: friends can join it. They type " + (myAddresses == null || myAddresses.isEmpty() ? "this PC's address." : "one of these:"), Panel.DIM);
        if (myAddresses != null && !myAddresses.isEmpty()) d.line(myAddresses, Panel.TEXT);
        if (cfg != null && cfg.hostEnabled && cfg.password.isEmpty()) d.callout("No password set: anyone who can reach this PC can join. Set one in SETTINGS.", Panel.WARN);
        List<String> off = SystemWatch.get().blockedIds();
        if (!off.isEmpty()) {
            StringBuilder names = new StringBuilder();
            for (int i = 0; i < off.size() && i < 6; i++) names.append(i == 0 ? "" : ", ").append(off.get(i));
            if (off.size() > 6) names.append(", and ").append(off.size() - 6).append(" more");
            d.section("Notices");
            d.callout("Switched off on this PC after a possible crash, so not shown when the host uses them: " + names + ".  F5: switch them back on.", Panel.WARN);
        }
        List<String> guardedScripts = SystemWatch.get().guardedIds();
        if (!guardedScripts.isEmpty()) {
            StringBuilder names = new StringBuilder();
            for (int i = 0; i < guardedScripts.size() && i < 4; i++) {
                String c = guardedScripts.get(i);
                names.append(i == 0 ? "" : ", ").append(c.substring(c.lastIndexOf('.') + 1));
            }
            if (guardedScripts.size() > 4) names.append(", and ").append(guardedScripts.size() - 4).append(" more");
            if (off.isEmpty()) d.section("Notices");
            d.callout("Mod battle scripts that crashed this PC's game, now guarded in your battles (an error switches one off instead of closing the game): "
                    + names + ".  F5: back to normal.", Panel.WARN);
        }
        String main = canJoin ? (hostLine.isEmpty() ? "JOIN WHEN IT STARTS" : "JOIN THE BATTLE") : form.address.length() == 0 ? "SAVE NAME"
                : state == ClientLink.State.CONNECTING ? "CONNECTING..." : "CONNECT";
        d.buttons(Panel.Doc.button(main, 28, Panel.GOOD),
                connected ? Panel.Doc.button("LOBBY", 62, Style.ACCENT) : null,
                own != null ? Panel.Doc.button("COPY MY CODE", 64, Panel.WARN) : null,
                state == ClientLink.State.CONNECTING ? Panel.Doc.button("STOP", 211, Panel.BAD) : null,
                state != ClientLink.State.CONNECTING ? Panel.Doc.button("PASTE ADDRESS", 66, Style.ACCENT) : null,
                state != ClientLink.State.CONNECTING && form.address.length() > 0 ? Panel.Doc.button("CLEAR ADDRESS", 65, Style.ACCENT) : null,
                Panel.Doc.button("HOW TO", 59, Style.ACCENT), Panel.Doc.button("MODS", 60, Style.ACCENT), Panel.Doc.button("SETTINGS", 61, Style.ACCENT));
        d.keys((canJoin ? "Enter: join the battle" : form.address.length() == 0 ? "Enter: save name" : "Enter: connect")
                + "     Tab: next field     Ctrl+V: paste     Delete: clear the box     F7: clear address     F8: paste address     F1: how to use     F2: mods     F3: settings     Esc: main menu");
        return d;
    }

    /** One page of the how-to. */
    static Panel.Doc helpDoc(int helpPage) {
        int p = Math.max(0, Math.min(helpPage, HELP.length - 1));
        boolean last = p == HELP.length - 1;
        Panel.Doc d = new Panel.Doc("HOW TO USE").note((p + 1) + " / " + HELP.length);
        d.section(HELP_TITLES[p]);
        String[] page = HELP[p];
        for (int i = 0; i < page.length; i++) {
            if (last || (p == 0 && i == 2)) d.callout(page[i], Panel.WARN);
            else d.line(page[i], Panel.TEXT);
        }
        d.buttons(Panel.Doc.button(last ? "DONE" : "NEXT", 28, Panel.GOOD), p > 0 ? Panel.Doc.button("BACK", 14, Style.ACCENT) : null);
        d.keys((last ? "Enter: done" : "Enter: next") + (p > 0 ? "     Backspace: back" : "") + "     Esc: close");
        return d;
    }

    /** One page of the mod compatibility report: its own headings ("Worth a look...") become sections. */
    static Panel.Doc reportDoc(List<String> report, int page, int pages, int perPage) {
        Panel.Doc d = new Panel.Doc("MOD COMPATIBILITY").note((page + 1) + " / " + pages);
        // The report: a line per mod, a blank line, then what was seen in play and what is worth a look.
        int blank = report.indexOf("");
        int from = page * perPage;
        if (page == 0) d.line("Scripted content from your mods. Unless marked \"each PC's own\", its timing comes from the host.", Panel.DIM);
        if (blank < 0 || from < blank) d.section(page == 0 ? "Your mods" : "Your mods (continued)");
        boolean looked = false;
        for (int i = from; i < report.size() && i < (page + 1) * perPage; i++) {
            String line = report.get(i);
            if (line.isEmpty()) { d.section("In play"); continue; }
            if (i == from && blank >= 0 && i > blank) d.section("In play (continued)");
            if (line.startsWith("Worth a look:")) {
                if (!looked) { d.line("Worth a look:", Panel.WARN); looked = true; }
                d.callout(line.substring("Worth a look:".length()).trim(), Panel.WARN);
            } else if (line.startsWith("Seen in play") || line.startsWith("Nothing seen")) d.line(line, Panel.GOOD);
            else d.line(line, Panel.TEXT);
        }
        d.buttons(Panel.Doc.button(page + 1 >= pages ? "DONE" : "NEXT", 28, Panel.GOOD), page > 0 ? Panel.Doc.button("BACK", 14, Style.ACCENT) : null,
                Panel.Doc.button("FORGET WHAT WAS SEEN", 211, Panel.WARN));
        d.keys((page + 1 >= pages ? "Enter: done" : "Enter: next") + (page > 0 ? "     Backspace: back" : "") + "     Delete: forget what was seen     Esc: close");
        return d;
    }

    @Override
    public void renderInUICoords(ViewportAPI viewport) {
        boolean pushed = Style.push();
        try { renderScaled(viewport); } finally { Style.pop(pushed); }
    }

    private void renderScaled(ViewportAPI viewport) {
        if (broken || !onTitle()) return;
        if (TitleMenu.gameBusy()) { // the game's own dialog or codex is open: nothing of ours over it, until it closes
            screenUp = false;
            panel.hide();
            wasDown = wasClickDown = wasLobbyDown = Mouse.isButtonDown(0);
            return;
        }
        try {
            ClientLink.State state = ClientLink.get().getState();
            boolean over = overButton();
            boolean down = Mouse.isButtonDown(0);
            if (down && !wasDown && over && !screenUp && helpPage < 0 && reportPage < 0 && !settings.open) {
                open = !open;
                if (open) {
                    cfg = WingmanConfig.load();
                    form.load(cfg.playerName);
                    if (myAddresses == null) myAddresses = WingmanHostPlugin.myAddresses();
                    try { Global.getSoundPlayer().playUISound("ui_button_pressed", 1f, 1f); } catch (Throwable t) { /* silent is fine */ }
                }
            }
            wasDown = down;
            // Anything of ours open: a screen of its own, the game's menu moved aside (on a small screen the menu sat
            // over our windows). If the menu can't be moved, the windows hang from the corner as before.
            boolean anything = open || helpPage >= 0 || reportPage >= 0 || settings.open;
            boolean wasUp = screenUp;
            screenUp = anything && !lobby.isBroken() && TitleMenu.hide();
            boolean disconnectShown = state == ClientLink.State.CONNECTED || state == ClientLink.State.CONNECTING;
            if (screenUp && down && !wasClickDown && wasUp) { // the header's buttons, as drawn last frame
                int a = screen.hitAt(Style.mx(), Style.my());
                if (a != 0) {
                    sound();
                    if (a == CoopScreen.MAIN_MENU) toMainMenu();
                    else if (a == CoopScreen.DISCONNECT) disconnect();
                    wasDown = down;
                    wasClickDown = down;
                    return; // the screen is drawn afresh next frame
                }
            }
            String sub = state == ClientLink.State.CONNECTED ? "connected" : state == ClientLink.State.CONNECTING ? "connecting..." : "join or host";
            if (!screenUp) panel.button(bx(), by(), W, H, "CO-OP", sub, over || open);
            // Connected: a LOBBY button beside it, straight to the host's fleet (when the lobby isn't up already).
            lobbyButtonShown = state == ClientLink.State.CONNECTED && !(open && lobbyOpen) && !screenUp;
            if (lobbyButtonShown) {
                boolean overL = overLobbyButton();
                panel.button(lbx(), by(), W, H, "LOBBY", roster == null ? "the host's fleet" : roster.hostName + "'s fleet", overL);
                if (down && !wasLobbyDown && overL && helpPage < 0 && reportPage < 0 && !settings.open) {
                    open = true;
                    lobbyOpen = true;
                    if (lobby.page == LobbyScreen.REFIT && refitMember.isEmpty()) lobby.page = LobbyScreen.FLEET;
                    if (cfg == null) cfg = WingmanConfig.load();
                    sound();
                }
            }
            wasLobbyDown = down;

            // The lobby as a screen of its own, with the game's menu moved aside (other pages draw over it).
            boolean full = screenUp && open && lobbyOpen && state == ClientLink.State.CONNECTED;
            if (!screenUp) { TitleMenu.show(); screen.clear(); }
            boolean click = down && !wasClickDown;
            float mx = Style.mx(), my = Style.my();
            if (click && shown != SHOWN_NONE && panel.contains(mx, my)) { // the corner window (drawn last frame) is on top
                panelClick(panel.hitAt(mx, my));
                click = false;
            }
            if (full) {
                float[] b = lobby.refitButton; // drawn last frame: a click on it opens the refit screen
                if (ChatBox.joiner.sender == null) ChatBox.joiner.sender = new ChatBox.Sender() {
                    public boolean send(String text) { return ClientLink.get().chat(text); }
                };
                String chatHit = click && lobby.page != LobbyScreen.REFIT ? ChatBox.joiner.at(mx, my) : null;
                if (chatHit != null) { ChatBox.joiner.click(chatHit); click = false; }
                else if (click) ChatBox.joiner.typing = false; // a click anywhere else: done typing
                float[] lh = click ? lobby.hitAt(mx, my) : null;
                if (lh != null) lobbyClick(lh);
                else if (click && b != null && lobby.page == LobbyScreen.FLEET && LobbyScreen.inside(b[0], b[1], b[2], b[3])) openRefit();
                else if (click && lobby.page == LobbyScreen.REFIT) refitAction(lobby.refit.click(mx, my));
                LobbyScreen.View v = lobbyView();
                v.reserveRight = CoopScreen.buttonsWidth(disconnectShown) + 14f;
                lobby.render(v);
                float sw = Style.sw(), sh = Style.sh();
                screen.buttons(sw - CoopScreen.margin(), sh - CoopScreen.margin() + 2f, disconnectShown);
            } else if (screenUp) { // the backdrop and header under the window drawn below
                headerBottom = screen.frame(screenTitle(), screenLine(state), state == ClientLink.State.CONNECTED ? Panel.GOOD : Panel.DIM, disconnectShown);
            }
            wasClickDown = down;
            shown = SHOWN_NONE;

            List<String> lines = new ArrayList<String>();
            List<Color> colors = new ArrayList<Color>();
            if (reportPage >= 0 && report != null) {
                int pages = Math.max(1, (report.size() + REPORT_LINES - 1) / REPORT_LINES);
                int page = Math.min(reportPage, pages - 1);
                if (screenUp) panel.renderCentred(720f, headerBottom, reportDoc(report, page, pages, REPORT_LINES));
                else panel.renderBelow(bx() + W, by() - 6f, boxWidth(), reportDoc(report, page, pages, REPORT_LINES));
                shown = SHOWN_REPORT;
                return;
            }
            if (settings.open) {
                try {
                    if (screenUp) panel.renderCentred(680f, headerBottom, settings.doc());
                    else panel.renderBelow(bx() + W, by() - 6f, Math.max(boxWidth(), 520f), settings.doc());
                    shown = SHOWN_SETTINGS;
                } catch (Throwable t) { // close the page, keep the CO-OP button
                    settings.open = false;
                    Global.getLogger(WingmanTitlePlugin.class).error("Wingman: the settings page could not be shown and was closed", t);
                }
                return;
            }
            if (helpPage >= 0) {
                if (screenUp) panel.renderCentred(680f, headerBottom, helpDoc(helpPage));
                else panel.renderBelow(bx() + W, by() - 6f, boxWidth(), helpDoc(helpPage));
                shown = SHOWN_HELP;
                return;
            }
            if (MapJoin.agreeing && full && roster != null) {
                panel.renderCentred(640f, Style.sh() - 60f, MapJoin.agreeDoc(roster.hostName));
                shown = SHOWN_MAP;
                return;
            }
            if (!open || full) { panel.hide(); return; }
            if (lobbyOpen && roster != null && state == ClientLink.State.CONNECTED) {
                renderLobby(lines, colors);
                panel.renderBelow(bx() + W, by() - 6f, boxWidth(), "LOBBY:  " + roster.hostName.toUpperCase() + "'S FLEET", lines, colors,
                        "Up/Down: choose     F: pick this ship     Delete: no pick     "
                        + (roster.hostState == 1 ? "Enter: join the battle" : "Enter: pick") + "     Esc: back");
                shown = SHOWN_LOBBY;
                return;
            }

            boolean canJoin = state == ClientLink.State.CONNECTED && welcomed && form.address.toString().trim().equals(connectedRaw);
            if (screenUp) panel.renderCentred(640f, headerBottom, coopDoc(state, canJoin));
            else panel.renderBelow(bx() + W, by() - 6f, boxWidth(), coopDoc(state, canJoin));
            shown = SHOWN_COOP;
        } catch (Throwable t) {
            fail(t);
        }
    }
}
