package wingman;

import java.awt.Color;
import java.util.HashMap;
import java.util.Map;

import org.lwjgl.opengl.GL11;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.graphics.SpriteAPI;

import wingman.net.RadarView;

/**
 * The lobby's Radar page (joiner side, LobbyScreen.RADAR): the host's campaign radar as the host's game last sent
 * it (Msg.RADAR, about once a second while this page shows), drawn with the game's own map icons. Left: the radar
 * and what it shows; right: the host's intel (to come). The mouse wheel or -/+ zooms; pointing at something names it.
 */
final class RadarPanel {
    /** How far from the host's fleet the radar reaches at each zoom, in map units. */
    static final float[] ZOOMS = { 3000f, 6000f, 12000f };
    int zoom = 1;

    private static final Color DISK = new Color(3, 7, 12, 250), RING = new Color(120, 210, 255, 26),
            HATCH = new Color(120, 210, 255, 44), HOST = new Color(110, 220, 120), HOSTILE = new Color(255, 80, 70);

    void zoomIn() { zoom = Math.max(0, zoom - 1); }
    void zoomOut() { zoom = Math.min(ZOOMS.length - 1, zoom + 1); }

    /** The blip under the mouse this frame, drawn last (over everything); its centre on screen. */
    private RadarView.Blip hover;
    private boolean hoverHost;
    private float hoverX, hoverY;

    void render(LobbyScreen screen, LobbyScreen.View v, float x, float top, float w, float h) {
        hover = null;
        hoverHost = false;
        float gap = 14f;
        float intelW = Math.max(300f, Math.min(480f, w * 0.3f));
        float radarW = w - intelW - gap;
        radar(screen, v, x, top, radarW, h);
        intel(x + radarW + gap, top, intelW, h);
        tooltip(v);
    }

    // ---- the radar ----

