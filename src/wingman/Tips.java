package wingman;

import java.awt.Color;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.ShipAPI.HullSize;
import com.fs.starfarer.api.combat.WeaponAPI;
import com.fs.starfarer.api.loading.Description;
import com.fs.starfarer.api.loading.FighterWingSpecAPI;
import com.fs.starfarer.api.loading.HullModSpecAPI;
import com.fs.starfarer.api.loading.WeaponSpecAPI;

/**
 * Pop-ups over weapons, fighter wings and hull mods, as the game's refit screen has: the name, what it is, its
 * numbers (range, damage, damage per second, flux, ammo; fighters, refit time; ordnance points) and the game's own
 * description. Read from this PC's game (the same mods as the host's), worked out once per item and kept.
 */
final class Tips {
    private Tips() {}

    /** One pop-up's content. */
    private static final class Tip {
        String title = "", kind = "", text = "";
        final List<String[]> stats = new ArrayList<String[]>();
        /** A fighter wing's craft weapons, as the game's own pop-up lists them: "2x Light Machine Gun", and what it is. */
        final List<String[]> arms = new ArrayList<String[]>();
        /** What it changes on the ship it is shown for: each part's heading and its numbers, before and after. */
        final List<Section> sections = new ArrayList<Section>();
    }

    private static final class Section {
        final String title;
        final List<ShipEffects.Change> changes;
        final String note;

        Section(String title, List<ShipEffects.Change> changes, String note) {
            this.title = title;
            this.changes = changes == null ? new ArrayList<ShipEffects.Change>() : changes;
            this.note = note == null ? "" : note;
        }
    }

    /** The ship the screen is showing (set each frame before hover()): pop-ups say what changes on it. */
    private static ShipEffects.Ship ship, hoverShip;

    static void ship(ShipEffects.Ship s) { ship = s; }

    /** Say the mouse is over an officer's skill this frame (on the ship 'on', if known). */
    static void hoverSkill(String skillId, ShipEffects.Ship on) {
        if (skillId == null || skillId.isEmpty()) return;
        hoverKey = "k:" + skillId;
        hoverMod = false;
        hoverSize = "";
        hoverOp = -1;
        hoverShip = on;
    }

    private static final Map<String, Tip> made = new HashMap<String, Tip>();

    /** What is under the mouse this frame, and since when (a pop-up shows after a short wait, as the game's do). */
    private static String hoverKey = "", lastKey = "";
    private static boolean hoverMod;
    private static String hoverSize = "";
    private static int hoverOp = -1;
    private static long since;

    /** Say what the mouse is over this frame: an item key ("w:" weapon, "f:" wing) or a hull mod id. */
    static void hover(String key, boolean mod, String hullSize, int op) {
        if (key == null || key.isEmpty()) return;
        hoverKey = key;
        hoverMod = mod;
        hoverSize = hullSize == null ? "" : hullSize;
        hoverOp = op;
        hoverShip = ship;
    }

    /** At the end of drawing a screen: the pop-up for what the mouse was over, if it stayed there long enough. */
    static void draw() {
        String key = hoverKey;
        ShipEffects.Ship on = hoverShip;
        hoverKey = "";
        hoverShip = null;
        ship = null; // (set again by the screen next frame)
        long now = System.currentTimeMillis();
        if (key.isEmpty()) { lastKey = ""; return; }
        if (!key.equals(lastKey)) { lastKey = key; since = now; return; }
        if (now - since < 250) return;
        try {
            Tip t = tip(key, hoverMod, hoverSize, on);
            if (t != null) render(t, hoverOp);
        } catch (Throwable e) { /* no pop-up for that one */ }
    }

    private static Tip tip(String key, boolean mod, String hullSize, ShipEffects.Ship on) {
        boolean onShip = on != null && (mod || key.startsWith("k:")) && !on.hullId.isEmpty();
        String id = (mod ? "m|" + hullSize + "|" : "") + key + (onShip ? "|" + on.key() : "");
        Tip t = made.get(id);
        if (t != null) return t;
        if (made.size() > 400) made.clear();
        t = key.startsWith("k:") ? skill(key.substring(2), onShip ? on : null)
                : mod ? hullMod(key, hullSize, onShip ? on : null) : key.startsWith("f:") ? wing(key.substring(2)) : weapon(key.substring(2));
        if (t != null) made.put(id, t);
        return t;
    }

