package wingman;

import java.util.ArrayList;
import java.util.GregorianCalendar;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.AsteroidAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CustomCampaignEntityAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.combat.StatBonus;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.fleet.FleetMemberType;
import com.fs.starfarer.api.loading.VariantSource;
import com.fs.starfarer.campaign.StarSystem;
import com.fs.starfarer.campaign.fleet.CampaignFleet;

import wingman.net.MapLive;

/**
 * A joiner's copy of the host's map, kept up with it (see net/MapLive, MapTell on the host). The copy itself stands
 * still. What goes round something is moved on by the time that has passed on the host's map, with the game's own
 * orbits, so it is where the host has it whichever mod made it; fleets are put where the host says. A fleet or an
 * object that came after the copy was made is made here from its ships or its kind; what can't be is a mark with a name.
 */
final class MapFollow {
    private static final String KEY = "wingman_map";

    /** The host's map time the copy was packed at, what we show, and what we were last told. -1: not known. */
    private final double packed;
    private double shown, told;
    /** How far the orbits of each place have been moved on. */
    private final Map<String, Double> moved = new HashMap<String, Double>();
    private final Map<Integer, CampaignFleetAPI> fleets = new HashMap<Integer, CampaignFleetAPI>();
    private final Map<Integer, String> names = new HashMap<Integer, String>();
    /** Orbits and pictures that failed once: left alone from then on. */
    private final Set<Object> bad = new HashSet<Object>();
    private MapLive.Fleets state;
    private MapLive.Things things;
    private String thingsPlace = "";
    private int failures;

    /** What the host sees and we can't show: { x, y } by name, drawn by MapScreen. */
    static final class Mark {
        final String name;
        float x, y;
        Mark(String name) { this.name = name; }
    }
    private final Map<Integer, Mark> fleetMarks = new LinkedHashMap<Integer, Mark>();
    private final List<Mark> thingMarks = new ArrayList<Mark>();

    MapFollow(double packed) {
        this.packed = packed;
        shown = told = packed;
    }

    List<Mark> marks() {
        List<Mark> l = new ArrayList<Mark>(fleetMarks.values());
        l.addAll(thingMarks);
        return l;
    }

    /** How far to go of the way to where the host has something, this frame (as MapScreen moves our own fleet). */
    static float part(float dt) { return Math.min(1f, dt * 12f); }

    /** What we show moves towards what was told, without going back; more than half a day behind, at once. */
    static double ease(double shown, double told, float dt, boolean atOnce) {
        if (told <= shown) return shown;
        if (atOnce || told - shown > 5) return told;
        return shown + (told - shown) * part(dt);
    }

    /** Once a frame, with our fleet already in the host's place. 'running': the host's map is. */
    void frame(SectorAPI s, CampaignFleetAPI me, LocationAPI here, long date, float dt, boolean jumped, boolean running) {
        MapLive.Fleets f = MapLive.inbox.takeFleets();
        if (f != null) { state = f; told = Math.max(told, f.seconds); }
        MapLive.Things th = MapLive.inbox.takeThings();
        if (th != null) things = th;
        clock(s, date);
        if (jumped) { fleetMarks.clear(); thingMarks.clear(); }
        if (packed >= 0) {
            shown = ease(shown, told, dt, jumped);
            if (here.isHyperspace()) systems(s, here);
            orbits(here, jumped);
        }
        for (MapLive.About a : MapLive.inbox.takeAbouts()) about(s, me, here, a);
        if (things != null && things.location.equals(here.getId())) {
            try { things(here, things); } catch (Throwable t) { complain("what is in this place", t); }
            things = null;
        }
        if (state != null && state.location.equals(here.getId())) place(me, here, state, dt, jumped);
        if (running) views(here, dt);
    }

    private void complain(String what, Throwable t) {
        if (failures++ < 5) Global.getLogger(MapFollow.class).warn("Wingman map: " + what + " could not follow the host's", t);
    }

