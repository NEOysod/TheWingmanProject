package wingman.net;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Friend refit (Msg.REFIT_DATA, host -> one joiner): what a joiner's refit screen needs while the host is docked
 * at a market, built only from the host's campaign. The joiner's picked ship as it stands (with its limits worked
 * out on the host, with the host's skills), what the host can fit to it (cargo, storage, each submarket's weapons
 * and fighter LPCs), credits and story points, and the hull mods the host knows. Sent when the joiner opens the
 * refit screen (Msg.REFIT_ASK) and again whenever any of it changes. See docs/FRIEND_REFIT_DESIGN.md.
 */
public final class RefitData {
    public static final int WEAPON = 0, WING = 1;
    public static final int MAX_ITEMS = 300, MAX_MARKETS = 8, MAX_MODS = 600, MAX_SLOTS = 160, MAX_BAYS = 20, MAX_VALUES = 2000;
    /** The most of one item a stack may say it holds, and the most credits or story points believed. */
    static final int MAX_COUNT = 1000000;
    static final float MAX_CREDITS = 1e12f;

    /** A weapon or a fighter LPC, and how many. */
    public static final class Item {
        public int kind;
        public String id = "";
        public int count;
        public Item() {}
        public Item(int kind, String id, int count) { this.kind = kind; this.id = id; this.count = count; }
        public String key() { return RefitData.key(kind, id); }
    }

    /** A submarket the host could trade with here (storage is apart: see storage). */
    public static final class Market {
        public String id = "", name = "";
        /** Fraction of value added to what is bought and taken from what is sold. */
        public float tariff;
        /** The host may trade here; if not, why (as the game says it: "Requires: ... - favorable"). */
        public boolean usable = true;
        public String reason = "";
        public List<Item> stock = new ArrayList<Item>();
        /** Items (by key) this submarket won't sell, and won't buy, under its own rules. */
        public List<String> cantBuy = new ArrayList<String>(), cantSell = new ArrayList<String>();
    }

    // ---- the ship ----
    public String market = "", memberId = "", hullId = "", hullSize = "";
    /** Ordnance points the ship has and uses, with the host's skills. */
    public int opMax, opUsed;
    public int vents, caps, maxVents, maxCaps;
    /** S-mods it may have, with the host's skills. */
    public int maxSMods;
    /** Weapons by slot, as fitted (built-ins and decorations left out). */
    public List<String> fitSlots = new ArrayList<String>(), fitWeapons = new ArrayList<String>();
    /** Wings by bay, "" for an empty bay. */
    public List<String> wings = new ArrayList<String>();
    /** Hull mods fitted (not built into the hull); S-mods (built into this ship by story points); other permanent ones (D-mods). */
    public List<String> hullmods = new ArrayList<String>(), sMods = new ArrayList<String>(), permaMods = new ArrayList<String>();

    // ---- what the host has ----
    public float credits;
    public int storyPoints;
    public List<Item> cargo = new ArrayList<Item>();
    /** In the host's cargo, set aside for this joiner's wish list; and set aside for other players (not free to use). */
    public List<Item> setAside = new ArrayList<Item>(), heldForOthers = new ArrayList<Item>();

    /** How many of an item in the host's cargo aren't set aside for someone else. */
    public int freeCargo(String key) { return Math.max(0, count(cargo, key) - count(heldForOthers, key)); }
    public boolean hasStorage;
    public List<Item> storage = new ArrayList<Item>();
    public List<Market> markets = new ArrayList<Market>();
    public List<String> knownHullmods = new ArrayList<String>();
    /** Base value per unit, by item key: prices are this plus (buying) or minus (selling) the submarket's tariff. */
    public Map<String, Float> values = new LinkedHashMap<String, Float>();
    /** Ordnance points each item named costs on this ship, with the host's skills, by item key. */
    public Map<String, Integer> opCosts = new LinkedHashMap<String, Integer>();
    /** Ordnance points each hull mod (known or fitted) costs on this hull size. */
    public Map<String, Integer> modCosts = new LinkedHashMap<String, Integer>();
    /** Hull mods that can't be built in (tagged no_build_in). */
    public List<String> noBuildIn = new ArrayList<String>();
    /**
     * The ship's weapon groups as the host has them, in order (group 1 first); null from a host whose Wingman
     * doesn't send them (written last, so either side reads the other's message).
     */
    public List<Group> groups;

