package wingman;

import java.awt.Color;
import java.util.List;

import org.lwjgl.opengl.GL11;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.CustomEntitySpecAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.listeners.CampaignInputListener;
import com.fs.starfarer.api.campaign.listeners.CampaignUIRenderingListener;
import com.fs.starfarer.api.combat.ViewportAPI;
import com.fs.starfarer.api.input.InputEventAPI;

import wingman.net.BattleInfo;
import wingman.net.ClientLink;
import wingman.net.Conn;
import wingman.net.HostSession;
import wingman.net.MapLive;
import wingman.net.MapShare;
import wingman.net.Msg;
import wingman.net.Roster;

/**
 * A joiner on the host's map (a copy of the host's campaign, see MapCopy): rides along with the host's fleet, goes into
 * the host's battles and back, and leaves. The copy stands still; only the host's fleet is moved, as the host says.
 * The game's own interface is hidden and its keys and clicks stop here (the wheel still zooms), so nothing can be
 * started, changed or saved in the copy. Installed only in a copy, never in a real campaign; transient like the rest.
 */
final class MapScreen implements EveryFrameScript, CampaignInputListener, CampaignUIRenderingListener {
    private static final float W = 380f;

    private final Widgets.Hits hits = new Widgets.Hits();
    private boolean broken;
    private int failures;
    private WingmanConfig cfg;
    /** The connection the host was told on that we have its map open: a new one is told again. */
    private Conn told;
    private MapShare.Where where;
    private long lastFrame;
    private String missing = "";
    private final MapFollow follow = new MapFollow(MapCopy.seconds);
    /** The date the copy was made on: its clock goes on with the host's. */
    private long copied;

    // the host's battle, and the way into it
    private final MapBattle battle = new MapBattle();
    /** In a battle joined from the map. Still so on the title screen: the game's own Exit was used in that battle. */
    static boolean inBattle;
    /** The places that have had their first moment (see MapCopy.wake); the first we are in had it on opening. */
    private final java.util.Set<String> awake = new java.util.HashSet<String>();
    private String hostName = "The host";

    /** The lobby over the map (L, or its button). */
    private final MapLobby lobby = new MapLobby();
    private boolean wasDown;

    // leaving, and rejoining after a drop
    private boolean leaving;
    private long escAt;
    private long droppedAt, retryAt;
    private int tries;
    private int dialogs;
    private long dialogsSince;

    static void install() throws Throwable {
        MapLive.inbox.clear(); // (all of it is told again once we say the map is open)
        MapScreen m = new MapScreen();
        SectorAPI s = Global.getSector();
        m.copied = s.getClock().getTimestamp();
        s.addTransientScript(m);
        s.getListenerManager().addListener(m, true);
    }

    public boolean isDone() { return false; }
    public boolean runWhilePaused() { return true; }

    public void advance(float amount) {
        if (leaving || !MapCopy.isCopy() || Global.getCurrentState() != GameState.CAMPAIGN) return;
        MapCopy.shown = true;
        try {
            MapCopy.holdAutosave();
            SectorAPI s = Global.getSector();
            s.setPaused(true);
            s.getCampaignUI().setHideUI(true);
            if (broken) return;
            step(s);
            failures = 0;
        } catch (Throwable t) {
            if (++failures < 30) return;
            broken = true;
            Global.getLogger(MapScreen.class).error("Wingman map: the host's map stopped working; back to the lobby", t);
            leave("The host's map stopped working (see starsector.log). You are still in their game.", MapShare.FAILED);
        }
    }

