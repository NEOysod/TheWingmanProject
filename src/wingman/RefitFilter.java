package wingman;

import java.util.Map;

import org.lwjgl.input.Keyboard;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.DamageType;
import com.fs.starfarer.api.combat.WeaponAPI;
import com.fs.starfarer.api.loading.FighterWingSpecAPI;
import com.fs.starfarer.api.loading.WeaponSpecAPI;
import com.fs.starfarer.api.loading.WingRole;

/**
 * The joiner refit screen's filters and sort for one list (weapons or fighter wings), as the Refit Filters mod puts
 * them in the game's own pickers: toggles for damage type, projectile / beam, PD / not, ammo / not (wings: their
 * craft weapons' damage types, and their role), a two-ended slider for one stat at a time (each stat keeps its own
 * limits; the slider's ends mean no limit), and a sort row. The search also finds items by design type and mod.
 * One for weapons and one for wings, kept for the session, as the mod keeps one per picker kind.
 */
final class RefitFilter {
    static final RefitFilter WEAPONS = new RefitFilter(false), WINGS = new RefitFilter(true);

    static RefitFilter of(boolean wings) { return wings ? WINGS : WEAPONS; }

    final boolean wings;

    /** The toggles: label, the group a click works within (as Refit Filters' FilterGroup), and on or off. */
    final String[] labels;
    final int[] groups;
    final boolean[] on;

    /** The slider's stats: label, and scale (lowest, highest = no limit, step); the limits set on each. */
    final String[] stats;
    final float[][] scales;
    final float[] lo, hi;
    int stat;

    /** The sort row: label, and whether a first click sorts highest first. */
    final String[] sorts;
    final boolean[] highFirst;
    int sort;
    boolean descending;

    /** Toggles' indices. */
    static final int KIN = 0, HE = 1, EN = 2, FRAG = 3;
    static final int PROJ = 4, BEAM = 5, PD = 6, NON_PD = 7, AMMO = 8, NO_AMMO = 9;
    static final int FTR = 4, BMB = 5, INT = 6, SUP = 7;

    private RefitFilter(boolean wings) {
        this.wings = wings;
        if (wings) {
            labels = new String[] { "KIN", "HE", "EN", "FRAG", "FIGHTER", "BOMBER", "INTERCEPT", "SUPPORT" };
            groups = new int[] { 0, 0, 0, 0, 1, 1, 1, 1 };
            stats = new String[] { "RANGE", "REFIT", "SIZE" };
            scales = new float[][] { { 0f, 6000f, 500f }, { 0f, 30f, 2f }, { 1f, 6f, 1f } };
            sorts = new String[] { "NAME", "OP", "RANGE", "REFIT", "SIZE" };
            highFirst = new boolean[] { false, true, true, false, true };
        } else {
            labels = new String[] { "KIN", "HE", "EN", "FRAG", "PROJ", "BEAM", "PD", "NON-PD", "AMMO", "NO AMMO" };
            groups = new int[] { 0, 0, 0, 0, 1, 1, 2, 2, 3, 3 };
            stats = new String[] { "RANGE", "DPS", "DMG", "EFF" };
            scales = new float[][] { { 0f, 1500f, 100f }, { 0f, 1000f, 100f }, { 0f, 2000f, 100f }, { 0f, 2f, 0.1f } };
            sorts = new String[] { "NAME", "OP", "RANGE", "DMG", "DPS", "EFF" };
            highFirst = new boolean[] { false, true, true, true, true, true };
        }
        on = new boolean[labels.length];
        lo = new float[stats.length];
        hi = new float[stats.length];
        reset();
    }

    /** Everything back as it started: all shown, no limits, by name (the list's own order before filters). */
    void reset() {
        java.util.Arrays.fill(on, true);
        for (int i = 0; i < stats.length; i++) { lo[i] = scales[i][0]; hi[i] = scales[i][1]; }
        stat = 0;
        sort = 0;
        descending = false;
    }