    private long dated = Long.MIN_VALUE;

    private void clock(SectorAPI s, long date) {
        if (date == dated) return;
        dated = date;
        try { date(s.getClock(), date); }
        catch (Throwable t) { complain("the date", t); }
    }

    /** Puts a clock at a time (below 0: the game's cycles are years long before 1970). */
    static void date(CampaignClockAPI c, long date) {
        if (c.getTimestamp() == date) return;
        GregorianCalendar cal = c.getCal();
        cal.setTimeInMillis(date);
        c.set(cal.get(1), cal.get(2), cal.get(5)); // (year, month from 0, day: the hour stays, and the clock takes it all over)
    }

    private void orbits(LocationAPI here, boolean jumped) {
        Double at = moved.get(here.getId());
        double from = at == null ? packed : at;
        float by = (float) (shown - from);
        if (by <= 0f) return;
        advance(here, by);
        if (jumped || by > 1f) try { here.updateAllOrbits(); } catch (Throwable t) { complain("orbits", t); } // (a moon was moved before its planet)
        planets(here);
    }

    private int nextSystem;
    /** On the first frame in hyperspace every system is brought up to now; then each about once a second. */
    private static final double SYSTEM_EVERY = 1;

    /** Jump points and gravity wells in hyperspace go by where their planets are inside every system, so those are moved on too. */
    private void systems(SectorAPI s, LocationAPI here) {
        List<StarSystemAPI> all = s.getStarSystems();
        if (all.isEmpty()) return;
        Double at = moved.get(here.getId());
        boolean every = shown - (at == null ? packed : at) > SYSTEM_EVERY;
        int n = every ? all.size() : 1 + all.size() / 60;
        for (int i = 0; i < n; i++) {
            StarSystemAPI y = all.get(nextSystem++ % all.size());
            Double had = moved.get(y.getId());
            float by = (float) (shown - (had == null ? packed : had));
            if (by <= 0f || !every && by < SYSTEM_EVERY) continue;
            advance(y, by);
            if (by > 10f) try { y.updateAllOrbits(); } catch (Throwable t) { complain("orbits", t); }
        }
        if (nextSystem >= all.size()) nextSystem %= all.size();
        if (every) try { // those points glide from the old place to the new one, over the time since they last heard: over at once
            float by = (float) (shown - (at == null ? packed : at));
            advance(here, by);
            for (SectorEntityToken e : new ArrayList<SectorEntityToken>(here.getAllEntities())) {
                if (e.getOrbit() instanceof StarSystem.UpdateFromSystemLocationOrbit && !bad.contains(e)) e.getOrbit().advance(by);
            }
        } catch (Throwable t) { complain("hyperspace", t); }
    }

    /** What goes round something in this place, moved on by so many seconds. */
    private void advance(LocationAPI place, float by) {
        moved.put(place.getId(), shown);
        for (SectorEntityToken e : new ArrayList<SectorEntityToken>(place.getAllEntities())) {
            if (e instanceof CampaignFleetAPI || e.getOrbit() == null || bad.contains(e)) continue;
            try { e.getOrbit().advance(by); }
            catch (Throwable t) { bad.add(e); complain(String.valueOf(e.getId()), t); }
        }
    }

    /** A planet's picture is put where the planet is only when the planet is run. */
    private void planets(LocationAPI here) {
        for (PlanetAPI p : new ArrayList<PlanetAPI>(here.getPlanets())) {
            if (bad.contains(p)) continue;
            try { p.advance(0f); }
            catch (Throwable t) { bad.add(p); complain(String.valueOf(p.getId()), t); }
        }
    }

    // ---- what is in this place ----