    private void step(SectorAPI s) throws Throwable {
        long now = System.currentTimeMillis();
        if (cfg == null) cfg = WingmanConfig.load();
        // what a battle may have left behind, as on the title screen
        AgentGate.stopOutOfBattle();
        LunaCopy.restoreIfLeft();
        ObjectiveMirror.restoreIfLeft();
        wingman.api.WingmanAPI.deliver();
        if (closeDialogs(s, now)) return;
        if (WingmanTitlePlugin.hostBattleOver) { // back from a battle that ended
            WingmanTitlePlugin.hostBattleOver = false;
            WingmanTitlePlugin.leftOnPurpose = false;
            battle.over();
        }

        ClientLink link = ClientLink.get();
        if (!connected(link, now)) return;
        if (hostName.equals("The host") && !link.hostName.equals("Host")) hostName = link.hostName;
        Conn c = link.getConn();
        if (c != told) { told = c; MapJoin.tell(MapShare.OPENED, MapCopy.id); }
        messages(c, now);
        lobby.step();
        if (lobby.join) { lobby.join = false; if (battle.on) battle.joinAt = 1; }
        if (WingmanTitlePlugin.rejoinRequested) { // out of a battle with the wrong battlefield: straight back in
            WingmanTitlePlugin.rejoinRequested = false;
            battle.on = true;
            battle.joinAt = now + 1200;
        }
        if (battle.joinAt != 0 && now >= battle.joinAt) { joinBattle(); return; }

        String over = MapShare.incoming.takeEnded();
        if (over != null) { leave(over.isEmpty() ? "The host left the map." : over, MapShare.STOP); return; }
        MapShare.Where w = MapShare.incoming.takeWhere();
        if (w != null) where = w;
        ride(s);
        if (MapJoin.follow() && !battle.on) leave("", -1); // a fresh copy is here: the title screen opens it at once
    }

    /** Windows other mods open on loading: closed. If they keep coming, this map isn't for us. */
    private boolean closeDialogs(SectorAPI s, long now) {
        InteractionDialogAPI d = s.getCampaignUI().getCurrentInteractionDialog();
        if (d == null || d.isBeingDismissed2()) return false;
        if (now - dialogsSince > 20000) { dialogsSince = now; dialogs = 0; }
        if (++dialogs > 5) { leave("A mod keeps opening windows on the host's map, so it was closed. You are still in their game.", MapShare.FAILED); return true; }
        d.dismiss();
        return false;
    }

    // ---- the link ----

    private boolean connected(ClientLink link, long now) {
        ClientLink.State st = link.getState();
        if (st == ClientLink.State.CONNECTED) { droppedAt = 0; tries = 0; return true; }
        if (st == ClientLink.State.CONNECTING) return false;
        if (st == ClientLink.State.IDLE) { leave("Disconnected.", -1); return false; }
        if (link.refused != null) { leave("The host refused the connection: " + link.refused.replace('\n', ' '), -1); return false; }
        if (droppedAt == 0) {
            droppedAt = now;
            retryAt = now + 3000;
            battle.over(); // (told again once we are back)
            MapJoin.cancel();
            Global.getLogger(MapScreen.class).info("Wingman map: the link to the host dropped");
        }
        if (!cfg.autoRejoin || now - droppedAt > WingmanTitlePlugin.REJOIN_FOR_MS) { leave("The link to the host dropped.", -1); return false; }
        if (now < retryAt) return false;
        tries++;
        retryAt = now + (tries == 1 ? 5000 : 10000);
        link.connect(cfg.hostAddress, cfg.port, cfg.playerName, Mods.enabled(), Mods.gameVersion(), cfg.joinPassword);
        return false;
    }