    /** "acts in battle" notes, for when a copy shows no numbers changing. */
    private static final String IN_BATTLE = "No change to these numbers outside battle: what it does acts once the battle starts (see below).";

    /** An officer's skill: its effects as the game words them, and what it changes on this ship (and elite, if it can be). */
    private static Tip skill(String id, ShipEffects.Ship on) {
        com.fs.starfarer.api.characters.SkillSpecAPI sp = Global.getSettings().getSkillSpec(id);
        Tip t = new Tip();
        t.title = sp.getName();
        t.kind = "Skill" + (sp.getGoverningAptitudeName() == null || sp.getGoverningAptitudeName().isEmpty() ? "" : ",  " + sp.getGoverningAptitudeName())
                + (sp.isElite() ? ",  can be elite" : "");
        int level = on != null && on.skills.containsKey(id) ? on.skills.get(id) : 0;
        if (on != null) {
            List<ShipEffects.Change> c = ShipEffects.skillChanges(on, id);
            String title = level > 0 ? "What it does on this ship" : "What it would do on this ship";
            t.sections.add(new Section(title, c, c == null ? "Couldn't be worked out here." : c.isEmpty() ? IN_BATTLE : ""));
            if (sp.isElite()) {
                List<ShipEffects.Change> e = ShipEffects.eliteChanges(on, id);
                if (e != null && !e.isEmpty()) t.sections.add(new Section(level >= 2 ? "Elite adds (they have it)" : "Elite would add", e, ""));
            }
        }
        StringBuilder sb = new StringBuilder();
        try {
            for (com.fs.starfarer.api.characters.SkillSpecAPI.SkillEffectSpecAPI ef : sp.getEffectsAPI()) {
                try {
                    com.fs.starfarer.api.characters.LevelBasedEffect lb = ef.getAsLevelBasedEffect();
                    if (lb == null) continue;
                    float req = ef.getRequiredSkillLevel();
                    String d = lb.getEffectDescription(Math.max(1f, req));
                    if (d == null || d.trim().isEmpty()) continue;
                    sb.append(sb.length() == 0 ? "" : "\n").append(req >= 2f ? "Elite: " : "").append(d.trim());
                } catch (Throwable x) { /* that effect unworded */ }
            }
        } catch (Throwable x) { /* none */ }
        String desc = sp.getDescription() == null ? "" : sp.getDescription().trim();
        t.text = (sb.length() > 0 ? sb.toString() + (desc.isEmpty() ? "" : "\n\n") : "") + desc;
        if (t.text.length() > 900) t.text = t.text.substring(0, 900) + "...";
        return t;
    }

    private static String num(float f) {
        if (Math.abs(f - Math.round(f)) < 0.05f) return String.valueOf(Math.round(f));
        return String.valueOf(Math.round(f * 10f) / 10f);
    }

    private static String cap(String s) {
        return s == null || s.isEmpty() ? "" : Character.toUpperCase(s.charAt(0)) + s.substring(1).toLowerCase().replace('_', ' ');
    }

    private static final int MAX_ROWS = 12;

