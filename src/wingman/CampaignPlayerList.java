package wingman;

import java.awt.Color;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.listeners.CampaignInputListener;
import com.fs.starfarer.api.campaign.listeners.CampaignUIRenderingListener;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.combat.ViewportAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.input.InputEventAPI;

import wingman.api.WingmanAPI;
import wingman.net.HostSession;

/**
 * The CO-OP panel on the campaign map (host setting playerList), top right: who is connected, in their colour, the
 * ship each picked, their linked officer and how their refits are taken. A click on a friend opens their row: the
 * officer (ASSIGN or CHANGE opens the officer links page on them), their refits (LOOK ONLY, ASK ME, TRUST) and any
 * refit of theirs waiting (REVIEW). REFITS in the header opens the friend refit page, SETTINGS the settings page; at
 * its foot OFFICER LINKS and WISH LISTS open those pages (their own corner buttons stay away while this shows).
 * Under it, the chat (ChatBox.host). The two minimize apart, each to a small tab in the corner (CO-OP and a count, CHAT
 * and what is new); both minimized, the tabs share one line with REFITS and WISH LISTS when those have something. The
 * key "coopPanel" tucks both away and brings them back. How they were left is remembered on this PC (UiState).
 * Shown only while friends are connected and nothing (a dialog, a fleet or cargo screen) is open over the map.
 * Registered on each game load as a transient listener: nothing of it goes into the save.
 */
final class CampaignPlayerList implements CampaignUIRenderingListener, CampaignInputListener {
    private static final float W = 440f;
    /** How far down the friends the list is scrolled (the first friend shown); the host's own row stays on top. */
    private int scroll;
    static final String[] PERMS = { "Look only", "Ask me", "Trust" };
    private static final String[] PERM_HELP = {
        "They can plan refits here, but not send them.",
        "Each refit waits for you to accept it.",
        "Done as they arrive (every check still runs), until they reconnect." };
    private WingmanConfig cfg;
    private long cfgAt;
    private int failures;
    private boolean broken;
    /** The friend whose row is open (their slot), 0 none. */
    private int openSlot;
    /** The player list is minimized to its tab (remembered on this PC). */
    static boolean listMin = UiState.get("coop.list.min", false);
    /** What was minimized before the key tucked everything away (list, chat), to bring back; null if not tucked. */
    private static boolean[] beforeTuck;
    static final float TAB_H = 28f;
    private final Widgets.Hits hits = new Widgets.Hits();

    static void install() {
        try {
            Global.getSector().getListenerManager().addListener(new CampaignPlayerList(), true);
        } catch (Throwable t) {
            Global.getLogger(CampaignPlayerList.class).warn("Wingman: the player list can't be shown on the campaign map", t);
        }
    }

    /** When the panel was last drawn (ms): the friend refit button stays away while it shows (it has REFITS). */
    static volatile long shownAt;

    static boolean showing() { return System.currentTimeMillis() - shownAt < 250; }

    public void renderInUICoordsBelowUI(ViewportAPI viewport) {}
    public void renderInUICoordsAboveUIAndTooltips(ViewportAPI viewport) {}

    public void renderInUICoordsAboveUIBelowTooltips(ViewportAPI viewport) {
        boolean pushed = Style.push();
        try { renderScaled(viewport); } finally { Style.pop(pushed); }
    }

    private void renderScaled(ViewportAPI viewport) {
        bottom = Float.MAX_VALUE; // until it is drawn this frame
        settingsButton = null;
        if (broken || Global.getCurrentState() != GameState.CAMPAIGN || CampaignSettings.isOpen() || FriendRefitPanel.isOpen() || OfficerLinkPanel.isOpen() || WishListPanel.isOpen()) { hits.clear(); return; }
        try {
            long now = System.currentTimeMillis();
            if (cfg == null || now - cfgAt > 5000) { cfg = WingmanConfig.load(); cfgAt = now; }
            HostSession s = HostSession.active();
            // (Shown while hosting even before anyone has come: it holds the join code, see codeFoot.)
            if (!cfg.playerList || s == null) { hits.clear(); return; }
            CampaignUIAPI ui = Global.getSector().getCampaignUI();
            if (ui == null || ui.isShowingDialog() || ui.getCurrentCoreTab() != null) { hits.clear(); return; } // only over the map itself
            if (ChatBox.host.sender == null) ChatBox.host.sender = new ChatBox.Sender() {
                public boolean send(String text) {
                    HostSession hs = HostSession.active();
                    if (hs == null) return false;
                    hs.chat(1, cfg.playerName, text);
                    return true;
                }
            };
            clicks();
            draw(rows(s, now), FriendRefit.pending.size());
            KeyHelp.draw("CO-OP panel");
            shownAt = now;
            failures = 0;
        } catch (Throwable t) {
            Style.forget();
            hits.clear();
            if (++failures >= 60) {
                broken = true;
                Global.getLogger(CampaignPlayerList.class).error("Wingman: the player list keeps failing to draw on the campaign map and is switched off", t);
            }
        }
    }