    /** A weapon group: its weapon slots, linked or alternating, and whether it starts on autofire. */
    public static final class Group {
        public boolean alternating, autofire;
        public List<String> slots = new ArrayList<String>();
        public Group copy() { Group g = new Group(); g.alternating = alternating; g.autofire = autofire; g.slots.addAll(slots); return g; }
        public boolean same(Group o) { return o != null && alternating == o.alternating && autofire == o.autofire && slots.equals(o.slots); }
    }

    /**
     * Loadout selectors on the ship: hidden hull mods that a mod's own hull mod swaps, one for the next in a cycle,
     * with the weapons (or hull) that go with each (Arma Armatura's arms, Diable Avionics' Virtuous). Found by the
     * host trying each step on a copy of the ship (ModRefit.Loadouts); empty from a host that doesn't send them.
     */
    public List<Loadout> loadouts = new ArrayList<Loadout>();
    /** The host sets weapon groups at once when asked (RefitRequest.groupsNow): false from a host that doesn't. */
    public boolean liveGroups;
    /** The ship's name now (an older host sends none: "", and the joiner can't rename). */
    public String shipName = "";
    /** The ship's officer, if the joiner may rename them and change their portrait (else all ""): first and last name, portrait. */
    public String officerFirst = "", officerLast = "", officerPortrait = "";
    public boolean officerEditable() { return !officerPortrait.isEmpty() || !officerFirst.isEmpty() || !officerLast.isEmpty(); }
    /**
     * Weapons the joiner can group but not change, by slot: those in built-in slots, including ones a hull mod or
     * the variant put there rather than the hull's own list (a modded ship's built-in gun). Empty from an older host.
     */
    public java.util.Map<String, String> fixedWeapons = new java.util.LinkedHashMap<String, String>();
    public static final int MAX_FIXED = 64;

    /** One selector's cycle: its options in order, the one on the ship, and what each puts in the slots it owns. */
    public static final class Loadout {
        /** What it picks ("R ARM"), from the options' names. */
        public String name = "";
        /** The option fitted now. */
        public int current;
        /** Each option: its hull mod, its name ("HEAVY RIFLE"), and the hull it puts the ship on (the same for most). */
        public List<String> mods = new ArrayList<String>(), labels = new ArrayList<String>(), hulls = new ArrayList<String>();
        /** The weapon slots the selector owns, and each option's weapon in each ("" for none), slot by slot. */
        public List<String> slots = new ArrayList<String>();
        public List<List<String>> weapons = new ArrayList<List<String>>();

        public String currentMod() { return mods.get(current); }
        public int indexOf(String mod) { return mods.indexOf(mod); }
        public String weapon(int option, String slot) {
            int i = slots.indexOf(slot);
            return i < 0 || option < 0 || option >= weapons.size() || i >= weapons.get(option).size() ? null : weapons.get(option).get(i);
        }
    }

    public static final int MAX_LOADOUTS = 8, MAX_OPTIONS = 16, MAX_LOADOUT_SLOTS = 8;

    /** The loadout an option's hull mod belongs to, or null. */
    public Loadout loadoutOf(String mod) {
        for (Loadout l : loadouts) if (l.mods.contains(mod)) return l;
        return null;
    }

    /** The loadout that owns a weapon slot, or null. */
    public Loadout loadoutOwning(String slot) {
        for (Loadout l : loadouts) if (l.slots.contains(slot)) return l;
        return null;
    }

