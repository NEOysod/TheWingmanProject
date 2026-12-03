package wingman;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.combat.MutableShipStatsAPI;
import com.fs.starfarer.api.combat.MutableStat;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.combat.StatBonus;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.fleet.FleetMemberType;

import wingman.net.Roster;

/**
 * What a hull mod or an officer's skill actually changes on a given ship, read from the game rather than from its
 * description: a copy of the ship is made here (the same mods as the host's) with and without it, with its officer
 * as captain, and the game works out each copy's numbers as it does for the fleet screen (hull mods' effects before
 * battle, the captain's own skills). The numbers that differ are listed, before and after.
 *
 * What only acts once a battle starts (on a hit, at low flux, near an enemy) can't be seen this way; nor can the
 * host's own fleet-wide skills (the copy has no fleet). The pop-up says so when nothing shows.
 */
final class ShipEffects {
    private ShipEffects() {}

    /** One ship as far as its numbers go: hull, weapons, hull mods, vents and capacitors, its officer's skills. */
    static final class Ship {
        String hullId = "", hullSize = "";
        final Map<String, String> weapons = new LinkedHashMap<String, String>();
        final List<String> wings = new ArrayList<String>();
        final LinkedHashSet<String> mods = new LinkedHashSet<String>(), sMods = new LinkedHashSet<String>(), perma = new LinkedHashSet<String>();
        int vents, caps;
        /** Vents and capacitors known (the lobby's cards don't have them). */
        boolean fluxKnown = true;
        /** Skill id -> level (2: elite). */
        final Map<String, Integer> skills = new LinkedHashMap<String, Integer>();

        Ship copy() {
            Ship c = new Ship();
            c.hullId = hullId;
            c.hullSize = hullSize;
            c.weapons.putAll(weapons);
            c.wings.addAll(wings);
            c.mods.addAll(mods);
            c.sMods.addAll(sMods);
            c.perma.addAll(perma);
            c.vents = vents;
            c.caps = caps;
            c.fluxKnown = fluxKnown;
            c.skills.putAll(skills);
            return c;
        }

        String key() {
            return hullId + "|" + weapons + "|" + wings + "|" + mods + "|" + sMods + "|" + perma + "|" + vents + "|" + caps + "|" + skills;
        }

        boolean has(String mod) {
            return mods.contains(mod) || sMods.contains(mod) || perma.contains(mod) || builtIn(mod);
        }

        boolean builtIn(String mod) {
            try {
                List<String> b = Global.getSettings().getHullSpec(hullId).getBuiltInMods();
                return b != null && b.contains(mod);
            } catch (Throwable t) {
                return false;
            }
        }

        /** A ship from what the lobby's card has of it: hull mods by name (as the host sends them), weapons, officer. */
        static Ship of(Roster.Member mem) {
            Ship s = new Ship();
            if (mem == null) return s;
            s.hullId = mem.hullId;
            s.hullSize = mem.hullSize;
            s.fluxKnown = false;
            for (String f : mem.fits) {
                String[] p = f.split("\\|");
                if (p.length >= 3 && "-1".equals(p[0]) && !p[2].isEmpty()) s.weapons.put(p[1], p[2]);
            }
            for (String n : mem.hullmods.split(", ")) {
                if (n.isEmpty()) continue;
                boolean sm = n.endsWith(" (S)");
                String id = LobbyScreen.modId(sm ? n.substring(0, n.length() - 4) : n);
                if (id == null || s.builtIn(id)) continue;
                if (sm) s.sMods.add(id); else s.mods.add(id);
            }
            for (String n : mem.dmods.split(", ")) {
                if (n.isEmpty()) continue;
                String id = LobbyScreen.modId(n.endsWith(" (S)") ? n.substring(0, n.length() - 4) : n);
                if (id != null && !s.builtIn(id)) s.perma.add(id);
            }
            for (String sk : mem.skills) {
                int c = sk.lastIndexOf(':');
                String id = c < 0 ? sk : sk.substring(0, c);
                int level = 1;
                try { level = Integer.parseInt(sk.substring(c + 1)); } catch (Throwable t) { /* 1 */ }
                s.skills.put(id, level);
            }
            return s;
        }
    }

    // ---- the numbers read from a copy ----

    /** One number shown: its name, unit ("" or "%" or " s"...), and whether more is better. */
    private abstract static class Def {
        final String label, unit;
        final boolean higherBetter;

