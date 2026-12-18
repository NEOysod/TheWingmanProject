package wingman;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CargoStackAPI;
import com.fs.starfarer.api.campaign.CoreUIAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI.CoreUITradeMode;
import com.fs.starfarer.api.ui.HintPanelAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.PlayerMarketTransaction;
import com.fs.starfarer.api.campaign.listeners.ListenerUtil;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.SubmarketPlugin;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.SubmarketAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.characters.SkillsChangeRemoveVentsCapsEffect;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.ids.Submarkets;
import com.fs.starfarer.api.loading.HullModSpecAPI;
import com.fs.starfarer.api.loading.VariantSource;
import com.fs.starfarer.api.loading.WeaponSlotAPI;
import com.fs.starfarer.api.loading.WeaponSpecAPI;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.util.Misc;

import wingman.api.WingmanAPI;
import wingman.net.HostSession;
import wingman.net.Msg;
import wingman.net.RefitData;
import wingman.net.RefitPlan;
import wingman.net.RefitRequest;
import wingman.net.RefitResult;

/**
 * Friend refit, host side (see docs/FRIEND_REFIT_DESIGN.md). While the host is docked at a market it can trade
 * with, joiners are told so in the roster (Roster.refitMarket) and get a Refit button for the ship they picked.
 * When one opens their refit screen (Msg.REFIT_ASK), the host checks they may, then sends what the screen shows
 * (Msg.REFIT_DATA), built only from the host's campaign; again whenever it changes, until they close it.
 *
 * Nothing here changes the host's campaign: this only reads it. Runs on the game thread, from CampaignLobby.
 */
final class FriendRefit {
    private FriendRefit() {}

    /** Players with the refit screen open: player id -> member id. */
    private static final Map<Integer, String> open = new HashMap<Integer, String>();
    /** What each of them was last sent, to send again only on a change. */
    private static final Map<Integer, byte[]> lastSent = new HashMap<Integer, byte[]>();
    private static long lastChecked, lastDiag;
    private static boolean broken;
    /** How long the game is given to settle after a screen closes, before a refit is done under it or the screen reopens (ms). */
    static final long SETTLE_MS = 400L;
    /** The ship to open the refit screen on again, over which dialog, and when. */
    private static FleetMemberAPI reopenMember;
    private static InteractionDialogAPI reopenDialog;
    private static long reopenAt;
    /** Set while Wingman reports its own trades to the markets and listeners (WishList ignores those). */
    static boolean reporting;

    /** The game's submarkets ask "may the player trade here?" of the core screen; this answers as the dialog's trade mode. */
    private static final class TradeUi implements CoreUIAPI {
        private final CoreUITradeMode mode;
        TradeUi(CoreUITradeMode mode) { this.mode = mode; }
        public CoreUITradeMode getTradeMode() { return mode; }
        public HintPanelAPI getHintPanel() { return null; }
        // Since RC10 a CoreUIAPI is a whole UI panel too. Submarket plugins only ask this one its trade mode (and the
        // hint panel), so the panel side does nothing: never shown, never added anywhere.
        public com.fs.starfarer.api.ui.PositionAPI addComponent(com.fs.starfarer.api.ui.UIComponentAPI c) { return null; }
        public void removeComponent(com.fs.starfarer.api.ui.UIComponentAPI c) { }
        public void bringComponentToTop(com.fs.starfarer.api.ui.UIComponentAPI c) { }
        public void sendToBottom(com.fs.starfarer.api.ui.UIComponentAPI c) { }
        public com.fs.starfarer.api.ui.UIComponentAPI wrapAndAdd(com.fs.starfarer.api.ui.UIComponentAPI c, com.fs.starfarer.api.util.FaderUtil f) { return c; }
        public com.fs.starfarer.api.ui.PositionAPI createPosition() { return null; }
        public void clearChildren() { }
        public List<com.fs.starfarer.api.ui.UIComponentAPI> getChildrenCopy2() { return new ArrayList<com.fs.starfarer.api.ui.UIComponentAPI>(); }
        public com.fs.starfarer.api.ui.PositionAPI getPosition() { return null; }
        public void render(float alpha) { }
        public void advance(float amount) { }
        public void setOpacity(float o) { }
        public float getOpacity() { return 0f; }
        public void focusLost() { }
        public float getWidth() { return 0f; }
        public float getHeight() { return 0f; }
        public float getX() { return 0f; }
        public float getY() { return 0f; }
        public com.fs.starfarer.api.ui.UIPanelAPI getParent() { return null; }
        public void setParent2(com.fs.starfarer.api.ui.UIPanelAPI p) { }
        public void setPosition2(com.fs.starfarer.api.ui.PositionAPI p) { }
        public void processInput(List<com.fs.starfarer.api.input.InputEventAPI> events) { }
    }

