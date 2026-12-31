package wingman;

import java.awt.Color;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.input.InputEventAPI;

/**
 * The in-game settings page. What is changed here is kept in the game's own "common" save folder (the one
 * place a mod may write) and laid over wingman_settings.json every time the settings are read, so nobody has to
 * edit a file. A setting put back to the file's value is simply forgotten here.
 *
 * The same page is shown from the CO-OP panel on the title screen (F3) and inside a battle (Ctrl+Shift+O),
 * where the settings that can change mid-battle take effect at once.
 */
final class Settings {
    private static final String FILE = "wingman_settings";

    static final int HOST = 1, JOINER = 2, BOTH = 3, LOCAL = 4;
    private static final String[] YES_NO = { "true", "false" };
    /** A key, set by pressing it (see Keys). */
    static final String[] KEY = {};

    static final class Item {
        final String key, label, help;
        final String[] options; // null: typed in
        final int who, page;
        final boolean live;     // takes effect in a battle already under way

        Item(int page, String key, String label, int who, boolean live, String[] options, String help) {
            this.page = page; this.key = key; this.label = label; this.who = who; this.live = live; this.options = options; this.help = help;
        }
    }

    static final String[] PAGES = { "HOSTING AND JOINING", "INTERFACE", "KEYS", "SMOOTHNESS", "KEEPING THE GAMES ALIKE", "TROUBLESHOOTING" };
    /** The same pages, short enough for tabs. */
    static final String[] PAGE_TABS = { "Connection", "Interface", "Keys", "Smoothness", "Sync", "Troubleshooting" };
    static final List<Item> ITEMS = new ArrayList<Item>();
    static {
        ITEMS.add(new Item(0, "hostEnabled", "Friends can join my battles", HOST, false, YES_NO,
                "On: every battle you start can be joined. Off: the mod does nothing in your own battles."));
        ITEMS.add(new Item(0, "password", "Join password", HOST, true, null,
                "Type it here; friends type the same into their CO-OP panel. Empty: anyone who can reach this PC may join."));
        ITEMS.add(new Item(0, "maxPlayers", "Players, host included", HOST, false, new String[] { "2", "3", "4", "5", "6", "8", "10", "12", "16", "24", "32", "64" },
                "4 is what the mod is built and tuned for. More players means more bandwidth and more work for the host's PC. "
                + "Any number up to 255 can be typed into wingman_settings.json."));
        ITEMS.add(new Item(0, "maxShipSize", "Largest ship a joiner may fly", HOST, true, new String[] { "FRIGATE", "DESTROYER", "CRUISER", "CAPITAL_SHIP" },
                "CAPITAL_SHIP means no limit."));
        ITEMS.add(new Item(0, "readyCheck", "Ready check before a battle", HOST, false, YES_NO,
                "On: the battle is held paused while everyone chooses a ship, then until everyone has pressed ready."));
        ITEMS.add(new Item(0, "instantTransfer", "Instant ship transfer", HOST, true, YES_NO,
                "On: Transfer Command takes every player (you and your friends) into the chosen ship at once, without the command shuttle. Off: the shuttle flies there, as in single player."));
        ITEMS.add(new Item(0, "automatedShips", "Friends can fly automated ships", HOST, true, YES_NO,
                "On: friends can take automated ships (no crew, like Remnant hulls) with Transfer Command or in the lobby. You still can't, as in single player. Off: automated ships fight under the AI only."));
        ITEMS.add(new Item(0, "campaignLobby", "Friends can connect on the campaign map", HOST, false, YES_NO,
                "On: as soon as a save is loaded, friends can connect, see your fleet and pick their ships before the battle. Off: only once a battle starts."));
        ITEMS.add(new Item(0, "mapShare", "Test: friends can see my campaign map", HOST, true, YES_NO,
                "On: friends who ask get a copy of your whole campaign and ride along on the map. They could read everything in it, hidden places too. Every mod must match. Your game stops for a moment while it is packed."));
        ITEMS.add(new Item(0, "mapJoin", "Test: offer me the host's campaign map", JOINER, true, YES_NO,
                "On: the lobby gets a SEE THE MAP button when the host shares theirs. Only for hosts you trust; it needs the host to have a join password, or a join code. The copy is never saved."));
        ITEMS.add(new Item(0, "friendRefit", "Friends can refit their ships", HOST, true, YES_NO,
                "On: while you are docked at a market, friends get a Refit button for the ship they picked. You accept or deny each refit they send."));
        ITEMS.add(new Item(0, "linkedOfficerLevelCap", "Friends' officers learn every combat skill", HOST, true, YES_NO,
                "An officer you link to a friend (Ctrl+Shift+L on the map) may level until it knows every combat skill (level 14 in vanilla), and each may be made elite in your officer screen (a story point each)."));
        ITEMS.add(new Item(0, "friendRefitReopen", "Reopen the refit screen after a friend's refit", HOST, true, YES_NO,
                "A friend's refit accepted in the refit screen is done when that screen closes. On: it then opens again on that ship, so you see the result."));
        ITEMS.add(new Item(0, "modCheck", "Mod list check", HOST, false, new String[] { "content", "all", "off" },
                "content: mods must match, except utility mods. all: every mod must match. off: no check (expect trouble)."));
        ITEMS.add(new Item(0, "autoJoin", "Join the host's battles by myself", JOINER, false, YES_NO,
                "On: while you are connected and on the title screen, you are taken into each battle the host starts, after a 3-second countdown (Esc skips one)."));
        ITEMS.add(new Item(0, "rememberShip", "Put me back in my last ship", JOINER, true, YES_NO,
                "On: at the start of a battle you are seated in the ship you flew last time, if it is there and free. You can still choose another."));
        ITEMS.add(new Item(0, "playerTags", "Player tags over ships", BOTH, true, YES_NO,
                "On: P1 (the host, green), P2 (blue), P3 (yellow), P4 (white) next to the ship each player flies."));
        ITEMS.add(new Item(0, "playerOutlines", "Outline around players' ships", BOTH, true, YES_NO,
                "On: a thin diamond in the player's colour around each player's ship (shown with the tags)."));
        ITEMS.add(new Item(0, "announceAddresses", "Show my addresses in battle", HOST, false, YES_NO,
                "On: when a battle starts, your addresses are shown in the message feed. Off: only in the CO-OP panel (safer on a stream). Never written to the log."));
        ITEMS.add(new Item(0, "port", "Port", BOTH, false, null,
                "Type a number. Must be the same for everyone; the host needs this TCP port reachable. Normally 24816."));

        ITEMS.add(new Item(1, "uiScale", "Size of Wingman's pages and panels", LOCAL, true, new String[] { "0.75", "0.85", "1", "1.1", "1.25", "1.5", "1.75", "2" },
                "On top of the game's own UI scaling. Bigger for a 4K screen, smaller to see more of the map. A size bigger than your screen has room for is used as the biggest that fits (at 1920 x 1080, 1.5; at 1280 x 720, 1)."));
        ITEMS.add(new Item(1, "playerColors", "Player colours", LOCAL, true, new String[] { "standard", "colorblind" },
                "colorblind: colours told apart with any kind of colour blindness (yellow, sky blue, orange, white, purple, teal, red, blue...). The P number is always shown with them."));
        ITEMS.add(new Item(1, "pingReadout", "Ping in battle", LOCAL, true, new String[] { "mine", "everyone", "off" },
                "mine: your own round trip to the host, at the top of the screen; it turns orange or red when the link is slow or spiking. everyone: every player's. The CO-OP panel and the lobby always show everyone's."));
        ITEMS.add(new Item(1, "autoRejoin", "Rejoin by myself after a drop", JOINER, true, YES_NO,
                "On: if the link to the host drops while you are in the lobby, you are reconnected as soon as the host can be reached again (for 10 minutes; a host who removed you is not retried)."));
        for (Keys.Bind b : Keys.list()) {
            ITEMS.add(new Item(2, Keys.setting(b.id), b.label, LOCAL, true, KEY, "Where: " + b.where + ". Enter (or a click), then press the new key with any Ctrl, Shift or Alt. Delete puts it back to " + b.def + "."));
        }

        ITEMS.add(new Item(3, "snapshotRate", "Updates per second", HOST, true, new String[] { "10", "15", "20", "30", "45", "60" },
                "How often the host sends positions. 30 is the best balance; more costs bandwidth and, on an uneven connection, is less smooth."));
        ITEMS.add(new Item(3, "sendEverything", "Send everything, every update", HOST, true, YES_NO,
                "On: smoothest (anything moving just as expected is left out anyway). Off: fighters every other update and less precise; less bandwidth."));
        ITEMS.add(new Item(3, "compactUpdates", "Send updates as changes only", HOST, true, YES_NO,
                "On: each update carries only what changed since the one before; about a third of the size, nothing lost."));
        ITEMS.add(new Item(3, "compressLink", "Compress the connection", BOTH, false, YES_NO,
                "On: everything sent is compressed, if the other side can read it. Used from the next time you connect."));
        ITEMS.add(new Item(3, "useUdp", "Updates and controls by UDP", BOTH, false, YES_NO,
                "On: a lost packet costs one update, not a freeze. Falls back to TCP by itself where UDP can't get through. Needed on both; used from the next time you connect."));
        ITEMS.add(new Item(3, "connectUdpOnly", "Connect by UDP only (playit.gg)", JOINER, true, YES_NO,
                "On: connect to the host by UDP alone, without trying TCP first. For a host behind a tunnel that passes only UDP (playit.gg's free tier). Off, UDP alone is still tried when TCP can't reach the host."));
        ITEMS.add(new Item(3, "bandwidthLimit", "Bandwidth limit per joiner (KB/s)", HOST, true, new String[] { "off", "24", "32", "48", "64", "96", "128" },
                "When a big battle needs more than this, what matters most to each joiner (near their ship, ships before fighters before missiles, anything firing) goes first; the rest a moment later."));
        ITEMS.add(new Item(3, "trimUnseen", "Send unseen enemies less often", HOST, false, YES_NO,
                "On: enemies nobody on your side can see are reported about once a second. Saves bandwidth, but they jump when they come into view."));
        ITEMS.add(new Item(3, "predictOwnShip", "My ship answers my controls at once", JOINER, true, YES_NO,
                "On: your ship moves straight away and is quietly kept in step with the host. Off: it waits for the host's answer."));
        ITEMS.add(new Item(3, "ownShipChecks", "My ship: knock and jump checks", JOINER, true, YES_NO,
                "On: your ship takes up knocks and jumps that happened only on the host, and is left alone a moment after one. Off: kept in step as in 0.9.4-beta; try it if your ship is pulled to and fro on a far-away link."));
        ITEMS.add(new Item(3, "hideLatency", "My flux and ammo answer at once", JOINER, true, YES_NO,
                "On: your ship's flux bar and ammo change the moment you fire, raise shields or vent, and are kept in step with the host. Off: they show the host's figures, a moment late."));
        ITEMS.add(new Item(3, "smoothCorrections", "Smooth corrections", JOINER, true, YES_NO,
                "On: other ships follow the host's exactly, and each correction fades out over a few frames. Off: the older way (corrected only beyond a tolerance)."));
        ITEMS.add(new Item(3, "jitterBuffer", "Jitter buffer (uneven connection)", JOINER, true, YES_NO,
                "On: other ships are shown a moment in the past (the link's unevenness, at most 0.45 s), so late updates make no difference. Your ship, shots and missiles are not delayed."));
        ITEMS.add(new Item(3, "steadyControls", "Steady controls (lossy connection)", HOST, true, YES_NO,
                "On: joiners send each set of controls with copies of the last two, and their ships play them back at an even pace, a little late. A lost or bunched-up packet then costs nothing."));
        ITEMS.add(new Item(3, "syncTolerance", "Difference from the host left alone", JOINER, true, new String[] { "0", "0.5", "1", "1.5", "2", "3" },
                "1 is normal. Raise it if ships, fighters or missiles shake; lower it to follow the host more exactly."));

        ITEMS.add(new Item(4, "scriptedHits", "Hits by shots with a script", JOINER, true, new String[] { "match", "host", "local" },
                "match: your game's own hits count, and the host's are played out only where yours are missing. "
                + "host: only the host's hits are shown. local: each PC judges for itself."));
        ITEMS.add(new Item(4, "matchWindowMs", "Same-hit window (ms)", JOINER, true, new String[] { "30", "50", "100", "150", "200", "300" },
                "With \"match\": how far apart in time your hit and the host's may be and still count as the same one. 30 is about two frames."));
        ITEMS.add(new Item(4, "wholeWrecks", "Wrecks stay whole", HOST, true, YES_NO,
                "On: wrecks never break into pieces, in your battles too, so every screen shows the same wrecks. Off: they break up as normal; the break lines may differ a little on joiners' screens."));
        ITEMS.add(new Item(4, "shotCounts", "Weapons fire as often as the host's", JOINER, true, YES_NO,
                "On: each weapon on a copy of a ship fires exactly as many times as the real one did, and its shots end as the host's did (struck, absorbed, reflected)."));
        ITEMS.add(new Item(4, "shieldGrace", "Joiners' shields forgive the delay", HOST, true, YES_NO,
                "On: a shot that a joiner's raised shield (or phase cloak) stopped on their screen, but that hit their ship here before their shield came up, is given back: hull and armor restored, the shield's flux added instead."));
        ITEMS.add(new Item(4, "syncStats", "Ship stats follow the host", BOTH, true, YES_NO,
                "Every ship stat (mods' own too), mass, collision, shield arc, switched-off shields or systems, and missiles changing sides. The host sends them, the joiner applies them: needed on both."));
        ITEMS.add(new Item(4, "syncScriptMemory", "Script memory follows the host", BOTH, true, YES_NO,
                "What mods' scripts keep on ships, missiles and the battle (values, marked ships, points, tags), and what each ship aims its system at, copied from the host. Needed on both."));
        ITEMS.add(new Item(4, "campaignStandIn", "Stand-in campaign for mod scripts", JOINER, false, YES_NO,
                "On: mods' battle scripts that look at the player fleet, its cargo, skills or campaign flags find a copy of the host's instead of nothing (which can crash the game). Off: if a mod misbehaves with it."));
        ITEMS.add(new Item(4, "playerList", "Player list on the campaign map", HOST, true, YES_NO,
                "A small list at the top right of the campaign map while friends are connected: each player in their colour, the ship they picked, and whose link has gone quiet."));
        ITEMS.add(new Item(4, "keepRunningInCommandMap", "Battle keeps running in the command map", HOST, false, YES_NO,
                "On: opening the command map (Tab) doesn't pause the battle while friends are in it (a pause on the host pauses everyone). Space still pauses."));
        ITEMS.add(new Item(4, "hostModSettings", "Mod settings follow the host", JOINER, false, YES_NO,
                "Mods' LunaLib settings are the host's while a battle runs, so copies of the host's ships behave as there. Your own keys stay yours, and your settings come back after the battle."));
        ITEMS.add(new Item(4, "shipMastery", "Ship Mastery follows the host", JOINER, false, YES_NO,
                "With Ship Mastery System: the host's masteries (and the enemy's) apply to the copies of ships here. Needs the stand-in campaign. Off: if it misbehaves."));
        ITEMS.add(new Item(4, "hostMessages", "Battle messages follow the host", BOTH, true, YES_NO,
                "Lines mods' scripts write to the message feed (an objective's hail, a system's warning) come from the host's game, so every screen reads the same. Needed on both."));
        ITEMS.add(new Item(4, "fighterHangars", "Fighters in their carriers' hangars", JOINER, false, YES_NO,
                "The host's fighters are put in the hangars of your copy of their carrier: the carrier panel shows them, and carrier scripts find them. Off: if carriers misbehave."));
        ITEMS.add(new Item(4, "joinerSubsystems", "Extra abilities follow the joiner", BOTH, true, YES_NO,
                "MagicLib subsystems (extra abilities on their own keys, as on many UAF ships) fire on the host when the joiner presses the key, not by the ship's AI. Needed on both."));
        ITEMS.add(new Item(4, "damageReports", "Damage reports", BOTH, true, YES_NO,
                "The host reports damage no weapon accounts for, and effects mods' AIs and damage listeners draw there; a joiner plays out what its own game missed. Needed on both."));

        ITEMS.add(new Item(5, "debugLog", "Detailed log for bug reports", BOTH, true, YES_NO,
                "On: co-op diagnostics are written to starsector.log. Turn it on (on both PCs) before reproducing a problem."));
        ITEMS.add(new Item(5, "recordTimeline", "Record battle timeline", BOTH, true, YES_NO,
                "On: every battle writes where each ship truly was (host) or was shown (joiner), ten times a second by the host's battle time, with every update's arrival, to saves/common/wingman_tl_*. For finding what goes wrong; a few MB per battle. In battle, F9 on a joiner shows it live."));
        ITEMS.add(new Item(5, "hostTethering", "Host tethering", HOST, true, YES_NO,
                "On: if a mod's script moves you into an enemy ship, you are put straight back in your own, and the log names the script. Dev mode's own takeovers are left alone."));
    }