    /**
     * A toggle clicked, as Refit Filters' groups answer: the only one on in its group turns the whole group back on;
     * with Shift or Ctrl held it is turned on or off alone; else it is shown alone in its group.
     */
    void toggle(int i) {
        if (i < 0 || i >= on.length) return;
        int g = groups[i], onInGroup = 0;
        for (int k = 0; k < on.length; k++) if (groups[k] == g && on[k]) onInGroup++;
        if (onInGroup == 1 && on[i]) {
            for (int k = 0; k < on.length; k++) if (groups[k] == g) on[k] = true;
        } else if (Keyboard.isKeyDown(Keyboard.KEY_LSHIFT) || Keyboard.isKeyDown(Keyboard.KEY_RSHIFT)
                || Keyboard.isKeyDown(Keyboard.KEY_LCONTROL) || Keyboard.isKeyDown(Keyboard.KEY_RCONTROL)) {
            on[i] = !on[i];
        } else {
            for (int k = 0; k < on.length; k++) if (groups[k] == g) on[k] = k == i;
        }
    }

    /** A sort clicked: the same one again reverses it; another starts the way it is most wanted. */
    void sortBy(int i) {
        if (i < 0 || i >= sorts.length) return;
        if (i == sort) descending = !descending;
        else { sort = i; descending = highFirst[i]; }
    }

    /** The slider's value at a fraction (0 to 1) along it, on its steps. */
    float valueAt(float frac) {
        float[] s = scales[stat];
        float v = s[0] + Math.max(0f, Math.min(1f, frac)) * (s[1] - s[0]);
        v = s[0] + Math.round((v - s[0]) / s[2]) * s[2];
        return Math.max(s[0], Math.min(s[1], v));
    }

    float fraction(float v) {
        float[] s = scales[stat];
        return s[1] <= s[0] ? 0f : (v - s[0]) / (s[1] - s[0]);
    }

    /** Set one end of the shown stat's limits (the other end is pushed along, never crossed). */
    void setLimit(boolean upper, float v) {
        if (upper) { hi[stat] = v; if (lo[stat] > v) lo[stat] = v; }
        else { lo[stat] = v; if (hi[stat] < v) hi[stat] = v; }
    }

    /** How many filters are narrowing the list (toggle groups not all on, stats with a limit). */
    int active() {
        int n = 0;
        java.util.Set<Integer> off = new java.util.HashSet<Integer>();
        for (int k = 0; k < on.length; k++) if (!on[k]) off.add(groups[k]);
        n += off.size();
        for (int i = 0; i < stats.length; i++) if (lo[i] > scales[i][0] || hi[i] < scales[i][1]) n++;
        return n;
    }

    boolean sorted() { return sort != 0 || descending; }

    /** What the list's cache needs to know of this filter. */
    String signature() {
        StringBuilder sb = new StringBuilder(wings ? "f" : "w");
        for (boolean b : on) sb.append(b ? '1' : '0');
        for (int i = 0; i < stats.length; i++) sb.append('|').append(lo[i]).append('-').append(hi[i]);
        return sb.append('|').append(sort).append(descending ? 'd' : 'a').toString();
    }

    /** One end of a stat's limits as words: "300", "any", "1500+". */
    String limitText(int i, float v) {
        float[] s = scales[i];
        String t = s[2] < 1f ? String.valueOf(Math.round(v * 10f) / 10f) : String.valueOf(Math.round(v));
        return v >= s[1] ? t + "+" : t;
    }

    String rangeText(int i) {
        float[] s = scales[i];
        if (lo[i] <= s[0] && hi[i] >= s[1]) return "any";
        if (hi[i] >= s[1]) return limitText(i, lo[i]) + " or more";
        if (lo[i] <= s[0]) return "up to " + limitText(i, hi[i]);
        return limitText(i, lo[i]) + " - " + limitText(i, hi[i]);
    }

    // ---- the items' numbers --------------------------------------------------------------------------------------

    /** An item's key ("w:" weapon, "f:" wing): whether the filters hide it. Items this game doesn't know stay. */
    boolean hides(String key) {
        if (key == null || key.length() < 3) return false;
        try {
            String id = key.substring(2);
            if (wings) return hidesWing(Global.getSettings().getFighterWingSpec(id));
            return hidesWeapon(Global.getSettings().getWeaponSpec(id));
        } catch (Throwable t) {
            return false;
        }
    }

    private boolean damageOff(DamageType d) {
        if (d == null) return false;
        switch (d) {
            case KINETIC: return !on[KIN];
            case HIGH_EXPLOSIVE: return !on[HE];
            case ENERGY: return !on[EN];
            case FRAGMENTATION: return !on[FRAG];
            default: return false;
        }
    }