    private void radar(LobbyScreen screen, LobbyScreen.View v, float x, float top, float w, float h) {
        RadarView r = v.radar;
        String note = r == null ? "" : r.location + "   " + age(v.radarAge);
        float y = Style.window(x, top - h, w, h, "HOST'S RADAR", note) - 12f;
        float bottom = top - h + 12f;
        float infoW = Math.max(230f, Math.min(320f, w * 0.32f));
        float hatchW = 24f;
        float areaW = w - Style.PAD - infoW - 28f - hatchW, areaH = y - bottom;
        float rad = Math.max(60f, Math.min(areaW / 2f, areaH / 2f));
        float cx = x + Style.PAD + rad, cy = bottom + areaH / 2f;

        holder(cx, cy, rad, hatchW);
        float infoX = cx + rad + hatchW + 28f;
        float infoTop = y - 4f;
        float iw = x + w - Style.PAD - infoX;

        if (r == null) {
            String wait = v.hostInBattle ? "The host is in a battle. Their radar shows here once they are back on the map."
                    : "Waiting for the host's radar...";
            float tw = Math.min(rad * 1.5f, 360f);
            Style.text(wait, Style.body(), Style.DIM, cx - tw / 2f, cy + Style.lineHeight(Style.body()), tw);
            info(screen, v, null, infoX, infoTop, iw, 0f);
            return;
        }
        boolean stale = v.hostInBattle || v.radarAge > 6000L;
        float alpha = stale ? 0.55f : 1f;
        float scale = rad / ZOOMS[zoom];

        // planets and stars as discs in their map colours, cut at the radar's edge
        for (int pass = 0; pass < 2; pass++) {
            for (RadarView.Blip b : r.blips) {
                if ((pass == 0) != (b.kind == RadarView.STAR)) continue;
                if (b.kind != RadarView.STAR && b.kind != RadarView.PLANET) continue;
                float px = cx + b.x * scale, py = cy + b.y * scale;
                float d = (float) Math.hypot(px - cx, py - cy);
                float pr = Math.max(b.kind == RadarView.STAR ? 5f : 2.5f, Math.min(rad * 0.7f, b.radius * scale));
                if (d - pr > rad) continue;
                Color c = rgb(b.color, alpha);
                if (b.kind == RadarView.STAR) { // a soft glow round it
                    disc(cx, cy, rad, px, py, pr * 2.2f, Style.alpha(c, Math.round(22 * alpha)));
                    disc(cx, cy, rad, px, py, pr * 1.5f, Style.alpha(c, Math.round(40 * alpha)));
                }
                disc(cx, cy, rad, px, py, pr, c);
                if ((b.flags & RadarView.MARKET) != 0 && d + pr + 3f < rad) circle(px, py, pr + 3f, Style.alpha(Color.WHITE, Math.round(110 * alpha)), false);
                if (d <= rad) near(b, px, py, Math.max(pr, 8f));
            }
        }
        // the host's sensor range
        float sr = r.sensorRange * scale;
        if (sr > 6f && sr < rad - 2f) circle(cx, cy, sr, Style.alpha(HOST, Math.round(70 * alpha)), true);

        // everything else as the game's map icons, fleets on top
        int[] order = { RadarView.JUMP_POINT, RadarView.GATE, RadarView.STATION, RadarView.OBJECTIVE, RadarView.OTHER, RadarView.CONTACT, RadarView.FLEET };
        for (int kind : order) {
            for (RadarView.Blip b : r.blips) {
                if (b.kind != kind) continue;
                float px = cx + b.x * scale, py = cy + b.y * scale;
                if (Math.hypot(px - cx, py - cy) > rad - 4f) continue;
                float size = size(b, scale);
                if ((b.flags & RadarView.HOSTILE) != 0) circle(px, py, size * 0.85f, Style.alpha(HOSTILE, Math.round(150 * alpha)), false);
                Color tint = b.kind == RadarView.CONTACT ? new Color(180, 180, 180) : rgb(b.color, 1f);
                float angle = b.kind == RadarView.FLEET ? b.facing - 90f : 0f;
                SpriteAPI s = LobbyScreen.sprite(iconPath(b));
                if (s != null) draw(s, px, py, size, angle, tint, alpha);
                else disc(cx, cy, rad, px, py, Math.max(2f, size * 0.3f), Style.alpha(tint, Math.round(220 * alpha)));
                near(b, px, py, Math.max(8f, size * 0.6f));
            }
        }
        // the host's fleet in the middle, in green
        SpriteAPI hs = LobbyScreen.sprite(gameIcon("icon_fleet" + hostSize(r.hostShips), "graphics/icons/fleet" + hostSize(r.hostShips) + ".png"));
        float hsz = 14f + 3f * hostSize(r.hostShips);
        if (hs != null) draw(hs, cx, cy, hsz, r.hostFacing - 90f, HOST, alpha);
        else disc(cx, cy, rad, cx, cy, 4f, HOST);
        Style.text("P1", Style.SMALL_FONT, Style.alpha(HOST, Math.round(230 * alpha)), cx + hsz * 0.6f + 3f, cy + Style.lineHeight(Style.SMALL_FONT) / 2f, 40f);
        if (hover == null && LobbyScreen.inside(cx - 10f, cy - 10f, 20f, 20f)) { hoverHost = true; hoverX = cx; hoverY = cy; }

        labels(r, cx, cy, rad, scale, alpha);
        circle(cx, cy, rad, Style.alpha(Style.ACCENT, 140), false);
        info(screen, v, r, infoX, infoTop, iw, scale);
    }

    /** The game's radar holder: hatching to the right of the circle, a dark disc and faint range rings. */
    private static void holder(float cx, float cy, float rad, float hatchW) {
        begin();
        color(HATCH);
        GL11.glLineWidth(1f);
        GL11.glBegin(GL11.GL_LINES);
        for (float yy = cy - rad + 3f; yy < cy + rad - 2f; yy += 4f) {
            float dy = yy - cy;
            float dx = (float) Math.sqrt(Math.max(0f, rad * rad - dy * dy));
            GL11.glVertex2f(cx + dx + 2f, yy);
            GL11.glVertex2f(cx + rad + hatchW, yy);
        }
        GL11.glEnd();
        color(Style.alpha(Style.ACCENT, 110));
        GL11.glBegin(GL11.GL_LINES);
        GL11.glVertex2f(cx + rad + hatchW, cy - rad); GL11.glVertex2f(cx + rad + hatchW, cy + rad);
        GL11.glVertex2f(cx, cy - rad); GL11.glVertex2f(cx + rad + hatchW, cy - rad);
        GL11.glEnd();
        GL11.glPopAttrib();
        disc(cx, cy, rad, cx, cy, rad, DISK);
        for (int i = 1; i < 4; i++) circle(cx, cy, rad * i / 4f, RING, false);
    }