    private static Tip weapon(String id) {
        WeaponSpecAPI w = Global.getSettings().getWeaponSpec(id);
        Tip t = new Tip();
        t.title = w.getWeaponName();
        String role = w.getPrimaryRoleStr();
        t.kind = cap(w.getSize().name()) + " " + w.getMountType().getDisplayName().toLowerCase() + (w.isBeam() ? " beam" : "")
                + (role == null || role.isEmpty() ? "" : ",  " + role) + (w.getManufacturer() == null || w.getManufacturer().isEmpty() ? "" : ",  " + w.getManufacturer());
        WeaponAPI.DerivedWeaponStatsAPI d = w.getDerivedStats();
        t.stats.add(new String[] { "Ordnance points", num(w.getOrdnancePointCost(null)) });
        t.stats.add(new String[] { "Range", num(w.getMaxRange()) });
        if (d != null) {
            if (d.getDamagePerShot() > 0f) t.stats.add(new String[] { "Damage", num(d.getDamagePerShot()) + (w.getDamageType() == null ? "" : "  " + w.getDamageType().getDisplayName().toLowerCase()) });
            if (!w.isNoDPSInTooltip() && d.getDps() > 0f) t.stats.add(new String[] { "Damage / second", num(d.getDps()) + (d.getSustainedDps() > 0f && Math.abs(d.getSustainedDps() - d.getDps()) > 1f ? "  (" + num(d.getSustainedDps()) + " sustained)" : "") });
            if (d.getEmpPerShot() > 0f) t.stats.add(new String[] { "EMP", num(d.getEmpPerShot()) });
            if (d.getFluxPerSecond() > 0f) t.stats.add(new String[] { "Flux / second", num(d.getFluxPerSecond()) });
            if (d.getFluxPerDam() > 0f) t.stats.add(new String[] { "Flux / damage", num(d.getFluxPerDam()) });
            if (d.getRoF() > 0f && !w.isBeam()) t.stats.add(new String[] { "Shots / second", num(d.getRoF()) });
        }
        if (w.getMaxAmmo() > 0 && w.getMaxAmmo() < 100000) t.stats.add(new String[] { "Ammo", String.valueOf(w.getMaxAmmo()) + (w.getAmmoPerSecond() > 0f ? "  (reloads)" : "") });
        tags(t, "w:" + id, false);
        t.text = description(id, Description.Type.WEAPON);
        return t;
    }

    private static Tip wing(String id) {
        FighterWingSpecAPI f = Global.getSettings().getFighterWingSpec(id);
        Tip t = new Tip();
        t.title = f.getWingName();
        t.kind = "Fighter wing" + (f.getRoleDesc() == null || f.getRoleDesc().isEmpty() ? "" : ",  " + f.getRoleDesc());
        try { t.stats.add(new String[] { "Ordnance points", num(f.getOpCost(null)) }); } catch (Throwable e) { /* left out */ }
        t.stats.add(new String[] { "Fighters", String.valueOf(f.getNumFighters()) });
        t.stats.add(new String[] { "Refit time", num(f.getRefitTime()) + " s" });
        try { if (f.getRange() > 0f) t.stats.add(new String[] { "Range", num(f.getRange()) }); } catch (Throwable e) { /* left out */ }
        if (f.getAttackRunRange() > 0f) t.stats.add(new String[] { "Attack run range", num(f.getAttackRunRange()) });
        try {
            com.fs.starfarer.api.combat.ShipHullSpecAPI h = f.getVariant().getHullSpec();
            t.stats.add(new String[] { "Craft", h.getHullName() });
            craft(t, h);
            t.text = description(h.getBaseHullId(), Description.Type.SHIP);
        } catch (Throwable e) { /* no craft named */ }
        try { arms(t, f.getVariant()); } catch (Throwable e) { /* no armaments listed */ }
        tags(t, "f:" + id, false);
        return t;
    }

    /** One craft's own numbers, as the game's wing pop-up has them: hull, armor, its shield or phase cloak, speed, system. */
    private static void craft(Tip t, com.fs.starfarer.api.combat.ShipHullSpecAPI h) {
        try { t.stats.add(new String[] { "Hull", num(h.getHitpoints()) }); } catch (Throwable e) { /* left out */ }
        try { t.stats.add(new String[] { "Armor", num(h.getArmorRating()) }); } catch (Throwable e) { /* left out */ }
        try {
            com.fs.starfarer.api.combat.ShieldAPI.ShieldType s = h.getShieldType();
            String d = null;
            if (s == com.fs.starfarer.api.combat.ShieldAPI.ShieldType.PHASE) d = "Phase cloak";
            else if (s == com.fs.starfarer.api.combat.ShieldAPI.ShieldType.FRONT || s == com.fs.starfarer.api.combat.ShieldAPI.ShieldType.OMNI) {
                d = cap(s.name()) + " shield";
                try { d += ",  " + Math.round(h.getShieldSpec().getArc()) + " arc"; } catch (Throwable e) { /* no arc */ }
            }
            if (d != null) t.stats.add(new String[] { "Defense", d });
        } catch (Throwable e) { /* left out */ }
        try { t.stats.add(new String[] { "Top speed", num(h.getEngineSpec().getMaxSpeed()) }); } catch (Throwable e) { /* left out */ }
        try {
            String sys = h.getShipSystemId();
            if (sys != null && !sys.isEmpty()) t.stats.add(new String[] { "System", Global.getSettings().getShipSystemSpec(sys).getName() });
        } catch (Throwable e) { /* left out */ }
    }