        Def(String label, String unit, boolean higherBetter) {
            this.label = label;
            this.unit = unit;
            this.higherBetter = higherBetter;
        }

        abstract float read(MutableShipStatsAPI s, ShipHullSpecAPI h);
    }

    /** A stat on top of the hull's own number (the base is the hull's, if the copy has none set). */
    private static Def stat(String label, String unit, boolean higher, final StatGet get, final Base base) {
        return new Def(label, unit, higher) {
            float read(MutableShipStatsAPI s, ShipHullSpecAPI h) {
                MutableStat m = get.of(s);
                float v = m.getModifiedValue();
                float b = base == null ? 0f : base.of(h);
                if (v <= 0f && b > 0f) v = (b + b * m.getPercentMod() / 100f + m.getFlatMod()) * m.getMult();
                return v;
            }
        };
    }

    /** A bonus applied to the hull's own number. */
    private static Def bonus(String label, String unit, boolean higher, final BonusGet get, final Base base) {
        return new Def(label, unit, higher) {
            float read(MutableShipStatsAPI s, ShipHullSpecAPI h) {
                return get.of(s).computeEffective(base.of(h));
            }
        };
    }

    /** A multiplier (1 = as normal), shown as a percent of normal. */
    private static Def mult(String label, boolean higher, final StatGet get) {
        return new Def(label, "%", higher) {
            float read(MutableShipStatsAPI s, ShipHullSpecAPI h) {
                return get.of(s).getModifiedValue() * 100f;
            }
        };
    }

    /** A bonus to anything (a weapon's range, a system's cooldown), shown as a percent of normal. */
    private static Def bonusPct(String label, boolean higher, final BonusGet get) {
        return new Def(label, "%", higher) {
            float read(MutableShipStatsAPI s, ShipHullSpecAPI h) {
                return get.of(s).computeEffective(100f);
            }
        };
    }

    private interface StatGet { MutableStat of(MutableShipStatsAPI s); }
    private interface BonusGet { StatBonus of(MutableShipStatsAPI s); }
    private interface Base { float of(ShipHullSpecAPI h); }

