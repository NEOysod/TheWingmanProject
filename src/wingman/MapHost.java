package wingman;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;

import wingman.net.HostSession;
import wingman.net.MapShare;
import wingman.net.ModList;
import wingman.net.Msg;

/**
 * The host's side of sharing the campaign map (setting mapShare, off by default): packs the campaign when a joiner has
 * asked for it and the map is paused with no window open, sends it, and then tells those who have it open where the
 * host's fleet is. Called each frame from CampaignLobby, so nothing of it runs in a battle: a map half sent waits.
 */
final class MapHost {
    private MapHost() {}

    private static final class Guest {
        boolean waiting, open, told;
        MapShare.Sending sending;
        String last = "";
        long lastAt;
        /** What it has been told of what moves on the map. */
        MapTell.Told knows = new MapTell.Told();
    }

    private static final Map<Integer, Guest> guests = new HashMap<Integer, Guest>();
    /** The packings made of the campaign that is open: a joiner with one of these has this campaign. */
    private static final Set<String> packs = new HashSet<String>();
    /** Without a password or a code nothing proves who is at the other end (see net/SecureIO). */
    static final String NEEDS_PASSWORD = "The map needs a join password: the host sets one, and you join again with it.";
    private static int packIn;
    private static boolean toldPassword;
    private static MapTell tell = new MapTell();

    /** This campaign is gone (another save, the title screen): whoever has or awaits its map is told. */
    static void over(String why) {
        packs.clear();
        tell = new MapTell();
        if (guests.isEmpty()) return;
        HostSession s = HostSession.active();
        if (s != null) for (HostSession.Player p : s.getPlayers()) {
            if (guests.containsKey(p.id)) p.conn.send(Msg.MAP_OFFER, new MapShare.Offer(MapShare.OVER, why).encode());
        }
        guests.clear();
        packIn = 0;
    }

    static boolean offered(WingmanConfig cfg) { return cfg.mapShare && MapCopy.problem().isEmpty(); }

    static void frame(HostSession s, WingmanConfig cfg) {
        try { step(s, cfg); }
        catch (Throwable t) {
            Global.getLogger(MapHost.class).error("Wingman map: sharing the map stopped", t);
            over("The host's game could not share its map.");
        }
    }

    private static void step(HostSession s, WingmanConfig cfg) {
        List<HostSession.Player> players = s.getPlayers();
        for (HostSession.Player p : players) {
            for (Object[] w : p.mapWords) hear(p, (Integer) w[0], (String) w[1], cfg);
            p.mapWords.clear();
        }
        if (cfg.mapShare && !toldPassword) for (HostSession.Player p : players) {
            if (p.verified()) continue;
            toldPassword = true;
            CampaignLobby.say("Co-op: set a join password to share your map (Ctrl+Shift+O). " + p.name + " joined without one, so they can't see it.");
            break;
        }
        if (guests.isEmpty()) return;
        if (!cfg.mapShare) { over("The host stopped sharing their map."); return; }
        Set<Integer> here = new HashSet<Integer>();
        for (HostSession.Player p : players) here.add(p.id);
        guests.keySet().retainAll(here);

        boolean waiting = false;
        for (Guest g : guests.values()) waiting |= g.waiting;
        if (!waiting) packIn = 0;
        else if (!still()) packIn = 0;
        else if (packIn == 0) { // the line is on screen before the game stops for it
            packIn = 4;
            CampaignLobby.say("Co-op: packing your map for a friend. The game stops for a moment.");
        } else if (--packIn == 1) { packIn = 0; pack(players); }

        boolean again = Global.getSector().isFastForwardIteration(); // (sped up, the map takes many steps a frame: told at the first)
        for (HostSession.Player p : players) {
            Guest g = guests.get(p.id);
            if (g == null) continue;
            if (g.sending != null && g.sending.feed(p.conn)) g.sending = null;
            if (g.open && !again) where(p, g);
        }
        if (again) return;
        List<HostSession.Player> open = new ArrayList<HostSession.Player>();
        List<MapTell.Told> knows = new ArrayList<MapTell.Told>();
        for (HostSession.Player p : players) {
            Guest g = guests.get(p.id);
            if (g != null && g.open) { open.add(p); knows.add(g.knows); }
        }
        tell.frame(open, knows);
    }

    private static void hear(HostSession.Player p, int word, String why, WingmanConfig cfg) {
        Guest g = guests.get(p.id);
        if (word == MapShare.ASK) {
            String no = refusal(p, WingmanConfig.load()); // (the settings as of now, not of a few seconds ago)
            if (no != null) { answer(p, MapShare.NO, no); return; }
            if (g == null) { g = new Guest(); guests.put(p.id, g); }
            g.waiting = true;
            g.sending = null;
            answer(p, MapShare.WAIT, "Waiting for the host to pause, with no window open. Their map is then packed and sent.");
            if (!still() && !g.told) CampaignLobby.say("Co-op: " + p.name + " would like to see your map. Pause with no window open and it is sent; your game stops for a moment.");
            g.told = true;
        } else if (word == MapShare.OPENED) {
            String no = refusal(p, cfg);
            if (no != null || !packs.contains(why)) { answer(p, MapShare.OVER, no != null ? no : "The host is in another campaign now."); return; }
            if (g == null) { g = new Guest(); guests.put(p.id, g); }
            if (!g.open) CampaignLobby.say("Co-op: " + p.name + " is on your map.");
            g.open = true;
            g.last = "";
            g.knows = new MapTell.Told();
        } else if (word == MapShare.NEVERMIND) {
            if (g != null) { g.waiting = false; g.sending = null; }
        } else if (word == MapShare.STOP || word == MapShare.FAILED) {
            if (g == null) return;
            guests.remove(p.id);
            if (word == MapShare.FAILED) CampaignLobby.say("Co-op: your map could not be opened on " + p.name + "'s PC: " + why);
            else if (g.open) CampaignLobby.say("Co-op: " + p.name + " left your map.");
        }
    }