    /** What the host says while we are on the map. */
    private void messages(Conn c, long now) throws Exception {
        Conn.Packet p;
        int read = 0;
        while (c != null && read++ < 2000 && (p = c.poll()) != null) {
            if (p.type == Msg.WELCOME) WingmanTitlePlugin.sendLunaKeys(c);
            else if (p.type == Msg.REPORT) AfterAction.onReport(p.data);
            else if (p.type == Msg.AFTERMATH) AfterAction.onAftermath(p.data);
            else if (p.type == Msg.LUNA) LunaCopy.remember(p.data);
            else if (p.type == Msg.CAMPAIGN) JoinSetup.rememberCampaign(p.data);
            else if (p.type == Msg.OFFICER_LEVEL) OfficerChoice.onMessage(p.data);
            else if (p.type == Msg.WISH_LIST) WishView.onList(p.data);
            else if (p.type == Msg.BATTLE_INFO) {
                JoinSetup.remember(BattleInfo.decode(p.data));
                lobby.onBattle();
                battle.battlefield(now, cfg.autoJoin && !WingmanTitlePlugin.leftOnPurpose);
            } else if (p.type == Msg.BATTLE_END) {
                JoinSetup.battleOver();
                battle.over();
                WingmanTitlePlugin.leftOnPurpose = false;
            } else if (p.type == Msg.ROSTER) {
                Roster r = Roster.decode(p.data);
                hostName = r.hostName;
                Roster.Member mine = r.pickOf(HostSession.cleanName(cfg.playerName));
                JoinSetup.lobbyPick = mine == null ? null : new String[] { mine.shipName, mine.hullName };
                battle.roster(r.hostState);
                lobby.onRoster(r, cfg);
            } else lobby.message(c, p);
        }
    }

    // ---- into the host's battle ----

    private void joinBattle() {
        battle.joinAt = 0;
        lobby.close();
        WingmanTitlePlugin.leftOnPurpose = false;
        String problem;
        try { problem = TitleLauncher.startFromMap("wingman_join"); }
        catch (Throwable t) {
            problem = String.valueOf(t);
            Global.getLogger(MapScreen.class).warn("Wingman map: could not go into the battle from the map; by the title screen instead", t);
        }
        if (problem == null) { inBattle = true; Global.getLogger(MapScreen.class).info("Wingman map: into the host's battle"); return; }
        leave("The battle could not be joined from the map (" + problem + "), so you were taken to it from the lobby.", MapShare.FAILED);
        WingmanTitlePlugin.rejoinRequested = true; // the title screen goes straight in
    }

    // ---- riding along ----

    private void ride(SectorAPI s) {
        CampaignFleetAPI f = s.getPlayerFleet();
        long t = System.nanoTime();
        float dt = lastFrame == 0 ? 0f : Math.min(0.25f, (t - lastFrame) / 1e9f);
        lastFrame = t;
        if (where == null || f == null || f.getContainingLocation() == null) return;
        boolean jumped = false;
        if (!where.location.equals(f.getContainingLocation().getId())) {
            LocationAPI to = null;
            for (LocationAPI l : s.getAllLocations()) if (where.location.equals(l.getId())) to = l;
            if (to == null) { missing = where.location; return; } // made since the copy was: REFRESH brings it
            f.getContainingLocation().removeEntity(f);
            to.addEntity(f);
            s.setCurrentLocation(to);
            if (awake.add(where.location)) MapCopy.wake(to);
            jumped = true;
        }
        missing = "";
        float dx = where.x - f.getLocation().x, dy = where.y - f.getLocation().y;
        boolean put = jumped || dx * dx + dy * dy > 1500f * 1500f;
        float part = put ? 1f : MapFollow.part(dt);
        f.setLocation(f.getLocation().x + dx * part, f.getLocation().y + dy * part);
        f.setFacing(where.facing);
        follow.frame(s, f, f.getContainingLocation(), where.date, dt, jumped, !where.paused);
    }

    // ---- leaving ----

    /** Back to the title screen, saving nothing. 'word' is what the host is told, -1 nothing. */
    private void leave(String why, int word) {
        if (leaving) return;
        leaving = true;
        inBattle = false;
        lobby.close();
        if (word >= 0) {
            MapJoin.cancel();
            MapJoin.tell(word, why);
            if (battle.on && ClientLink.get().getConn() != null) ClientLink.get().getConn().send(Msg.SYNC_REQ, Msg.EMPTY); // the lobby hears of the battle afresh
        }
        if (!why.isEmpty()) MapJoin.say(why, word == MapShare.STOP ? Panel.DIM : Panel.WARN);
        Global.getLogger(MapScreen.class).info("Wingman map: leaving the host's map" + (why.isEmpty() ? "" : ": " + why));
        CampaignUIAPI ui = Global.getSector().getCampaignUI();
        ui.setHideUI(false);
        ui.cmdExitWithoutSaving();
    }

