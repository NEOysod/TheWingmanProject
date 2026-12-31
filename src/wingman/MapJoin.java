package wingman;

import java.awt.Color;
import java.util.List;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CustomUIPanelPlugin;
import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.api.ui.CustomPanelAPI;
import com.fs.starfarer.api.ui.PositionAPI;
import com.fs.starfarer.api.ui.UIPanelAPI;
import com.fs.starfarer.title.TitleScreenState;
import com.fs.state.AppDriver;

import wingman.net.ClientLink;
import wingman.net.Conn;
import wingman.net.MapShare;
import wingman.net.Msg;

/**
 * The joiner's way onto the host's map and off it again: agreeing to this host, asking, waiting, and opening the copy
 * from the title screen (MapCopy), or dropping it on coming back. While the map is open MapScreen takes over. Static:
 * the game makes a new title plugin each time the title screen loads.
 */
final class MapJoin {
    private MapJoin() {}

    /** The window asking whether this host is trusted is up. */
    static boolean agreeing;
    /** We have asked for the map and it isn't here yet. */
    static boolean asking;
    static String note = "";
    static Color noteColor = Panel.DIM;

    private static byte[] ready;
    private static long full;
    private static String packId = "";
    private static double seconds = -1;

    static void say(String text, Color c) { note = text; noteColor = c; }

    // ---- trust: once for each host, on this PC ----

    /** A mark for this host that shows neither its address nor its name. */
    private static String hostKey(WingmanConfig cfg, String hostName) {
        String s = cfg.hostAddress.trim().toLowerCase() + ":" + cfg.port + "|" + hostName;
        long h = 1125899906842597L;
        for (int i = 0; i < s.length(); i++) h = 31 * h + s.charAt(i);
        return "map.ok." + Long.toHexString(h);
    }

    static boolean agreed(WingmanConfig cfg, String hostName) { return UiState.get(hostKey(cfg, hostName), false); }

    /** SEE THE MAP pressed: ask the player about this host the first time, else ask the host for it. */
    static void press(WingmanConfig cfg, String hostName) {
        if (asking) { cancel(); say("Stopped waiting for the map.", Panel.DIM); return; }
        String no = MapCopy.problem();
        if (!no.isEmpty()) { say("The host's map can't be opened here: " + no + ".", Panel.WARN); return; }
        if (!agreed(cfg, hostName)) { agreeing = true; return; }
        ask();
    }

    static void agree(WingmanConfig cfg, String hostName) {
        agreeing = false;
        UiState.set(hostKey(cfg, hostName), true);
        ask();
    }

    static Panel.Doc agreeDoc(String hostName) {
        Panel.Doc d = new Panel.Doc("OPEN " + hostName.toUpperCase() + "'S MAP?");
        d.callout("Only say yes to someone you trust. Your game opens a copy of their campaign, as it would open a save file they sent you.", Panel.WARN);
        d.line("Wingman refuses anything in it that isn't from the game or from mods you have installed. That blocks the known ways to misuse a save, but it can't promise there are no others.", Panel.TEXT);
        d.line("The copy is never saved, and your own saves aren't touched. A mod that keeps files of its own outside the saves may still write them.", Panel.TEXT);
        d.line("You are asked once for each host.", Panel.DIM);
        d.buttons(Panel.Doc.button("I TRUST THEM: OPEN IT", 28, Panel.GOOD), Panel.Doc.button("NO", 1, Panel.BAD));
        d.keys("Enter: yes     Esc: no");
        return d;
    }

    // ---- asking ----

    /** Ask the host for its map (the first time, or afresh while a copy is open). */
    static void ask() {
        Conn c = ClientLink.get().getConn();
        if (c == null || ClientLink.get().getState() != ClientLink.State.CONNECTED) { say("Not connected.", Panel.BAD); return; }
        if (!ClientLink.get().verified()) { say(MapHost.NEEDS_PASSWORD, Panel.WARN); return; }
        ready = null;
        MapShare.incoming.begin();
        asking = true;
        c.send(Msg.MAP_JOIN, MapShare.join(MapShare.ASK, ""));
        say("Asking the host for their map...", Panel.DIM);
    }

    static void tell(int word, String why) {
        Conn c = ClientLink.get().getConn();
        if (c != null && ClientLink.get().getState() == ClientLink.State.CONNECTED) c.send(Msg.MAP_JOIN, MapShare.join(word, why));
    }

    /** No longer wanted. The host hears it, and whether we still have an older copy open. */
    static void cancel() {
        boolean was = asking || ready != null;
        asking = false;
        ready = null;
        MapShare.incoming.clear();
        if (was) tell(MapCopy.isCopy() ? MapShare.NEVERMIND : MapShare.STOP, "");
    }