    // ---- clicks: on the panel they do what it shows, and none goes through to the map ----

    public int getListenerInputPriority() { return 95; }

    public void processCampaignInputPreCore(List<InputEventAPI> events) {
        if (broken || events == null || hits.empty() || !showing()) return;
        try {
            float scale = Style.eventScale();
            for (InputEventAPI e : events) {
                if (e.isConsumed()) continue;
                if (e.isKeyboardEvent()) { // the chat: while typing every key is its own; otherwise only its key
                    boolean down = e.isKeyDownEvent(), ctrl = e.isCtrlDown(), shift = e.isShiftDown(), alt = e.isAltDown();
                    int key = e.getEventValue();
                    char ch = e.getEventChar();
                    if (KeyHelp.isOpen("CO-OP panel") && down && (key == 1 || key == 59)) { KeyHelp.close(); e.consume(); continue; }
                    if (ChatBox.host.typing) { e.consume(); if (down) ChatBox.host.key(key, ch, ctrl, shift, alt); continue; }
                    if (!down || Pages.anyOpen()) continue;
                    if (Keys.is("coopPanel", key, ctrl, shift, alt)) { tuck(); e.consume(); continue; }
                    if (Keys.is("chat", key, ctrl, shift, alt)) { ChatBox.host.startTyping(); beforeTuck = null; e.consume(); continue; } // (a minimized chat opens)
                    continue;
                }
                if (!e.isMouseEvent() || e.isMouseMoveEvent()) continue;
                float mx = e.getX() / scale, my = e.getY() / scale;
                if (ChatBox.host.at(mx, my) != null) { // (clicks are read while drawing; the wheel goes back through the lines)
                    if (e.isMouseScrollEvent()) ChatBox.host.wheel(mx, my, e.getEventValue());
                    e.consume();
                    continue;
                }
                String id = hits.at(mx, my);
                if (id == null || id.equals("settings")) continue; // (the settings page takes its own button)
                if (e.isMouseScrollEvent()) { scroll = Math.max(0, scroll + (e.getEventValue() > 0 ? -1 : 1)); e.consume(); continue; }
                e.consume(); // (clicks are read while drawing: see clicks())
            }
        } catch (Throwable t) {
            Global.getLogger(CampaignPlayerList.class).warn("Wingman: a click on the CO-OP panel failed", t);
        }
    }

    private boolean wasDown = true;

    /** A click on the panel, read while drawing from the mouse button itself (against what was drawn last frame). */
    private void clicks() {
        boolean down;
        try { down = org.lwjgl.input.Mouse.isButtonDown(0); } catch (Throwable t) { down = false; }
        boolean press = down && !wasDown;
        wasDown = down;
        if (!press || hits.empty()) return;
        String chat = ChatBox.host.at(Style.mx(), Style.my());
        if (chat != null) { ChatBox.host.click(chat); return; }
        ChatBox.host.typing = false; // a click anywhere else: done typing
        if (KeyHelp.isOpen("CO-OP panel")) { KeyHelp.close(); return; }
        String id = hits.at(Style.mx(), Style.my());
        if (id != null && !id.isEmpty() && !id.equals("settings")) act(id); // (the settings page takes its own button)
    }

    public void processCampaignInputPreFleetControl(List<InputEventAPI> events) {}
    public void processCampaignInputPostCore(List<InputEventAPI> events) {}