    public static void writeLoadouts(Out o, List<Loadout> l) throws IOException {
        int n = Math.min(l.size(), MAX_LOADOUTS);
        o.writeVarInt(n);
        for (int i = 0; i < n; i++) {
            Loadout x = l.get(i);
            int k = Math.min(x.mods.size(), MAX_OPTIONS);
            o.writeUTF(cap(x.name, 60));
            o.writeVarInt(Math.max(0, Math.min(k - 1, x.current)));
            writeStrings(o, x.slots, MAX_LOADOUT_SLOTS, 100);
            o.writeVarInt(k);
            for (int j = 0; j < k; j++) {
                o.writeUTF(cap(x.mods.get(j), 100));
                o.writeUTF(cap(j < x.labels.size() ? x.labels.get(j) : x.mods.get(j), 60));
                o.writeUTF(cap(j < x.hulls.size() ? x.hulls.get(j) : "", 100));
                List<String> w = j < x.weapons.size() ? x.weapons.get(j) : new ArrayList<String>();
                for (int s = 0; s < Math.min(x.slots.size(), MAX_LOADOUT_SLOTS); s++) o.writeUTF(cap(s < w.size() ? w.get(s) : "", 100));
            }
        }
    }

    public static List<Loadout> readLoadouts(In in) throws IOException {
        int n = count(in, MAX_LOADOUTS, "loadouts");
        List<Loadout> l = new ArrayList<Loadout>();
        for (int i = 0; i < n; i++) {
            Loadout x = new Loadout();
            x.name = id(in, 60);
            int cur = in.readVarInt();
            readStrings(in, x.slots, MAX_LOADOUT_SLOTS, 100, "slots");
            int k = count(in, MAX_OPTIONS, "loadout options");
            if (k < 1 || cur < 0 || cur >= k) throw new IOException("impossible loadout");
            x.current = cur;
            for (int j = 0; j < k; j++) {
                x.mods.add(id(in, 100));
                x.labels.add(id(in, 60));
                x.hulls.add(id(in, 100));
                List<String> w = new ArrayList<String>();
                for (int s = 0; s < x.slots.size(); s++) w.add(id(in, 100));
                x.weapons.add(w);
            }
            l.add(x);
        }
        return l;
    }

    /** Most groups sent; the game's own keys go to 7. */
    public static final int MAX_GROUPS = 10;

    public static void writeGroups(Out o, List<Group> l) throws IOException {
        int n = Math.min(l.size(), MAX_GROUPS);
        o.writeVarInt(n);
        for (int i = 0; i < n; i++) {
            Group g = l.get(i);
            o.writeByte((g.alternating ? 1 : 0) | (g.autofire ? 2 : 0));
            writeStrings(o, g.slots, MAX_SLOTS, 100);
        }
    }

    public static List<Group> readGroups(In in) throws IOException {
        int n = count(in, MAX_GROUPS, "weapon groups");
        List<Group> l = new ArrayList<Group>();
        for (int i = 0; i < n; i++) {
            Group g = new Group();
            int f = in.readByte();
            g.alternating = (f & 1) != 0;
            g.autofire = (f & 2) != 0;
            readStrings(in, g.slots, MAX_SLOTS, 100, "slots");
            l.add(g);
        }
        return l;
    }

    /** The groups without empty ones at the end (the same loadout either way). */
    public static List<Group> trimmed(List<Group> l) {
        List<Group> out = new ArrayList<Group>();
        if (l == null) return out;
        for (Group g : l) out.add(g);
        while (!out.isEmpty() && out.get(out.size() - 1).slots.isEmpty()) out.remove(out.size() - 1);
        return out;
    }

    public static boolean sameGroups(List<Group> a, List<Group> b) {
        List<Group> x = trimmed(a), y = trimmed(b);
        if (x.size() != y.size()) return false;
        for (int i = 0; i < x.size(); i++) if (!x.get(i).same(y.get(i))) return false;
        return true;
    }

    public static String key(int kind, String id) { return (kind == WING ? "f:" : "w:") + id; }