    private static boolean outside(float v, float lo, float hi, float[] scale) {
        return (lo > scale[0] && v < lo) || (hi < scale[1] && v > hi);
    }

    private boolean hidesWeapon(WeaponSpecAPI w) {
        if (w == null) return false;
        if (damageOff(w.getDamageType())) return true;
        if (w.isBeam() ? !on[BEAM] : !on[PROJ]) return true;
        boolean pd = isPd(w);
        if (pd ? !on[PD] : !on[NON_PD]) return true;
        if (w.usesAmmo() ? !on[AMMO] : !on[NO_AMMO]) return true;
        for (int i = 0; i < stats.length; i++) if (outside(weaponStat(w, i), lo[i], hi[i], scales[i])) return true;
        return false;
    }

    static boolean isPd(WeaponSpecAPI w) {
        try {
            java.util.EnumSet<WeaponAPI.AIHints> h = w.getAIHints();
            return h.contains(WeaponAPI.AIHints.PD) || h.contains(WeaponAPI.AIHints.PD_ALSO) || h.contains(WeaponAPI.AIHints.PD_ONLY);
        } catch (Throwable t) {
            return false;
        }
    }

    private boolean hidesWing(FighterWingSpecAPI f) {
        if (f == null) return false;
        try { // a wing goes when any of its craft's weapons does damage of a type turned off (as Refit Filters does)
            com.fs.starfarer.api.combat.ShipVariantAPI v = f.getVariant();
            for (String slot : v.getFittedWeaponSlots()) {
                WeaponSpecAPI w = v.getWeaponSpec(slot);
                if (w != null && damageOff(w.getDamageType())) return true;
            }
        } catch (Throwable t) { /* no weapons known */ }
        WingRole r = null;
        try { r = f.getRole(); } catch (Throwable t) { /* no role */ }
        if ((r == WingRole.FIGHTER || r == WingRole.ASSAULT) && !on[FTR]) return true;
        if (r == WingRole.BOMBER && !on[BMB]) return true;
        if (r == WingRole.INTERCEPTOR && !on[INT]) return true;
        if (r == WingRole.SUPPORT && !on[SUP]) return true;
        for (int i = 0; i < stats.length; i++) if (outside(wingStat(f, i), lo[i], hi[i], scales[i])) return true;
        return false;
    }

    /** Weapons: range, sustained damage per second, damage per shot, damage per flux (Refit Filters' numbers). */
    private static float weaponStat(WeaponSpecAPI w, int i) {
        try {
            WeaponAPI.DerivedWeaponStatsAPI d = w.getDerivedStats();
            switch (i) {
                case 0: return w.getMaxRange();
                case 1: return d == null ? 0f : d.getSustainedDps();
                case 2: return d == null ? 0f : d.getDamagePerShot();
                default: return efficiency(w);
            }
        } catch (Throwable t) {
            return 0f;
        }
    }

    /** Damage per point of flux: a damaging weapon that makes no flux is endlessly efficient, one without damage 0. */
    static float efficiency(WeaponSpecAPI w) {
        WeaponAPI.DerivedWeaponStatsAPI d = w.getDerivedStats();
        if (d == null) return 0f;
        float fpd = d.getFluxPerDam();
        if (Float.isNaN(fpd) || (d.getDamagePerShot() <= 0f && d.getSustainedDps() <= 0f)) return 0f;
        return fpd <= 0f ? Float.POSITIVE_INFINITY : 1f / fpd;
    }

    /** Wings: engagement range, refit time, craft in the wing. */
    private static float wingStat(FighterWingSpecAPI f, int i) {
        try {
            switch (i) {
                case 0: return f.getRange();
                case 1: return f.getRefitTime();
                default: return f.getNumFighters();
            }
        } catch (Throwable t) {
            return 0f;
        }
    }