    /**
     * A craft's weapons, each counted once per slot it is in: the variant's fitted ones and the hull's built-in ones
     * (decorative slots left out), in the order first met. Each with its damage type, range, and PD when it is one.
     */
    private static void arms(Tip t, com.fs.starfarer.api.combat.ShipVariantAPI v) {
        com.fs.starfarer.api.combat.ShipHullSpecAPI h = v.getHullSpec();
        Map<String, String> bySlot = new java.util.LinkedHashMap<String, String>();
        for (String slot : v.getFittedWeaponSlots()) {
            String id = v.getWeaponId(slot);
            if (id != null && !id.isEmpty()) bySlot.put(slot, id);
        }
        try {
            Map<String, String> built = h.getBuiltInWeapons();
            if (built != null) for (Map.Entry<String, String> e : built.entrySet()) if (!bySlot.containsKey(e.getKey()) && e.getValue() != null) bySlot.put(e.getKey(), e.getValue());
        } catch (Throwable e) { /* the variant's only */ }
        Map<String, Integer> count = new java.util.LinkedHashMap<String, Integer>();
        for (Map.Entry<String, String> e : bySlot.entrySet()) {
            try {
                com.fs.starfarer.api.loading.WeaponSlotAPI s = h.getWeaponSlotAPI(e.getKey());
                if (s != null && (s.isDecorative() || s.isSystemSlot())) continue;
            } catch (Throwable x) { /* counted */ }
            Integer n = count.get(e.getValue());
            count.put(e.getValue(), n == null ? 1 : n + 1);
        }
        for (Map.Entry<String, Integer> e : count.entrySet()) {
            String name = e.getKey(), what = "";
            try {
                WeaponSpecAPI w = Global.getSettings().getWeaponSpec(e.getKey());
                name = w.getWeaponName();
                StringBuilder sb = new StringBuilder();
                if (w.getDamageType() != null) sb.append(w.getDamageType().getDisplayName().toLowerCase());
                if (w.getMaxRange() > 0f) sb.append(sb.length() == 0 ? "" : ",  ").append(Math.round(w.getMaxRange())).append(" range");
                if (w.getAIHints().contains(WeaponAPI.AIHints.PD) || w.getAIHints().contains(WeaponAPI.AIHints.PD_ONLY)) sb.append(",  PD");
                what = sb.toString();
            } catch (Throwable x) { /* its id then */ }
            t.arms.add(new String[] { e.getValue() + "x  " + name, what });
        }
    }

    /** The item's tags (what the refit screen's search and TAGS chips find it by), as one line. */
    private static void tags(Tip t, String key, boolean hullMod) {
        try {
            java.util.List<String> tags = RefitFilter.tagsOf(key, hullMod);
            if (tags.isEmpty()) return;
            StringBuilder sb = new StringBuilder();
            for (String tag : tags) {
                if (sb.length() > 70) { sb.append(", ..."); break; }
                sb.append(sb.length() > 0 ? ", " : "").append(tag.replace('_', ' '));
            }
            t.stats.add(new String[] { "Tags", sb.toString() });
        } catch (Throwable e) { /* left out */ }
    }

