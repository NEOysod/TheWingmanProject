package wingman;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.AsteroidAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignTerrainAPI;
import com.fs.starfarer.api.campaign.CustomCampaignEntityAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.combat.StatBonus;
import com.fs.starfarer.api.fleet.FleetMemberAPI;

import wingman.net.HostSession;
import wingman.net.MapLive;
import wingman.net.Msg;

/**
 * The host's side of what moves on the map, for joiners who have it open (see MapHost, net/MapLive): the fleets the
 * host sees, each frame; what each is, when it comes into view or changes; and what else is in this place and where on
 * its orbit, on coming here, when that changes, and now and then. Only what the host's own screen shows is described.
 */
final class MapTell {
    /** How long this map has run, in its own seconds, since the game was started (see CampaignLobby.advance). */
    static double seconds;

    /** What one joiner has been told. */
    static final class Told {
        final Map<Integer, String> fleets = new HashMap<Integer, String>();
        String state = "", things = "";
        long stateAt;
        double thingsAt = -1;
    }

    private static final Map<String, Integer> numbers = new HashMap<String, Integer>();
    private final Map<Integer, String> marks = new HashMap<Integer, String>();
    private final Map<Integer, byte[]> abouts = new HashMap<Integer, byte[]>();
    private final Map<Integer, Long> looked = new HashMap<Integer, Long>();
    private long thingsLooked;
    private byte[] things;
    private String thingsMark = "";
    private double thingsSeconds;
    private int failures;

    private static int number(String id) {
        Integer n = numbers.get(id);
        if (n == null) { n = numbers.size() + 1; numbers.put(id, n); }
        return n;
    }

    private static final int EVERY_MS = 1000;
    /** Map seconds after which the places of things are told again though nothing changed (10 are a day). */
    private static final double THINGS_AGAIN = 30;

    /** Once a frame, for everyone with the map open. */
    void frame(List<HostSession.Player> players, List<Told> tolds) {
        if (players.isEmpty()) return;
        try {
            SectorAPI s = Global.getSector();
            CampaignFleetAPI me = s.getPlayerFleet();
            LocationAPI here = me == null ? null : me.getContainingLocation();
            if (here == null) return;
            long now = System.currentTimeMillis();
            MapLive.Fleets state = new MapLive.Fleets();
            state.location = here.getId();
            state.seconds = seconds;
            state.sensors = senses(me.getSensorStrength(), me.getSensorRangeMod());
            state.transponder = me.isTransponderOn();
            state.vx = me.getVelocity().x;
            state.vy = me.getVelocity().y;
            Set<Integer> seen = new HashSet<Integer>();
            describe(me, 0, now);
            seen.add(0);
            for (CampaignFleetAPI f : here.getFleets()) {
                try {
                    if (f == me || f.getId() == null || f.isHidden() || f.isExpired()) continue;
                    float shown = f.getSensorFaderBrightness(), contact = f.getSensorContactFaderBrightness();
                    if (shown * contact <= 0.004f) continue;
                    MapLive.Fleet m = new MapLive.Fleet();
                    m.num = number(f.getId());
                    m.x = f.getLocation().x;
                    m.y = f.getLocation().y;
                    m.facing = f.getFacing();
                    m.shown = shown;
                    m.contact = contact;
                    m.vx = f.getVelocity().x;
                    m.vy = f.getVelocity().y;
                    if (Float.isNaN(m.x) || Float.isNaN(m.y) || Float.isNaN(m.facing)) continue;
                    describe(f, m.num, now);
                    seen.add(m.num);
                    state.list.add(m);
                } catch (Throwable t) { complain("a fleet", t); }
            }
            things(here, now);
            byte[] out = null;
            StringBuilder mark = new StringBuilder(state.location).append('|').append(seconds);
            for (MapLive.Fleet f : state.list) mark.append('|').append(f.num).append(',').append(f.x).append(',').append(f.y).append(',').append(f.facing).append(',').append(f.contact).append(',').append(f.shown);
            String key = mark.toString();
            for (int i = 0; i < players.size(); i++) {
                HostSession.Player p = players.get(i);
                Told t = tolds.get(i);
                for (Integer n : seen) { // what a fleet is goes ahead of where it is
                    String m = marks.get(n);
                    if (m == null || m.equals(t.fleets.get(n))) continue;
                    p.conn.send(Msg.MAP_FLEET, abouts.get(n));
                    t.fleets.put(n, m);
                }
                if (things != null && (!thingsMark.equals(t.things) || t.thingsAt != thingsSeconds)) {
                    p.conn.send(Msg.MAP_THINGS, things);
                    t.things = thingsMark;
                    t.thingsAt = thingsSeconds;
                }
                if (key.equals(t.state) && now - t.stateAt < 2000) continue;
                if (out == null) out = state.encode();
                if (p.conn.sendDroppable(Msg.MAP_FLEETS, out)) { t.state = key; t.stateAt = now; }
            }
        } catch (Throwable t) { complain("what moves", t); }
    }