    private void act(String id) {
        Widgets.click();
        String[] p = id.split(":", 3);
        HostSession.Player pl = p.length > 1 ? bySlot(p[1]) : null;
        if (p[0].equals("up")) scroll = Math.max(0, scroll - 3);
        else if (p[0].equals("down")) scroll += 3;
        else if (p[0].equals("row")) {
            int slot = Integer.parseInt(p[1]);
            openSlot = openSlot == slot ? 0 : slot;
        } else if (p[0].equals("links")) {
            HostSession.Player open = bySlot(String.valueOf(openSlot));
            if (open != null) OfficerLinkPanel.openFor(open.name);
            else OfficerLinkPanel.open();
        } else if (p[0].equals("min")) {
            setListMin(true);
        } else if (p[0].equals("list")) {
            setListMin(false);
        } else if (p[0].equals("chat")) {
            ChatBox.host.setOpen(true);
            beforeTuck = null;
        } else if (p[0].equals("wish")) {
            WishListPanel.openPage();
        } else if (p[0].equals("keys")) {
            KeyHelp.toggle("CO-OP panel");
        } else if (p[0].equals("refits")) {
            FriendRefitPanel.openFor(null);
        } else if (p[0].equals("officer") && pl != null) {
            OfficerLinkPanel.openFor(pl.name);
        } else if (p[0].equals("review") && pl != null) {
            FriendRefitPanel.openFor(pl.name);
        } else if (p[0].equals("perm") && pl != null && p.length > 2) {
            setPermission(pl, Integer.parseInt(p[2]));
        } else if (p[0].equals("copycode")) {
            copyCode(false, true);
        } else if (p[0].equals("newcode")) {
            long since = System.currentTimeMillis() - newCodeAskedAt;
            HostSession s = HostSession.active();
            if (s == null) codeNote("Not hosting.", Panel.WARN);
            else if (since > NEW_CODE_ASK_MS) {
                newCodeAskedAt = System.currentTimeMillis();
                codeNote("Click again for a new code: the old one stops working.", Panel.WARN);
            } else if (since > 400) { // (a double click is not a yes)
                newCodeAskedAt = 0;
                boolean saved = CodeSecret.renew();
                s.setCodeSecret(CodeSecret.get());
                copyCode(true, saved);
            }
        } else if (p[0].equals("letin")) {
            HostSession s = HostSession.active();
            String text = Clip.paste();
            String why = s == null ? "Not hosting." : text.isEmpty() ? "Copy your friend's code first (they press COPY MY CODE), then click here." : s.letIn(text);
            Global.getLogger(CampaignPlayerList.class).info("Wingman: LET IN BY CODE: " + (text.isEmpty() ? "clipboard empty" : wingman.net.JoinCode.kinds(text)) + (why == null ? "; sending to it for 3 minutes" : "; " + why));
            if (why == null) codeNote("Letting your friend in: they connect within seconds (this keeps trying for 3 minutes).", Panel.GOOD);
            else codeNote(why, Panel.WARN);
        }
        builtAt = 0; // shown as it now is
    }

    /** This host's code onto the clipboard. fresh: NEW CODE has just made it; saved: and it will outlive this game. */
    private static void copyCode(boolean fresh, boolean saved) {
        HostSession s = HostSession.active();
        String code = s == null ? null : s.joinCode();
        Global.getLogger(CampaignPlayerList.class).info("Wingman: " + (fresh ? "NEW CODE" : "COPY JOIN CODE") + ": " + (code == null ? "no code yet (no IPv6 here, no STUN answer yet)" : wingman.net.JoinCode.kinds(code)) + (saved ? "" : " (not saved)"));
        String old = fresh ? "Old codes are off. " : "";
        if (code == null) { codeNote(old + "No code yet: this PC has no IPv6 and no STUN server has answered (yet).", Panel.WARN); return; }
        String where = Clip.copy(code);
        if (where != null) codeNote(old + "Couldn't use the clipboard: written to " + where + ".", Panel.WARN);
        else if (!fresh) codeNote("Copied. Friends paste it where the host address goes.", Panel.GOOD);
        else if (saved) codeNote("New code copied, the old one is off. Players here stay.", Panel.GOOD);
        else codeNote("New code copied, but not saved: only good until you quit.", Panel.WARN);
    }

    /** When NEW CODE was clicked the first time; a second click within this long does it. */
    private static long newCodeAskedAt;
    private static final long NEW_CODE_ASK_MS = 6000;

    private static void setListMin(boolean min) {
        listMin = min;
        beforeTuck = null;
        UiState.set("coop.list.min", min);
    }

    /** The key "coopPanel": everything to tabs, or (already so) back as it was before. */
    private static void tuck() {
        Widgets.click();
        boolean chatMin = !ChatBox.host.open;
        if (listMin && chatMin) {
            boolean[] b = beforeTuck;
            boolean list = b != null ? b[0] : false, chat = b != null ? b[1] : false;
            if (list && chat) { list = false; chat = false; } // (they were both tabs already: open both)
            listMin = list;
            UiState.set("coop.list.min", list);
            ChatBox.host.setOpen(!chat);
            beforeTuck = null;
        } else {
            boolean[] b = { listMin, chatMin };
            listMin = true;
            UiState.set("coop.list.min", true);
            ChatBox.host.setOpen(false);
            beforeTuck = b;
        }
    }