    private Settings() {}

    /** What has been changed in the settings page: setting name to value. */
    static Map<String, String> loadOverrides() {
        Map<String, String> out = new LinkedHashMap<String, String>();
        try {
            if (!Global.getSettings().fileExistsInCommon(FILE)) return out;
            String text = Global.getSettings().readTextFileFromCommon(FILE);
            if (text == null) return out;
            for (String line : text.split("\n")) {
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String key = line.substring(0, eq).trim();
                if (find(key) == null) continue; // only names we know: the file is the player's, but still
                String value = line.substring(eq + 1).replace('\r', ' ').trim();
                out.put(key, value.length() > 64 ? value.substring(0, 64) : value);
            }
        } catch (Throwable t) {
            Global.getLogger(Settings.class).warn("Wingman: could not read the settings changed in game; wingman_settings.json is used as it is", t);
        }
        return out;
    }

    static boolean save(Map<String, String> overrides) {
        try {
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, String> e : overrides.entrySet()) {
                sb.append(e.getKey()).append('=').append(e.getValue().replace('\n', ' ').replace('\r', ' ')).append('\n');
            }
            Global.getSettings().writeTextFileToCommon(FILE, sb.toString());
            return true;
        } catch (Throwable t) {
            Global.getLogger(Settings.class).warn("Wingman: could not save the settings; they last until the game is closed", t);
            return false;
        }
    }

    static Item find(String key) {
        for (Item it : ITEMS) if (it.key.equals(key)) return it;
        return null;
    }

    /** The page itself: which row is picked, the keys that change it, and the lines to draw. */
    static final class Menu {
        boolean open;
        private int page, row;
        private WingmanConfig cfg, file;
        private Map<String, String> overrides = new LinkedHashMap<String, String>();
        private boolean inBattle, saveFailed;
        /** A key row is waiting for the new key. */
        private boolean capturing;
        /** Settings changed since the owner last looked; the owner empties it. */
        final List<String> changed = new ArrayList<String>();

        /**
         * @param live the settings object a running battle is reading, which is then changed in place;
         *             null on the title screen, where the next battle reads everything afresh.
         */
        void open(WingmanConfig live) {
            inBattle = live != null;
            cfg = live != null ? live : WingmanConfig.load();
            file = WingmanConfig.fromFile();
            overrides = loadOverrides();
            open = true;
            saveFailed = false;
            capturing = false;
        }

        private List<Item> rows() {
            List<Item> out = new ArrayList<Item>();
            for (Item it : ITEMS) if (it.page == page) out.add(it);
            return out;
        }

        private void put(Item it, String value) {
            String before = cfg.get(it.key);
            cfg.set(it.key, value);
            cfg.tidy(false);
            cfg.applyLocal();
            String now = cfg.get(it.key);
            // The same as the file says: nothing to remember. (A half-typed port is remembered as typed.)
            if (it.options != null && now != null && now.equals(file.get(it.key))) overrides.remove(it.key);
            else if (it.options != null) overrides.put(it.key, now);
            else if (value.equals(file.get(it.key))) overrides.remove(it.key);
            else overrides.put(it.key, value);
            saveFailed = !save(overrides);
            if (now != null && !now.equals(before)) changed.add(it.key);
            if ("debugLog".equals(it.key)) Dbg.on = cfg.debugLog;
        }

        /** What the row shows: for a typed setting, what has been typed so far (which may not be valid yet). */
        private String shown(Item it) {
            if (it.options == null && overrides.containsKey(it.key)) return overrides.get(it.key);
            String v = cfg.get(it.key);
            return v == null ? "" : v;
        }

        private void step(Item it, int dir) {
            if (it.options == KEY) { capturing = true; return; }
            if (it.options == null || it.options.length == 0) return;
            String cur = cfg.get(it.key);
            int at = -1;
            for (int i = 0; i < it.options.length; i++) if (it.options[i].equalsIgnoreCase(cur)) at = i;
            if (at < 0) { // a value from the file that is not one of the steps: go to the nearest step that way
                at = dir > 0 ? -1 : it.options.length;
                try {
                    float f = Float.parseFloat(cur);
                    for (int i = 0; i < it.options.length; i++) {
                        if (Float.parseFloat(it.options[i]) < f) { if (dir > 0) at = i; }
                        else if (dir < 0 && at == it.options.length) at = i;
                    }
                } catch (Throwable t) { /* start from the end */ }
            }
            at = (at + dir + it.options.length) % it.options.length;
            put(it, it.options[at]);
        }

        /**
         * A click on the page (as Panel.hitAt found it): a row marks that setting, a tab shows that page, an arrow
         * steps the value, a clicked marked row steps it on. Key hints and the close box come back as keys
         * (returned for the owner to hand to keys(), as a FakeKey), else null.
         */
        FakeKey mouse(Panel.Hit h) {
            if (!open || h == null) return null;
            List<Item> rows = rows();
            switch (h.kind) {
                case Panel.Hit.TAB:
                    if (h.value >= 0 && h.value < PAGES.length) { page = h.value; row = 0; }
                    return null;
                case Panel.Hit.ROW:
                    if (h.value < 0 || h.value >= rows.size()) return null;
                    if (h.value == row && rows.get(row).options != null) step(rows.get(row), 1); // a second click: the next value
                    row = h.value;
                    return null;
                case Panel.Hit.STEP:
                    if (row < rows.size()) step(rows.get(row), h.value);
                    return null;
                default:
                    return new FakeKey(h.value, h.ctrl);
            }
        }

        /** Takes every key while the page is up. */
        void keys(List<InputEventAPI> events) {
            if (!open || events == null) return;
            for (InputEventAPI e : events) {
                if (e.isConsumed() || !e.isKeyboardEvent()) continue;
                // Read the event before consuming it: the game refuses any read of a consumed event
                // ("Attempt to access data of a consumed InputEvent").
                boolean down = e.isKeyDownEvent();
                int key = e.getEventValue();
                char ch = e.getEventChar();
                boolean shift = e.isShiftDown(), ctrl = e.isCtrlDown(), alt = e.isAltDown();
                e.consume();
                if (!down) continue;
                List<Item> rows = rows();
                if (row >= rows.size()) row = Math.max(0, rows.size() - 1);
                Item it = rows.isEmpty() ? null : rows.get(row);
                if (capturing) { // the new key for this row: the next one pressed, with its Ctrl, Shift and Alt
                    if (key == 1) { capturing = false; continue; }                                    // Esc: as it was
                    if (key == 29 || key == 157 || key == 42 || key == 54 || key == 56 || key == 184 || key == 219 || key == 220) continue; // a modifier alone
                    if (it != null && it.options == KEY && Keys.bindable(key)) { put(it, Keys.format(key, ctrl, shift, alt)); capturing = false; }
                    continue;
                }
                if (key == 1) { open = false; return; }                                              // Escape
                if (key == 15) { page = (page + (shift ? PAGES.length - 1 : 1)) % PAGES.length; row = 0; continue; } // Tab
                if (key == 200) { row = (row + rows.size() - 1) % Math.max(1, rows.size()); continue; } // up
                if (key == 208) { row = (row + 1) % Math.max(1, rows.size()); continue; }             // down
                if (it == null) continue;
                if (key == 211) { // Delete: back to what the file says
                    overrides.remove(it.key);
                    String before = cfg.get(it.key);
                    if (it.key.startsWith("key.")) cfg.keys.remove(it.key);
                    else cfg.set(it.key, file.get(it.key));
                    cfg.tidy(false);
                    cfg.applyLocal();
                    saveFailed = !save(overrides);
                    if (before != null && !before.equals(cfg.get(it.key))) changed.add(it.key);
                    if ("debugLog".equals(it.key)) Dbg.on = cfg.debugLog;
                    continue;
                }
                if (it.options != null) {
                    if (key == 203) step(it, -1);
                    else if (key == 205 || key == 57 || Panel.isEnter(key)) step(it, 1); // right, space, enter
                    continue;
                }
                String text = shown(it);
                if (key == 14) { // Backspace
                    if (text.length() > 0) put(it, text.substring(0, text.length() - 1));
                } else {
                    char c = ch;
                    boolean ok = "port".equals(it.key) ? (c >= '0' && c <= '9') : (c >= ' ' && c < 127 && c != '=');
                    int max = "port".equals(it.key) ? 5 : 32;
                    if (ok && text.length() < max) put(it, text + c);
                }
            }
        }

        String title() { return "SETTINGS: " + PAGES[page] + "   (" + (page + 1) + "/" + PAGES.length + ")"; }

        String footer() {
            return "Up/Down: pick     Left/Right: change     Delete: back to default     Tab: next page     Esc: done";
        }

        void lines(List<String> lines, List<Color> colors) {
            List<Item> rows = rows();
            if (row >= rows.size()) row = Math.max(0, rows.size() - 1);
            boolean blink = (System.currentTimeMillis() / 400) % 2 == 0;
            for (int i = 0; i < rows.size(); i++) {
                Item it = rows.get(i);
                String v = shown(it);
                if ("true".equals(v)) v = "on"; else if ("false".equals(v)) v = "off";
                if ("password".equals(it.key) && v.isEmpty() && i != row) v = "(none)";
                if (it.options == null && i == row && blink) v += "_";
                String who = it.who == HOST ? "host" : it.who == JOINER ? "joiner" : it.who == LOCAL ? "this PC" : "both";
                lines.add((i == row ? ">  " : "    ") + it.label + ":   " + v + "     [" + who + "]"
                        + (overrides.containsKey(it.key) ? " *" : ""));
                colors.add(i == row ? Panel.TEXT : Panel.DIM);
            }
            if (!rows.isEmpty()) {
                Item it = rows.get(row);
                lines.add(it.help);
                colors.add(Panel.GOOD);
                String when;
                if ("port".equals(it.key)) {
                    int typed = -1;
                    try { typed = Integer.parseInt(shown(it)); } catch (Throwable t) { /* not a number yet */ }
                    when = typed < 1024 || typed > 65535 ? "Not a usable port yet (1024-65535): 24816 is used until it is."
                            : "Used from the next battle you host or join.";
                } else if (it.who == LOCAL) {
                    when = "Takes effect now, on this PC only.";
                } else if (!inBattle) {
                    when = it.who == HOST ? "Matters when you host. Used from your next battle."
                            : it.who == JOINER ? "Matters when you join. Used from your next battle."
                            : "Used from your next battle.";
                } else {
                    when = it.live ? "Takes effect now." : "Takes effect from the next battle.";
                }
                lines.add(when + (overrides.containsKey(it.key) ? "   (* = changed here; wingman_settings.json says " + display(file.get(it.key)) + ")" : ""));
                colors.add(Panel.DIM);
            }
            if (saveFailed) {
                lines.add("Could not save: these settings last until the game is closed. See starsector.log.");
                colors.add(Panel.BAD);
            }
        }

        /** The page as a window: a tab per page, a row per setting, then what the picked one does. */
        Panel.Doc doc() {
            List<Item> rows = rows();
            if (row >= rows.size()) row = Math.max(0, rows.size() - 1);
            boolean blink = (System.currentTimeMillis() / 400) % 2 == 0;
            Panel.Doc d = new Panel.Doc("SETTINGS").note((page + 1) + " / " + PAGES.length);
            List<String> tabs = new ArrayList<String>();
            for (String p : PAGE_TABS) tabs.add(p);
            d.tabs(tabs, page);
            d.section(PAGES[page]);
            for (int i = 0; i < rows.size(); i++) {
                Item it = rows.get(i);
                String v = shown(it);
                if ("true".equals(v)) v = "on"; else if ("false".equals(v)) v = "off";
                if ("password".equals(it.key) && v.isEmpty() && i != row) v = "none";
                if (it.options == null && i == row && blink) v += "_";
                if (it.options == KEY && i == row && capturing) v = blink ? "press a key..." : "";
                String who = it.who == HOST ? "host" : it.who == JOINER ? "joiner" : it.who == LOCAL ? "this PC" : "both";
                d.option(it.label, v, who, i == row, overrides.containsKey(it.key), it.options == null);
            }
            if (!rows.isEmpty()) {
                Item it = rows.get(row);
                d.section("About this setting");
                d.line(it.help, Panel.TEXT);
                if (it.options == KEY) {
                    String clash = Keys.clash(it.key.substring(4), shown(it));
                    if (capturing) d.line("Press the new key now (with Ctrl, Shift or Alt if you like). Esc: keep " + shown(it) + ".", Panel.WARN);
                    if (!clash.isEmpty()) d.line("Also used by: " + clash + ". Both happen when it is pressed: change one of them.", Panel.BAD);
                }
                String when;
                if ("port".equals(it.key)) {
                    int typed = -1;
                    try { typed = Integer.parseInt(shown(it)); } catch (Throwable t) { /* not a number yet */ }
                    when = typed < 1024 || typed > 65535 ? "Not a usable port yet (1024-65535): 24816 is used until it is."
                            : "Used from the next battle you host or join.";
                } else if (it.who == LOCAL) {
                    when = "Takes effect now, on this PC only.";
                } else if (!inBattle) {
                    when = it.who == HOST ? "Matters when you host. Used from your next battle."
                            : it.who == JOINER ? "Matters when you join. Used from your next battle."
                            : "Used from your next battle.";
                } else {
                    when = it.live ? "Takes effect now." : "Takes effect from the next battle.";
                }
                d.line(when, it.live && inBattle ? Panel.GOOD : Panel.DIM);
                if (overrides.containsKey(it.key)) d.line("Edited here. wingman_settings.json says " + display(file.get(it.key)) + "; Delete goes back to that.", Panel.WARN);
            }
            if (saveFailed) d.callout("Could not save: these settings last until the game is closed. See starsector.log.", Panel.BAD);
            d.buttons(Panel.Doc.button("DONE", 1, Panel.GOOD), rows.isEmpty() ? null : Panel.Doc.button("BACK TO DEFAULT", 211, Panel.WARN));
            d.keys("Up/Down: pick     Left/Right: change     Delete: default     Tab: next page     Esc: done");
            return d;
        }

        private static String display(String v) {
            if (v == null) return "?";
            return "true".equals(v) ? "on" : "false".equals(v) ? "off" : v.isEmpty() ? "nothing" : v;
        }
    }
}