    private void things(LocationAPI here, MapLive.Things now) {
        Map<String, SectorEntityToken> mine = new HashMap<String, SectorEntityToken>();
        for (SectorEntityToken e : here.getAllEntities()) if (e.getId() != null && !(e instanceof AsteroidAPI) && !mine.containsKey(e.getId())) mine.put(e.getId(), e);
        Set<String> there = new HashSet<String>();
        thingMarks.clear();
        float since = packed < 0 ? 0f : (float) Math.max(-60, Math.min(60, shown - now.seconds));
        for (MapLive.Thing t : now.list) {
            there.add(t.id);
            SectorEntityToken e = mine.get(t.id);
            try {
                if (e == null) {
                    if (!t.custom || !t.seen) continue;
                    e = make(here, t);
                    if (e == null && !shows(t.type)) continue;
                    if (e != null) round(e, t, mine.containsKey(t.focus) ? mine.get(t.focus) : null);
                    if (e == null) { Mark m = new Mark(t.name); m.x = t.x; m.y = t.y; thingMarks.add(m); continue; }
                }
                if (t.orbits && e.getOrbit() != null) {
                    if (packed >= 0 && !bad.contains(e)) {
                        e.setCircularOrbitAngle(t.angle);
                        e.getOrbit().advance(since);
                    }
                } else if (e.getOrbit() == null) e.setLocation(t.x, t.y);
                e.setFacing(t.facing);
                if (e.hasSensorProfile()) {
                    e.forceSensorFaderBrightness(t.seen ? 1f : 0f);
                    e.forceSensorContactFaderBrightness(t.seen ? 1f : 0f);
                }
            } catch (Throwable x) { complain(t.id, x); }
        }
        if (!there.isEmpty() && now.list.size() < MapLive.MAX_THINGS) for (SectorEntityToken e : mine.values()) { // gone on the host since
            if (!(e instanceof CustomCampaignEntityAPI) || there.contains(e.getId())) continue;
            try { here.removeEntity(e); } catch (Throwable x) { complain(e.getId(), x); }
        }
        if (packed >= 0) try { here.updateAllOrbits(); } catch (Throwable t) { complain("orbits", t); }
        planets(here);
    }

    /** One made here goes round what it goes round on the host. (Its angle is set by the caller.) */
    private void round(SectorEntityToken e, MapLive.Thing t, SectorEntityToken focus) {
        if (focus == null || t.focus.isEmpty() || t.period == 0f || e.getOrbit() != null) return;
        e.setCircularOrbit(focus, t.angle, t.radius, t.period);
    }

    /** A player gets to see something of this kind. Mods keep helpers of theirs on the map that nobody is meant to see: no mark for those. */
    private static boolean shows(String type) {
        try {
            com.fs.starfarer.api.campaign.CustomEntitySpecAPI s = Global.getSettings().getCustomEntitySpec(type);
            return s == null || s.isShowInCampaign() && (s.isShowIconOnMap() || s.isShowNameOnMap());
        } catch (Throwable t) { return true; }
    }

    /**
     * An object that came after the copy, made from its kind. Only one whose picture is the game's own: a mod's own
     * may need what it was made with there, which isn't told, and it would fail while the game draws it. Null: a mark.
     */
    private SectorEntityToken make(LocationAPI here, MapLive.Thing t) {
        SectorEntityToken e = null;
        try {
            if (t.type.isEmpty() || Global.getSettings().getCustomEntitySpec(t.type) == null) return null;
            String faction = Global.getSector().getFaction(t.faction) == null ? "neutral" : t.faction;
            e = here.addCustomEntity(t.id, t.name, t.type, faction);
            Object plugin = e.getCustomPlugin();
            if (plugin != null && !plugin.getClass().getName().startsWith("com.fs.")) { here.removeEntity(e); return null; }
            e.setLocation(t.x, t.y);
            e.advance(0f);
            Global.getLogger(MapFollow.class).info("Wingman map: " + t.type + " came up on the host's map; made here");
            return e;
        } catch (Throwable x) {
            complain("a " + t.type, x);
            try { if (e != null) here.removeEntity(e); } catch (Throwable y) { /* stays, unseen */ }
            return null;
        }
    }

    // ---- fleets ----