    private static HostSession.Player bySlot(String slot) {
        HostSession s = HostSession.active();
        if (s == null) return null;
        for (HostSession.Player p : s.getPlayers()) if (String.valueOf(p.slot).equals(slot)) return p;
        return null;
    }

    /** How a friend's refits are taken: 0 look only, 1 ask, 2 trust. */
    static int permission(HostSession.Player p) { return p.refitsLookOnly ? 0 : p.trustedRefits ? 2 : 1; }

    static void setPermission(HostSession.Player p, int k) {
        p.refitsLookOnly = k == 0;
        p.trustedRefits = k == 2;
        String text = k == 0 ? p.name + "'s refits: look only. They can plan them but not send them."
                : k == 2 ? "You trust " + p.name + "'s refits: done as they arrive (checks still run), until they reconnect."
                : p.name + "'s refits wait for your yes.";
        CampaignLobby.say("Co-op: " + text);
        FriendRefit.permissionChanged(p);
    }

    // ---- what it says: one row per player, read once a second ----

    static final class Row {
        int slot;
        String name = "", ship = "";
        boolean quiet, host;
        /** Round trip to us (ms), -1 unknown. */
        int ping = -1;
        /** Their linked officer ("" none), its portrait, level and personality. */
        String officer = "", portrait = "", officerNote = "";
        /** 0 look only, 1 ask, 2 trust. */
        int permission = 1;
        /** Their refit waiting ("" none). */
        String refitShip = "";
    }

    /** The SETTINGS button in the list's header as drawn ({x, y, w, h}), or null: CampaignSettings opens on a click. */
    static volatile float[] settingsButton;

    /** The bottom edge of the list as drawn this frame (screen units), for what goes under it; huge when not shown. */
    static volatile float bottom = Float.MAX_VALUE;

    private List<Row> list = new ArrayList<Row>();
    private long builtAt;

    private List<Row> rows(HostSession s, long now) {
        if (now - builtAt >= 1000) {
            builtAt = now;
            List<Row> l = new ArrayList<Row>();
            Row me = new Row();
            me.slot = 1; me.name = cfg.playerName + " (you)"; me.host = true; me.ship = "host";
            l.add(me);
            Map<String, String> ships = new HashMap<String, String>();
            for (FleetMemberAPI m : CampaignLobby.fleet()) ships.put(m.getId(), CampaignLobby.label(m));
            List<HostSession.Player> ps = new ArrayList<HostSession.Player>(s.getPlayers());
            Collections.sort(ps, new Comparator<HostSession.Player>() {
                public int compare(HostSession.Player a, HostSession.Player b) { return a.slot - b.slot; }
            });
            for (int i = 0; i < ps.size(); i++) {
                HostSession.Player p = ps.get(i);
                Row r = new Row();
                r.slot = p.slot;
                r.name = p.name;
                r.quiet = p.conn.idleMillis() > 1500;
                r.ping = p.conn.rttMs();
                String pick = WingmanAPI.reservedShip(p.name), ship = pick == null ? null : ships.get(pick);
                r.ship = ship == null ? "" : ship;
                PersonAPI o = OfficerLinks.officerOf(p.name);
                if (o != null) {
                    r.officer = o.getNameString();
                    r.portrait = o.getPortraitSprite();
                    String pers = "";
                    try { pers = o.getPersonalityAPI().getDisplayName().toLowerCase(); } catch (Throwable t) { /* none */ }
                    r.officerNote = "Level " + o.getStats().getLevel() + (pers.isEmpty() ? "" : ", " + pers) + "  -  captains the ship " + p.name + " picks";
                }
                r.permission = permission(p);
                FriendRefit.Pending pd = FriendRefit.pending.get(p.id);
                if (pd != null) r.refitShip = pd.ship;
                l.add(r);
            }
            list = l;
        }
        return list;
    }

    // ---- drawing: a window, top right ----

    private static final float ROW_H = 46f;

    private float openHeight(Row r) {
        String body = Style.body();
        float lh = Style.lineHeight(body), sh = Style.lineHeight(Style.SMALL_FONT);
        float h = 6f + sh + 5f + 44f + 12f;                       // OFFICER: the portrait row
        h += sh + 5f + 30f + 6f + lh + 10f;                       // THEIR REFITS: the toggles and a line
        if (!r.refitShip.isEmpty()) h += 36f + 8f;                // a refit waiting
        return h + 4f;
    }