    /** Names on the map: stars, colonies, stations, jump points and gates; nothing that would run off the radar. */
    private void labels(RadarView r, float cx, float cy, float rad, float scale, float alpha) {
        String font = Style.SMALL_FONT;
        float lh = Style.lineHeight(font);
        int shown = 0;
        java.util.List<float[]> taken = new java.util.ArrayList<float[]>(); // labels placed: none drawn over another
        // colonies and stations first, then stars, jump points and gates, then other planets (zoomed in)
        for (int rank = 0; rank < 3; rank++) for (RadarView.Blip b : r.blips) {
            if (shown >= 24) break;
            int want = b.kind == RadarView.STATION || (b.flags & RadarView.MARKET) != 0 ? 0
                    : b.kind == RadarView.STAR || b.kind == RadarView.JUMP_POINT || b.kind == RadarView.GATE ? 1
                    : b.kind == RadarView.PLANET && zoom == 0 ? 2 : -1;
            if (want != rank || b.name.isEmpty()) continue;
            float px = cx + b.x * scale, py = cy + b.y * scale;
            float below = b.kind == RadarView.STAR || b.kind == RadarView.PLANET ? Math.max(b.kind == RadarView.STAR ? 5f : 2.5f, Math.min(rad * 0.7f, b.radius * scale)) : size(b, scale) / 2f;
            String t = b.name.toUpperCase();
            float tw = Style.width(t, font);
            float tx = px - tw / 2f, ty = py - below - 3f;
            // all of it inside the circle
            if (Math.hypot(tx - cx, ty - cy) > rad - 2f || Math.hypot(tx + tw - cx, ty - lh - cy) > rad - 2f
                    || Math.hypot(tx - cx, ty - lh - cy) > rad - 2f || Math.hypot(tx + tw - cx, ty - cy) > rad - 2f) continue;
            boolean clash = false;
            for (float[] q : taken) if (tx < q[0] + q[2] + 4f && tx + tw + 4f > q[0] && ty > q[1] - q[3] - 2f && ty - lh - 2f < q[1]) { clash = true; break; }
            if (clash) continue;
            taken.add(new float[] { tx, ty, tw, lh });
            Color c = b.kind == RadarView.STAR || b.kind == RadarView.PLANET ? Style.DIM : rgb(b.color, 1f);
            Style.text(t, font, Style.alpha(c, Math.round(200 * alpha)), tx, ty, tw + 20f);
            shown++;
        }
    }