    /** Follow what arrives. True when a whole map is here and can be opened. */
    static boolean follow() {
        if (ready != null) return true;
        if (!asking) return false;
        MapShare.Offer o = MapShare.incoming.offer();
        if (o == null) return false;
        if (o.status == MapShare.NO) {
            asking = false;
            MapShare.incoming.clear();
            say(o.text.isEmpty() ? "The host can't share their map now." : o.text, Panel.WARN);
        } else if (o.status == MapShare.WAIT) {
            say(o.text, Panel.DIM);
        } else {
            String no = MapCopy.tooBig(o.full);
            if (no != null) { cancel(); tell(MapShare.FAILED, "not enough free memory"); say(no, Panel.WARN); return false; }
            byte[] whole = MapShare.incoming.takeWhole();
            if (whole == null) { say("The host's map is coming: " + MapShare.incoming.percent() + "% of " + mb(o.packed) + ".", Panel.DIM); return false; }
            if (!ClientLink.get().verified()) { cancel(); say(MapHost.NEEDS_PASSWORD, Panel.WARN); return false; }
            ready = whole;
            full = o.full;
            packId = String.valueOf(o.id);
            seconds = o.seconds;
            asking = false;
            MapShare.incoming.clear();
            say("The host's map is here. Opening it...", Panel.GOOD);
            return true;
        }
        return false;
    }

    private static String mb(int bytes) { return bytes < 1048576 ? Math.max(1, bytes / 1024) + " KB" : Math.round(bytes / 104857.6f) / 10f + " MB"; }

    // ---- the title screen ----

    /** The copy is opening: the title screen is fading out into it, and must start nothing else. */
    static boolean opening() { return MapCopy.isCopy() && !MapCopy.shown; }

    /**
     * Each frame on the title screen. True: the title screen should do nothing else this frame.
     * @param battleFirst the host is in a battle (or we are about to join one): that comes before any map.
     */
    static boolean title(boolean connected, boolean battleFirst) {
        if (opening()) return true;
        if (MapScreen.inBattle) { // out of a battle by the game's own Exit: not taken back in, and the lobby hears of it afresh
            MapScreen.inBattle = false;
            cancel();
            tell(MapShare.STOP, "");
            if (connected) {
                WingmanTitlePlugin.leftOnPurpose = true;
                ClientLink.get().getConn().send(Msg.SYNC_REQ, Msg.EMPTY);
            }
            say("You left the battle and the host's map.", Panel.DIM);
        }
        if (MapCopy.isCopy() && !dropFailed) { panel(false); return true; } // back from the map: the copy goes first
        if (!connected) {
            if (asking || ready != null) { asking = false; ready = null; MapShare.incoming.clear(); say("", Panel.DIM); }
            agreeing = false;
            return false;
        }
        String over = MapShare.incoming.takeEnded();
        if (over != null && asking) { cancel(); say(over.isEmpty() ? "The host can't share their map now." : over, Panel.WARN); }
        if (follow() && !battleFirst) { panel(true); return true; }
        return false;
    }

    /** The copy would not go (it stays guarded against saving until another campaign is loaded); the lobby carries on. */
    private static boolean dropFailed;
    private static Starter starter;
    private static long starterAt;

    /**
     * Opening or dropping a campaign empties the title screen's background battle, so it can't happen inside that
     * battle's update, which is where the title plugin runs (the game then crashes on it). An invisible panel added to
     * the title screen does it instead, from where the game's own New Game window does.
     */
    private static void panel(boolean open) {
        long now = System.currentTimeMillis();
        if (starter != null && now - starterAt < 3000) return; // (a title screen loaded afresh loses its panels: tried again)
        starterAt = now;
        try {
            if (starter != null) starter.done = true;
            UIPanelAPI screen = (UIPanelAPI) (Object) ((TitleScreenState) AppDriver.getInstance().getCurrentState()).getScreenPanel();
            Starter s = new Starter(open, screen);
            s.panel = Global.getSettings().createCustom(1f, 1f, s);
            starter = s;
            screen.addComponent(s.panel).inBL(0f, 0f);
        } catch (Throwable t) {
            Global.getLogger(MapJoin.class).error("Wingman map: the title screen would not take our panel", t);
            if (open) failed("the title screen isn't as expected");
        }
    }

    private static void failed(String why) {
        ready = null;
        MapShare.incoming.clear();
        tell(MapShare.FAILED, why);
        say("The host's map could not be opened: " + why + ". You are still in their game.", Panel.WARN);
        saves();
    }

    /** The map is gone: the player's own saves, and Continue, are as they were, or they hear what isn't. */
    private static void saves() {
        String s = SaveWatch.check();
        if (!s.isEmpty()) say((note.isEmpty() ? "" : note + " ") + s, Panel.WARN);
    }

    private static final class Starter implements CustomUIPanelPlugin {
        private final boolean open;
        private final UIPanelAPI screen;
        CustomPanelAPI panel;
        boolean done;

        Starter(boolean open, UIPanelAPI screen) { this.open = open; this.screen = screen; }

        private void go() {
            if (done) return;
            done = true;
            screen.removeComponent(panel);
            starter = null;
            try {
                if (!open) { MapCopy.drop(); if (ready == null) saves(); return; } // (a fresh copy follows: compared after that one)
                byte[] b = ready;
                ready = null;
                if (b == null) return;
                String why = MapCopy.open(b, full, packId, seconds);
                if (why != null) failed(why); else say("", Panel.DIM);
            } catch (Throwable t) {
                Global.getLogger(MapJoin.class).error("Wingman map: " + (open ? "opening" : "leaving") + " the host's map failed", t);
                if (open) failed("the game's parts aren't as expected"); else dropFailed = true;
            }
        }

        public void advance(float amount) { go(); }
        public void processInput(List<InputEventAPI> events) { go(); }
        public void positionChanged(PositionAPI p) {}
        public void renderBelow(float a) {}
        public void render(float a) {}
        public void buttonPressed(Object id) {}
    }
}