    void draw(List<Row> rows, int waiting) {
        hits.clear();
        float sw = Style.sw(), sh = Style.sh(), right = sw - 10f, top = sh - 10f;
        boolean chatMin = !ChatBox.host.open;
        int unread = wingman.net.ChatLog.unread(), forSale = 0, wished = 0;
        try { forSale = WishList.availableHere(); wished = WishList.wishedCount(); } catch (Throwable t) { /* none */ }
        boolean pulse = (System.currentTimeMillis() / 600) % 2 == 0;
        float y;
        if (listMin) { // the player list as a tab; the chat's beside it if that is a tab too; what waits, beside them
            boolean quiet = false;
            for (Row r : rows) quiet |= r.quiet;
            float tx = Widgets.tab(right, top, TAB_H, "CO-OP", String.valueOf(rows.size()), quiet ? Panel.WARN : Style.DIM, false, hits, "list") - 6f;
            if (chatMin) tx = Widgets.tab(tx, top, TAB_H, "CHAT", unread > 0 ? String.valueOf(unread) : "", Panel.WARN, unread > 0, hits, "chat") - 6f;
            if (waiting > 0) tx = Widgets.tab(tx, top, TAB_H, "REFITS", String.valueOf(waiting), Panel.WARN, pulse, hits, "refits") - 6f;
            if (forSale > 0) tx = Widgets.tab(tx, top, TAB_H, "WISH LISTS", forSale + " here", Panel.GOOD, pulse, hits, "wish") - 6f;
            y = top - TAB_H;
            if (chatMin) { bottom = y; return; }
        } else {
            y = drawList(rows, waiting, wished, forSale, chatMin);
        }
        if (chatMin) { // the chat as a tab, under the list
            Widgets.tab(right, y - 6f, TAB_H, "CHAT", unread > 0 ? String.valueOf(unread) : "", Panel.WARN, unread > 0, hits, "chat");
            bottom = y - 6f - TAB_H;
        } else {
            bottom = ChatBox.host.draw(sw - W - 10f, y - 6f, W, Math.max(ChatBox.HEAD_H, y - 16f));
        }
    }