    private void complain(String what, Throwable t) {
        if (failures++ == 0) Global.getLogger(MapTell.class).warn("Wingman map: " + what + " could not be told to friends on the map (not logged again)", t);
    }

    private static MapLive.Senses senses(float base, StatBonus b) {
        MapLive.Senses s = new MapLive.Senses();
        s.base = base;
        if (b != null) { s.flat = b.getFlatBonus(); s.percent = b.getPercentMod(); s.mult = b.getMult(); }
        return s;
    }

    /** What this fleet is, looked at about once a second (one that is new at once). */
    private void describe(CampaignFleetAPI f, int num, long now) {
        Long at = looked.get(num);
        if (at != null && now - at < EVERY_MS) return;
        looked.put(num, now + num % 7 * 30L); // (not all in the same frame)
        MapLive.About a = new MapLive.About();
        a.num = num;
        a.id = f.getId() == null ? "" : f.getId();
        a.name = f.getName() == null ? "" : f.getName();
        a.faction = f.getFaction() == null ? "" : f.getFaction().getId();
        a.transponder = f.isTransponderOn();
        a.station = f.isStationMode();
        a.plainName = f.isNoFactionInName();
        a.profile = senses(f.getSensorProfile(), f.getDetectedRangeMod());
        for (FleetMemberAPI m : f.getFleetData().getMembersListCopy()) {
            if (m.isFighterWing()) continue;
            MapLive.Ship s = new MapLive.Ship();
            s.id = m.getId() == null ? "" : m.getId();
            s.hullId = m.getVariant() == null ? m.getHullId() : m.getVariant().getHullSpec().getHullId();
            s.name = m.getShipName() == null ? "" : m.getShipName();
            s.flagship = m.isFlagship();
            s.mothballed = m.isMothballed();
            a.ships.add(s);
        }
        byte[] b = a.encode();
        String mark = Long.toHexString(sum(b)) + "/" + b.length;
        marks.put(num, mark);
        abouts.put(num, b);
    }

    private static long sum(byte[] b) {
        long h = 1125899906842597L;
        for (int i = 0; i < b.length; i++) h = h * 31 + b[i];
        return h;
    }

    /** What else is here: looked over about once a second; made afresh when it changed, or its places are old. */
    private void things(LocationAPI here, long now) {
        if (now - thingsLooked < EVERY_MS && thingsMark.startsWith(here.getId() + "|")) return;
        thingsLooked = now;
        MapLive.Things all = new MapLive.Things();
        all.location = here.getId();
        all.seconds = seconds;
        long h = 7;
        Set<String> had = new HashSet<String>();
        for (SectorEntityToken e : here.getAllEntities()) {
            try {
                String id = e.getId();
                if (id == null || id.isEmpty() || e instanceof CampaignFleetAPI || e instanceof AsteroidAPI || e.isExpired() || !had.add(id)) continue;
                MapLive.Thing t = new MapLive.Thing();
                t.id = id;
                t.x = e.getLocation().x;
                t.y = e.getLocation().y;
                t.facing = e.getFacing();
                if (Float.isNaN(t.x) || Float.isNaN(t.y) || Float.isNaN(t.facing) || Math.abs(t.facing) > 1e6f || Math.abs(t.x) > 1e7f || Math.abs(t.y) > 1e7f) continue;
                t.orbits = e.getOrbit() != null;
                if (t.orbits) t.angle = e.getCircularOrbitAngle();
                t.custom = e instanceof CustomCampaignEntityAPI;
                t.seen = !e.hasSensorProfile() || e.getSensorFaderBrightness() * e.getSensorContactFaderBrightness() > 0.004f;
                if (t.custom && t.seen) {
                    t.type = e.getCustomEntityType() == null ? "" : e.getCustomEntityType();
                    t.name = e.getName() == null ? "" : e.getName();
                    t.faction = e.getFaction() == null ? "" : e.getFaction().getId();
                    SectorEntityToken round = t.orbits ? e.getOrbitFocus() : null;
                    if (round != null && round.getId() != null && round.getContainingLocation() == here) {
                        float dx = t.x - round.getLocation().x, dy = t.y - round.getLocation().y, days = e.getCircularOrbitPeriod();
                        t.radius = (float) Math.sqrt(dx * dx + dy * dy);
                        if (days != 0f && Math.abs(days) < 1e6f && t.radius < 1e6f) { t.focus = round.getId(); t.period = days; } // (not a number: neither holds)
                        else t.radius = 0f;
                    }
                }
                all.list.add(t);
                h = h * 31 + id.hashCode() * 4L + (t.seen ? 1 : 0) + (t.orbits ? 2 : 0);
                if (!t.orbits && !(e instanceof CampaignTerrainAPI)) h = h * 31 + Math.round(t.x) * 7919L + Math.round(t.y);
            } catch (Throwable x) { complain("something in " + here.getId(), x); }
        }
        String mark = here.getId() + "|" + Long.toHexString(h);
        if (mark.equals(thingsMark) && seconds - thingsSeconds < THINGS_AGAIN) return;
        thingsMark = mark;
        thingsSeconds = seconds;
        things = all.encode();
    }
}