    private static void answer(HostSession.Player p, int status, String text) { p.conn.send(Msg.MAP_OFFER, new MapShare.Offer(status, text).encode()); }

    /** Why this player can't have the map, or null. */
    private static String refusal(HostSession.Player p, WingmanConfig cfg) {
        if (!cfg.mapShare) return "The host doesn't share their map.";
        if (!p.verified()) return NEEDS_PASSWORD;
        if (!MapCopy.problem().isEmpty()) return "The host's game can't share its map: " + MapCopy.problem() + ".";
        List<String> diff = ModList.differences(Mods.enabled(), p.mods, true);
        if (diff.isEmpty()) return null;
        StringBuilder sb = new StringBuilder("The map needs every mod to match, utility mods too. ");
        for (int i = 0; i < diff.size() && i < 3; i++) sb.append(i == 0 ? "" : "; ").append(diff.get(i).replaceAll("  +", " "));
        if (diff.size() > 3) sb.append("; and ").append(diff.size() - 3).append(" more");
        return sb.append('.').toString();
    }

    /** The map stands still and nothing is open over it: a moment the game itself could be saved in. */
    private static boolean still() {
        try {
            SectorAPI sec = Global.getSector();
            CampaignUIAPI ui = sec.getCampaignUI();
            return sec.isPaused() && sec.getPlayerFleet() != null && !ui.isShowingDialog() && !ui.isShowingMenu() && ui.getCurrentCoreTab() == null;
        } catch (Throwable t) { return false; }
    }

    private static void pack(List<HostSession.Player> players) {
        MapCopy.Packed made = null;
        String why = null;
        try {
            made = MapCopy.pack();
            if (made.data.length > MapShare.MAX_PACKED) { made = null; why = "The host's campaign is too big to send."; }
        } catch (Throwable t) {
            Global.getLogger(MapHost.class).error("Wingman map: the campaign could not be packed", t);
            why = "The host's campaign could not be packed. A mod may not allow it (the host's starsector.log says more).";
            CampaignLobby.say("Co-op: your map could not be packed (see starsector.log). Your campaign is as it was.");
        }
        MapShare.Offer o = new MapShare.Offer(MapShare.COMING, "");
        if (made != null) {
            o.id = made.id;
            o.packed = made.data.length;
            o.full = made.full;
            o.seconds = MapTell.seconds;
            packs.add(String.valueOf(made.id));
        }
        for (HostSession.Player p : players) {
            Guest g = guests.get(p.id);
            if (g == null || !g.waiting) continue;
            g.waiting = false;
            g.told = false;
            if (made == null) { answer(p, MapShare.NO, why); if (!g.open) guests.remove(p.id); continue; }
            p.conn.send(Msg.MAP_OFFER, o.encode());
            g.sending = new MapShare.Sending(made.id, made.data);
        }
    }

    /** Where our fleet is: every frame while the map runs, and when it changes while it doesn't. */
    private static void where(HostSession.Player p, Guest g) {
        SectorAPI sec = Global.getSector();
        CampaignFleetAPI f = sec.getPlayerFleet();
        if (f == null || f.getContainingLocation() == null) return;
        MapShare.Where w = new MapShare.Where();
        w.location = f.getContainingLocation().getId();
        w.x = f.getLocation().x;
        w.y = f.getLocation().y;
        w.facing = f.getFacing();
        w.date = sec.getClock().getTimestamp();
        w.paused = sec.isPaused();
        w.doing = doing(sec);
        long now = System.currentTimeMillis();
        String key = w.location + "|" + w.x + "|" + w.y + "|" + w.paused + "|" + w.doing;
        if (key.equals(g.last) && now - g.lastAt < 2000) return;
        if (!p.conn.sendDroppable(Msg.MAP_STATE, w.encode())) return; // (told again next frame)
        g.last = key;
        g.lastAt = now;
    }

    private static String doing(SectorAPI sec) {
        CampaignUIAPI ui = sec.getCampaignUI();
        InteractionDialogAPI d = ui.getCurrentInteractionDialog();
        if (d != null) {
            SectorEntityToken at = d.getInteractionTarget();
            if (at != null && at.getMarket() != null && at.getName() != null) return "at " + at.getName();
            return at != null && at.getName() != null ? "talking or looking at " + at.getName() : "in a conversation";
        }
        if (ui.isShowingDialog() || ui.isShowingMenu() || ui.getCurrentCoreTab() != null) return "in a menu";
        return sec.isPaused() ? "paused" : "flying";
    }
}