    /** The player list, opened: a window top right. Returns its bottom. */
    private float drawList(List<Row> rows, int waiting, int wished, int forSale, boolean chatMin) {
        String body = Style.body();
        float headH = Style.lineHeight(Style.SMALL_FONT) + 16f;
        float codeH = 30f + 8f + Style.lineHeight(Style.SMALL_FONT) + 6f; // the join code buttons and their line (codeFoot)
        float footH = 30f + 14f + Style.lineHeight(Style.SMALL_FONT) + 4f + codeH, moreH = 22f; // the OFFICER LINKS button, and a line under it
        float sw = Style.sw(), sh = Style.sh();
        // Room for friends: up to most of the screen's height; past that the list scrolls (the wheel, or the arrows).
        Row host = rows.isEmpty() ? null : rows.get(0);
        List<Row> friends = rows.size() > 1 ? rows.subList(1, rows.size()) : new ArrayList<Row>();
        float chatH = chatMin ? TAB_H + 6f : ChatBox.host.height(ChatBox.HEAD_H + ChatBox.LINES_H + ChatBox.INPUT_H + 12f) + 6f;
        float room = Math.max(ROW_H * 3f, Math.min(sh * 0.62f, sh - 30f - chatH) - headH - footH - ROW_H);
        float all = 0f;
        for (Row r : friends) all += height(r);
        boolean scrolls = all > room;
        if (!scrolls) scroll = 0;
        else {
            room -= 2f * moreH;
            scroll = Math.max(0, Math.min(scroll, friends.size() - 1));
            while (scroll > 0 && fits(friends, scroll - 1, friends.size() - 1, room)) scroll--; // no empty room at the end
            int open = -1; // an open row is kept in view
            for (int i = 0; i < friends.size(); i++) if (friends.get(i).slot == openSlot) open = i;
            if (open >= 0 && open < scroll) scroll = open;
            while (open >= 0 && scroll < open && !fits(friends, scroll, open, room)) scroll++;
        }
        boolean upLine = scrolls && scroll > 0; // (at the top, no line saying there is more above)
        if (scrolls && !upLine) room += moreH;
        int last = scroll - 1;
        float used = 0f;
        for (int i = scroll; i < friends.size(); i++) {
            if (used + height(friends.get(i)) > room + 0.5f) break;
            used += height(friends.get(i));
            last = i;
        }
        float h = headH + footH + 4f + (host == null ? 0f : ROW_H) + used + (scrolls ? (upLine ? 2f : 1f) * moreH : 0f);
        float x = sw - W - 10f, y = sh - h - 10f;
        hits.add(x, y, W, h, ""); // the panel: clicks on it go no further
        Style.frame(x, y, W, h, new Color(6, 12, 20, 228), Style.EDGE, 6f);
        float hy = y + h - headH;
        Style.fill(x + 1f, hy, W - 8f, headH - 1f, Style.BAR);
        Style.fill(x + 1f, hy, 3f, headH - 1f, Style.ACCENT);
        float ty = y + h - (headH - Style.lineHeight(Style.SMALL_FONT)) / 2f;
        Style.text("CO-OP", Style.SMALL_FONT, Style.ACCENT, x + 12f, ty, 80f);
        // minimize, SETTINGS, ?, then REFITS while any wait
        float bh = headH - 8f, by = hy + 4f, right = x + W - 8f;
        Widgets.minimizeBox(right - bh, by, bh);
        hits.add(right - bh, by, bh, bh, "min");
        right -= bh + 6f;
        String st = "SETTINGS";
        float sbw = Style.width(st, Style.SMALL_FONT) + 16f;
        Widgets.box(right - sbw, by, sbw, bh, st, Style.TEXT, false);
        settingsButton = new float[] { right - sbw, by, sbw, bh };
        hits.add(right - sbw, by, sbw, bh, "settings");
        right -= sbw + 6f;
        Widgets.box(right - bh, by, bh, bh, "?", Style.TEXT, KeyHelp.isOpen("CO-OP panel"));
        hits.add(right - bh, by, bh, bh, "keys");
        right -= bh + 6f;
        if (waiting > 0) {
            String rt = "REFITS  " + waiting;
            float rbw = Style.width(rt, Style.SMALL_FONT) + 16f;
            boolean pulse = (System.currentTimeMillis() / 600) % 2 == 0;
            Widgets.box(right - rbw, by, rbw, bh, rt, Panel.WARN, pulse);
            hits.add(right - rbw, by, rbw, bh, "refits");
            right -= rbw + 6f;
        }
        Style.textRight(rows.size() + " players", Style.SMALL_FONT, Style.DIM, right - 4f, ty);

        float top = hy;
        if (host != null) top = row(host, x, top, body);
        if (upLine) top = more("up", scroll > 0 ? scroll + " more above" : "", x, top);
        for (int i = scroll; i <= last; i++) top = row(friends.get(i), x, top, body);
        if (scrolls) top = more("down", last < friends.size() - 1 ? (friends.size() - 1 - last) + " more below   (wheel to scroll)" : "", x, top);
        // The foot: the join code, then the officer links page for everyone (on the friend whose row is open, if one is).
        Style.fill(x + 8f, y + footH - 2f, W - 16f, 1f, Style.alpha(Style.RULE, 60));
        codeFoot(x, y + footH - 8f);
        float fy = y + footH - codeH - 8f - 30f;
        float half = (W - 24f - 8f) / 2f;
        Widgets.box(x + 12f, fy, half, 30f, "OFFICER LINKS", Style.ACCENT, false);
        hits.add(x + 12f, fy, half, 30f, "links");
        String wl = forSale > 0 ? "WISH LISTS  " + forSale + " HERE" : wished > 0 ? "WISH LISTS  " + wished : "WISH LISTS";
        float wx = x + 12f + half + 8f;
        Widgets.box(wx, fy, half, 30f, wl, forSale > 0 ? Panel.GOOD : Style.ACCENT, forSale > 0 && (System.currentTimeMillis() / 600) % 2 == 0);
        hits.add(wx, fy, half, 30f, "wish");
        Style.text("Click a friend to manage them.", Style.SMALL_FONT, Style.FAINT, x + 12f, fy - 4f, W - 24f);
        Style.textRight(Keys.name("officerLinks") + " / " + Keys.name("wishLists"), Style.SMALL_FONT, Style.FAINT, x + W - 12f, fy - 4f);
        return y;
    }

    /** What became of the code buttons, shown under them for a while. */
    private static String codeNote = "";
    private static Color codeNoteColor = Style.DIM;
    private static long codeNoteAt;

    private static void codeNote(String text, Color c) { codeNote = text; codeNoteColor = c; codeNoteAt = System.currentTimeMillis(); }