    private static void senses(StatBonus b, MapLive.Senses s) {
        b.unmodify();
        if (s.flat != 0f) b.modifyFlat(KEY, s.flat);
        if (s.percent != 0f) b.modifyPercent(KEY, s.percent);
        if (s.mult != 1f) b.modifyMult(KEY, s.mult);
    }

    private void about(SectorAPI s, CampaignFleetAPI me, LocationAPI here, MapLive.About a) {
        names.put(a.num, a.name);
        CampaignFleetAPI f = a.num == 0 ? me : fleets.get(a.num);
        try {
            if (f == null) f = find(s, a.id);
            boolean made = false;
            if (f == null) {
                f = Global.getFactory().createEmptyFleet(s.getFaction(a.faction) == null ? "neutral" : a.faction, a.name, true);
                f.setId(a.id);
                made = true;
            }
            ships(f, a.ships, a.num == 0);
            if (f.getFleetData().getNumMembers() == 0) { fleets.remove(a.num); return; } // nothing of it is known here: a mark
            if (a.num != 0) {
                f.setName(a.name);
                f.setNoFactionInName(a.plainName);
                if (!made && f.getFaction() != null && !a.faction.equals(f.getFaction().getId()) && s.getFaction(a.faction) != null) f.setFaction(a.faction, false);
                if (a.station) f.setStationMode(true);
            }
            f.setTransponderOn(a.transponder);
            f.setSensorProfile(a.profile.base);
            senses(f.getDetectedRangeMod(), a.profile);
            if (a.num != 0) fleets.put(a.num, f);
            f.updateFleetView();
        } catch (Throwable t) {
            complain("the fleet " + a.name, t);
            if (a.num != 0) { CampaignFleetAPI old = fleets.remove(a.num); if (old != null) try { old.setHidden(true); } catch (Throwable x) { /* stays */ } }
        }
    }

    private static CampaignFleetAPI find(SectorAPI s, String id) {
        if (id.isEmpty()) return null;
        for (LocationAPI l : s.getAllLocations()) for (CampaignFleetAPI f : l.getFleets()) if (id.equals(f.getId())) return f;
        return null;
    }

    /** The fleet's ships as the host has them. Our own fleet always keeps a ship it can be flown with (or the game says it is lost). */
    private void ships(CampaignFleetAPI f, List<MapLive.Ship> ships, boolean own) {
        if (ships.isEmpty()) return;
        Map<String, FleetMemberAPI> mine = new HashMap<String, FleetMemberAPI>();
        for (FleetMemberAPI m : f.getFleetData().getMembersListCopy()) if (!m.isFighterWing()) mine.put(m.getId(), m);
        for (MapLive.Ship w : ships) {
            FleetMemberAPI m = mine.remove(w.id);
            if (m == null) {
                try {
                    if (Global.getSettings().getHullSpec(w.hullId) == null) continue;
                    ShipVariantAPI v = Global.getSettings().createEmptyVariant(w.hullId + "_wingman_map", Global.getSettings().getHullSpec(w.hullId));
                    m = Global.getFactory().createFleetMember(FleetMemberType.SHIP, v);
                    if (!w.id.isEmpty()) m.setId(w.id);
                    m.setShipName(w.name);
                    f.getFleetData().addFleetMember(m);
                } catch (Throwable t) { complain("a " + w.hullId, t); continue; }
            } else if (m.getVariant() != null && !w.hullId.equals(m.getVariant().getHullSpec().getHullId())) { // it was damaged or repaired since
                try {
                    if (Global.getSettings().getHullSpec(w.hullId) != null) {
                        ShipVariantAPI v = m.getVariant().clone();
                        v.setSource(VariantSource.REFIT);
                        v.setHullSpecAPI(Global.getSettings().getHullSpec(w.hullId));
                        m.setVariant(v, false, false);
                    }
                } catch (Throwable t) { complain("a " + w.hullId, t); }
            }
            if (w.flagship && !m.isFlagship()) f.getFleetData().setFlagship(m);
        }
        for (FleetMemberAPI m : mine.values()) {
            f.getFleetData().removeFleetMember(m);
            if (own && !f.isValidPlayerFleet()) { f.getFleetData().addFleetMember(m); break; }
        }
    }