    /** The market the host is docked at, if refitting is possible there now; else null. */
    static MarketAPI dockedMarket() {
        try {
            InteractionDialogAPI dialog = Global.getSector().getCampaignUI().getCurrentInteractionDialog();
            if (dialog == null) return null;
            SectorEntityToken target = dialog.getInteractionTarget();
            MarketAPI market = target == null ? null : target.getMarket();
            if (market == null || market.isPlanetConditionMarketOnly()) return null;
            if (tradeMode(target) == CoreUITradeMode.NONE) return null; // not allowed to dock (hostile, or the market is shut)
            if (market.getSubmarketsCopy().isEmpty()) return null;
            return market;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * The submarkets a player can buy from at this market, as the trade screen lists them (no storage, no local
     * resources, no hidden or free-transfer ones), each with whether trade is open to the player there now.
     */
    static List<Object[]> submarkets(MarketAPI market) {
        List<Object[]> out = new ArrayList<Object[]>();
        if (market == null) return out;
        TradeUi ui = new TradeUi(tradeMode(market.getPrimaryEntity()));
        for (SubmarketAPI sub : market.getSubmarketsCopy()) {
            try {
                String id = sub.getSpecId();
                if (Submarkets.SUBMARKET_STORAGE.equals(id) || Submarkets.LOCAL_RESOURCES.equals(id)) continue;
                SubmarketPlugin plugin = sub.getPlugin();
                if (plugin == null || plugin.isHidden() || !plugin.showInCargoScreen() || plugin.isFreeTransfer()) continue;
                boolean enabled;
                try { enabled = plugin.isEnabled(ui); } catch (Throwable t) { enabled = false; }
                out.add(new Object[] { sub, enabled });
            } catch (Throwable t) { /* left out */ }
        }
        return out;
    }

    /** The submarket would sell this item (weapon or wing key) to the player: it isn't illegal there. */
    static boolean sells(SubmarketAPI sub, String key) {
        try {
            CargoStackAPI st = stackOf(key);
            return st != null && !sub.getPlugin().isIllegalOnSubmarket(st, SubmarketPlugin.TransferAction.PLAYER_BUY);
        } catch (Throwable t) {
            return false;
        }
    }

    /** An item's base value (its price before tariffs), 0 if unknown. */
    static float baseValue(String key) {
        try {
            String id = key.substring(2);
            return key.startsWith("f:") ? Global.getSettings().getFighterWingSpec(id).getBaseValue() : Global.getSettings().getWeaponSpec(id).getBaseValue();
        } catch (Throwable t) {
            return 0f;
        }
    }

    static CoreUITradeMode tradeMode(SectorEntityToken target) {
        try { return Misc.getTradeMode(target.getMemoryWithoutUpdate()); } catch (Throwable t) { return CoreUITradeMode.OPEN; }
    }

    /** What joiners are told: the market's name while they may refit there, else "". */
    static String availableAt(WingmanConfig cfg) {
        if (broken || !cfg.friendRefit) return "";
        MarketAPI m = dockedMarket();
        if (m == null) return "";
        String name = m.getName();
        return name == null || name.isEmpty() ? "this market" : name;
    }

    /** Why this player can't refit that member now, or null. */
    private static String refusal(HostSession.Player p, String memberId, WingmanConfig cfg) { return refusal(p, memberId, cfg, null); }

    /**
     * Why this player can't have the refit screen open on that member, or null. Docking isn't needed: away from a
     * market the joiner plans (the ship, the host's cargo, credits and story points are shown), and sends once the
     * host docks.
     */
    private static String refusalToPlan(HostSession.Player p, String memberId, WingmanConfig cfg) {
        if (!cfg.friendRefit) return "the host has switched friend refits off";
        return shipRefusal(p, memberId);
    }

    /**
     * acceptedAt: for a refit the host accepted under a core screen, the market it was docked at then. It no longer
     * needs to be docked: the host said yes while it was, and that market is still at hand.
     */
    private static String refusal(HostSession.Player p, String memberId, WingmanConfig cfg, MarketAPI acceptedAt) {
        if (!cfg.friendRefit) return "the host has switched friend refits off";
        if (dockedMarket() == null && acceptedAt == null) return "the host isn't docked at a market";
        return shipRefusal(p, memberId);
    }

    private static String shipRefusal(HostSession.Player p, String memberId) {
        if (!memberId.equals(WingmanAPI.reservedShip(p.name))) return "you can only refit the ship you picked";
        FleetMemberAPI m = member(memberId);
        if (m == null) return "that ship is no longer in the fleet";
        CampaignFleetAPI pf = Global.getSector().getPlayerFleet();
        if (pf != null && m == pf.getFlagship()) return "that is the host's flagship";
        if (m.isMothballed()) return "that ship is mothballed";
        if (m.isStation()) return "a station can't be refitted";
        return null;
    }

    private static FleetMemberAPI member(String id) {
        for (FleetMemberAPI f : CampaignLobby.fleet()) if (id.equals(f.getId())) return f;
        return null;
    }

    /** Each frame on the campaign map: answer asks, keep open screens up to date, close the ones that can't stay. */
    static void advance(HostSession s, WingmanConfig cfg) {
        if (broken) return;
        try {
            for (HostSession.Player p : s.getPlayers()) {
                byte[] rq = p.refitRequest;
                if (rq != null) { p.refitRequest = null; receive(p, rq, cfg); }
                String ask = p.refitAsk;
                if (ask == null) continue;
                p.refitAsk = null;
                if (ask.isEmpty()) { open.remove(p.id); lastSent.remove(p.id); continue; }
                String why = refusalToPlan(p, ask, cfg);
                if (why != null) {
                    p.conn.send(Msg.NOTICE, Msg.utf("Can't refit: " + why + "."));
                    open.remove(p.id);
                    continue;
                }
                open.put(p.id, ask);
                lastSent.remove(p.id);
                lastChecked = 0; // send it now
            }
            if (open.isEmpty() && pending.isEmpty()) return;
            long now = System.currentTimeMillis();
            if (now - lastChecked < 1000) return; // changes (a purchase, the cargo, the credits) show within a second
            lastChecked = now;
            keepPending(s, cfg);
            for (Iterator<Map.Entry<Integer, String>> it = open.entrySet().iterator(); it.hasNext();) {
                Map.Entry<Integer, String> e = it.next();
                HostSession.Player p = playerById(s, e.getKey());
                if (p == null) { it.remove(); lastSent.remove(e.getKey()); continue; }
                String why = refusalToPlan(p, e.getValue(), cfg);
                if (why != null) { // the pick changed, or the ship can't be refitted: the joiner's screen closes on the roster
                    it.remove();
                    lastSent.remove(p.id);
                    continue;
                }
                byte[] data = build(member(e.getValue()), dockedMarket(), p.name, null).encode(); // away from a market: no market, no storage
                if (Arrays.equals(data, lastSent.get(p.id))) continue;
                lastSent.put(p.id, data);
                p.conn.send(Msg.REFIT_DATA, data);
            }
        } catch (Throwable t) {
            broken = true;
            open.clear();
            lastSent.clear();
            Global.getLogger(FriendRefit.class).error("Wingman: friend refits stopped working and are switched off until the game is restarted", t);
        }
    }

    /**
     * The campaign this all belongs to is gone (another save loaded, or back to the title screen): every request is
     * withdrawn, and nothing waits to be done or reopened in a campaign that isn't there.
     */
    static void forgetCampaign(String why) {
        WishList.forgetCampaign();
        if (pending.isEmpty() && open.isEmpty() && lastSent.isEmpty() && reopenMember == null && reopenDialog == null && watched == null) return;
        for (Pending pd : pending.values()) send(pd.player, new RefitResult(RefitResult.WITHDRAWN, "Your refit was withdrawn: " + why));
        pending.clear();
        open.clear();
        lastSent.clear();
        reopenMember = null;
        reopenDialog = null;
        watched = null;
        reporting = false;
    }

    /** The host went into a battle: no refit screen stays open, and no request waits. */
    static void closeAll() {
        open.clear();
        lastSent.clear();
        for (Pending p : pending.values()) send(p.player, new RefitResult(RefitResult.WITHDRAWN, "The host went into a battle."));
        pending.clear();
    }

    private static HostSession.Player playerById(HostSession s, int id) {
        for (HostSession.Player p : s.getPlayers()) if (p.id == id) return p;
        return null;
    }

    // ---- what the joiner's refit screen shows ----

    /**
     * What a joiner is shown of the ship and the host's means. player: the joiner's name, for what is set aside for
     * them in the host's cargo (and for others); request: theirs, for the prices of what it names.
     */
    static RefitData build(FleetMemberAPI m, MarketAPI market, String player, RefitRequest request) {
        RefitData d = new RefitData();
        MutableCharacterStatsAPI stats = Global.getSector().getPlayerStats();
        ShipVariantAPI v = m.getVariant();
        d.market = market == null ? "" : market.getName() == null || market.getName().isEmpty() ? "this market" : market.getName();
        d.memberId = m.getId();
        try { d.shipName = m.getShipName() == null ? "" : m.getShipName(); } catch (Throwable t) { /* none */ }
        PersonAPI eo = editableOfficer(player, m);
        if (eo != null) {
            try {
                d.officerFirst = eo.getName().getFirst() == null ? "" : eo.getName().getFirst();
                d.officerLast = eo.getName().getLast() == null ? "" : eo.getName().getLast();
                d.officerPortrait = eo.getPortraitSprite() == null ? "" : eo.getPortraitSprite();
            } catch (Throwable t) { /* not editable */ }
        }
        d.hullId = m.getHullId() == null ? "" : m.getHullId();
        d.hullSize = String.valueOf(m.getHullSpec().getHullSize());
        try { d.opMax = m.getHullSpec().getOrdnancePoints(stats); } catch (Throwable t) { d.opMax = m.getHullSpec().getOrdnancePoints(null); }
        try { d.opUsed = v.computeOPCost(stats); } catch (Throwable t) { /* 0 */ }
        d.vents = v.getNumFluxVents();
        d.caps = v.getNumFluxCapacitors();
        try {
            d.maxVents = SkillsChangeRemoveVentsCapsEffect.getMaxVents(m.getHullSpec().getHullSize(), stats);
            d.maxCaps = SkillsChangeRemoveVentsCapsEffect.getMaxCaps(m.getHullSpec().getHullSize(), stats);
        } catch (Throwable t) { /* 0: unknown */ }
        try { d.maxSMods = Misc.getMaxPermanentMods(m, stats); } catch (Throwable t) { /* 0 */ }

        Set<String> keys = new LinkedHashSet<String>(); // every item named below, for its price
        for (String slot : v.getFittedWeaponSlots()) {
            String id = v.getWeaponId(slot);
            if (id == null) continue;
            try {
                WeaponSlotAPI ws = v.getSlot(slot);
                if (ws != null && (ws.isBuiltIn() || ws.isDecorative() || ws.isSystemSlot() || ws.isHidden() || ws.isStationModule())) {
                    // not the joiner's to change, but theirs to group (built in by the hull, a hull mod or the variant)
                    if (groupable(ws) && d.fixedWeapons.size() < RefitData.MAX_FIXED) d.fixedWeapons.put(slot, id);
                    continue;
                }
            } catch (Throwable t) { /* listed */ }
            d.fitSlots.add(slot);
            d.fitWeapons.add(id);
            keys.add(RefitData.key(RefitData.WEAPON, id));
        }
        int bays = 0;
        try { bays = m.getNumFlightDecks(); } catch (Throwable t) { /* none */ }
        for (int i = 0; i < bays && i < RefitData.MAX_BAYS; i++) {
            String w = null;
            try { w = v.getWingId(i); } catch (Throwable t) { /* empty */ }
            d.wings.add(w == null ? "" : w);
            if (w != null) keys.add(RefitData.key(RefitData.WING, w));
        }
        Set<String> sMods = new LinkedHashSet<String>();
        try { sMods.addAll(v.getSMods()); } catch (Throwable t) { /* none */ }
        try { sMods.addAll(v.getSModdedBuiltIns()); } catch (Throwable t) { /* none */ }
        Set<String> perma = new LinkedHashSet<String>(v.getPermaMods());
        perma.removeAll(sMods);
        Set<String> fitted = new LinkedHashSet<String>(v.getNonBuiltInHullmods());
        fitted.removeAll(perma);
        fitted.removeAll(sMods);
        d.hullmods.addAll(fitted);
        d.sMods.addAll(sMods);
        d.permaMods.addAll(perma);

        CampaignFleetAPI pf = Global.getSector().getPlayerFleet();
        d.credits = pf.getCargo().getCredits().get();
        d.storyPoints = stats.getStoryPoints();
        items(pf.getCargo(), d.cargo, keys);
        if (player != null) {
            d.setAside.addAll(PlayerItems.SET_ASIDE.mine(player, pf.getCargo()));
            d.heldForOthers.addAll(PlayerItems.SET_ASIDE.others(player, pf.getCargo()));
        }
        if (request != null) for (RefitRequest.Change c : request.changes) if (!c.item.isEmpty()) keys.add(RefitData.key(c.wing ? RefitData.WING : RefitData.WEAPON, c.item));
        if (market != null) try {
            if (Misc.playerHasStorageAccess(market)) {
                d.hasStorage = true;
                items(Misc.getStorageCargo(market), d.storage, keys);
            }
        } catch (Throwable t) { d.hasStorage = false; d.storage.clear(); }

        SubmarketPlugin.TransferAction buy = SubmarketPlugin.TransferAction.PLAYER_BUY, sell = SubmarketPlugin.TransferAction.PLAYER_SELL;
        CoreUIAPI ui = market == null ? null : new TradeUi(tradeMode(market.getPrimaryEntity()));
        List<SubmarketPlugin> plugins = new ArrayList<SubmarketPlugin>();
        for (SubmarketAPI sub : market == null ? new ArrayList<SubmarketAPI>() : market.getSubmarketsCopy()) {
            if (d.markets.size() >= RefitData.MAX_MARKETS) break;
            try {
                String id = sub.getSpecId();
                if (Submarkets.SUBMARKET_STORAGE.equals(id) || Submarkets.LOCAL_RESOURCES.equals(id)) continue;
                SubmarketPlugin pl = sub.getPlugin();
                if (pl == null || pl.isHidden() || !pl.showInCargoScreen() || pl.isFreeTransfer()) continue;
                RefitData.Market rm = new RefitData.Market();
                rm.id = id;
                rm.name = sub.getNameOneLine() == null ? id : sub.getNameOneLine();
                rm.tariff = sub.getTariff();
                try { rm.usable = pl.isEnabled(ui); } catch (Throwable t) { rm.usable = false; }
                if (!rm.usable) {
                    try { rm.reason = pl.getTooltipAppendix(ui); } catch (Throwable t) { /* none given */ }
                    if (rm.reason == null || rm.reason.isEmpty()) rm.reason = "Not open to the host";
                }
                CargoAPI stock = sub.getCargo();
                if (stock != null) {
                    items(stock, rm.stock, keys);
                    for (CargoStackAPI st : stock.getStacksCopy()) {
                        String k = keyOf(st);
                        if (k != null && pl.isIllegalOnSubmarket(st, buy) && !rm.cantBuy.contains(k)) rm.cantBuy.add(k);
                    }
                }
                d.markets.add(rm);
                plugins.add(pl);
            } catch (Throwable t) { /* that submarket isn't offered */ }
        }
        // What each submarket won't take: checked for everything the host could sell (cargo, storage, the ship's own).
        for (int i = 0; i < d.markets.size(); i++) {
            SubmarketPlugin pl = plugins.get(i);
            for (String k : keys) {
                if (d.markets.get(i).cantSell.size() >= RefitData.MAX_ITEMS) break;
                try {
                    CargoStackAPI st = stackOf(k);
                    if (st != null && pl.isIllegalOnSubmarket(st, sell)) d.markets.get(i).cantSell.add(k);
                } catch (Throwable t) { /* allowed */ }
            }
        }
        for (String id : knownHullmods()) {
            if (d.knownHullmods.size() >= RefitData.MAX_MODS) break;
            d.knownHullmods.add(id);
        }
        for (String k : keys) { // what each item costs in ordnance points on this ship
            if (d.opCosts.size() >= RefitData.MAX_VALUES) break;
            try {
                String id = k.substring(2);
                float op = k.startsWith("f:") ? Global.getSettings().getFighterWingSpec(id).getOpCost(m.getStats())
                        : Global.getSettings().getWeaponSpec(id).getOrdnancePointCost(stats, m.getStats());
                d.opCosts.put(k, Math.round(op));
            } catch (Throwable t) { /* 0 */ }
        }
        Set<String> mods = new LinkedHashSet<String>(d.knownHullmods);
        mods.addAll(d.hullmods);
        mods.addAll(d.sMods);
        for (String id : mods) {
            if (d.modCosts.size() >= RefitData.MAX_MODS) break;
            try {
                HullModSpecAPI spec = Global.getSettings().getHullModSpec(id);
                d.modCosts.put(id, spec.getCostFor(m.getHullSpec().getHullSize()));
                if (spec.hasTag(Tags.HULLMOD_NO_BUILD_IN) && d.noBuildIn.size() < RefitData.MAX_MODS) d.noBuildIn.add(id);
            } catch (Throwable t) { /* unknown here */ }
        }
        for (String k : keys) {
            if (d.values.size() >= RefitData.MAX_VALUES) break;
            try {
                String id = k.substring(2);
                float base = k.startsWith("f:") ? Global.getSettings().getFighterWingSpec(id).getBaseValue() : Global.getSettings().getWeaponSpec(id).getBaseValue();
                d.values.put(k, base);
            } catch (Throwable t) { /* no price known: shown as 0 */ }
        }
        try {
            List<RefitData.Group> groups = new ArrayList<RefitData.Group>();
            for (com.fs.starfarer.api.loading.WeaponGroupSpec g : v.getWeaponGroups()) {
                if (groups.size() >= RefitData.MAX_GROUPS) break;
                RefitData.Group rg = new RefitData.Group();
                rg.alternating = g.getType() == com.fs.starfarer.api.loading.WeaponGroupType.ALTERNATING;
                rg.autofire = g.isAutofireOnByDefault();
                for (String slot : g.getSlots()) if (slot != null && rg.slots.size() < RefitData.MAX_SLOTS) rg.slots.add(slot);
                groups.add(rg);
            }
            d.groups = groups;
        } catch (Throwable t) { /* not sent: the joiner can't change them */ }
        d.loadouts = ModRefit.Loadouts.find(v);
        d.liveGroups = true;
        return d;
    }

    /** A slot whose weapon can be put in a weapon group: a weapon slot (built in or not), not decorative or the system's. */
    static boolean groupable(WeaponSlotAPI s) {
        // The game's isWeaponSlot() is false for a slot of type BUILT_IN (it names the mountable types only), and
        // that is where most hulls keep their built-in guns (UAF's Super Nakiha its two HVARs): so those count
        // too. The game itself groups every weapon a ship has but decorative ones (autoGenerateWeaponGroups).
        return s != null && (s.isWeaponSlot() || s.isBuiltIn()) && !s.isDecorative() && !s.isSystemSlot() && !s.isStationModule();
    }

    /** The joiner's weapon groups put on a variant: each weapon once, in a slot that has one; the rest the game places. */
    private static void applyGroups(ShipVariantAPI v, List<RefitData.Group> groups) {
        List<RefitData.Group> want = RefitData.trimmed(groups);
        List<com.fs.starfarer.api.loading.WeaponGroupSpec> specs = new ArrayList<com.fs.starfarer.api.loading.WeaponGroupSpec>();
        Set<String> placed = new java.util.HashSet<String>();
        for (int i = 0; i < want.size() && i < 7; i++) {
            RefitData.Group g = want.get(i);
            com.fs.starfarer.api.loading.WeaponGroupSpec spec = new com.fs.starfarer.api.loading.WeaponGroupSpec(
                    g.alternating ? com.fs.starfarer.api.loading.WeaponGroupType.ALTERNATING : com.fs.starfarer.api.loading.WeaponGroupType.LINKED);
            spec.setAutofireOnByDefault(g.autofire);
            for (String slot : g.slots) {
                WeaponSlotAPI ws = null;
                try { ws = v.getSlot(slot); } catch (Throwable t) { /* none */ }
                if (!groupable(ws) || v.getWeaponId(slot) == null || !placed.add(slot)) continue;
                spec.addSlot(slot);
            }
            specs.add(spec);
        }
        while (!specs.isEmpty() && specs.get(specs.size() - 1).getSlots().isEmpty()) specs.remove(specs.size() - 1);
        v.getWeaponGroups().clear();
        for (com.fs.starfarer.api.loading.WeaponGroupSpec spec : specs) v.addWeaponGroup(spec);
    }

    /**
     * The hull mods the host's refit screen offers: those the player has learned and those every player has from
     * the start (always unlocked), less the hidden ones and D-mods. (The player faction's list is left out: mods
     * fill it with hull mods the player can't fit.)
     */
    static List<String> knownHullmods() {
        Set<String> ids = new LinkedHashSet<String>();
        try { ids.addAll(Global.getSector().getCharacterData().getHullMods()); } catch (Throwable t) { /* none from there */ }
        try {
            for (HullModSpecAPI spec : Global.getSettings().getAllHullModSpecs()) if (spec.isAlwaysUnlocked()) ids.add(spec.getId());
        } catch (Throwable t) { /* none from there */ }
        List<String> out = new ArrayList<String>();
        for (String id : ids) {
            try {
                HullModSpecAPI spec = Global.getSettings().getHullModSpec(id);
                if (spec == null || spec.isHidden() || spec.isHiddenEverywhere() || spec.hasTag(Tags.HULLMOD_DMOD)) continue;
                out.add(id);
            } catch (Throwable t) { /* not a hull mod this game has */ }
        }
        return out;
    }

    /** Weapons and fighter LPCs in a cargo, into the list; their keys into keys. */
    private static void items(CargoAPI cargo, List<RefitData.Item> to, Set<String> keys) {
        if (cargo == null) return;
        for (CargoAPI.CargoItemQuantity<String> q : cargo.getWeapons()) {
            if (to.size() >= RefitData.MAX_ITEMS) return;
            if (q.getItem() == null || q.getCount() <= 0) continue;
            to.add(new RefitData.Item(RefitData.WEAPON, q.getItem(), q.getCount()));
            keys.add(RefitData.key(RefitData.WEAPON, q.getItem()));
        }
        for (CargoAPI.CargoItemQuantity<String> q : cargo.getFighters()) {
            if (to.size() >= RefitData.MAX_ITEMS) return;
            if (q.getItem() == null || q.getCount() <= 0) continue;
            to.add(new RefitData.Item(RefitData.WING, q.getItem(), q.getCount()));
            keys.add(RefitData.key(RefitData.WING, q.getItem()));
        }
    }

    static String keyOf(CargoStackAPI st) {
        try {
            if (st.isWeaponStack()) return RefitData.key(RefitData.WEAPON, st.getWeaponSpecIfWeapon().getWeaponId());
            if (st.isFighterWingStack()) return RefitData.key(RefitData.WING, st.getFighterWingSpecIfWing().getId());
        } catch (Throwable t) { /* not one of ours */ }
        return null;
    }

    /** A stack of one, to ask a submarket about. */
    private static CargoStackAPI stackOf(String key) {
        String id = key.substring(2);
        CargoAPI.CargoItemType type = key.startsWith("f:") ? CargoAPI.CargoItemType.FIGHTER_CHIP : CargoAPI.CargoItemType.WEAPONS;
        CargoStackAPI st = Global.getFactory().createCargoStack(type, id, null);
        st.setSize(1f);
        return st;
    }

    // ---- refit requests: received, checked, shown to the host, accepted or denied ----

    /** A request waiting for the host: whose, for which ship, and what the checks found (refreshed each second). */
    static final class Pending {
        HostSession.Player player;
        RefitRequest request;
        String ship = "";
        long at;
        RefitPlan plan;
        List<String> problems = new ArrayList<String>();
        /** The ordnance points of the new loadout as the game counts them on a copy of the ship, and the most it has. */
        int op, opMax;
        /** The host accepted it with a core screen open: it is done the moment that screen closes. */
        boolean acceptOnClose;
        /** Then: the market docked at, and the dialog that was up (its closing closes its core screen too). */
        MarketAPI acceptedAt;
        InteractionDialogAPI dialogAtAccept;
        /** When that screen was seen closed (ms; 0 not yet): the refit is done once the game has settled (SETTLE_MS). */
        long closedAt;
    }

    /** Where a request is done: the market docked at, else the one a refit accepted under a core screen was accepted at. */
    private static MarketAPI marketFor(Pending pd) {
        MarketAPI m = dockedMarket();
        return m != null ? m : pd != null && pd.acceptOnClose ? pd.acceptedAt : null;
    }

    private static MarketAPI acceptedAt(Pending pd) { return pd.acceptOnClose ? pd.acceptedAt : null; }

    /**
     * The host accepts with the fleet, cargo or refit screen open. That screen keeps its own copy of the ship, which
     * would undo a change made under it, so the refit is done as soon as it closes (applyWaiting).
     */
    static void acceptOnClose(Pending pd) {
        pd.acceptOnClose = true;
        pd.acceptedAt = dockedMarket();
        pd.dialogAtAccept = Global.getSector().getCampaignUI().getCurrentInteractionDialog();
        // The screen is closed now (its copy of the ship goes with it); the refit is done the next frame, and the
        // refit screen opens again on the ship. Without a dialog to close it through, it waits for the host to.
        try {
            if (pd.dialogAtAccept != null) {
                pd.dialogAtAccept.getVisualPanel().closeCoreUI();
                pd.closedAt = System.currentTimeMillis();
                watch(pd.dialogAtAccept);
            }
        } catch (Throwable t) {
            pd.closedAt = 0L;
            Global.getLogger(FriendRefit.class).warn("Wingman: couldn't close the refit screen for a friend's refit; it is done when the host closes it", t);
        }
        send(pd.player, new RefitResult(RefitResult.RECEIVED, "The host accepted your refit of " + pd.ship + "."));
    }

    /**
     * Each frame: refits accepted under a core screen are done once it has closed. Then, if the host wishes, the
     * refit screen opens again on the (last) ship refitted, from the market's dialog as the game's own rules open it.
     */
    static void applyWaiting() {
        keepOptions();
        reopenWhenSettled();
        if (broken || pending.isEmpty()) return;
        try {
            com.fs.starfarer.api.campaign.CampaignUIAPI ui = Global.getSector().getCampaignUI();
            if (ui == null) return;
            InteractionDialogAPI dialog = ui.getCurrentInteractionDialog();
            long now = System.currentTimeMillis();
            if (Dbg.on && now - lastDiag > 1000) {
                for (Pending pd : pending.values()) {
                    if (!pd.acceptOnClose) continue;
                    lastDiag = now;
                    Dbg.info(FriendRefit.class, "Wingman: refit waiting on the screen closing: core tab " + ui.getCurrentCoreTab() + ", showing dialog "
                            + ui.isShowingDialog() + ", showing menu " + ui.isShowingMenu() + ", dialog " + (dialog == null ? "none" : dialog == pd.dialogAtAccept ? "same" : "another"));
                    break;
                }
            }
            FleetMemberAPI last = null;
            boolean reopenable = false;
            for (Pending pd : new ArrayList<Pending>(pending.values())) {
                if (!pd.acceptOnClose) continue;
                // The screen has closed and the game has settled: the dialog it was opened over is gone (taking its screen
                // with it), or there has been no core tab for SETTLE_MS (3 s at most after Wingman closed it). Done sooner,
                // the game's own closing of the screen could still put its copy of the ship back.
                boolean dialogGone = pd.dialogAtAccept != null && dialog != pd.dialogAtAccept;
                boolean noTab = ui.getCurrentCoreTab() == null;
                if (noTab && pd.closedAt == 0L) pd.closedAt = now;
                boolean settled = pd.closedAt > 0L && now - pd.closedAt >= SETTLE_MS && (noTab || now - pd.closedAt >= 3000L);
                if (!dialogGone && !settled) continue;
                reopenable = dialog != null && dialog == pd.dialogAtAccept;
                String why = accept(pd);
                if (why != null) CampaignLobby.say("Co-op: the refit for " + pd.player.name + " couldn't be done: " + why);
                else last = member(pd.request.memberId);
            }
            if (last != null && reopenable && WingmanConfig.load().friendRefitReopen) {
                // opened again once the dialog has settled too (reopenWhenSettled), not in the same frame
                reopenMember = last;
                reopenDialog = dialog;
                reopenAt = now + SETTLE_MS;
                watch(dialog);
            }
            else if (last != null) Dbg.info(FriendRefit.class, "Wingman: refit screen not opened again (" + (!reopenable ? "the dialog changed" : "setting off") + ")");
        } catch (Throwable t) {
            Global.getLogger(FriendRefit.class).warn("Wingman: a friend's refit accepted under the refit screen failed", t);
        }
    }

    /** The market dialog Wingman closed a screen of (or opened one in), watched until its options are back. */
    private static InteractionDialogAPI watched;
    private static long watchedSince;

    private static void watch(InteractionDialogAPI d) {
        watched = d;
        watchedSince = System.currentTimeMillis();
    }

    /** The refit screen opened again on a refitted ship once the dialog has settled, if it is still the same and no screen is up. */
    private static void reopenWhenSettled() {
        if (reopenMember == null || System.currentTimeMillis() < reopenAt) return;
        FleetMemberAPI m = reopenMember;
        InteractionDialogAPI d = reopenDialog;
        reopenMember = null;
        reopenDialog = null;
        try {
            com.fs.starfarer.api.campaign.CampaignUIAPI ui = Global.getSector().getCampaignUI();
            if (ui == null || ui.getCurrentInteractionDialog() != d || ui.getCurrentCoreTab() != null) {
                Dbg.info(FriendRefit.class, "Wingman: refit screen not opened again (the dialog changed, or a screen is up)");
                return;
            }
            reopen(m);
        } catch (Throwable t) {
            Global.getLogger(FriendRefit.class).warn("Wingman: couldn't open the refit screen again after a friend's refit", t);
        }
    }

    /**
     * After Wingman closes the host's refit screen, or opens it again, the market dialog must get its options back,
     * as when the host closes it by hand. Some ways out don't (the screen closed from code, a reopen the game turned
     * down, a refit that failed so nothing reopened): the dialog was left with no options and nothing to click, as
     * if it had vanished. Once no screen is up, a dialog with no options gets the market's options again.
     */
    private static void keepOptions() {
        InteractionDialogAPI d = watched;
        if (d == null) return;
        try {
            com.fs.starfarer.api.campaign.CampaignUIAPI ui = Global.getSector().getCampaignUI();
            if (ui == null || ui.getCurrentInteractionDialog() != d) { watched = null; return; } // closed or replaced: not ours to fix
            long now = System.currentTimeMillis();
            if (ui.getCurrentCoreTab() != null || reopenMember != null) { watchedSince = now; return; } // a screen is up (or about to be)
            if (now - watchedSince < 800L) return; // the game's own listener gets the first moments
            watched = null;
            if (d.getOptionPanel().hasOptions()) return;
            if (!(d.getPlugin() instanceof com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl)) {
                Global.getLogger(FriendRefit.class).warn("Wingman: the market dialog was left without options after a friend's refit, and it isn't one Wingman can refill");
                return;
            }
            Map<String, com.fs.starfarer.api.campaign.rules.MemoryAPI> memory =
                    ((com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl) d.getPlugin()).getMemoryMap();
            com.fs.starfarer.api.impl.campaign.rulecmd.FireAll.fire(null, d, memory, "PopulateOptions");
            Global.getLogger(FriendRefit.class).info("Wingman: the market dialog's options were put back after a friend's refit");
        } catch (Throwable t) {
            watched = null;
            Global.getLogger(FriendRefit.class).warn("Wingman: could not put the market dialog's options back after a friend's refit", t);
        }
    }

    /** The refit screen again, on that ship, opened by the market's dialog (as its OpenCoreTab rule does). */
    private static void reopen(FleetMemberAPI m) {
        final InteractionDialogAPI dialog = Global.getSector().getCampaignUI().getCurrentInteractionDialog();
        if (dialog == null || !(dialog.getPlugin() instanceof com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl)) return;
        final Map<String, com.fs.starfarer.api.campaign.rules.MemoryAPI> memory =
                ((com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl) dialog.getPlugin()).getMemoryMap();
        dialog.getOptionPanel().clearOptions();
        watch(dialog); // if the game doesn't open it, the options come back (keepOptions)
        dialog.getVisualPanel().showCore(com.fs.starfarer.api.campaign.CoreUITabId.REFIT, dialog.getInteractionTarget(), m,
                tradeMode(dialog.getInteractionTarget()), new com.fs.starfarer.api.campaign.CoreInteractionListener() {
                    public void coreUIDismissed() {
                        // as the game's own OpenCoreTab: the dialog's options come back
                        com.fs.starfarer.api.impl.campaign.rulecmd.FireAll.fire(null, dialog, memory, "PopulateOptions");
                    }
                });
    }

    /** True while the host is docked where a refit can be done. */
    static boolean docked() { return dockedMarket() != null; }

    /** Waiting requests by player id, oldest first. */
    static final Map<Integer, Pending> pending = new java.util.LinkedHashMap<Integer, Pending>();

    static void send(HostSession.Player p, RefitResult r) {
        try { p.conn.send(Msg.REFIT_RESULT, r.encode()); } catch (Throwable t) { /* gone */ }
    }

    private static void receive(HostSession.Player p, byte[] data, WingmanConfig cfg) {
        RefitRequest r;
        try { r = RefitRequest.decode(data); } catch (java.io.IOException e) { return; } // garbled: nothing to answer
        if (r.groupsNow) { groupsNow(p, r, cfg); return; }
        String why = refusal(p, r.memberId, cfg);
        if (why != null) {
            Global.getLogger(FriendRefit.class).info("Wingman: refit from " + p.name + " refused: " + why);
            send(p, new RefitResult(RefitResult.REFUSED, "Can't refit: " + why + "."));
            return;
        }
        if (p.refitsLookOnly) {
            Global.getLogger(FriendRefit.class).info("Wingman: refit from " + p.name + " refused: their refits are look only");
            send(p, new RefitResult(RefitResult.REFUSED, "The host has your refits on look only: plan them here, and ask the host to let you send them."));
            return;
        }
        Pending pd = new Pending();
        pd.player = p;
        pd.request = r;
        pd.at = System.currentTimeMillis();
        FleetMemberAPI m = member(r.memberId);
        pd.ship = CampaignLobby.label(m);
        check(pd, m);
        if (pd.plan.isEmpty() && renames(pd)) { // a new name and nothing else: no market needed
            boolean again = pending.remove(p.id) != null;
            if (p.trustedRefits) { rename(pd); return; }
            pending.put(p.id, pd);
            send(p, new RefitResult(RefitResult.RECEIVED, "The host has your new names for " + pd.ship + (again ? " (they replace what you sent before)" : "") + " and will accept or deny them."));
            CampaignLobby.say("Co-op: " + p.name + " wants to rename " + renamesWhat(pd) + " (" + pd.ship + "). " + Keys.name("friendRefits") + " to look at it.");
            return;
        }
        if (pd.plan.isEmpty()) {
            Global.getLogger(FriendRefit.class).info("Wingman: refit from " + p.name + " refused: it changes nothing");
            send(p, new RefitResult(RefitResult.REFUSED, "Nothing changes in that refit."));
            return;
        }
        if (!pd.problems.isEmpty()) { // the design: a request that fails a check is refused with the reason
            Global.getLogger(FriendRefit.class).info("Wingman: refit from " + p.name + " refused: " + join(pd.problems).replace('\n', ' '));
            send(p, new RefitResult(RefitResult.REFUSED, join(pd.problems)));
            return;
        }
        boolean replaced = pending.remove(p.id) != null;
        pending.put(p.id, pd);
        if (p.trustedRefits) {
            Global.getLogger(FriendRefit.class).info("Wingman: refit from " + p.name + " done without asking (trusted): " + pd.ship);
            if (autoAccept(pd)) return;
            send(p, new RefitResult(RefitResult.RECEIVED, "The host trusts your refits: it will be done at the next market."));
            return;
        }
        send(p, new RefitResult(RefitResult.RECEIVED, "The host has your refit" + (replaced ? " (it replaces the one before)" : "") + " and will accept or deny it."));
        CampaignLobby.say("Co-op: " + p.name + " sent a refit for " + pd.ship + ". " + Keys.name("friendRefits") + " to look at it.");
    }

    /**
     * Weapon groups set at once (the joiner's SET GROUPS NOW): they cost nothing and touch nothing else, so no market,
     * no yes and no refit setting is needed, only that the ship is theirs to refit.
     */
    private static void groupsNow(HostSession.Player p, RefitRequest r, WingmanConfig cfg) {
        String why = refusalToPlan(p, r.memberId, cfg);
        FleetMemberAPI m = why == null ? member(r.memberId) : null;
        if (m == null) {
            send(p, new RefitResult(RefitResult.REFUSED, "Can't set weapon groups: " + (why == null ? "that ship is no longer in the fleet" : why) + "."));
            return;
        }
        try {
            ShipVariantAPI nv = m.getVariant().clone();
            nv.setSource(VariantSource.REFIT);
            applyGroups(nv, r.groups);
            m.setVariant(nv, false, true);
        } catch (Throwable t) {
            Global.getLogger(FriendRefit.class).warn("Wingman: weapon groups from " + p.name + " not set", t);
            send(p, new RefitResult(RefitResult.REFUSED, "The weapon groups couldn't be set on the host's ship."));
            return;
        }
        String ship = CampaignLobby.label(m);
        CampaignLobby.forgetLoadout(m.getId());
        lastSent.remove(p.id); // their refit page gets the ship afresh
        lastChecked = 0;
        Pending pd = pending.get(p.id); // a refit of theirs waiting: checked again against the new groups
        if (pd != null) check(pd, m);
        send(p, new RefitResult(RefitResult.GROUPS_SET, "Weapon groups set on " + ship + "."));
        Global.getLogger(FriendRefit.class).info("Wingman: weapon groups set for " + p.name + " on " + ship);
    }

    /** The host changed how a player's refits are taken (CO-OP panel): a waiting one, now trusted, is done if it can be. */
    static void permissionChanged(HostSession.Player p) {
        Pending pd = pending.get(p.id);
        if (pd != null && p.trustedRefits && pd.problems.isEmpty() && !pd.acceptOnClose) autoAccept(pd);
    }

    /** Each second: requests that can't be done any more are withdrawn; the others are checked again. */
    private static void keepPending(HostSession s, WingmanConfig cfg) {
        for (Pending pd : new ArrayList<Pending>(pending.values())) { // (a copy: accepting or withdrawing changes the map)
            if (pending.get(pd.player.id) != pd) continue;
            if (playerById(s, pd.player.id) != pd.player) { pending.remove(pd.player.id); continue; }
            // Away from a market a request waits (it is checked again at the next one); it is withdrawn only when the
            // ship can't be refitted at all any more.
            String why = refusalToPlan(pd.player, pd.request.memberId, cfg);
            if (why != null) {
                pending.remove(pd.player.id);
                send(pd.player, new RefitResult(RefitResult.WITHDRAWN, "Your refit was withdrawn: " + why + "."));
                continue;
            }
            check(pd, member(pd.request.memberId));
            if (pd.player.trustedRefits && !pd.acceptOnClose && pd.problems.isEmpty()) autoAccept(pd);
        }
    }

    /**
     * A trusted player's refit done without the host's yes, as the host's own accept would: at once, or under a
     * refit screen once it closes. False when it has to wait (not docked, or a check fails: then it stays pending).
     */
    static boolean autoAccept(Pending pd) {
        if (!pd.problems.isEmpty() || dockedMarket() == null) return false;
        com.fs.starfarer.api.campaign.CampaignUIAPI ui = Global.getSector().getCampaignUI();
        if (ui != null && ui.getCurrentCoreTab() != null) { acceptOnClose(pd); return true; }
        String why = accept(pd);
        if (why == null) CampaignLobby.say("Co-op: " + pd.player.name + "'s refit of " + pd.ship + " was done (you trust their refits).");
        return why == null;
    }

    /** Every check, on the real campaign: the plan's (items, money, story points, limits) and the game's own. */
    static void check(Pending pd, FleetMemberAPI m) {
        MarketAPI market = marketFor(pd);
        RefitData d = build(m, market, pd.player.name, pd.request);
        pd.plan = new RefitPlan(d, pd.request, new Names(d));
        List<String> problems = new ArrayList<String>(pd.plan.problems); // ordnance points: the game's count below
        RefitRequest r = pd.request;
        ShipVariantAPI v = m.getVariant();
        ShipHullSpecAPI hull = m.getHullSpec();
        for (RefitRequest.Change c : r.changes) {
            if (pd.plan.sameAsBefore(c)) continue;
            if (c.wing) {
                int bay;
                try { bay = Integer.parseInt(c.place); } catch (NumberFormatException e) { problems.add("No such fighter bay."); continue; }
                int builtIn = 0;
                try { builtIn = hull.getBuiltInWings().size(); } catch (Throwable t) { /* none */ }
                if (bay < builtIn) problems.add("Fighter bay " + (bay + 1) + " holds a built-in wing.");
                if (!c.item.isEmpty()) {
                    try { Global.getSettings().getFighterWingSpec(c.item).getId(); } catch (Throwable t) { problems.add("Unknown fighter wing " + c.item + "."); }
                }
                continue;
            }
            WeaponSlotAPI slot = null;
            try { slot = v.getSlot(c.place); } catch (Throwable t) { /* none */ }
            if (slot == null || !slot.isWeaponSlot() || slot.isBuiltIn() || slot.isDecorative() || slot.isSystemSlot() || slot.isHidden() || slot.isStationModule()) {
                problems.add("Slot " + c.place + " can't take a weapon.");
                continue;
            }
            if (d.loadoutOwning(c.place) != null) {
                problems.add("Slot " + c.place + " holds the " + d.loadoutOwning(c.place).name + " loadout's weapon: pick the loadout instead.");
                continue;
            }
            if (c.item.isEmpty()) continue;
            WeaponSpecAPI spec;
            try { spec = Global.getSettings().getWeaponSpec(c.item); } catch (Throwable t) { problems.add("Unknown weapon " + c.item + "."); continue; }
            if (!slot.weaponFits(spec)) problems.add(spec.getWeaponName() + " doesn't fit slot " + c.place + " (" + slot.getSlotSize().name().toLowerCase() + " "
                    + slot.getWeaponType().name().toLowerCase() + ").");
        }
        for (String id : r.addMods) {
            if (ModRefit.Loadouts.option(d, id)) { // a loadout option: picked by stepping its selector round
                RefitData.Loadout l = d.loadoutOf(id);
                if (!id.equals(l.currentMod()) && !r.removeMods.contains(l.currentMod())) problems.add("Loadout " + l.name + ": pick it in place of the one fitted.");
                continue;
            }
            try {
                HullModSpecAPI spec = Global.getSettings().getHullModSpec(id);
                if (spec.isHidden() || spec.isHiddenEverywhere()) problems.add(spec.getDisplayName() + " can't be fitted.");
                if (hull.getBuiltInMods().contains(id)) problems.add(spec.getDisplayName() + " is built into the hull already.");
            } catch (Throwable t) { problems.add("Unknown hull mod " + id + "."); }
        }
        // The real ordnance cost: the new loadout on a copy of the ship, counted by the game with the host's skills.
        try {
            ShipVariantAPI test = v.clone();
            test = applyTo(test, pd);
            MutableCharacterStatsAPI stats = Global.getSector().getPlayerStats();
            pd.op = test.computeOPCost(stats);
            pd.opMax = hull.getOrdnancePoints(stats);
            if (pd.op > pd.opMax) problems.add("Ordnance points: " + pd.op + " used, " + pd.opMax + " available.");
        } catch (Throwable t) {
            pd.op = pd.plan.opUsed;
            pd.opMax = d.opMax;
            problems.addAll(pd.plan.opProblems);
        }
        pd.problems = problems;
    }

    /** The request's loadout put on a variant (a copy for the checks, the new one on accepting). */
    private static ShipVariantAPI applyTo(ShipVariantAPI v, Pending pd) {
        RefitRequest r = pd.request;
        for (RefitRequest.Change c : r.changes) {
            if (pd.plan.sameAsBefore(c)) continue;
            if (c.wing) v.setWingId(Integer.parseInt(c.place), c.item.isEmpty() ? null : c.item);
            else {
                v.clearSlot(c.place);
                if (!c.item.isEmpty()) v.addWeapon(c.place, c.item);
            }
        }
        RefitData d = pd.plan.d;
        for (String id : r.removeMods) if (!ModRefit.Loadouts.option(d, id)) v.removeMod(id);
        for (String id : r.addMods) if (!ModRefit.Loadouts.option(d, id)) v.addMod(id); // (loadouts are stepped to, after)
        for (String id : r.buildIn) v.addPermaMod(id, true);
        ModRefit.afterHullMods(v); // other mods' loadout switches (a Diable Virtuous selector taken off, say)
        v.setNumFluxVents(r.vents);
        v.setNumFluxCapacitors(r.caps);
        if (r.groups != null) {
            try { applyGroups(v, r.groups); } catch (Throwable t) { Global.getLogger(FriendRefit.class).warn("Wingman: weapon groups from the refit not set; the game places the weapons", t); }
        }
        if (d.loadouts.isEmpty()) return v;
        try {
            return ModRefit.Loadouts.reach(v, d, r); // each loadout stepped round to the option picked
        } catch (Throwable t) {
            Global.getLogger(FriendRefit.class).warn("Wingman: loadouts from the refit not stepped", t);
            return v;
        }
    }

    /** The host denies a request. */
    static void deny(Pending pd) {
        pending.remove(pd.player.id);
        send(pd.player, new RefitResult(RefitResult.DENIED, "The host denied your refit of " + pd.ship + "."));
    }

    /** True if the request gives the ship a name it doesn't have, or its officer a new name or portrait. */
    static boolean renames(Pending pd) {
        FleetMemberAPI m = member(pd.request.memberId);
        if (m == null) return false;
        if (!pd.request.shipName.isEmpty() && !pd.request.shipName.equals(m.getShipName())) return true;
        PersonAPI o = editableOfficer(pd.player.name, m);
        if (o == null || !pd.request.officerChange()) return false;
        RefitRequest r = pd.request;
        return (!r.officerFirst.isEmpty() && !r.officerFirst.equals(o.getName().getFirst())) || (!r.officerLast.isEmpty() && !r.officerLast.equals(o.getName().getLast()))
                || (!r.officerPortrait.isEmpty() && !r.officerPortrait.equals(o.getPortraitSprite()) && portraitKnown(r.officerPortrait));
    }

    /** What the request renames, in words ("" if nothing): "the ship to X; the officer to Y; a new portrait". */
    static String renamesWhat(Pending pd) {
        FleetMemberAPI m = member(pd.request.memberId);
        if (m == null) return "";
        RefitRequest r = pd.request;
        StringBuilder sb = new StringBuilder();
        if (!r.shipName.isEmpty() && !r.shipName.equals(m.getShipName())) sb.append("the ship to ").append(r.shipName);
        PersonAPI o = editableOfficer(pd.player.name, m);
        if (o != null) {
            String first = r.officerFirst.isEmpty() ? o.getName().getFirst() : r.officerFirst, last = r.officerLast.isEmpty() ? o.getName().getLast() : r.officerLast;
            if (!first.equals(o.getName().getFirst()) || !last.equals(o.getName().getLast()))
                sb.append(sb.length() == 0 ? "" : "; ").append("its officer ").append(o.getNameString()).append(" to ").append((first + " " + last).trim());
            if (!r.officerPortrait.isEmpty() && !r.officerPortrait.equals(o.getPortraitSprite()) && portraitKnown(r.officerPortrait))
                sb.append(sb.length() == 0 ? "" : "; ").append("a new portrait for the officer");
        }
        return sb.toString();
    }

    /**
     * The officer a joiner may rename and give a portrait: the one linked to them, if any (it commands the ship they
     * fly in battle; until 0.9.4 the ship's officer in the fleet was edited, often someone else); else the ship's
     * officer if a real one (not the host, not an AI core); else null.
     */
    static PersonAPI editableOfficer(String player, FleetMemberAPI m) {
        try {
            // the officer linked to this player (Officers for friends): the one who takes command of the ship they fly,
            // so theirs to name, whatever officer the ship has in the fleet meanwhile
            PersonAPI linked = player == null ? null : OfficerLinks.officerOf(player);
            if (linked != null) return linked;
            PersonAPI c = m.getCaptain();
            if (c == null || c.isDefault() || c.isPlayer() || c.isAICore()) return null;
            return c;
        } catch (Throwable t) {
            return null;
        }
    }

    private static java.util.Set<String> portraits;

    /** Every portrait the game has: each faction's, men and women. */
    static java.util.Set<String> allPortraits() {
        if (portraits != null) return portraits;
        java.util.Set<String> out = new java.util.LinkedHashSet<String>();
        try {
            for (com.fs.starfarer.api.campaign.FactionSpecAPI f : Global.getSettings().getAllFactionSpecs()) {
                try { out.addAll(f.getMalePortraits().getItems()); } catch (Throwable t) { /* none */ }
                try { out.addAll(f.getFemalePortraits().getItems()); } catch (Throwable t) { /* none */ }
            }
        } catch (Throwable t) { /* the lists below */ }
        java.util.Iterator<String> it = out.iterator();
        while (it.hasNext()) { String s = it.next(); if (s == null || RefitRequest.cleanPortrait(s).isEmpty()) it.remove(); }
        portraits = out;
        return out;
    }

    static boolean portraitKnown(String p) { return allPortraits().contains(p); }

    /**
     * The request's new names (ship, officer) and portrait put in place (allowed as its refit is), the player told;
     * null if done, else why not. Needs no market.
     */
    static String rename(Pending pd) {
        WingmanConfig cfg = WingmanConfig.load();
        String why = refusal(pd.player, pd.request.memberId, cfg);
        FleetMemberAPI m = member(pd.request.memberId);
        if (why == null && m == null) why = "that ship is no longer in the fleet";
        if (why != null) {
            pending.remove(pd.player.id);
            send(pd.player, new RefitResult(RefitResult.REFUSED, "Can't rename: " + why + "."));
            return why;
        }
        String what = renamesWhat(pd);
        applyNames(pd.player.name, m, pd.request);
        pending.remove(pd.player.id);
        lastSent.remove(pd.player.id); // the joiner's refit screen gets the new names at once
        lastChecked = 0;
        CampaignLobby.forgetLoadout(m.getId());
        CampaignLobby.say("Co-op: " + pd.player.name + " renamed " + what + ".");
        send(pd.player, new RefitResult(RefitResult.ACCEPTED, "Done: " + what + "."));
        return null;
    }

    /** The ship's and its officer's new names and portrait, as asked (each only if it is one that may be taken). */
    static void applyNames(String who, FleetMemberAPI m, RefitRequest r) {
        if (!r.shipName.isEmpty() && !r.shipName.equals(m.getShipName())) {
            Global.getLogger(FriendRefit.class).info("Wingman: " + who + " renamed " + m.getShipName() + " to " + r.shipName);
            m.setShipName(r.shipName);
        }
        PersonAPI o = editableOfficer(who, m);
        if (o == null || !r.officerChange()) return;
        String was = o.getNameString();
        if (!r.officerFirst.isEmpty()) o.getName().setFirst(r.officerFirst);
        if (!r.officerLast.isEmpty()) o.getName().setLast(r.officerLast);
        if (!r.officerPortrait.isEmpty() && portraitKnown(r.officerPortrait)) o.setPortraitSprite(r.officerPortrait);
        Global.getLogger(FriendRefit.class).info("Wingman: " + who + " changed officer " + was + " (now " + o.getNameString() + ", portrait " + o.getPortraitSprite() + ")");
    }

    /**
     * The host accepts a request: checked once more, then done as the game's refit and market screens would do it.
     * Returns null when done, else what stopped it (the joiner is told too).
     */
    static String accept(Pending pd) {
        if (pd.plan != null && pd.plan.isEmpty() && renames(pd)) return rename(pd); // a name alone: no market needed
        WingmanConfig cfg = WingmanConfig.load();
        if (dockedMarket() == null && acceptedAt(pd) == null) return "Dock at a market to accept it: the refit waits until then.";
        String why = refusal(pd.player, pd.request.memberId, cfg, acceptedAt(pd));
        if (why != null) {
            pending.remove(pd.player.id);
            send(pd.player, new RefitResult(RefitResult.WITHDRAWN, "Your refit was withdrawn: " + why + "."));
            return "It can't be done any more: " + why + ".";
        }
        FleetMemberAPI m = member(pd.request.memberId);
        check(pd, m);
        if (!pd.problems.isEmpty()) {
            pending.remove(pd.player.id);
            send(pd.player, new RefitResult(RefitResult.REFUSED, join(pd.problems)));
            return "It no longer passes the checks: " + pd.problems.get(0);
        }
        MarketAPI market = marketFor(pd);
        RefitPlan plan = pd.plan;
        RefitData d = plan.d;
        RefitRequest r = pd.request;
        CampaignFleetAPI pf = Global.getSector().getPlayerFleet();
        CoreUITradeMode mode = tradeMode(market.getPrimaryEntity());
        Map<String, PlayerMarketTransaction> deals = new java.util.LinkedHashMap<String, PlayerMarketTransaction>();

        // Out first (into cargo or storage, or sold), then in (from cargo, storage, or bought).
        for (RefitRequest.Change c : r.changes) {
            if (plan.sameAsBefore(c)) continue;
            String old = plan.before(c);
            if (old == null) continue;
            String to = plan.to(c);
            move(cargoOf(to, pf, market), old, 1);
            RefitData.Market rm = d.market(to);
            if (rm != null) {
                float price = d.sellPrice(rm, old);
                pf.getCargo().getCredits().add(price);
                PlayerMarketTransaction t = deal(deals, market, to, mode);
                move(t.getSold(), old, 1);
                t.setCreditValue(t.getCreditValue() + price);
            }
        }
        for (RefitRequest.Change c : r.changes) {
            if (plan.sameAsBefore(c)) continue;
            String now = plan.after(c);
            if (now == null) continue;
            String from = plan.from(c); // (a plan made away from a market: where the host can get it now)
            move(cargoOf(from, pf, market), now, -1);
            RefitData.Market rm = d.market(from);
            if (rm != null) {
                float price = d.buyPrice(rm, now);
                pf.getCargo().getCredits().subtract(price);
                PlayerMarketTransaction t = deal(deals, market, from, mode);
                move(t.getBought(), now, 1);
                t.setCreditValue(t.getCreditValue() - price);
            }
        }
        // The ship: a refit variant of its own (never the shared stock one), with the new loadout.
        ShipVariantAPI nv = m.getVariant().clone();
        nv.setSource(VariantSource.REFIT);
        nv = applyTo(nv, pd);
        if (nv.hasUnassignedWeapons()) nv.assignUnassignedWeapons();
        m.setVariant(nv, false, true);
        m.updateStats();
        // Story points for S-mods, with the bonus experience the game gives for building in.
        for (String id : r.buildIn) {
            try {
                HullModSpecAPI spec = Global.getSettings().getHullModSpec(id);
                Global.getSector().getPlayerStats().spendStoryPoints(1, true, null, true, Misc.getBuildInBonusXP(spec, m.getHullSpec().getHullSize()),
                        "Built " + spec.getDisplayName() + " into " + pd.ship + " (refit for " + pd.player.name + ")");
            } catch (Throwable t) {
                Global.getLogger(FriendRefit.class).warn("Wingman: story point for building in " + id + " not spent", t);
            }
        }
        // The markets hear of it as of any trade: prices, stock and standing react as usual.
        report(market, deals);
        // What was set aside in cargo for this player and has now gone into their ship is no longer set aside.
        for (RefitRequest.Change c : r.changes) {
            if (!plan.sameAsBefore(c) && plan.after(c) != null && RefitRequest.CARGO.equals(plan.from(c))) PlayerItems.SET_ASIDE.add(pd.player.name, plan.after(c), -1);
        }
        pending.remove(pd.player.id);
        applyNames(pd.player.name, m, r); // its new names and portrait, sent with the refit
        CampaignLobby.forgetLoadout(m.getId());
        lastSent.remove(pd.player.id); // the joiner's refit screen gets the new loadout at once
        lastChecked = 0;
        int net = plan.net();
        send(pd.player, new RefitResult(RefitResult.ACCEPTED, "The host accepted your refit of " + pd.ship + "."));
        CampaignLobby.say("Co-op: refit of " + pd.ship + " for " + pd.player.name + " done"
                + (net > 0 ? ", " + net + " credits paid" : net < 0 ? ", " + (-net) + " credits received" : "")
                + (plan.storyPoints > 0 ? ", " + plan.storyPoints + " story point" + (plan.storyPoints > 1 ? "s" : "") : "") + ".");
        Global.getLogger(FriendRefit.class).info("Wingman: friend refit applied for " + pd.player.name + " on " + pd.ship + " (credits " + (-net) + ", story points " + plan.storyPoints + ")");
        return null;
    }

    /** Trades told to the submarkets, the sector and listeners, as the game's own trade screen does (WishList looks away meanwhile). */
    static void report(MarketAPI market, Map<String, PlayerMarketTransaction> deals) {
        reporting = true;
        try {
            for (Map.Entry<String, PlayerMarketTransaction> e : deals.entrySet()) {
                PlayerMarketTransaction t = e.getValue();
                try { market.getSubmarket(e.getKey()).getPlugin().reportPlayerMarketTransaction(t); } catch (Throwable x) { /* that report is missed */ }
                try { Global.getSector().reportPlayerMarketTransaction(t); } catch (Throwable x) { /* that report is missed */ }
                try { ListenerUtil.reportPlayerMarketTransaction(t); } catch (Throwable x) { /* that report is missed */ }
            }
        } finally {
            reporting = false;
        }
    }

    static PlayerMarketTransaction deal(Map<String, PlayerMarketTransaction> deals, MarketAPI market, String sub, CoreUITradeMode mode) {
        PlayerMarketTransaction t = deals.get(sub);
        if (t == null) { t = new PlayerMarketTransaction(market, market.getSubmarket(sub), mode); deals.put(sub, t); }
        return t;
    }

    static CargoAPI cargoOf(String id, CampaignFleetAPI pf, MarketAPI market) {
        if (RefitRequest.CARGO.equals(id)) return pf.getCargo();
        if (RefitRequest.STORAGE.equals(id)) return Misc.getStorageCargo(market);
        return market.getSubmarket(id).getCargo();
    }

    /** Add (n > 0) or take (n < 0) items of a key to or from a cargo. */
    static void move(CargoAPI cargo, String key, int n) {
        String id = key.substring(2);
        boolean wing = key.startsWith("f:");
        if (n > 0) { if (wing) cargo.addFighters(id, n); else cargo.addWeapons(id, n); }
        else { if (wing) cargo.removeFighters(id, -n); else cargo.removeWeapons(id, -n); }
    }

    private static String join(List<String> l) {
        StringBuilder sb = new StringBuilder();
        for (String s : l) sb.append(sb.length() == 0 ? "" : "\n").append(s);
        return sb.toString();
    }

    /** The host's view of a request, line by line, with names. */
    static List<String> describe(Pending pd) {
        List<String> out = new ArrayList<String>();
        RefitPlan plan = pd.plan;
        Names n = new Names(plan.d);
        ShipHullSpecAPI hull = null;
        try { hull = Global.getSettings().getHullSpec(plan.d.hullId); } catch (Throwable t) { /* plain ids */ }
        for (RefitRequest.Change c : pd.request.changes) {
            if (plan.sameAsBefore(c)) continue;
            String old = plan.before(c), now = plan.after(c);
            String place = c.wing ? "Bay " + (Integer.parseInt(c.place) + 1) : "Slot " + c.place + slotKind(hull, c.place);
            String from = plan.from(c), to = plan.to(c);
            String in = now == null ? "empty" : n.item(now) + " (" + (RefitRequest.ANY.equals(from) ? "still to find"
                    : plan.d.market(from) != null ? "bought at " + n.source(from) + ", " + Math.round(plan.d.buyPrice(plan.d.market(from), now)) + " cr"
                    : RefitRequest.CARGO.equals(from) && RefitData.count(plan.d.setAside, now) > 0 ? "set aside in cargo" : "from " + n.source(from)) + ")";
            String outTo = old == null ? "" : ";  " + n.item(old) + (plan.d.market(to) != null ? " sold at " + n.source(to) + ", "
                    + Math.round(plan.d.sellPrice(plan.d.market(to), old)) + " cr" : " to " + n.source(to));
            out.add(place + ":  " + in + outTo);
        }
        RefitData d = pd.plan == null ? null : pd.plan.d;
        for (String id : pd.request.removeMods) if (!ModRefit.Loadouts.option(d, id)) out.add("Hull mod off:  " + n.mod(id));
        for (String id : pd.request.addMods) if (!ModRefit.Loadouts.option(d, id)) out.add("Hull mod on:  " + n.mod(id));
        if (d != null) for (RefitData.Loadout l : d.loadouts) {
            String to = ModRefit.Loadouts.picked(l, pd.request);
            if (to != null) out.add("Loadout " + l.name + ":  " + l.labels.get(l.current) + "  ->  " + l.labels.get(l.indexOf(to)));
        }
        for (String id : pd.request.buildIn) out.add("Built in (S-mod, 1 story point):  " + n.mod(id));
        if (pd.request.vents != plan.d.vents) out.add("Flux vents:  " + plan.d.vents + " -> " + pd.request.vents);
        if (pd.request.caps != plan.d.caps) out.add("Flux capacitors:  " + plan.d.caps + " -> " + pd.request.caps);
        if (plan.groupsChanged()) {
            List<RefitData.Group> gs = RefitData.trimmed(pd.request.groups);
            for (int i = 0; i < gs.size(); i++) {
                RefitData.Group g = gs.get(i);
                StringBuilder sb = new StringBuilder();
                for (String slot : g.slots) {
                    String w = null;
                    for (RefitRequest.Change c : pd.request.changes) if (!c.wing && c.place.equals(slot)) w = c.item;
                    if (w == null) w = plan.d.weaponIn(slot);
                    if (w == null) w = plan.d.fixedWeapons.get(slot);
                    if (w == null) { try { w = hull.getBuiltInWeapons().get(slot); } catch (Throwable t) { /* unnamed */ } }
                    if (w == null || w.isEmpty()) continue;
                    sb.append(sb.length() == 0 ? "" : ", ").append(n.item(RefitData.key(RefitData.WEAPON, w)));
                }
                out.add("Weapon group " + (i + 1) + " (" + (g.alternating ? "alternating" : "linked") + (g.autofire ? ", autofire" : "") + "):  "
                        + (sb.length() == 0 ? "empty" : sb.toString()));
            }
        }
        return out;
    }

    /**
     * The changes as rows for the review page: {what, picture before, before, picture after, after, how}. A picture is
     * a refit-screen key ("w:", "f:") or "m:" and a hull mod id, or null.
     */
    static List<String[]> rows(Pending pd) {
        List<String[]> out = new ArrayList<String[]>();
        RefitPlan plan = pd.plan;
        Names n = new Names(plan.d);
        ShipHullSpecAPI hull = null;
        try { hull = Global.getSettings().getHullSpec(plan.d.hullId); } catch (Throwable t) { /* plain ids */ }
        for (RefitRequest.Change c : pd.request.changes) {
            if (plan.sameAsBefore(c)) continue;
            String old = plan.before(c), now = plan.after(c);
            String kind = c.wing ? "" : slotKind(hull, c.place).replace("(", "").replace(")", "").trim();
            String place = c.wing ? "Fighter bay " + (Integer.parseInt(c.place) + 1) : (kind.isEmpty() ? "Slot" : Character.toUpperCase(kind.charAt(0)) + kind.substring(1)) + "  " + c.place;
            String from = plan.from(c), to = plan.to(c);
            String how = now == null ? "" : RefitRequest.ANY.equals(from) ? "still to find"
                    : plan.d.market(from) != null ? "bought at " + n.source(from) + ", " + LobbyScreen.grouped(Math.round(plan.d.buyPrice(plan.d.market(from), now))) + " cr"
                    : RefitRequest.CARGO.equals(from) && RefitData.count(plan.d.setAside, now) > 0 ? "set aside in cargo" : "from " + n.source(from);
            if (old != null) how += (how.isEmpty() ? "" : "  -  ") + "old one " + (plan.d.market(to) != null ? "sold at " + n.source(to) + ", "
                    + LobbyScreen.grouped(Math.round(plan.d.sellPrice(plan.d.market(to), old))) + " cr" : "to " + n.source(to));
            out.add(new String[] { place, old, old == null ? "empty" : n.item(old), now, now == null ? "empty" : n.item(now), how });
        }
        RefitData d = plan.d;
        for (String id : pd.request.removeMods) if (!ModRefit.Loadouts.option(d, id)) out.add(new String[] { "Hull mod", "m:" + id, n.mod(id), null, "taken off", "" });
        for (String id : pd.request.addMods) if (!ModRefit.Loadouts.option(d, id)) out.add(new String[] { "Hull mod", null, "none", "m:" + id, n.mod(id), "" });
        for (RefitData.Loadout l : d.loadouts) {
            String to = ModRefit.Loadouts.picked(l, pd.request);
            if (to != null) out.add(new String[] { "Loadout " + l.name, "m:" + l.currentMod(), l.labels.get(l.current), "m:" + to, l.labels.get(l.indexOf(to)), "stepped by the ship's own mod" });
        }
        for (String id : pd.request.buildIn) out.add(new String[] { "S-mod", "m:" + id, n.mod(id), "m:" + id, "built in", "1 story point" });
        if (pd.request.vents != d.vents) out.add(new String[] { "Flux vents", null, String.valueOf(d.vents), null, String.valueOf(pd.request.vents), "" });
        if (pd.request.caps != d.caps) out.add(new String[] { "Flux capacitors", null, String.valueOf(d.caps), null, String.valueOf(pd.request.caps), "" });
        if (plan.groupsChanged()) out.add(new String[] { "Weapon groups", null, "as they were", null, "rearranged", RefitData.trimmed(pd.request.groups).size() + " groups" });
        return out;
    }

    private static String slotKind(ShipHullSpecAPI hull, String slotId) {
        try {
            WeaponSlotAPI s = hull.getWeaponSlotAPI(slotId);
            return " (" + s.getSlotSize().name().toLowerCase() + " " + s.getWeaponType().name().toLowerCase().replace('_', ' ') + ")";
        } catch (Throwable t) {
            return "";
        }
    }

    /** Names from this game's specs, and the submarkets' as the host's data has them. */
    static final class Names implements RefitPlan.Names {
        private final RefitData d;
        Names(RefitData d) { this.d = d; }
        public String item(String key) {
            String id = key.length() > 2 ? key.substring(2) : key;
            try {
                return key.startsWith("f:") ? Global.getSettings().getFighterWingSpec(id).getWingName() + " LPC" : Global.getSettings().getWeaponSpec(id).getWeaponName();
            } catch (Throwable t) {
                return id;
            }
        }
        public String mod(String id) {
            try { return Global.getSettings().getHullModSpec(id).getDisplayName(); } catch (Throwable t) { return id; }
        }
        public String source(String id) {
            if (RefitRequest.ANY.equals(id)) return "anywhere";
            if (RefitRequest.CARGO.equals(id)) return "cargo";
            if (RefitRequest.STORAGE.equals(id)) return "storage";
            RefitData.Market m = d == null ? null : d.market(id);
            if (m != null) return m.name;
            // a submarket that isn't here (a plan made at another market): its id, made readable ("open_market": "Open market")
            String s = id.replace('_', ' ').trim();
            return s.isEmpty() ? "a market" : Character.toUpperCase(s.charAt(0)) + s.substring(1);
        }
    }
}