    private void act(String id) {
        Widgets.click();
        if (id.equals("leave")) { WingmanTitlePlugin.leftOnPurpose = battle.on; leave("You left the host's map.", MapShare.STOP); }
        else if (id.equals("lobby")) lobby.show(LobbyScreen.FLEET);
        else if (id.equals("battle")) battle.joinAt = 1;
        else if (id.equals("wait")) { battle.joinAt = 0; WingmanTitlePlugin.leftOnPurpose = true; }
        else if (id.equals("fresh")) { if (MapJoin.asking) { MapJoin.cancel(); MapJoin.say("", Panel.DIM); } else MapJoin.ask(); }
    }

    // ---- keys and clicks: none of them reach the copy ----

    public int getListenerInputPriority() { return Integer.MAX_VALUE; }

    public void processCampaignInputPreCore(List<InputEventAPI> events) {
        if (events == null || !MapCopy.isCopy()) return;
        boolean window = false; // a window of a mod's own that has to be answered to go away
        try { window = Global.getSector().getCampaignUI().isShowingDialog(); } catch (Throwable t) { /* none */ }
        for (InputEventAPI e : events) {
            if (e.isConsumed()) continue;
            if (!window && lobby.open && !broken) { lobby.input(e, cfg, battle.on); if (!e.isMouseMoveEvent()) e.consume(); continue; }
            if (e.isMouseScrollEvent() && !window && ChatBox.joiner.wheel(Style.mx(), Style.my(), e.getEventValue())) { e.consume(); continue; }
            if (e.isKeyboardEvent()) {
                int k = e.getEventValue();
                if (!window && e.isKeyDownEvent() && ChatBox.joiner.key(k, e.getEventChar(), e.isCtrlDown(), e.isShiftDown(), e.isAltDown())) { e.consume(); continue; }
                if (window && k != 1 && k != 63 && k != 67) continue; // (never Esc, F5, F9: the menu, quicksave, quickload)
                if (e.isKeyDownEvent() && k == 1 && !window) {
                    long now = System.currentTimeMillis();
                    if (battle.joinAt != 0) act("wait");
                    else if (now - escAt < 4000) act("leave");
                    else escAt = now;
                } else if (e.isKeyDownEvent() && k == 38 && !window) act("lobby"); // L
                e.consume();
            } else if (!window && (e.isMouseDownEvent() || e.isMouseUpEvent())) e.consume();
        }
    }

    public void processCampaignInputPreFleetControl(List<InputEventAPI> events) {}
    public void processCampaignInputPostCore(List<InputEventAPI> events) {}

    // ---- drawing: one small window, top right (the game's own interface is hidden) ----

    public void renderInUICoordsBelowUI(ViewportAPI viewport) {}
    public void renderInUICoordsAboveUIBelowTooltips(ViewportAPI viewport) {}

    public void renderInUICoordsAboveUIAndTooltips(ViewportAPI viewport) {
        if (broken || leaving || !MapCopy.isCopy() || Global.getCurrentState() != GameState.CAMPAIGN) return;
        boolean pushed = Style.push();
        try {
            boolean down = org.lwjgl.input.Mouse.isButtonDown(0), click = down && !wasDown;
            wasDown = down;
            if (lobby.open) {
                hits.clear();
                Object[] l = line(System.currentTimeMillis());
                lobby.draw(click, (String) l[0], (Color) l[1], cfg, battle.on);
                return;
            }
            String id = hits.clicked();
            if (id != null) act(id);
            if (click) {
                String chat = ChatBox.joiner.at(Style.mx(), Style.my());
                if (chat != null) ChatBox.joiner.click(chat); else ChatBox.joiner.typing = false;
            }
            if (!leaving && !lobby.open) { marks(viewport); draw(); }
        } catch (Throwable t) {
            Style.forget();
            hits.clear();
            if (++drawFailures == 60) Global.getLogger(MapScreen.class).error("Wingman map: its window can't be drawn; Esc twice leaves the map", t);
        } finally { Style.pop(pushed); }
    }
    private int drawFailures;

