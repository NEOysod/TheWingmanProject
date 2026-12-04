package wingman;

import java.awt.Color;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CustomCampaignEntityAPI;
import com.fs.starfarer.api.campaign.CustomEntitySpecAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.JumpPointAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.SectorEntityToken.VisibilityLevel;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.Tags;

import wingman.net.HostSession;
import wingman.net.Msg;
import wingman.net.RadarView;

/**
 * The host's campaign radar for joiners in the lobby (Msg.RADAR): what is around the host's fleet, as the host's
 * game shows it. Sent about once a second, only to joiners looking at the lobby's Radar page (Msg.RADAR_WATCH),
 * and at once when one starts looking. Only what the host can see goes out: fleets the host's sensors don't
 * reach are left out, and a bare sensor contact goes as a contact, without its name or faction.
 */
final class HostRadar {
    private HostRadar() {}

    private static long lastBuilt;
    private static byte[] last;
    private static boolean broken;
    private static int failures;

    /** On the game thread, each frame on the campaign map (from CampaignLobby). */
    static void advance(HostSession s) {
        if (broken) return;
        try {
            long now = System.currentTimeMillis();
            boolean anyone = false, fresh = false;
            for (HostSession.Player p : s.getPlayers()) {
                if (!p.radarWatch) { p.radarSentAt = 0L; continue; }
                anyone = true;
                if (p.radarSentAt == 0L) fresh = true;
            }
            if (!anyone) return;
            // Built once a second for everyone watching; someone who just started looking gets a fresh one at once.
            if (last == null || now - lastBuilt >= 1000L || (fresh && now - lastBuilt > 200L)) {
                lastBuilt = now;
                RadarView v = build();
                last = v == null ? null : v.encode();
            }
            if (last == null) return;
            for (HostSession.Player p : s.getPlayers()) {
                if (!p.radarWatch || (p.radarSentAt != 0L && now - p.radarSentAt < 950L)) continue;
                p.conn.send(Msg.RADAR, last);
                p.radarSentAt = now;
            }
            failures = 0;
        } catch (Throwable t) {
            if (++failures >= 30) {
                broken = true;
                Global.getLogger(HostRadar.class).error("Wingman: the radar for joiners stopped (the lobby still works)", t);
            }
        }
    }

    /** What the host's radar shows now; null outside the campaign map. */
    static RadarView build() {
        CampaignFleetAPI pf = Global.getSector() == null ? null : Global.getSector().getPlayerFleet();
        if (pf == null) return null;
        LocationAPI loc = pf.getContainingLocation();
        if (loc == null) return null;
        RadarView v = new RadarView();
        v.location = text(loc.getName());
        v.locationId = text(loc.getId());
        v.hyperspace = loc.isHyperspace();
        try { v.date = Global.getSector().getClock().getDateString(); } catch (Throwable t) { /* no date */ }
        float hx = pf.getLocation().x, hy = pf.getLocation().y;
        v.hostX = hx;
        v.hostY = hy;
        v.hostFacing = pf.getFacing();
        try { v.sensorRange = pf.getSensorStrength(); } catch (Throwable t) { /* no ring */ }
        v.hostFleet = text(pf.getName());
        v.hostShips = pf.getNumMembersFast();
        v.moving = pf.getVelocity() != null && pf.getVelocity().lengthSquared() > 4f;

        final float reach = RadarView.REACH;
        List<RadarView.Blip> all = new ArrayList<RadarView.Blip>();
        for (PlanetAPI p : loc.getPlanets()) {
            try { add(all, planet(p), p, hx, hy, reach); } catch (Throwable t) { /* skip it */ }
        }
        for (SectorEntityToken e : loc.getJumpPoints()) {
            try { add(all, jumpPoint(e), e, hx, hy, reach); } catch (Throwable t) { /* skip it */ }
        }
        for (CustomCampaignEntityAPI e : loc.getCustomEntities()) {
            try { add(all, custom(e), e, hx, hy, reach); } catch (Throwable t) { /* skip it */ }
        }
        for (CampaignFleetAPI f : loc.getFleets()) {
            if (f == pf) continue;
            try { add(all, fleet(f, pf), f, hx, hy, reach); } catch (Throwable t) { /* skip it */ }
        }
        // The nearest first: a crowded view loses its far edge, never what is close to the host.
        Collections.sort(all, new Comparator<RadarView.Blip>() {
            public int compare(RadarView.Blip a, RadarView.Blip b) {
                return Float.compare(a.x * a.x + a.y * a.y, b.x * b.x + b.y * b.y);
            }
        });
        for (int i = 0; i < all.size() && i < RadarView.MAX_BLIPS; i++) v.blips.add(all.get(i));
        return v;
    }

    private static void add(List<RadarView.Blip> all, RadarView.Blip b, SectorEntityToken e, float hx, float hy, float reach) {
        if (b == null || e.getLocation() == null) return;
        b.x = e.getLocation().x - hx;
        b.y = e.getLocation().y - hy;
        float far = reach + Math.max(0f, b.radius);
        if (Math.abs(b.x) > far || Math.abs(b.y) > far || b.x * b.x + b.y * b.y > far * far) return;
        all.add(b);
    }

    private static RadarView.Blip planet(PlanetAPI p) {
        if (p.isDiscoverable()) return null;
        RadarView.Blip b = new RadarView.Blip();
        b.kind = p.isStar() ? RadarView.STAR : RadarView.PLANET;
        b.radius = p.getRadius();
        Color c = p.getSpec() == null ? null : p.getSpec().getIconColor();
        b.color = c == null ? 0xC8C8C8 : rgb(c);
        b.name = text(p.getName());
        String type = "";
        try { type = p.isStar() ? (p.getSpec() == null ? "Star" : p.getSpec().getName()) : p.getTypeNameWithWorld(); } catch (Throwable t) { /* no type */ }
        b.sub = text(type);
        MarketAPI m = p.getMarket();
        if (m != null && !m.isPlanetConditionMarketOnly() && !m.isHidden()) {
            b.flags |= RadarView.MARKET;
            FactionAPI f = m.getFaction();
            b.sub = join(b.sub, (f == null ? "" : f.getDisplayName() + " ") + "colony, size " + m.getSize());
        }
        return b;
    }

