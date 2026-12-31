package wingman;

import java.awt.Color;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.input.InputEventAPI;

import wingman.net.ClientLink;
import wingman.net.Conn;
import wingman.net.HostSession;
import wingman.net.Lobby;
import wingman.net.Msg;
import wingman.net.RefitData;
import wingman.net.RefitResult;
import wingman.net.Roster;

/**
 * The co-op lobby over the host's map (see MapScreen): the same screen as on the title screen (LobbyScreen), so a
 * joiner picks and refits a ship, chats, levels up their officer and reads the last battle without leaving the map.
 * What the title screen has and this doesn't: the settings, the how-to pages, and the game's own refit screen.
 */
final class MapLobby {
    boolean open;
    private final LobbyScreen screen = new LobbyScreen();
    private Roster roster;
    private String players = "", note = "";
    private Color noteColor = Panel.DIM;
    private int at;
    /** The ship on the refit page ("" none), the one last sent, and what the host said of it. */
    private String refitMember = "", sentMember = "";
    private RefitData refitData;
    private int lastRow = -1;
    private long lastRowAt;
    /** Enter, or its button: into the host's battle now. MapScreen takes it. */
    boolean join;

    private static String me(WingmanConfig cfg) { return HostSession.cleanName(cfg == null ? "" : cfg.playerName); }

    private void note(String text, Color c) { note = text; noteColor = c; }

    private static Conn conn() {
        ClientLink l = ClientLink.get();
        return l.getState() == ClientLink.State.CONNECTED ? l.getConn() : null;
    }

    private boolean send(byte type, byte[] data) {
        Conn c = conn();
        if (c == null) { note("Not connected.", Panel.BAD); return false; }
        c.send(type, data);
        return true;
    }

    void show(int page) {
        if (screen.isBroken()) return;
        open = true;
        if (page != LobbyScreen.REFIT) closeRefit(null);
        screen.page = page;
    }

    void close() {
        closeRefit(null);
        ChatBox.joiner.typing = false;
        open = false;
        note("", Panel.DIM);
    }

    /** Each frame on the map: the report of a battle just over is shown by itself, and what was chosen goes out. */
    void step() {
        if (AfterAction.unseen) {
            AfterAction.unseen = false;
            show(LobbyScreen.REPORT);
        }
        Conn c = conn();
        if (c == null) return;
        for (byte[] w : WishView.takeOutgoing()) c.send(Msg.WISH, w);
        for (String s : OfficerChoice.takeOutgoing()) c.send(Msg.OFFICER_PICK, Msg.utf(s));
    }

    // ---- what the host says ----

    void onRoster(Roster r, WingmanConfig cfg) {
        if (roster == null) { Roster.Member mine = r.pickOf(me(cfg)); if (mine != null) at = r.members.indexOf(mine); }
        roster = r;
        List<String> names = new ArrayList<String>();
        for (Roster.Player p : r.players) names.add(p.name);
        players = WingmanTitlePlugin.inThisGame(r.hostName, names);
        if (refitMember.isEmpty()) return;
        Roster.Member mine = r.pickOf(me(cfg));
        if (r.hostState == 1) closeRefit("The host went into a battle, so the refit screen closed. Your plan is kept.");
        else if (mine == null || !mine.id.equals(refitMember)) closeRefit("Your pick changed, so the refit screen closed. Your plan for that ship is kept.");
    }

    void onBattle() { closeRefit("The host went into a battle, so the refit screen closed. Your plan is kept."); }

    /** The messages only the lobby reads. False: not one of them. One that doesn't read is skipped. */
    boolean message(Conn c, Conn.Packet p) {
        try {
            if (p.type == Msg.NOTICE) {
                note(Msg.readUtf(p.data), Panel.WARN);
                if (note.startsWith("Can't refit")) closeRefit(note);
            } else if (p.type == Msg.LOBBY) {
                Lobby l = Lobby.decode(p.data);
                List<String> names = new ArrayList<String>();
                for (Lobby.Entry e : l.players) names.add(e.name);
                players = WingmanTitlePlugin.inThisGame(l.hostName, names);
            } else if (p.type == Msg.REFIT_DATA) {
                RefitData d = RefitData.decode(p.data);
                if (d.memberId.equals(refitMember)) refitData = d;
            } else if (p.type == Msg.REFIT_RESULT) {
                RefitResult r = RefitResult.decode(p.data);
                screen.refit.onResult(r);
                boolean done = r.status == RefitResult.ACCEPTED;
                if (done && !sentMember.isEmpty()) Drafts.forget(sentMember);
                Global.getLogger(MapLobby.class).info("Wingman: the host on our refit: " + r.text.replace('\n', ' '));
                if ((done || r.status == RefitResult.GROUPS_SET) && !refitMember.isEmpty()) { // the ship changed: asked for afresh
                    refitData = null;
                    c.send(Msg.REFIT_ASK, Msg.utf(refitMember));
                }
                if (refitMember.isEmpty() || done) note(r.text.replace('\n', ' '), done || r.status == RefitResult.RECEIVED ? Panel.GOOD : Panel.WARN);
            } else return false;
        } catch (IOException e) { /* the next one replaces it */ }
        return true;
    }