    /** The column right of the radar: where, when, the host's fleet, the zoom and a scale bar. */
    private void info(LobbyScreen screen, LobbyScreen.View v, RadarView r, float x, float top, float w, float scale) {
        String body = Style.body();
        float y = top;
        y = Style.section("Location", x, y, w);
        if (r == null) {
            y = Style.text("Not known yet", body, Style.DIM, x, y, w) - 10f;
        } else {
            y = Style.text(r.location.isEmpty() ? "Unknown" : r.location, Style.TITLE_FONT, Style.TEXT, x, y, w) - 2f;
            if (!r.date.isEmpty()) y = Style.text(r.date, body, Style.DIM, x, y, w);
            y -= 12f;
            y = Style.section("Host's fleet", x, y, w);
            String host = v.roster == null || v.roster.hostName.isEmpty() ? "P1" : "P1 " + v.roster.hostName;
            y = Style.text(host, body, HOST, x, y, w) - 1f;
            String size = r.hostShips > 0 ? r.hostShips + " ship" + (r.hostShips == 1 ? "" : "s") : "";
            y = Style.text(size + (size.isEmpty() ? "" : ", ") + (r.moving ? "under way" : "holding still"), body, Style.DIM, x, y, w);
            if (r.sensorRange > 0f) y = Style.text("Sensor range " + thousands(r.sensorRange) + " (green ring)", body, Style.DIM, x, y, w);
            y -= 12f;
        }
        y = Style.section("View", x, y, w);
        y = Style.text("Out to " + thousands(ZOOMS[zoom]) + " from the host's fleet", body, Style.TEXT, x, y, w) - 6f;
        float bw = 44f, bh = 28f;
        boolean canOut = zoom < ZOOMS.length - 1, canIn = zoom > 0;
        Style.button(x, y - bh, bw, bh, "-", Style.ACCENT, canOut, canOut && LobbyScreen.inside(x, y - bh, bw, bh));
        Style.button(x + bw + 6f, y - bh, bw, bh, "+", Style.ACCENT, canIn, canIn && LobbyScreen.inside(x + bw + 6f, y - bh, bw, bh));
        if (canOut) screen.hits.add(new float[] { x, y - bh, bw, bh, LobbyScreen.KEY, 12, 0 });
        if (canIn) screen.hits.add(new float[] { x + bw + 6f, y - bh, bw, bh, LobbyScreen.KEY, 13, 0 });
        Style.text("zoom", body, Style.DIM, x + 2f * bw + 16f, y - (bh - Style.lineHeight(body)) / 2f, 80f);
        y -= bh + 12f;
        if (scale > 0f) { // a scale bar: a round length about 100 pixels long
            float[] lengths = { 250f, 500f, 1000f, 2000f, 2500f, 5000f };
            float len = lengths[0];
            for (float l : lengths) if (l * scale <= Math.min(140f, w)) len = l;
            float px = len * scale;
            Style.fill(x, y - 6f, px, 2f, Style.ACCENT);
            Style.fill(x, y - 10f, 1f, 10f, Style.ACCENT);
            Style.fill(x + px - 1f, y - 10f, 1f, 10f, Style.ACCENT);
            Style.text(thousands(len), body, Style.DIM, x + px + 8f, y - 6f + Style.lineHeight(body) / 2f, 100f);
            y -= 22f;
        }
        y -= 6f;
        String status;
        Color sc;
        if (r == null) { status = "Waiting for the host's radar..."; sc = Style.DIM; }
        else if (v.hostInBattle) { status = "The host is in a battle: this is the map from before it."; sc = Style.WARN; }
        else if (v.radarAge > 6000L) { status = "No update for " + (v.radarAge / 1000L) + " s: the host's game may be busy."; sc = Style.WARN; }
        else { status = "Live: the host's game sends it every second."; sc = Style.GOOD; }
        y = Style.callout(status, sc, x, y, w) - 8f;
        Style.text("Point at anything on the radar to see what it is.", body, Style.FAINT, x, y, w);
    }

    // ---- intel (to come) ----

    private static void intel(float x, float top, float w, float h) {
        float y = Style.window(x, top - h, w, h, "INTEL", "") - 14f;
        Style.text("The host's intel goes here: bounties, missions, exploration and incoming comms.", Style.body(), Style.DIM, x + Style.PAD, y, w - 2 * Style.PAD);
    }

    // ---- pointing at things ----

    private void near(RadarView.Blip b, float px, float py, float reach) {
        float mx = Style.mx(), my = Style.my();
        float d = (float) Math.hypot(mx - px, my - py);
        if (d > reach) return;
        if (hover != null && Math.hypot(mx - hoverX, my - hoverY) <= d) return;
        hover = b;
        hoverHost = false;
        hoverX = px;
        hoverY = py;
    }