    /** What one costs to buy from that submarket, or what selling one there brings. */
    public float buyPrice(Market m, String key) { Float v = values.get(key); return v == null ? 0f : Math.round(v * (1f + m.tariff)); }
    public float sellPrice(Market m, String key) { Float v = values.get(key); return v == null ? 0f : Math.round(v * Math.max(0f, 1f - m.tariff)); }

    private static String cap(String s, int n) { return s == null ? "" : s.length() > n ? s.substring(0, n) : s; }

    private static void writeStrings(Out out, List<String> l, int max, int len) throws IOException {
        int n = Math.min(l.size(), max);
        out.writeVarInt(n);
        for (int i = 0; i < n; i++) out.writeUTF(cap(l.get(i), len));
    }

    private static void writeInts(Out out, Map<String, Integer> m, int max) throws IOException {
        int n = Math.min(m.size(), max);
        out.writeVarInt(n);
        int i = 0;
        for (Map.Entry<String, Integer> e : m.entrySet()) {
            if (i++ >= n) break;
            out.writeUTF(cap(e.getKey(), 102));
            out.writeVarInt(Math.max(0, Math.min(100000, e.getValue())));
        }
    }

    private static void readInts(In in, Map<String, Integer> m, int max) throws IOException {
        int n = count(in, max, "costs");
        for (int i = 0; i < n; i++) {
            String k = id(in, 102);
            int v = in.readVarInt();
            if (v < 0 || v > 100000) throw new IOException("impossible cost");
            m.put(k, v);
        }
    }

    private static void writeItems(Out out, List<Item> l) throws IOException {
        int n = Math.min(l.size(), MAX_ITEMS);
        out.writeVarInt(n);
        for (int i = 0; i < n; i++) {
            Item it = l.get(i);
            out.writeByte(it.kind);
            out.writeUTF(cap(it.id, 100));
            out.writeVarInt(Math.max(0, Math.min(MAX_COUNT, it.count)));
        }
    }

    public byte[] encode() {
        Msg.W w = new Msg.W();
        try {
            Out o = w.out;
            o.writeUTF(cap(market, 80));
            o.writeUTF(cap(memberId, 64));
            o.writeUTF(cap(hullId, 100));
            o.writeUTF(cap(hullSize, 20));
            for (int v : new int[] { opMax, opUsed, vents, caps, maxVents, maxCaps, maxSMods }) o.writeVarInt(Math.max(0, Math.min(100000, v)));
            int nf = Math.min(Math.min(fitSlots.size(), fitWeapons.size()), MAX_SLOTS);
            o.writeVarInt(nf);
            for (int i = 0; i < nf; i++) { o.writeUTF(cap(fitSlots.get(i), 100)); o.writeUTF(cap(fitWeapons.get(i), 100)); }
            writeStrings(o, wings, MAX_BAYS, 100);
            writeStrings(o, hullmods, MAX_MODS, 100);
            writeStrings(o, sMods, MAX_MODS, 100);
            writeStrings(o, permaMods, MAX_MODS, 100);

            o.writeFloat(Math.max(-MAX_CREDITS, Math.min(MAX_CREDITS, credits)));
            o.writeVarInt(Math.max(0, Math.min(MAX_COUNT, storyPoints)));
            writeItems(o, cargo);
            o.writeBoolean(hasStorage);
            writeItems(o, storage);
            int nm = Math.min(markets.size(), MAX_MARKETS);
            o.writeByte(nm);
            for (int i = 0; i < nm; i++) {
                Market m = markets.get(i);
                o.writeUTF(cap(m.id, 64));
                o.writeUTF(cap(m.name, 60));
                o.writeFloat(Math.max(0f, Math.min(10f, m.tariff)));
                o.writeBoolean(m.usable);
                o.writeUTF(cap(m.reason, 200));
                writeItems(o, m.stock);
                writeStrings(o, m.cantBuy, MAX_ITEMS, 102);
                writeStrings(o, m.cantSell, MAX_ITEMS, 102);
            }
            writeStrings(o, knownHullmods, MAX_MODS, 100);
            int nv = Math.min(values.size(), MAX_VALUES);
            o.writeVarInt(nv);
            int i = 0;
            for (Map.Entry<String, Float> e : values.entrySet()) {
                if (i++ >= nv) break;
                o.writeUTF(cap(e.getKey(), 102));
                o.writeFloat(Math.max(0f, Math.min(MAX_CREDITS, e.getValue())));
            }
            writeInts(o, opCosts, MAX_VALUES);
            writeInts(o, modCosts, MAX_MODS);
            writeStrings(o, noBuildIn, MAX_MODS, 100);
            writeItems(o, setAside);
            writeItems(o, heldForOthers);
            if (groups != null) writeGroups(o, groups); // a host without groups stops before this
            if (groups != null) writeLoadouts(o, loadouts); // a host without loadouts stops before this
            if (groups != null) o.writeByte(liveGroups ? 1 : 0); // what the host does besides (bit 1: weapon groups at once)
            if (groups != null) { // then the weapons that can be grouped but not changed
                int n = Math.min(MAX_FIXED, fixedWeapons.size());
                o.writeShort(n);
                int k = 0;
                for (java.util.Map.Entry<String, String> e : fixedWeapons.entrySet()) {
                    if (k++ >= n) break;
                    o.writeUTF(e.getKey());
                    o.writeUTF(e.getValue());
                }
            }
            if (groups != null) { // then the ship's name, and its officer's
                o.writeUTF(cap(shipName, 64));
                o.writeUTF(cap(officerFirst, 64));
                o.writeUTF(cap(officerLast, 64));
                o.writeUTF(cap(officerPortrait, 200));
            }

        } catch (IOException ex) { throw new IllegalStateException(ex); }
        return w.done();
    }