    private static final List<Def> DEFS = new ArrayList<Def>();
    static {
        DEFS.add(bonus("Hull", "", true, new BonusGet() { public StatBonus of(MutableShipStatsAPI s) { return s.getHullBonus(); } }, new Base() { public float of(ShipHullSpecAPI h) { return h.getHitpoints(); } }));
        DEFS.add(bonus("Armor", "", true, new BonusGet() { public StatBonus of(MutableShipStatsAPI s) { return s.getArmorBonus(); } }, new Base() { public float of(ShipHullSpecAPI h) { return h.getArmorRating(); } }));
        DEFS.add(bonusPct("Armor in damage reduction", true, new BonusGet() { public StatBonus of(MutableShipStatsAPI s) { return s.getEffectiveArmorBonus(); } }));
        DEFS.add(stat("Flux capacity", "", true, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getFluxCapacity(); } }, new Base() { public float of(ShipHullSpecAPI h) { return h.getFluxCapacity(); } }));
        DEFS.add(stat("Flux dissipation", "", true, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getFluxDissipation(); } }, new Base() { public float of(ShipHullSpecAPI h) { return h.getFluxDissipation(); } }));
        DEFS.add(mult("Hard flux dissipated with shields up", true, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getHardFluxDissipationFraction(); } }));
        DEFS.add(stat("Top speed", "", true, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getMaxSpeed(); } }, new Base() { public float of(ShipHullSpecAPI h) { return h.getEngineSpec().getMaxSpeed(); } }));
        DEFS.add(stat("Acceleration", "", true, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getAcceleration(); } }, new Base() { public float of(ShipHullSpecAPI h) { return h.getEngineSpec().getAcceleration(); } }));
        DEFS.add(stat("Deceleration", "", true, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getDeceleration(); } }, new Base() { public float of(ShipHullSpecAPI h) { return h.getEngineSpec().getDeceleration(); } }));
        DEFS.add(stat("Turn rate", "", true, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getMaxTurnRate(); } }, new Base() { public float of(ShipHullSpecAPI h) { return h.getEngineSpec().getMaxTurnRate(); } }));
        DEFS.add(stat("Turn acceleration", "", true, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getTurnAcceleration(); } }, new Base() { public float of(ShipHullSpecAPI h) { return h.getEngineSpec().getTurnAcceleration(); } }));
        DEFS.add(stat("Zero-flux speed boost", "", true, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getZeroFluxSpeedBoost(); } }, null));
        DEFS.add(bonusPct("Shield arc", true, new BonusGet() { public StatBonus of(MutableShipStatsAPI s) { return s.getShieldArcBonus(); } }));
        DEFS.add(mult("Shield upkeep", false, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getShieldUpkeepMult(); } }));
        DEFS.add(mult("Shield damage taken", false, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getShieldDamageTakenMult(); } }));
        DEFS.add(mult("Shield flux per damage", false, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getShieldAbsorptionMult(); } }));
        DEFS.add(mult("Shield raise speed", true, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getShieldUnfoldRateMult(); } }));
        DEFS.add(mult("Shield turn speed", true, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getShieldTurnRateMult(); } }));
        DEFS.add(bonusPct("Phase activation cost", false, new BonusGet() { public StatBonus of(MutableShipStatsAPI s) { return s.getPhaseCloakActivationCostBonus(); } }));
        DEFS.add(bonusPct("Phase upkeep", false, new BonusGet() { public StatBonus of(MutableShipStatsAPI s) { return s.getPhaseCloakUpkeepCostBonus(); } }));
        DEFS.add(bonusPct("Phase cooldown", false, new BonusGet() { public StatBonus of(MutableShipStatsAPI s) { return s.getPhaseCloakCooldownBonus(); } }));
        DEFS.add(mult("Hull damage taken", false, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getHullDamageTakenMult(); } }));
        DEFS.add(mult("Armor damage taken", false, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getArmorDamageTakenMult(); } }));
        DEFS.add(mult("Kinetic damage taken", false, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getKineticDamageTakenMult(); } }));
        DEFS.add(mult("High explosive damage taken", false, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getHighExplosiveDamageTakenMult(); } }));
        DEFS.add(mult("Energy damage taken", false, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getEnergyDamageTakenMult(); } }));
        DEFS.add(mult("Fragmentation damage taken", false, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getFragmentationDamageTakenMult(); } }));
        DEFS.add(mult("EMP damage taken", false, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getEmpDamageTakenMult(); } }));
        DEFS.add(mult("Damage taken by weapons", false, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getWeaponDamageTakenMult(); } }));
        DEFS.add(mult("Damage taken by engines", false, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getEngineDamageTakenMult(); } }));
        DEFS.add(bonusPct("Overload time", false, new BonusGet() { public StatBonus of(MutableShipStatsAPI s) { return s.getOverloadTimeMod(); } }));
        DEFS.add(mult("Venting speed", true, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getVentRateMult(); } }));
        DEFS.add(bonusPct("Ballistic range", true, new BonusGet() { public StatBonus of(MutableShipStatsAPI s) { return s.getBallisticWeaponRangeBonus(); } }));
        DEFS.add(bonusPct("Energy range", true, new BonusGet() { public StatBonus of(MutableShipStatsAPI s) { return s.getEnergyWeaponRangeBonus(); } }));
        DEFS.add(bonusPct("Missile range", true, new BonusGet() { public StatBonus of(MutableShipStatsAPI s) { return s.getMissileWeaponRangeBonus(); } }));
        DEFS.add(bonusPct("Beam range", true, new BonusGet() { public StatBonus of(MutableShipStatsAPI s) { return s.getBeamWeaponRangeBonus(); } }));
        DEFS.add(bonusPct("Point-defense range (non-beam)", true, new BonusGet() { public StatBonus of(MutableShipStatsAPI s) { return s.getNonBeamPDWeaponRangeBonus(); } }));
        DEFS.add(bonusPct("Point-defense range (beam)", true, new BonusGet() { public StatBonus of(MutableShipStatsAPI s) { return s.getBeamPDWeaponRangeBonus(); } }));
        DEFS.add(bonusPct("Ballistic flux cost", false, new BonusGet() { public StatBonus of(MutableShipStatsAPI s) { return s.getBallisticWeaponFluxCostMod(); } }));
        DEFS.add(bonusPct("Energy flux cost", false, new BonusGet() { public StatBonus of(MutableShipStatsAPI s) { return s.getEnergyWeaponFluxCostMod(); } }));
        DEFS.add(bonusPct("Missile flux cost", false, new BonusGet() { public StatBonus of(MutableShipStatsAPI s) { return s.getMissileWeaponFluxCostMod(); } }));
        DEFS.add(mult("Beam flux cost", false, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getBeamWeaponFluxCostMult(); } }));
        DEFS.add(mult("Ballistic damage", true, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getBallisticWeaponDamageMult(); } }));
        DEFS.add(mult("Energy damage", true, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getEnergyWeaponDamageMult(); } }));
        DEFS.add(mult("Missile damage", true, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getMissileWeaponDamageMult(); } }));
        DEFS.add(mult("Beam damage", true, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getBeamWeaponDamageMult(); } }));
        DEFS.add(mult("Ballistic rate of fire", true, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getBallisticRoFMult(); } }));
        DEFS.add(mult("Energy rate of fire", true, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getEnergyRoFMult(); } }));
        DEFS.add(mult("Missile rate of fire", true, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getMissileRoFMult(); } }));
        DEFS.add(bonusPct("Missile ammo", true, new BonusGet() { public StatBonus of(MutableShipStatsAPI s) { return s.getMissileAmmoBonus(); } }));
        DEFS.add(bonusPct("Ballistic ammo", true, new BonusGet() { public StatBonus of(MutableShipStatsAPI s) { return s.getBallisticAmmoBonus(); } }));
        DEFS.add(bonusPct("Energy ammo", true, new BonusGet() { public StatBonus of(MutableShipStatsAPI s) { return s.getEnergyAmmoBonus(); } }));
        DEFS.add(bonusPct("Missile speed", true, new BonusGet() { public StatBonus of(MutableShipStatsAPI s) { return s.getMissileMaxSpeedBonus(); } }));
        DEFS.add(bonusPct("Missile hitpoints", true, new BonusGet() { public StatBonus of(MutableShipStatsAPI s) { return s.getMissileHealthBonus(); } }));
        DEFS.add(mult("Projectile speed", true, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getProjectileSpeedMult(); } }));
        DEFS.add(bonusPct("Weapon turn rate", true, new BonusGet() { public StatBonus of(MutableShipStatsAPI s) { return s.getWeaponTurnRateBonus(); } }));
        DEFS.add(bonusPct("Weapon hitpoints", true, new BonusGet() { public StatBonus of(MutableShipStatsAPI s) { return s.getWeaponHealthBonus(); } }));
        DEFS.add(bonusPct("Engine hitpoints", true, new BonusGet() { public StatBonus of(MutableShipStatsAPI s) { return s.getEngineHealthBonus(); } }));
        DEFS.add(mult("Recoil", false, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getRecoilPerShotMult(); } }));
        DEFS.add(mult("Autofire accuracy", true, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getAutofireAimAccuracy(); } }));
        DEFS.add(mult("Damage to fighters", true, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getDamageToFighters(); } }));
        DEFS.add(mult("Damage to missiles", true, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getDamageToMissiles(); } }));
        DEFS.add(mult("Damage to frigates", true, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getDamageToFrigates(); } }));
        DEFS.add(mult("Damage to destroyers", true, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getDamageToDestroyers(); } }));
        DEFS.add(mult("Damage to cruisers", true, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getDamageToCruisers(); } }));
        DEFS.add(mult("Damage to capital ships", true, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getDamageToCapital(); } }));
        DEFS.add(mult("Fighter refit time", false, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getFighterRefitTimeMult(); } }));
        DEFS.add(stat("Fighter bays", "", true, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getNumFighterBays(); } }, new Base() { public float of(ShipHullSpecAPI h) { return h.getFighterBays(); } }));
        DEFS.add(bonusPct("System cooldown", false, new BonusGet() { public StatBonus of(MutableShipStatsAPI s) { return s.getSystemCooldownBonus(); } }));
        DEFS.add(bonusPct("System charges", true, new BonusGet() { public StatBonus of(MutableShipStatsAPI s) { return s.getSystemUsesBonus(); } }));
        DEFS.add(bonusPct("System recharge", true, new BonusGet() { public StatBonus of(MutableShipStatsAPI s) { return s.getSystemRegenBonus(); } }));
        DEFS.add(bonusPct("System range", true, new BonusGet() { public StatBonus of(MutableShipStatsAPI s) { return s.getSystemRangeBonus(); } }));
        DEFS.add(bonus("Peak performance time", " s", true, new BonusGet() { public StatBonus of(MutableShipStatsAPI s) { return s.getPeakCRDuration(); } }, new Base() { public float of(ShipHullSpecAPI h) { return h.getNoCRLossTime(); } }));
        DEFS.add(bonus("CR per deployment", "%", false, new BonusGet() { public StatBonus of(MutableShipStatsAPI s) { return s.getCRPerDeploymentPercent(); } }, new Base() { public float of(ShipHullSpecAPI h) { return h.getCRToDeploy(); } }));
        DEFS.add(bonus("CR lost per second after peak", "%", false, new BonusGet() { public StatBonus of(MutableShipStatsAPI s) { return s.getCRLossPerSecondPercent(); } }, new Base() { public float of(ShipHullSpecAPI h) { return h.getCRLossPerSecond(); } }));
        DEFS.add(new Def("Maximum CR", "%", true) {
            float read(MutableShipStatsAPI s, ShipHullSpecAPI h) { return s.getMaxCombatReadiness().getModifiedValue() * 100f; }
        });
        DEFS.add(mult("Crew lost in battle", false, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getCrewLossMult(); } }));
        DEFS.add(stat("Supplies per month", "", false, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getSuppliesPerMonth(); } }, new Base() { public float of(ShipHullSpecAPI h) { return h.getSuppliesPerMonth(); } }));
        DEFS.add(stat("Supplies to recover", "", false, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getSuppliesToRecover(); } }, new Base() { public float of(ShipHullSpecAPI h) { return h.getSuppliesToRecover(); } }));
        DEFS.add(bonus("Fuel per light year", "", false, new BonusGet() { public StatBonus of(MutableShipStatsAPI s) { return s.getFuelUseMod(); } }, new Base() { public float of(ShipHullSpecAPI h) { return h.getFuelPerLY(); } }));
        DEFS.add(stat("Burn level", "", true, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getMaxBurnLevel(); } }, null));
        DEFS.add(bonus("Cargo", "", true, new BonusGet() { public StatBonus of(MutableShipStatsAPI s) { return s.getCargoMod(); } }, new Base() { public float of(ShipHullSpecAPI h) { return h.getCargo(); } }));
        DEFS.add(bonus("Fuel capacity", "", true, new BonusGet() { public StatBonus of(MutableShipStatsAPI s) { return s.getFuelMod(); } }, new Base() { public float of(ShipHullSpecAPI h) { return h.getFuel(); } }));
        DEFS.add(bonus("Crew capacity", "", true, new BonusGet() { public StatBonus of(MutableShipStatsAPI s) { return s.getMaxCrewMod(); } }, new Base() { public float of(ShipHullSpecAPI h) { return h.getMaxCrew(); } }));
        DEFS.add(bonus("Crew needed", "", false, new BonusGet() { public StatBonus of(MutableShipStatsAPI s) { return s.getMinCrewMod(); } }, new Base() { public float of(ShipHullSpecAPI h) { return h.getMinCrew(); } }));
        DEFS.add(stat("Sensor strength", "", true, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getSensorStrength(); } }, null));
        DEFS.add(stat("Sensor profile", "", false, new StatGet() { public MutableStat of(MutableShipStatsAPI s) { return s.getSensorProfile(); } }, null));
    }

    private static final Map<String, float[]> cache = new LinkedHashMap<String, float[]>();
    /** An officer couldn't be put on a copy in this game: what skills do can't be worked out. */
    private static boolean noCaptain;

    /** Every number of DEFS for this ship (NaN where it couldn't be read), or null if no copy could be made. */
    static float[] values(Ship ship) {
        String key = ship.key();
        if (cache.containsKey(key)) return cache.get(key);
        float[] out = null;
        try {
            ShipHullSpecAPI hull = Global.getSettings().getHullSpec(ship.hullId);
            ShipVariantAPI v = Global.getSettings().createEmptyVariant(ship.hullId + "_wingman_effects", hull);
            for (Map.Entry<String, String> e : ship.weapons.entrySet()) {
                if (e.getValue() == null || e.getValue().isEmpty()) continue;
                try { v.addWeapon(e.getKey(), e.getValue()); } catch (Throwable t) { /* left out */ }
            }
            for (int i = 0; i < ship.wings.size(); i++) {
                String w = ship.wings.get(i);
                if (w != null && !w.isEmpty()) { try { v.setWingId(i, w); } catch (Throwable t) { /* left out */ } }
            }
            for (String id : ship.mods) { try { v.addMod(id); } catch (Throwable t) { /* left out */ } }
            for (String id : ship.sMods) { try { v.addPermaMod(id, true); } catch (Throwable t) { /* left out */ } }
            for (String id : ship.perma) { try { v.addPermaMod(id, false); } catch (Throwable t) { /* left out */ } }
            v.setNumFluxVents(ship.vents);
            v.setNumFluxCapacitors(ship.caps);
            FleetMemberAPI m = Global.getFactory().createFleetMember(FleetMemberType.SHIP, v);
            if (!ship.skills.isEmpty()) {
                try {
                    PersonAPI p = Global.getFactory().createPerson();
                    for (Map.Entry<String, Integer> e : ship.skills.entrySet()) {
                        try { p.getStats().setSkillLevel(e.getKey(), e.getValue()); } catch (Throwable t) { /* left out */ }
                    }
                    m.setCaptain(p);
                } catch (Throwable t) {
                    noCaptain = true; // (no officer can be put on a copy here: skills can't be shown, hull mods still can)
                }
            }
            m.updateStats();
            MutableShipStatsAPI s = m.getStats();
            out = new float[DEFS.size()];
            for (int i = 0; i < DEFS.size(); i++) {
                try { out[i] = DEFS.get(i).read(s, hull); } catch (Throwable t) { out[i] = Float.NaN; }
            }
        } catch (Throwable t) {
            out = null;
        }
        if (cache.size() > 120) cache.clear();
        cache.put(key, out);
        return out;
    }

    /** One number that differs: its name, before and after (as shown), and whether the change is for the better. */
    static final class Change {
        final String label, before, after;
        final boolean better;

        Change(String label, String before, String after, boolean better) {
            this.label = label;
            this.before = before;
            this.after = after;
            this.better = better;
        }
    }

    /** The numbers that differ between the two ships (empty if none, null if either couldn't be worked out). */
    static List<Change> changes(Ship before, Ship after) {
        float[] a = values(before), b = values(after);
        if (a == null || b == null) return null;
        List<Change> out = new ArrayList<Change>();
        for (int i = 0; i < DEFS.size(); i++) {
            float x = a[i], y = b[i];
            if (Float.isNaN(x) || Float.isNaN(y) || Float.isInfinite(x) || Float.isInfinite(y)) continue;
            if (Math.abs(y - x) <= Math.max(0.0005f * Math.max(Math.abs(x), Math.abs(y)), 0.001f)) continue;
            Def d = DEFS.get(i);
            out.add(new Change(d.label, num(x, d.unit), num(y, d.unit), (y > x) == d.higherBetter));
        }
        return out;
    }

    private static String num(float f, String unit) {
        String n = Math.abs(f - Math.round(f)) < 0.05f ? String.valueOf(Math.round(f)) : String.valueOf(Math.round(f * 10f) / 10f);
        return n + unit;
    }

    // ---- what a hull mod or a skill does on a ship ----

    /** What the hull mod changes on this ship: with it against without it (it on as fitted, or added as a plain mod). */
    static List<Change> modChanges(Ship ship, String mod) {
        Ship with = ship.copy(), without = ship.copy();
        if (ship.builtIn(mod)) return null; // (built into the hull: there is no copy without it)
        without.mods.remove(mod);
        without.sMods.remove(mod);
        without.perma.remove(mod);
        if (!ship.has(mod)) with.mods.add(mod);
        return changes(without, with);
    }

    /** What building the mod in (as an S-mod) changes beyond having it fitted. */
    static List<Change> sModChanges(Ship ship, String mod) {
        Ship plain = ship.copy(), built = ship.copy();
        plain.sMods.remove(mod);
        plain.perma.remove(mod);
        plain.mods.add(mod);
        built.mods.remove(mod);
        built.perma.remove(mod);
        built.sMods.add(mod);
        return changes(plain, built);
    }

    /** What the skill changes on this ship: at its level against without it (a skill they haven't: at level 1). */
    static List<Change> skillChanges(Ship ship, String skill) {
        Ship with = ship.copy(), without = ship.copy();
        without.skills.remove(skill);
        if (!with.skills.containsKey(skill)) with.skills.put(skill, 1);
        List<Change> c = changes(without, with);
        return noCaptain ? null : c;
    }

    /** What making the skill elite adds on this ship. */
    static List<Change> eliteChanges(Ship ship, String skill) {
        Ship plain = ship.copy(), elite = ship.copy();
        plain.skills.put(skill, 1);
        elite.skills.put(skill, 2);
        List<Change> c = changes(plain, elite);
        return noCaptain ? null : c;
    }

    /** A collection's entries without the one given. */
    static <T> List<T> without(Collection<T> c, T x) {
        List<T> out = new ArrayList<T>(c);
        out.remove(x);
        return out;
    }
}