    private void tooltip(LobbyScreen.View v) {
        RadarView r = v.radar;
        if (r == null || (hover == null && !hoverHost)) return;
        String body = Style.body();
        String title, sub, dist;
        Color tc;
        if (hover != null) {
            title = hover.name.isEmpty() ? kindName(hover.kind) : hover.name;
            sub = hover.sub.isEmpty() ? (hover.name.isEmpty() ? "" : kindName(hover.kind)) : hover.sub;
            if ((hover.flags & RadarView.HOSTILE) != 0) sub = sub.isEmpty() ? "Hostile" : sub + ", hostile";
            dist = thousands((float) Math.hypot(hover.x, hover.y)) + " from the host's fleet";
            tc = hover.kind == RadarView.FLEET || hover.kind == RadarView.STATION || hover.kind == RadarView.OBJECTIVE ? brighten(rgb(hover.color, 1f)) : Style.TEXT;
        } else {
            title = r.hostFleet.isEmpty() ? "The host's fleet" : r.hostFleet;
            sub = (v.roster == null ? "P1" : "P1 " + v.roster.hostName) + (r.hostShips > 0 ? ", " + r.hostShips + " ships" : "");
            dist = r.moving ? "under way" : "holding still";
            tc = HOST;
        }
        float w = Math.max(Style.width(title, body), Math.max(Style.width(sub, body), Style.width(dist, body))) + 24f;
        w = Math.min(w, 380f);
        float lh = Style.lineHeight(body);
        float h = lh * (sub.isEmpty() ? 2 : 3) + 16f;
        float bx = hoverX + 18f, by = hoverY - h / 2f;
        if (bx + w > Style.sw() - 8f) bx = hoverX - 18f - w;
        by = Math.max(8f, Math.min(Style.sh() - h - 8f, by));
        Style.frame(bx, by, w, h, new Color(6, 10, 16, 245), Style.EDGE, 5f);
        float y = by + h - 8f;
        y = Style.text(title, body, tc, bx + 12f, y, w - 20f);
        if (!sub.isEmpty()) y = Style.text(sub, body, Style.DIM, bx + 12f, y, w - 20f);
        Style.text(dist, body, Style.FAINT, bx + 12f, y, w - 20f);
    }

    private static String kindName(int kind) {
        switch (kind) {
            case RadarView.STAR: return "Star";
            case RadarView.PLANET: return "Planet";
            case RadarView.STATION: return "Station";
            case RadarView.JUMP_POINT: return "Jump point";
            case RadarView.FLEET: return "Fleet";
            case RadarView.CONTACT: return "Sensor contact";
            case RadarView.OBJECTIVE: return "Objective";
            case RadarView.GATE: return "Gate";
            default: return "Something";
        }
    }

    // ---- the game's icons ----

    private static final Map<String, String> names = new HashMap<String, String>();

    /** A sprite path from the game's settings (category systemMap), or the vanilla one if it can't be read. */
    static String gameIcon(String id, String fallback) {
        String p = names.get(id);
        if (p != null) return p;
        try { p = Global.getSettings().getSpriteName("systemMap", id); } catch (Throwable t) { p = null; }
        if (p == null || p.isEmpty()) p = fallback;
        names.put(id, p);
        return p;
    }

    private static String iconPath(RadarView.Blip b) {
        if (!b.icon.isEmpty()) return b.icon;
        switch (b.kind) {
            case RadarView.FLEET: return gameIcon("icon_fleet" + b.size, "graphics/icons/fleet" + b.size + ".png");
            case RadarView.CONTACT: return gameIcon("sensor_contact", "graphics/icons/fleet_triangle.png");
            case RadarView.JUMP_POINT: return gameIcon("icon_jump_point", "graphics/icons/jump-point2.png");
            case RadarView.STATION: return gameIcon("icon_station", "graphics/icons/station0.png");
            default: return "";
        }
    }

    /** How big an icon is drawn, in pixels. */
    private static float size(RadarView.Blip b, float scale) {
        switch (b.kind) {
            case RadarView.FLEET: return 13f + 3f * b.size;
            case RadarView.CONTACT: return 13f;
            case RadarView.JUMP_POINT: return Math.max(16f, Math.min(34f, b.radius * scale * 2f));
            case RadarView.STATION: return 20f;
            case RadarView.GATE: return 18f;
            case RadarView.OBJECTIVE: return 17f;
            default: return 15f;
        }
    }