    /**
     * The sort's number for an item (NAME sorts by name, not this). OP: on this ship if known ('op'), else the
     * item's own.
     */
    float sortValue(String key, Map<String, Integer> op) {
        if (key == null || key.length() < 3) return 0f;
        try {
            String id = key.substring(2);
            String s = sorts[sort];
            if ("OP".equals(s)) {
                Integer o = op == null ? null : op.get(key);
                if (o != null) return o;
                return wings ? Global.getSettings().getFighterWingSpec(id).getOpCost(null) : Global.getSettings().getWeaponSpec(id).getOrdnancePointCost(null);
            }
            if (wings) {
                FighterWingSpecAPI f = Global.getSettings().getFighterWingSpec(id);
                return "RANGE".equals(s) ? f.getRange() : "REFIT".equals(s) ? f.getRefitTime() : f.getNumFighters();
            }
            WeaponSpecAPI w = Global.getSettings().getWeaponSpec(id);
            return "RANGE".equals(s) ? w.getMaxRange() : "DMG".equals(s) ? weaponStat(w, 2) : "DPS".equals(s) ? weaponStat(w, 1) : efficiency(w);
        } catch (Throwable t) {
            return 0f;
        }
    }

    // ---- tags (tag search: typed words and the TAGS chips) ------------------------------------------------------

    private static final Map<String, java.util.List<String>> TAGS = new java.util.HashMap<String, java.util.List<String>>();

    /**
     * An item's tags, lower case, spaces as '_', each once: for a weapon its damage type (kinetic, he, energy, frag),
     * mount type and size, beam or projectile, pd, ammo, its AI hints (strike, anti_ftr...), its own tags from
     * weapon_data.csv (weights such as "kinetic3" left out), its design type and its mod; for a wing its role, its
     * craft weapons' damage types, its own tags, design type and mod; for a hull mod its tags and UI tags (defenses,
     * engines...), design type and mod. Kept once worked out (the game's specs don't change during a session).
     * Key: "w:" weapon, "f:" wing, or a hull mod's id with hullMod set.
     */
    static java.util.List<String> tagsOf(String key, boolean hullMod) {
        if (key == null) return java.util.Collections.emptyList();
        String k = (hullMod ? "m|" : "") + key;
        java.util.List<String> t = TAGS.get(k);
        if (t != null) return t;
        java.util.LinkedHashSet<String> set = new java.util.LinkedHashSet<String>();
        try {
            if (hullMod) {
                com.fs.starfarer.api.loading.HullModSpecAPI m = Global.getSettings().getHullModSpec(key);
                for (String x : m.getTags()) add(set, x);
                try { for (String x : m.getUITags()) add(set, x); } catch (Throwable e) { /* none */ }
                add(set, m.getManufacturer());
                mod(set, m);
            } else if (key.startsWith("f:")) {
                FighterWingSpecAPI f = Global.getSettings().getFighterWingSpec(key.substring(2));
                try { if (f.getRole() != null) add(set, f.getRole() == WingRole.ASSAULT ? "fighter" : f.getRole().name()); } catch (Throwable e) { /* no role */ }
                try {
                    com.fs.starfarer.api.combat.ShipVariantAPI v = f.getVariant();
                    for (String slot : v.getFittedWeaponSlots()) {
                        WeaponSpecAPI w = v.getWeaponSpec(slot);
                        if (w != null) add(set, damage(w.getDamageType()));
                    }
                } catch (Throwable e) { /* no weapons known */ }
                for (String x : f.getTags()) if (!weight(x)) add(set, x);
                try { add(set, f.getVariant().getHullSpec().getManufacturer()); } catch (Throwable e) { /* none */ }
                mod(set, f);
            } else if (key.startsWith("w:")) {
                WeaponSpecAPI w = Global.getSettings().getWeaponSpec(key.substring(2));
                add(set, damage(w.getDamageType()));
                try { add(set, w.getMountType().name()); } catch (Throwable e) { /* none */ }
                try { add(set, w.getSize().name()); } catch (Throwable e) { /* none */ }
                add(set, w.isBeam() ? "beam" : "projectile");
                if (isPd(w)) add(set, "pd");
                if (w.usesAmmo()) add(set, "ammo");
                try { for (WeaponAPI.AIHints h : w.getAIHints()) add(set, h.name()); } catch (Throwable e) { /* none */ }
                for (String x : w.getTags()) if (!weight(x)) add(set, x);
                add(set, w.getManufacturer());
                mod(set, w);
            }
        } catch (Throwable e) { /* not known here: no tags */ }
        t = java.util.Collections.unmodifiableList(new java.util.ArrayList<String>(set));
        if (TAGS.size() > 5000) TAGS.clear();
        TAGS.put(k, t);
        return t;
    }