    // ---- choosing ----

    private void pick(WingmanConfig cfg) {
        int n = roster == null ? 0 : roster.members.size();
        if (n == 0) return;
        Roster.Member m = roster.members.get(Math.max(0, Math.min(n - 1, at)));
        if ((m.flags & Roster.FLAGSHIP) != 0) note("That is the host's flagship.", Panel.WARN);
        else if ((m.flags & Roster.MOTHBALLED) != 0) note("That ship is mothballed.", Panel.WARN);
        else if ((m.flags & Roster.CANT_FLY) != 0) note("Can't pick that ship: " + m.note + ".", Panel.WARN);
        else if (!m.pickedBy.isEmpty() && !m.pickedBy.equalsIgnoreCase(me(cfg))) note(m.pickedBy + " has picked that one.", Panel.WARN);
        else sendPick(m.id);
    }

    private void sendPick(String id) {
        if (send(Msg.PICK, Msg.utf(id))) note(id.isEmpty() ? "No ship picked: you will choose one in the battle." : "Asked the host for it...", Panel.DIM);
    }

    private void openRefit(WingmanConfig cfg, boolean battle) {
        Roster.Member mine = roster == null ? null : roster.pickOf(me(cfg));
        if (roster == null) { note("The host's fleet isn't here yet.", Panel.WARN); return; }
        if (battle || roster.hostState == 1) { note("Refitting waits until the host's battle is over.", Panel.WARN); return; }
        if (mine == null) { note("Pick a ship first: you can refit the ship you picked.", Panel.WARN); return; }
        if ((mine.flags & (Roster.FLAGSHIP | Roster.MOTHBALLED)) != 0) { note("That ship can't be refitted.", Panel.WARN); return; }
        if (!send(Msg.REFIT_ASK, Msg.utf(mine.id))) return;
        refitMember = mine.id;
        refitData = null;
        screen.page = LobbyScreen.REFIT;
        note("", Panel.DIM);
    }

    private void refit(int action) {
        if (action == RefitScreen.GAME_REFIT) {
            screen.refit.say("The game's own refit screen opens from the title screen only. Your plan here is kept if you leave the map for it.", Panel.WARN);
        } else if (action == RefitScreen.GROUPS_NOW) {
            if (conn() == null) note("Not connected.", Panel.BAD); else send(Msg.REFIT_REQUEST, screen.refit.groupsNow().encode());
        } else if (action == RefitScreen.CLOSE) closeRefit(null);
        else if (action == RefitScreen.SEND) {
            if (conn() == null) { note("Not connected.", Panel.BAD); return; }
            if (send(Msg.REFIT_REQUEST, screen.refit.request().encode())) sentMember = refitMember;
        }
    }

    private void closeRefit(String why) {
        if (screen.page == LobbyScreen.REFIT) screen.page = LobbyScreen.FLEET;
        if (refitMember.isEmpty()) return;
        screen.refit.saveDraft();
        refitMember = "";
        refitData = null;
        Conn c = conn();
        if (c != null) c.send(Msg.REFIT_ASK, Msg.utf(""));
        if (why != null) note(why, Panel.WARN);
    }

    private void skill(int i) {
        if (i >= 0) { OfficerChoice.chosen = i; return; }
        int c = OfficerChoice.chosen;
        if (c < 0 || c >= OfficerChoice.skills.size()) return;
        String officer = OfficerChoice.officer, skill = OfficerChoice.skills.get(c);
        if (OfficerChoice.pick(c)) note("Sent to the host: " + OfficerChoice.name(skill) + " for " + officer + ".", Panel.GOOD);
    }

    // ---- keys and clicks ----