    /**
     * The join code buttons (see JoinCode): COPY JOIN CODE puts this host's code on the clipboard, for friends to
     * paste where an address goes; NEW CODE (two clicks) makes another and turns the old one off, for when it got into
     * the wrong hands; LET IN BY CODE takes a friend's code from the clipboard (when this PC's router
     * didn't let them in by themselves) and sends to them until they are in. Returns the height used.
     */
    private float codeFoot(float x, float top) {
        HostSession s = HostSession.active();
        if (s == null) return 0f;
        float copyW = 146f, newW = 104f, letW = W - 24f - 16f - copyW - newW, y = top - 30f;
        boolean letting = s.lettingIn(), sure = System.currentTimeMillis() - newCodeAskedAt < NEW_CODE_ASK_MS;
        float bx = x + 12f;
        Widgets.box(bx, y, copyW, 30f, "COPY JOIN CODE", Style.ACCENT, false);
        hits.add(bx, y, copyW, 30f, "copycode");
        bx += copyW + 8f;
        Widgets.box(bx, y, newW, 30f, sure ? "SURE?" : "NEW CODE", sure ? Panel.WARN : Style.ACCENT, sure);
        hits.add(bx, y, newW, 30f, "newcode");
        bx += newW + 8f;
        Widgets.box(bx, y, letW, 30f, letting ? "LETTING IN..." : "LET IN BY CODE", letting ? Panel.GOOD : Style.ACCENT, letting && (System.currentTimeMillis() / 600) % 2 == 0);
        hits.add(bx, y, letW, 30f, "letin");
        float lh = Style.lineHeight(Style.SMALL_FONT);
        boolean fresh = !codeNote.isEmpty() && System.currentTimeMillis() - codeNoteAt < 20000;
        String line = fresh ? codeNote : "No virtual LAN needed: friends paste your code where the host address goes.";
        Style.text(Widgets.fit(line, Style.SMALL_FONT, W - 24f), Style.SMALL_FONT, fresh ? codeNoteColor : Style.FAINT, x + 12f, y - 4f, W - 24f);
        return 30f + 8f + lh + 6f;
    }

    /** A round trip's colour: fine, slow, bad. */
    static Color pingColor(int ms) {
        int g = wingman.net.Pings.grade(ms);
        return g < 0 ? Style.FAINT : g == 0 ? Style.DIM : g == 1 ? Panel.WARN : Panel.BAD;
    }

    private float height(Row r) { return ROW_H + (r.slot == openSlot && !r.host ? openHeight(r) : 0f); }

    private boolean fits(List<Row> friends, int from, int to, float room) {
        float u = 0f;
        for (int i = from; i <= to; i++) u += height(friends.get(i));
        return u <= room + 0.5f;
    }

    /** A line saying how many more friends are above or below, which scrolls to them. */
    private float more(String id, String text, float x, float top) {
        float h = 22f;
        if (!text.isEmpty()) {
            boolean over = Widgets.over(x + 2f, top - h, W - 4f, h);
            if (over) Style.fill(x + 2f, top - h, W - 4f, h, Style.HOVER);
            Style.text(text, Style.SMALL_FONT, over ? Style.TEXT : Style.DIM, x + 50f, top - (h - Style.lineHeight(Style.SMALL_FONT)) / 2f, W - 60f);
            hits.add(x + 2f, top - h, W - 4f, h, id);
        }
        return top - h;
    }