    private static int hostSize(int ships) {
        return ships >= 20 ? 3 : ships >= 10 ? 2 : ships >= 4 ? 1 : 0;
    }

    /** A sprite centred at (x, y), its longer side 'size' pixels, turned and tinted. */
    private static void draw(SpriteAPI s, float x, float y, float size, float angle, Color tint, float alpha) {
        float w0 = s.getWidth(), h0 = s.getHeight();
        if (w0 <= 0f || h0 <= 0f) return;
        float k = size / Math.max(w0, h0);
        s.setSize(w0 * k, h0 * k);
        s.setAngle(angle);
        s.setColor(tint);
        s.setAlphaMult(alpha);
        s.renderAtCenter(x, y);
        s.setSize(w0, h0);
        s.setAngle(0f);
        s.setAlphaMult(1f);
        s.setColor(Color.WHITE);
    }

    // ---- drawing ----

    private static void begin() {
        GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_COLOR_BUFFER_BIT | GL11.GL_LINE_BIT);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    }

    private static void color(Color c) { GL11.glColor4f(c.getRed() / 255f, c.getGreen() / 255f, c.getBlue() / 255f, c.getAlpha() / 255f); }

    /** A filled disc, its points kept inside the radar's circle (cx, cy, rad). */
    private static void disc(float cx, float cy, float rad, float x, float y, float r, Color c) {
        int n = Math.max(16, Math.min(64, Math.round(r)));
        begin();
        color(c);
        GL11.glBegin(GL11.GL_TRIANGLE_FAN);
        float[] p = inside(cx, cy, rad, x, y);
        GL11.glVertex2f(p[0], p[1]);
        for (int i = 0; i <= n; i++) {
            double a = Math.PI * 2 * i / n;
            p = inside(cx, cy, rad, x + (float) Math.cos(a) * r, y + (float) Math.sin(a) * r);
            GL11.glVertex2f(p[0], p[1]);
        }
        GL11.glEnd();
        GL11.glPopAttrib();
    }

    private static float[] inside(float cx, float cy, float rad, float x, float y) {
        float dx = x - cx, dy = y - cy;
        float d = (float) Math.sqrt(dx * dx + dy * dy);
        if (d <= rad || d <= 0f) return new float[] { x, y };
        return new float[] { cx + dx / d * rad, cy + dy / d * rad };
    }

    /** A circle's outline, dashed or not. */
    private static void circle(float x, float y, float r, Color c, boolean dashed) {
        int n = Math.max(24, Math.min(160, Math.round(r * 0.8f)));
        if (dashed) n -= n % 2;
        begin();
        color(c);
        GL11.glLineWidth(1f);
        GL11.glBegin(dashed ? GL11.GL_LINES : GL11.GL_LINE_LOOP);
        for (int i = 0; i < n; i++) {
            double a = Math.PI * 2 * i / n;
            GL11.glVertex2f(x + (float) Math.cos(a) * r, y + (float) Math.sin(a) * r);
        }
        GL11.glEnd();
        GL11.glPopAttrib();
    }

    private static Color rgb(int rgb, float alpha) {
        return new Color((rgb >> 16) & 0xFF, (rgb >> 8) & 0xFF, rgb & 0xFF, Math.max(0, Math.min(255, Math.round(255 * alpha))));
    }

    private static Color brighten(Color c) {
        return new Color(Math.min(255, c.getRed() + 40), Math.min(255, c.getGreen() + 40), Math.min(255, c.getBlue() + 40));
    }

    /** "1,240". */
    static String thousands(float v) {
        int n = Math.round(v);
        String s = String.valueOf(Math.abs(n));
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            if (i > 0 && (s.length() - i) % 3 == 0) b.append(',');
            b.append(s.charAt(i));
        }
        return (n < 0 ? "-" : "") + b;
    }

    /** "just now", "as of 12 s ago", "as of 3 min ago". */
    static String age(long ms) {
        if (ms < 0L) return "";
        if (ms < 2000L) return "just now";
        if (ms < 60000L) return "as of " + (ms / 1000L) + " s ago";
        return "as of " + (ms / 60000L) + " min ago";
    }
}