    /** Whether an item has this tag (as typed after '#', any case). */
    static boolean hasTag(String key, boolean hullMod, String tag) {
        return tagsOf(key, hullMod).contains(norm(tag));
    }

    static String norm(String s) {
        return s == null ? "" : s.trim().toLowerCase().replace(' ', '_');
    }

    private static void add(java.util.Set<String> set, String s) {
        String n = norm(s);
        if (!n.isEmpty() && n.length() <= 40) set.add(n);
    }

    private static void mod(java.util.Set<String> set, com.fs.starfarer.api.loading.WithSourceMod spec) {
        try {
            com.fs.starfarer.api.ModSpecAPI m = spec.getSourceMod();
            if (m != null) add(set, m.getName());
        } catch (Throwable e) { /* the game's own */ }
    }

    /** A faction's weighting tag in weapon_data.csv ("kinetic3", "strike10", "missile2"): not something to search by. */
    private static boolean weight(String tag) {
        return tag != null && !tag.isEmpty() && Character.isDigit(tag.charAt(tag.length() - 1));
    }

    static String damage(DamageType d) {
        if (d == null) return "";
        switch (d) {
            case KINETIC: return "kinetic";
            case HIGH_EXPLOSIVE: return "he";
            case ENERGY: return "energy";
            case FRAGMENTATION: return "frag";
            default: return "";
        }
    }

    /**
     * The tags to offer as chips for a list: by how many items have each, most first, leaving out those every item
     * has (they would narrow nothing) unless already chosen; the chosen ones first.
     */
    static java.util.List<String> chipTags(java.util.List<String> keys, java.util.Set<String> chosen, int max) {
        final Map<String, Integer> count = new java.util.HashMap<String, Integer>();
        int n = 0;
        for (String key : keys) {
            if (key == null) continue;
            n++;
            for (String tag : tagsOf(key, false)) {
                Integer c = count.get(tag);
                count.put(tag, c == null ? 1 : c + 1);
            }
        }
        java.util.List<String> out = new java.util.ArrayList<String>();
        for (String c : chosen) out.add(c);
        java.util.List<String> rest = new java.util.ArrayList<String>();
        for (Map.Entry<String, Integer> e : count.entrySet()) {
            if (chosen.contains(e.getKey())) continue;
            if (e.getValue() < n || n == 1) rest.add(e.getKey());
        }
        java.util.Collections.sort(rest, new java.util.Comparator<String>() {
            public int compare(String a, String b) {
                int c = count.get(b) - count.get(a);
                return c != 0 ? c : a.compareTo(b);
            }
        });
        for (String r : rest) { if (out.size() >= max) break; out.add(r); }
        return out;
    }

    /** How many of these items have the tag. */
    static int countWith(java.util.List<String> keys, String tag) {
        int c = 0;
        for (String key : keys) if (key != null && tagsOf(key, false).contains(tag)) c++;
        return c;
    }

    /** An item's design type and the mod it comes from, for the search (as Refit Filters' "search by design type"). */
    static String designOf(String key, boolean hullMod) {
        StringBuilder sb = new StringBuilder();
        try {
            com.fs.starfarer.api.loading.WithSourceMod spec;
            String maker;
            if (hullMod) {
                com.fs.starfarer.api.loading.HullModSpecAPI m = Global.getSettings().getHullModSpec(key);
                spec = m;
                maker = m.getManufacturer();
            } else if (key.startsWith("f:")) {
                FighterWingSpecAPI f = Global.getSettings().getFighterWingSpec(key.substring(2));
                spec = f;
                maker = null;
                try { maker = f.getVariant().getHullSpec().getManufacturer(); } catch (Throwable t) { /* none */ }
            } else {
                WeaponSpecAPI w = Global.getSettings().getWeaponSpec(key.substring(2));
                spec = w;
                maker = w.getManufacturer();
            }
            if (maker != null) sb.append(maker);
            try {
                com.fs.starfarer.api.ModSpecAPI mod = spec.getSourceMod();
                if (mod != null && mod.getName() != null) sb.append(' ').append(mod.getName());
            } catch (Throwable t) { /* the game's own */ }
        } catch (Throwable t) { /* not known here */ }
        return sb.toString();
    }
}