    /** What the host sees that could not be made here: a mark and its name where it is. */
    private void marks(ViewportAPI view) {
        float u = Style.u(), h = Style.lineHeight(Style.SMALL_FONT);
        for (CampaignFleetAPI f : Global.getSector().getCurrentLocation().getFleets()) { // the rings round fleets are part of the hidden interface
            if (f.isHidden()) continue;
            float lit = f.getSensorFaderBrightness() * f.getSensorContactFaderBrightness();
            if (f.isPlayerFleet()) lit = 1f;
            if (lit < 0.05f) continue;
            float x = view.convertWorldXtoScreenX(f.getLocation().x) / u, y = view.convertWorldYtoScreenY(f.getLocation().y) / u;
            float r = view.convertWorldXtoScreenX(f.getLocation().x + f.getRadius()) / u - x;
            if (x < -r || y < -r || x > Style.sw() + r || y > Style.sh() + r) continue;
            ring(x, y, r, Style.alpha(f.getFaction().getColor(), Math.round(150 * lit)));
        }
        for (SectorEntityToken e : Global.getSector().getCurrentLocation().getCustomEntities()) { // and those round stations and the like
            CustomEntitySpecAPI s = e.getCustomEntitySpec();
            if (s == null || !s.isShowInCampaign() || !s.isRenderCircleIndicator()) continue;
            float lit = e.hasSensorProfile() ? e.getSensorFaderBrightness() * e.getSensorContactFaderBrightness() : 1f;
            if (lit < 0.05f) continue;
            float x = view.convertWorldXtoScreenX(e.getLocation().x) / u, y = view.convertWorldYtoScreenY(e.getLocation().y) / u;
            float r = view.convertWorldXtoScreenX(e.getLocation().x + e.getRadius()) / u - x;
            if (x < -r || y < -r || x > Style.sw() + r || y > Style.sh() + r) continue;
            ring(x, y, r, Style.alpha(e.getFaction().getColor(), Math.round(150 * lit)));
        }
        for (MapFollow.Mark m : follow.marks()) {
            float x = view.convertWorldXtoScreenX(m.x) / u, y = view.convertWorldYtoScreenY(m.y) / u;
            if (x < -50f || y < -50f || x > Style.sw() + 50f || y > Style.sh() + 50f) continue;
            Style.outline(x - 6f, y - 6f, 12f, 12f, Panel.WARN);
            Style.text(m.name.isEmpty() ? "Unknown" : m.name, Style.SMALL_FONT, Panel.WARN, x + 11f, y + h / 2f, 260f);
        }
    }