    private static RadarView.Blip jumpPoint(SectorEntityToken e) {
        if (e.isDiscoverable()) return null;
        RadarView.Blip b = new RadarView.Blip();
        b.kind = RadarView.JUMP_POINT;
        b.radius = e.getRadius();
        b.name = text(e.getName());
        b.color = 0xFFFFFF;
        if (e instanceof JumpPointAPI) {
            JumpPointAPI j = (JumpPointAPI) e;
            if (j.isWormhole()) { b.sub = "Wormhole"; b.icon = "graphics/icons/icon_portal.png"; }
            else if (j.isGasGiantAnchor()) { b.sub = "Gravity well"; b.icon = "graphics/icons/gas_giant_well2.png"; }
            else if (j.isStarAnchor()) {
                // In hyperspace, a star system shows as its star: drawn like one, in its colour.
                SectorEntityToken star = j.getDestinationVisualEntity();
                if (star instanceof PlanetAPI && ((PlanetAPI) star).getSpec() != null) {
                    b.kind = RadarView.STAR;
                    b.color = rgb(((PlanetAPI) star).getSpec().getIconColor());
                    b.radius = Math.max(b.radius, star.getRadius() * 0.5f);
                }
                b.sub = "Star system";
            } else b.sub = "Jump point";
        } else b.sub = "Jump point";
        return b;
    }

    private static RadarView.Blip custom(CustomCampaignEntityAPI e) {
        if (e.isDiscoverable()) return null; // not found yet: the host's map doesn't show it either
        CustomEntitySpecAPI spec = e.getCustomEntitySpec();
        boolean station = e.hasTag(Tags.STATION), gate = e.hasTag(Tags.GATE);
        boolean objective = e.hasTag(Tags.COMM_RELAY) || e.hasTag(Tags.NAV_BUOY) || e.hasTag(Tags.SENSOR_ARRAY);
        MarketAPI m = e.getMarket();
        boolean market = m != null && !m.isPlanetConditionMarketOnly() && !m.isHidden();
        if (!station && !gate && !objective && !market) {
            if (spec == null || !spec.isShowIconOnMap()) return null;
            VisibilityLevel vis = e.getVisibilityLevelToPlayerFleet();
            if (vis == null || vis == VisibilityLevel.NONE) return null;
        }
        String icon = spec == null ? "" : text(spec.getIconName());
        if (icon.isEmpty() && !station && !objective && !gate && !market) return null;
        RadarView.Blip b = new RadarView.Blip();
        b.kind = station || market ? RadarView.STATION : gate ? RadarView.GATE : objective ? RadarView.OBJECTIVE : RadarView.OTHER;
        b.radius = e.getRadius();
        b.icon = icon;
        b.name = text(e.getName());
        FactionAPI f = e.getFaction();
        boolean owned = f != null && !f.isNeutralFaction();
        b.color = owned && (b.kind == RadarView.STATION || b.kind == RadarView.OBJECTIVE) ? rgb(f.getBaseUIColor()) : 0xFFFFFF;
        if (market) {
            b.flags |= RadarView.MARKET;
            FactionAPI mf = m.getFaction();
            b.sub = (mf == null ? "" : mf.getDisplayName() + " ") + "market, size " + m.getSize();
        } else if (owned) b.sub = text(f.getDisplayName());
        return b;
    }

    private static RadarView.Blip fleet(CampaignFleetAPI f, CampaignFleetAPI pf) {
        if (f.isStationMode()) return null; // a station's guns: the station itself is on the map
        VisibilityLevel vis = f.getVisibilityLevelToPlayerFleet();
        if (vis == null || vis == VisibilityLevel.NONE) return null;
        RadarView.Blip b = new RadarView.Blip();
        b.radius = f.getRadius();
        b.facing = f.getFacing();
        b.size = RadarView.sizeOf(f.getFleetPoints());
        if (vis == VisibilityLevel.SENSOR_CONTACT) {
            // What the host sees: something is there. No name, no faction, no count.
            b.kind = RadarView.CONTACT;
            b.color = 0xB4B4B4;
            b.name = "Sensor contact";
            return b;
        }
        b.kind = RadarView.FLEET;
        b.ships = f.getNumMembersFast();
        if (f.isHostileTo(pf)) b.flags |= RadarView.HOSTILE;
        if (vis == VisibilityLevel.COMPOSITION_DETAILS) {
            b.color = 0xDCDCDC;
            b.name = "Unidentified fleet";
            b.sub = b.ships + " ship" + (b.ships == 1 ? "" : "s");
            return b;
        }
        FactionAPI fac = f.getFaction();
        b.color = fac == null ? 0xDCDCDC : rgb(fac.getBaseUIColor());
        b.name = text(f.getFullName());
        if (b.name.isEmpty()) b.name = text(f.getName());
        b.sub = join(fac == null ? "" : text(fac.getDisplayName()), b.ships + " ship" + (b.ships == 1 ? "" : "s"));
        return b;
    }

    private static int rgb(Color c) { return c == null ? 0xFFFFFF : (c.getRed() << 16) | (c.getGreen() << 8) | c.getBlue(); }
    private static String text(String s) { return s == null ? "" : s; }
    private static String join(String a, String b) { return a.isEmpty() ? b : b.isEmpty() ? a : a + ", " + b; }
}