    private void place(CampaignFleetAPI me, LocationAPI here, MapLive.Fleets now, float dt, boolean jumped) {
        try {
            me.setSensorStrength(now.sensors.base);
            senses(me.getSensorRangeMod(), now.sensors);
            me.setTransponderOn(now.transponder);
            moving(me, now.vx, now.vy, jumped);
        } catch (Throwable t) { complain("sensors", t); }
        Set<CampaignFleetAPI> seen = new HashSet<CampaignFleetAPI>();
        Set<Integer> marked = new HashSet<Integer>();
        for (MapLive.Fleet w : now.list) {
            CampaignFleetAPI f = fleets.get(w.num);
            if (f == null) {
                String name = names.get(w.num);
                if (name == null) continue; // (what it is comes first; this one is on its way)
                Mark m = fleetMarks.get(w.num);
                if (m == null) fleetMarks.put(w.num, m = new Mark(name));
                m.x = w.x; m.y = w.y;
                marked.add(w.num);
                continue;
            }
            try {
                boolean came = f.getContainingLocation() != here;
                if (came) {
                    if (f.getContainingLocation() != null) f.getContainingLocation().removeEntity(f);
                    here.addEntity(f);
                    f.setContainingLocation(here);
                }
                if (f.getOrbit() != null) f.setOrbit(null);
                float dx = w.x - f.getLocation().x, dy = w.y - f.getLocation().y;
                boolean put = came || jumped || f.isHidden() || dx * dx + dy * dy > 1500f * 1500f;
                float part = put ? 1f : part(dt);
                f.setLocation(f.getLocation().x + dx * part, f.getLocation().y + dy * part);
                f.setFacing(w.facing);
                moving(f, w.vx, w.vy, put);
                f.forceSensorFaderBrightness(w.shown);
                f.forceSensorContactFaderBrightness(w.contact);
                f.setHidden(null);
                seen.add(f);
            } catch (Throwable t) { complain("the fleet " + names.get(w.num), t); }
        }
        fleetMarks.keySet().retainAll(marked);
        for (CampaignFleetAPI f : new ArrayList<CampaignFleetAPI>(here.getFleets())) { // the host doesn't see it (any more)
            if (f == me || seen.contains(f) || f.isHidden()) continue;
            try { f.setHidden(true); } catch (Throwable t) { complain("a fleet out of sight", t); }
        }
    }

    /**
     * How fast a fleet goes and where to, for its engines and their trails (dark near where it is headed): the copy
     * stands still, so nothing else follows from it. The game keeps the speed twice, in the fleet and in what moves it.
     */
    private static void moving(CampaignFleetAPI f, float vx, float vy, boolean put) {
        f.setVelocity(vx, vy);
        f.getVelocity().set(vx, vy);
        f.setMoveDestination(f.getLocation().x + vx * 10f, f.getLocation().y + vy * 10f);
        if (put && f instanceof CampaignFleet && ((CampaignFleet) f).getFleetView() != null) ((CampaignFleet) f).getFleetView().clear(); // (no trail across the map)
    }

    /** The ships of the fleets in sight keep to their places in the formation and leave trails, as on a running map. */
    private void views(LocationAPI here, float dt) {
        if (dt <= 0f) return;
        for (CampaignFleetAPI f : here.getFleets()) {
            if (f.isHidden() || bad.contains(f) || !(f instanceof CampaignFleet)) continue;
            try { if (((CampaignFleet) f).getFleetView() != null) ((CampaignFleet) f).getFleetView().advance(dt); }
            catch (Throwable t) { bad.add(f); complain("a fleet's ships", t); }
        }
    }
}