    /** Everything while it is open is the lobby's: nothing reaches the map under it. */
    void input(InputEventAPI e, WingmanConfig cfg, boolean battle) {
        if (e.isMouseScrollEvent()) {
            float mx = Style.mx(), my = Style.my();
            int v = e.getEventValue(), n = roster == null ? 0 : roster.members.size();
            if (screen.page == LobbyScreen.REFIT) screen.refit.scroll(mx, my, v);
            else if (screen.page == LobbyScreen.FLEET) {
                if (n > 0 && in(screen.listBox)) at = Math.max(0, Math.min(n - 1, at + (v > 0 ? -1 : 1)));
                else if (!ChatBox.joiner.wheel(mx, my, v) && in(screen.playersBox)) screen.playersScroll = Math.max(0, screen.playersScroll + (v > 0 ? -2 : 2));
            }
        } else if (e.isKeyDownEvent()) {
            int k = e.getEventValue();
            char ch = e.getEventChar();
            boolean ctrl = e.isCtrlDown(), shift = e.isShiftDown(), alt = e.isAltDown();
            if (screen.page == LobbyScreen.REFIT || !ChatBox.joiner.key(k, ch, ctrl, shift, alt)) key(k, ch, ctrl, shift, cfg, battle);
        }
    }

    private static boolean in(float[] b) { return b != null && LobbyScreen.inside(b[0], b[1], b[2], b[3]); }

    private void key(int key, char ch, boolean ctrl, boolean shift, WingmanConfig cfg, boolean battle) {
        if (screen.page == LobbyScreen.REFIT) { refit(screen.refit.key(key, ch, ctrl, shift)); return; }
        int n = roster == null ? 0 : roster.members.size();
        if (key >= 2 && key <= 9 && OfficerChoice.pending() && key - 2 < OfficerChoice.skills.size()) skill(OfficerChoice.chosen == key - 2 ? -1 : key - 2);
        else if (key == 1 || key == 50 || key == 38) close();                       // Esc, M, L: back to the map
        else if (key == 19) openRefit(cfg, battle);                                 // R
        else if (key == 15) screen.page = screen.page == LobbyScreen.FLEET ? LobbyScreen.REPORT : LobbyScreen.FLEET; // Tab
        else if (n > 0 && key == 200) at = (at + n - 1) % n;
        else if (n > 0 && key == 208) at = (at + 1) % n;
        else if (key == 201) at = Math.max(0, at - screen.rows);
        else if (key == 209) at = Math.min(Math.max(0, n - 1), at + screen.rows);
        else if (key == 211 && roster != null) sendPick("");
        else if (Panel.isEnter(key) && battle) join = true;
        else if (key == 33 || Panel.isEnter(key)) pick(cfg);
    }

    private void click(float[] h, WingmanConfig cfg, boolean battle) {
        Widgets.click();
        int kind = (int) h[4], value = (int) h[5];
        if (kind == LobbyScreen.ROW) {
            long now = System.currentTimeMillis();
            boolean twice = value == lastRow && now - lastRowAt < 450;
            lastRow = value;
            lastRowAt = now;
            at = value;
            if (twice) pick(cfg);
        } else if (kind == LobbyScreen.SKILL) skill(value);
        else if (kind == LobbyScreen.TAB) {
            if (value == screen.page) return;
            if (screen.page == LobbyScreen.REFIT) closeRefit(null);
            if (value == LobbyScreen.REFIT) openRefit(cfg, battle); else screen.page = value;
        } else key(value, (char) 0, h[6] > 0f, false, cfg, battle);
    }

    /** Draws it, and reads a click on what was drawn last frame. */
    void draw(boolean click, String hostLine, Color hostColor, WingmanConfig cfg, boolean battle) {
        if (screen.isBroken()) { close(); return; }
        float mx = Style.mx(), my = Style.my();
        if (click) {
            String chat = screen.page == LobbyScreen.REFIT ? null : ChatBox.joiner.at(mx, my);
            float[] h = chat != null ? null : screen.hitAt(mx, my), b = screen.refitButton;
            if (chat != null) ChatBox.joiner.click(chat);
            else {
                ChatBox.joiner.typing = false;
                if (h != null) click(h, cfg, battle);
                else if (screen.page == LobbyScreen.FLEET && in(b)) openRefit(cfg, battle);
                else if (screen.page == LobbyScreen.REFIT) refit(screen.refit.click(mx, my));
            }
            if (!open) return;
        }
        int n = roster == null ? 0 : roster.members.size();
        at = Math.max(0, Math.min(Math.max(0, n - 1), at));
        LobbyScreen.View v = new LobbyScreen.View();
        v.onMap = true;
        v.roster = roster;
        v.me = me(cfg);
        v.at = at;
        v.hostInBattle = battle;
        v.hostLine = hostLine;
        v.hostColor = hostColor;
        v.players = players.isEmpty() ? "" : "In this game: " + players;
        v.note = note;
        v.noteColor = noteColor;
        v.map = "BACK TO THE MAP";
        v.refitMarket = roster == null ? "" : roster.refitMarket;
        v.refitOpen = !refitMember.isEmpty();
        v.refitData = refitData;
        screen.render(v);
    }
}