    /** An id from the host: a short one, used only to look things up in this game's own specs. */
    private static String id(In in, int max) throws IOException {
        String s = in.readUTF();
        if (s.length() > max) throw new IOException("id too long");
        return s;
    }

    private static int count(In in, int max, String what) throws IOException {
        int n = in.readVarInt();
        if (n < 0 || n > max) throw new IOException("too many " + what);
        return n;
    }

    private static void readStrings(In in, List<String> l, int max, int len, String what) throws IOException {
        int n = count(in, max, what);
        for (int i = 0; i < n; i++) l.add(id(in, len));
    }

    private static void readItems(In in, List<Item> l) throws IOException {
        int n = count(in, MAX_ITEMS, "items");
        for (int i = 0; i < n; i++) {
            Item it = new Item();
            it.kind = in.readByte();
            if (it.kind != WEAPON && it.kind != WING) throw new IOException("unknown kind of item");
            it.id = id(in, 100);
            it.count = in.readVarInt();
            if (it.count < 0 || it.count > MAX_COUNT) throw new IOException("impossible count");
            l.add(it);
        }
    }

    private static float number(In in, float min, float max) throws IOException {
        float f = in.readFloat();
        if (f != f || f < min || f > max) throw new IOException("impossible number");
        return f;
    }

    public static RefitData decode(byte[] data) throws IOException {
        In in = Msg.reader(data);
        RefitData d = new RefitData();
        d.market = Roster.clean(in.readUTF());
        d.memberId = id(in, 64);
        d.hullId = id(in, 100);
        d.hullSize = id(in, 20);
        int[] v = new int[7];
        for (int i = 0; i < v.length; i++) {
            v[i] = in.readVarInt();
            if (v[i] < 0 || v[i] > 100000) throw new IOException("impossible number");
        }
        d.opMax = v[0]; d.opUsed = v[1]; d.vents = v[2]; d.caps = v[3]; d.maxVents = v[4]; d.maxCaps = v[5]; d.maxSMods = v[6];
        int nf = count(in, MAX_SLOTS, "weapons");
        for (int i = 0; i < nf; i++) { d.fitSlots.add(id(in, 100)); d.fitWeapons.add(id(in, 100)); }
        readStrings(in, d.wings, MAX_BAYS, 100, "bays");
        readStrings(in, d.hullmods, MAX_MODS, 100, "hull mods");
        readStrings(in, d.sMods, MAX_MODS, 100, "hull mods");
        readStrings(in, d.permaMods, MAX_MODS, 100, "hull mods");

        d.credits = number(in, -MAX_CREDITS, MAX_CREDITS);
        d.storyPoints = count(in, MAX_COUNT, "story points");
        readItems(in, d.cargo);
        d.hasStorage = in.readBoolean();
        readItems(in, d.storage);
        int nm = in.readByte() & 0xFF;
        if (nm > MAX_MARKETS) throw new IOException("too many submarkets");
        for (int i = 0; i < nm; i++) {
            Market m = new Market();
            m.id = id(in, 64);
            m.name = Roster.clean(in.readUTF());
            m.tariff = number(in, 0f, 10f);
            m.usable = in.readBoolean();
            m.reason = Roster.cleanLong(in.readUTF());
            readItems(in, m.stock);
            readStrings(in, m.cantBuy, MAX_ITEMS, 102, "items");
            readStrings(in, m.cantSell, MAX_ITEMS, 102, "items");
            d.markets.add(m);
        }
        readStrings(in, d.knownHullmods, MAX_MODS, 100, "hull mods");
        int nv = count(in, MAX_VALUES, "prices");
        for (int i = 0; i < nv; i++) {
            String k = id(in, 102);
            d.values.put(k, number(in, 0f, MAX_CREDITS));
        }
        readInts(in, d.opCosts, MAX_VALUES);
        readInts(in, d.modCosts, MAX_MODS);
        readStrings(in, d.noBuildIn, MAX_MODS, 100, "hull mods");
        readItems(in, d.setAside);
        readItems(in, d.heldForOthers);
        if (in.remaining() > 0) d.groups = readGroups(in); // (a host without groups stops here)
        if (in.remaining() > 0) d.loadouts = readLoadouts(in); // (a host without loadouts stops here)
        if (in.remaining() > 0) d.liveGroups = (in.readByte() & 1) != 0;
        if (in.remaining() > 0) { // (a host without them stops here)
            int n = in.readShort() & 0xFFFF;
            if (n > MAX_FIXED) throw new IOException("too many fixed weapons: " + n);
            for (int i = 0; i < n; i++) {
                String slot = in.readUTF(), id = in.readUTF();
                if (slot.length() > 100 || id.length() > 200) throw new IOException("fixed weapon name too long");
                d.fixedWeapons.put(slot, id);
            }
        }
        if (in.remaining() > 0) d.shipName = RefitRequest.cleanName(in.readUTF());
        if (in.remaining() > 0) {
            d.officerFirst = RefitRequest.cleanName(in.readUTF());
            d.officerLast = RefitRequest.cleanName(in.readUTF());
            d.officerPortrait = RefitRequest.cleanPortrait(in.readUTF());
        }
        return d;
    }

    /** Every item of one key the host could fit: in cargo, in storage, and for sale in usable submarkets. */
    public int available(String key) {
        int n = freeCargo(key) + count(storage, key);
        for (Market m : markets) if (m.usable && !m.cantBuy.contains(key)) n += count(m.stock, key);
        return n;
    }

    /** The submarket with that id, or null. */
    public Market market(String id) {
        for (Market m : markets) if (m.id.equals(id)) return m;
        return null;
    }

    /** The weapon fitted in a slot, or null. */
    public String weaponIn(String slot) {
        int i = fitSlots.indexOf(slot);
        return i < 0 ? null : fitWeapons.get(i);
    }

    public static int count(List<Item> l, String key) {
        int n = 0;
        for (Item it : l) if (it.key().equals(key)) n += it.count;
        return n;
    }
}