    /** One player's row (and, opened, what is under it). Returns its bottom. */
    private float row(Row r, float x, float top, String body) {
        boolean open = r.slot == openSlot && !r.host;
        float ry = top - ROW_H;
        if (!r.host) {
            hits.add(x + 2f, ry, W - 4f, ROW_H, "row:" + r.slot);
            if (open) Style.fill(x + 2f, ry, W - 4f, ROW_H, Style.MARKED);
            else if (Widgets.over(x + 2f, ry, W - 4f, ROW_H)) Style.fill(x + 2f, ry, W - 4f, ROW_H, Style.HOVER);
        }
        Color c = PlayerTags.color(r.slot);
        float cw = Style.chip("P" + r.slot, c, x + 12f, top - (ROW_H - Style.chipHeight()) / 2f);
        float tx = x + 12f + Math.max(cw, Style.width("P00", Style.SMALL_FONT) + 10f) + 10f;
        // right side: the officer's first name and how their refits are taken
        float rx = x + W - 12f;
        if (!r.host) {
            String tag = PERMS[r.permission].toUpperCase();
            Color tc = r.permission == 2 ? Panel.GOOD : r.permission == 0 ? Style.DIM : Style.ACCENT;
            float tw = Style.width(tag, Style.SMALL_FONT) + 10f;
            Style.outline(rx - tw, top - ROW_H / 2f - 9f, tw, 18f, Style.alpha(tc, 160));
            Style.text(tag, Style.SMALL_FONT, tc, rx - tw + 5f, top - ROW_H / 2f + 6f, tw);
            rx -= tw + 10f;
            if (!r.refitShip.isEmpty()) {
                Style.fill(rx - 8f, top - ROW_H / 2f - 4f, 8f, 8f, Panel.WARN);
                rx -= 16f;
            }
            if (!r.officer.isEmpty()) {
                String first = r.officer.split(" ")[0];
                rx = Style.textRight(first, body, Panel.GOOD, rx, top - (ROW_H - Style.lineHeight(body)) / 2f) - 10f;
            }
            if (r.quiet) rx = Style.textRight("link quiet", body, Panel.WARN, rx, top - (ROW_H - Style.lineHeight(body)) / 2f) - 10f;
            else if (r.ping >= 0) rx = Style.textRight(wingman.net.Pings.text(r.ping), Style.SMALL_FONT, pingColor(r.ping), rx, top - (ROW_H - Style.lineHeight(Style.SMALL_FONT)) / 2f) - 10f;
        }
        float tw = Math.max(40f, rx - tx);
        float ny = Style.text(Widgets.fit(r.name, body, tw), body, r.host ? Style.TEXT : c, tx, top - 5f, tw);
        String ship = r.host ? "host: commands the fleet" : r.ship.isEmpty() ? "no ship picked" : r.ship;
        Style.text(Widgets.fit(ship, body, tw), body, r.ship.isEmpty() && !r.host ? Style.FAINT : Style.DIM, tx, ny - 1f, tw);
        float bottomY = ry;
        if (open) bottomY = drawOpen(r, x, bottomY);
        Style.fill(x + 8f, bottomY, W - 16f, 1f, Style.alpha(Style.RULE, 40));
        return bottomY;
    }

    /** A friend's row, opened: their officer, how their refits are taken, a refit of theirs waiting. Returns its bottom. */
    private float drawOpen(Row r, float x, float top) {
        String body = Style.body();
        float h = openHeight(r);
        Style.fill(x + 2f, top - h, W - 4f, h, new Color(12, 29, 48, 230));
        float px = x + 50f, pw = W - 50f - 14f;
        float y = Widgets.head("Officer", px, top - 6f);
        Widgets.picture(r.portrait.isEmpty() ? null : r.portrait, px, y - 44f, 44f, null);
        String act = r.officer.isEmpty() ? "ASSIGN" : "CHANGE";
        float bw = Style.width(act, Style.SMALL_FONT) + 24f;
        Widgets.box(px + pw - bw, y - 36f, bw, 28f, act, Style.ACCENT, false);
        hits.add(px + pw - bw, y - 36f, bw, 28f, "officer:" + r.slot);
        float tw = pw - 44f - 10f - bw - 8f;
        float ny = Style.text(r.officer.isEmpty() ? "None linked" : r.officer, body, r.officer.isEmpty() ? Style.DIM : Style.TEXT, px + 54f, y - 2f, tw);
        Style.text(r.officer.isEmpty() ? "Their ship keeps the officer it has, if any." : r.officerNote, Style.SMALL_FONT, Style.DIM, px + 54f, ny - 2f, tw);
        y -= 44f + 12f;
        y = Widgets.head("Their refits", px, y);
        Widgets.toggles(PERMS, r.permission, px, y - 30f, pw, 30f, Style.ACCENT, hits, "perm:" + r.slot);
        y -= 30f + 6f;
        y = Style.text(PERM_HELP[r.permission], Style.SMALL_FONT, Style.DIM, px, y, pw) - 10f;
        if (!r.refitShip.isEmpty()) {
            float rh = 36f, ry = y - rh;
            boolean over = Widgets.over(px, ry, pw, rh);
            Style.fill(px, ry, pw, rh, Style.alpha(Panel.WARN, over ? 46 : 22));
            Style.outline(px, ry, pw, rh, Style.alpha(Panel.WARN, over ? 230 : 140));
            float lh = Style.lineHeight(body);
            Style.text(Widgets.fit("Refit waiting: " + r.refitShip, body, pw - 90f), body, Panel.WARN, px + 10f, ry + (rh + lh) / 2f, pw - 90f);
            Style.textRight("REVIEW", Style.SMALL_FONT, over ? Color.WHITE : Panel.WARN, px + pw - 10f, ry + (rh + Style.lineHeight(Style.SMALL_FONT)) / 2f);
            hits.add(px, ry, pw, rh, "review:" + r.slot);
        }
        return top - h;
    }
}