    private static Tip hullMod(String id, String hullSize, ShipEffects.Ship on) {
        HullModSpecAPI m = Global.getSettings().getHullModSpec(id);
        Tip t = new Tip();
        t.title = m.getDisplayName();
        HullSize size = HullSize.CRUISER;
        try { if (!hullSize.isEmpty()) size = HullSize.valueOf(hullSize); } catch (Throwable e) { /* a cruiser's numbers */ }
        t.kind = "Hull mod" + (m.getManufacturer() == null || m.getManufacturer().isEmpty() ? "" : ",  " + m.getManufacturer());
        t.stats.add(new String[] { "Ordnance points", String.valueOf(m.getCostFor(size)) + "  (" + cap(size.name()) + ")" });
        tags(t, id, true);
        String text = "";
        try { text = m.getDescription(size); } catch (Throwable e) { /* none */ }
        if (text != null && text.contains("%s")) { // the parameters filled in from the hull mod's own code
            StringBuilder sb = new StringBuilder();
            int i = 0, at = 0, p;
            while ((p = text.indexOf("%s", at)) >= 0) {
                String v = "?";
                try { v = m.getEffect().getDescriptionParam(i, size); } catch (Throwable e) { /* unknown */ }
                sb.append(text, at, p).append(v == null ? "?" : v);
                at = p + 2;
                i++;
            }
            sb.append(text.substring(at));
            text = sb.toString();
        }
        t.text = text == null ? "" : text.replace("%%", "%");
        // its S-mod effect, as the game words it (the hull mod's own numbers filled in)
        String sm = "";
        try { sm = m.getSModDescription(size); } catch (Throwable e) { /* none */ }
        if (sm != null && !sm.trim().isEmpty()) {
            StringBuilder sb = new StringBuilder();
            int i = 0, at = 0, p;
            while ((p = sm.indexOf("%s", at)) >= 0) {
                String v = "?";
                try { v = m.getEffect().getSModDescriptionParam(i, size); } catch (Throwable e) { /* unknown */ }
                sb.append(sm, at, p).append(v == null ? "?" : v);
                at = p + 2;
                i++;
            }
            sb.append(sm.substring(at));
            boolean penalty = false;
            try { penalty = m.getEffect().isSModEffectAPenalty(); } catch (Throwable e) { /* a bonus */ }
            t.text = t.text + (t.text.isEmpty() ? "" : "\n\n") + (penalty ? "Built in (S-mod), a drawback: " : "Built in (S-mod): ") + sb.toString().replace("%%", "%").trim();
        }
        if (on != null) {
            boolean has = on.has(id);
            List<ShipEffects.Change> c = ShipEffects.modChanges(on, id);
            if (c != null || !on.builtIn(id)) {
                t.sections.add(new Section(has ? "What it does on this ship" : "What fitting it would do on this ship", c,
                        c == null ? "Couldn't be worked out here." : c.isEmpty() ? IN_BATTLE : ""));
            }
            boolean canBuildIn = !on.builtIn(id) && !m.hasTag(com.fs.starfarer.api.impl.campaign.ids.Tags.HULLMOD_DMOD);
            if (canBuildIn) {
                List<ShipEffects.Change> s = ShipEffects.sModChanges(on, id);
                if (s != null && !s.isEmpty()) t.sections.add(new Section(on.sMods.contains(id) ? "Built in (S-mod) adds" : "Building it in (S-mod) would add", s, ""));
            }
            if (!on.fluxKnown) t.kind = t.kind + "  (vents and capacitors not counted)";
        }
        if (t.text.length() > 900) t.text = t.text.substring(0, 900) + "...";
        return t;
    }

    private static String description(String id, Description.Type type) {
        try {
            Description d = Global.getSettings().getDescription(id, type);
            String s = d == null ? "" : d.getText1();
            if (s == null) return "";
            s = s.trim();
            return s.length() > 700 ? s.substring(0, 700) + "..." : s;
        } catch (Throwable e) {
            return "";
        }
    }