    private static void ring(float x, float y, float r, Color c) {
        GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_COLOR_BUFFER_BIT | GL11.GL_LINE_BIT);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glEnable(GL11.GL_LINE_SMOOTH);
        GL11.glLineWidth(1.5f);
        GL11.glColor4f(c.getRed() / 255f, c.getGreen() / 255f, c.getBlue() / 255f, c.getAlpha() / 255f);
        GL11.glBegin(GL11.GL_LINE_LOOP);
        for (int i = 0; i < 40; i++) GL11.glVertex2f(x + r * (float) Math.cos(i * Math.PI / 20), y + r * (float) Math.sin(i * Math.PI / 20));
        GL11.glEnd();
        GL11.glPopAttrib();
    }

    /** What the host is doing, in a line, and its colour. */
    private Object[] line(long now) {
        String line;
        Color c = Panel.TEXT;
        ClientLink.State st = ClientLink.get().getState();
        if (st != ClientLink.State.CONNECTED) {
            line = "The link to the host dropped. Reconnecting...";
            c = Panel.WARN;
        } else if (battle.on) {
            line = battle.joinAt > now ? hostName + "'s battle has begun. Joining it in " + Math.max(1, (battle.joinAt - now + 999) / 1000) + "..." : hostName + " is in a battle.";
            c = Panel.GOOD;
        } else if (!missing.isEmpty()) {
            line = hostName + " is somewhere this copy doesn't have. REFRESH fetches the map again.";
            c = Panel.WARN;
        } else line = where == null || where.doing.isEmpty() ? "Riding along with " + hostName + "." : hostName + " is " + where.doing + ".";
        return new Object[] { line, c };
    }

    private void draw() {
        long now = System.currentTimeMillis();
        String body = Style.body(), title = hostName.toUpperCase() + "'S MAP", small;
        Object[] l = line(now);
        String line = (String) l[0];
        Color c = (Color) l[1];
        if (MapJoin.asking || !MapJoin.note.isEmpty()) small = MapJoin.note;
        else {
            long days = where == null ? 0 : Math.max(0, (where.date - copied) / 86400000L);
            small = (days == 0 ? "Copied today." : "Copied " + days + (days == 1 ? " day ago." : " days ago.")) + " Fleets, planets and the date keep up with the host; REFRESH brings markets and the rest up to date.";
        }
        String foot = now - escAt < 4000 ? "Esc again: leave the map" : "Mouse wheel: zoom     L: lobby     Esc twice: leave";

        float in = W - 24f, headH = Style.lineHeight(Style.SMALL_FONT) + 16f, bh = 30f;
        float lineH = Style.height(line, body, in), smallH = Style.height(small, Style.SMALL_FONT, in);
        float h = headH + 8f + lineH + 6f + smallH + 12f + (battle.on ? bh + 8f : 0f) + 2f * bh + 18f + Style.lineHeight(Style.SMALL_FONT) + 8f;
        float x = Style.sw() - W - 10f, top = Style.sh() - 10f, y = top - h;
        hits.clear();
        hits.add(x, y, W, h, "");
        Style.frame(x, y, W, h, new Color(6, 12, 20, 228), Style.EDGE, 6f);
        Style.fill(x + 1f, top - headH, W - 8f, headH - 1f, Style.BAR);
        Style.fill(x + 1f, top - headH, 3f, headH - 1f, Style.ACCENT);
        Style.text(Widgets.fit(title, Style.SMALL_FONT, in), Style.SMALL_FONT, Style.ACCENT, x + 12f, top - 8f, in);
        float ty = top - headH - 8f;
        Style.text(line, body, c, x + 12f, ty, in);
        ty -= lineH + 6f;
        Style.text(small, Style.SMALL_FONT, MapJoin.asking ? Style.TEXT : Style.DIM, x + 12f, ty, in);
        ty -= smallH + 12f;
        if (battle.on) {
            boolean soon = battle.joinAt > now;
            float bw = soon ? (in - 8f) / 2f : in;
            button(x + 12f, ty - bh, bw, bh, "JOIN THE BATTLE", Panel.GOOD, "battle");
            if (soon) button(x + 12f + bw + 8f, ty - bh, bw, bh, "NOT THIS ONE", Panel.WARN, "wait");
            ty -= bh + 8f;
        }
        button(x + 12f, ty - bh, in, bh, OfficerChoice.pending() ? "LOBBY: YOUR OFFICER CAN LEVEL UP" : "LOBBY", Style.ACCENT, "lobby");
        ty -= bh + 8f;
        float half = (in - 8f) / 2f;
        button(x + 12f, ty - bh, half, bh, MapJoin.asking ? "STOP WAITING" : "REFRESH", Style.ACCENT, "fresh");
        button(x + 12f + half + 8f, ty - bh, half, bh, "LEAVE THE MAP", Panel.BAD, "leave");
        ty -= bh + 10f;
        Style.text(foot, Style.SMALL_FONT, Style.FAINT, x + 12f, ty, in);
        if (ChatBox.joiner.sender == null) ChatBox.joiner.sender = new ChatBox.Sender() {
            public boolean send(String text) { return ClientLink.get().chat(text); }
        };
        ChatBox.joiner.draw(x, y - 8f, W, Math.min(300f, y - 18f));
    }

    private void button(float x, float y, float w, float h, String text, Color c, String id) {
        Style.button(x, y, w, h, text, c, true, Widgets.over(x, y, w, h));
        hits.add(x, y, w, h, id);
    }
}