    /** The pop-up by the mouse, kept on the screen. 'op': the ordnance points on this ship, if known (else the item's own). */
    private static void render(Tip t, int op) {
        String body = Style.body();
        float w = t.sections.isEmpty() && t.arms.isEmpty() ? 400f : 450f, pad = 12f, inner = w - 2 * pad;
        float rowH = Style.lineHeight(body) + 3f;
        float secH = t.arms.isEmpty() ? 0f : Style.lineHeight(body) + 6f + t.arms.size() * rowH + 6f;
        for (Section s : t.sections) {
            secH += Style.lineHeight(body) + 6f + Math.min(s.changes.size(), MAX_ROWS) * rowH + (s.changes.size() > MAX_ROWS ? rowH : 0f)
                    + (s.note.isEmpty() ? 0f : Style.height(s.note, Style.SMALL_FONT, inner) + 4f) + 6f;
        }
        float h = pad + Style.lineHeight(Style.TITLE_FONT) + 4f + Style.height(t.kind, Style.SMALL_FONT, inner) + 8f
                + t.stats.size() * rowH + 6f + secH
                + (t.text.isEmpty() ? 0f : Style.height(t.text, body, inner) + 10f) + pad;
        float sw = Style.sw(), sh = Style.sh();
        String text = t.text;
        while (h > sh - 8f && text.length() > 80) { // too tall for the screen: the description is cut (the numbers stay)
            float was = Style.height(text, body, inner);
            text = text.substring(0, Math.max(80, (int) (text.length() * 0.7f))) + "...";
            h -= was - Style.height(text, body, inner);
        }
        float mx = Style.mx(), my = Style.my();
        float x = mx + 20f, y = my - h - 10f;
        if (x + w > sw - 4f) x = mx - w - 20f;
        if (y < 4f) y = Math.min(sh - h - 4f, my + 20f);
        x = Math.max(4f, x);
        Style.frame(x, y, w, h, new Color(8, 13, 20, 255), Style.EDGE, 8f);
        float top = y + h - pad;
        top = Style.text(t.title, Style.TITLE_FONT, Style.ACCENT, x + pad, top, inner) - 4f;
        top = Style.text(t.kind.toUpperCase(), Style.SMALL_FONT, Style.DIM, x + pad, top, inner) - 8f;
        Style.rule(x + pad, top + 3f, inner);
        float labelW = inner * 0.42f;
        for (int i = 0; i < t.stats.size(); i++) {
            String[] s = t.stats.get(i);
            String value = s[1];
            if (i == 0 && op >= 0 && "Ordnance points".equals(s[0])) value = op + (value.contains("  (") ? value.substring(value.indexOf("  (")) : "");
            float cy = top - i * rowH - 3f;
            Style.text(s[0], body, Style.DIM, x + pad, cy, labelW);
            Style.text(value, body, Style.TEXT, x + pad + labelW, cy, inner - labelW);
        }
        top -= t.stats.size() * rowH + 6f;
        if (!t.arms.isEmpty()) { // a wing's craft weapons: "2x  Name", then its damage type and range
            Style.rule(x + pad, top + 2f, inner);
            top = Style.text("Armaments", body, Style.ACCENT, x + pad, top - 4f, inner) - 2f;
            for (String[] a : t.arms) {
                Style.text(RefitScreen.fit(a[0], body, inner * 0.55f), body, Style.TEXT, x + pad, top, inner * 0.55f + 40f);
                Style.text(RefitScreen.fit(a[1], body, inner * 0.44f), body, Style.DIM, x + pad + inner * 0.56f, top, inner * 0.44f + 40f);
                top -= rowH;
            }
            top -= 6f;
        }
        for (Section s : t.sections) { // what it changes on this ship: name, before -> after (green better, red worse)
            Style.rule(x + pad, top + 2f, inner);
            top = Style.text(s.title, body, Style.ACCENT, x + pad, top - 4f, inner) - 2f;
            for (int i = 0; i < Math.min(s.changes.size(), MAX_ROWS); i++) {
                ShipEffects.Change c = s.changes.get(i);
                Style.text(c.label, body, Style.DIM, x + pad, top, inner * 0.55f);
                Style.text(c.before + "  \u2192  " + c.after, body, c.better ? Style.GOOD : Style.BAD, x + pad + inner * 0.56f, top, inner * 0.44f);
                top -= rowH;
            }
            if (s.changes.size() > MAX_ROWS) {
                Style.text("and " + (s.changes.size() - MAX_ROWS) + " more", body, Style.DIM, x + pad, top, inner);
                top -= rowH;
            }
            if (!s.note.isEmpty()) top = Style.text(s.note, Style.SMALL_FONT, Style.DIM, x + pad, top, inner) - 4f;
            top -= 6f;
        }
        if (!text.isEmpty()) {
            Style.rule(x + pad, top + 2f, inner);
            Style.text(text, body, Style.TEXT, x + pad, top - 6f, inner);
        }
    }
}
