package dev.npclife;

import net.citizensnpcs.api.event.DespawnReason;
import net.citizensnpcs.api.exception.NPCLoadException;
import net.citizensnpcs.api.trait.Trait;
import net.citizensnpcs.api.trait.TraitName;
import net.citizensnpcs.api.util.DataKey;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Per-NPC persistent state: personality, wander centre/radius, return-home distance, group, sequence, hotbar. */
@TraitName("npclife")
public class LifeTrait extends Trait {
    private boolean enabled;
    private String personalityName = "default";
    private Personality p = Personality.base("default");
    private boolean hasCenter;
    private String cWorld;
    private double cx, cy, cz;
    private double radius = 100;
    private double homeDist = -1;                // -1 = use config return-distance, 0 = off, >0 = custom
    private String group;
    private boolean army;
    private String team, style, kit, combatMode, armyName;
    private double skill = 0.5;
    private String seqName;
    private boolean seqLoop, seqCombine, hasSo;
    private String soWorld;
    private double sox, soy, soz;
    private final List<Material> hotbar = new ArrayList<>();
    private final Map<String, String> opts = new java.util.TreeMap<>();   // other things set for just this one (smoke trail, how it attacks from the air, its guard duty ...)
    private final Brain brain = new Brain(this);

    public LifeTrait() { super("npclife"); }

    Brain brain() { return brain; }
    boolean isEnabled() { return enabled; }
    Personality personality() { return p; }
    String personalityName() { return personalityName; }
    List<Material> hotbar() { return hotbar; }
    String group() { return group; }
    void setGroup(String g) { this.group = g; }
    boolean isArmy() { return army; }
    void setArmy(boolean v) { this.army = v; }
    String team() { return team; }
    void setTeam(String t) { this.team = t == null ? null : t.toLowerCase(java.util.Locale.ROOT); }
    double skill() { return skill; }
    void setSkill(double v) { this.skill = Math.max(0, Math.min(1, v)); }
    String style() { return style; }
    void setStyle(String s) { this.style = s; }
    String kit() { return kit; }
    void setKit(String k) { this.kit = k; }
    String armyName() { return armyName; }
    void setArmyName(String n) { this.armyName = n == null ? null : n.toLowerCase(java.util.Locale.ROOT); }

    /** Combat is on for army NPCs by default (combat.army-default); /npcx combat on|off|auto overrides per NPC. */
    boolean combatOn() {
        if ("on".equals(combatMode)) return true;
        if ("off".equals(combatMode)) return false;
        return army && NPCLifePlugin.get().getConfig().getBoolean("combat.army-default", true);
    }
    void setCombatMode(String m) { this.combatMode = m; }
    private Boolean noDeaggro;                   // null = use combat.no-deaggro from config
    /** Never backs off, never gives up a chase. */
    boolean noDeaggro() { return BossManager.is(this) || (noDeaggro != null ? noDeaggro : NPCLifePlugin.get().getConfig().getBoolean("combat.no-deaggro", false)); }
    void setNoDeaggro(Boolean v) { this.noDeaggro = v; }
    Boolean ownNoDeaggro() { return noDeaggro; }
    private final Map<String, Double> traps = new HashMap<>();   // its own settings (0-1); none = the ones in config.yml
    /** How likely it goes for this trap whenever it could, 0 to 1. trap: "headweb", "chamber" (the box round that web) or "torture-chamber" (the lid). */
    double trap(String trap) {
        Double own = traps.get(trap);
        if (own != null) return own;
        return Combat.cfgB(trap, true) ? Math.max(0, Math.min(1, Combat.cfg(trap + "-chance", 0.6))) : 0;
    }
    Double ownTrap(String trap) { return traps.get(trap); }
    void setTrap(String trap, Double chance) { if (chance == null) traps.remove(trap); else traps.put(trap, Math.max(0, Math.min(1, chance))); }
    static final List<String> TRAPS = List.of("headweb", "chamber", "torture-chamber");
    String combatMode() { return combatMode; }
    String opt(String k) { return opts.get(k); }
    void setOpt(String k, String v) { if (v == null) opts.remove(k); else opts.put(k, v); }
    Map<String, String> opts() { return opts; }
    /** How it attacks from the air: mix, land, pass, mace or bow. */
    String airStyle() { String s = opts.get("air"); return s != null ? s : NPCLifePlugin.get().getConfig().getString("elytra.attack-style", "mix"); }
    private String type = SoldierType.NORMAL;
    /** What kind of soldier it is: "normal" or "elytra". */
    String type() { return type; }
    boolean flyer() { return SoldierType.ELYTRA.equals(type); }
    void setType(String ty) {
        String v = SoldierType.parse(ty);
        boolean was = flyer();
        type = v == null ? SoldierType.NORMAL : v;
        if (!getNPC().isSpawned() || !(getNPC().getEntity() instanceof org.bukkit.entity.Player pl)) return;
        if (flyer()) ElytraGear.ensure(pl);
        else if (was) { if (brain.flight.active()) brain.flight.land(); else ElytraGear.takeBack(pl); }   // in the air: lands first
    }

    /** Re-applies this NPC's kit a few ticks after every spawn/respawn (Citizens doesn't keep the live inventory). */
    private void applyKitLater() {
        if (flyer()) brain.flight.softFor(200);                                  // it may have been in mid-air when the server stopped
        if (kit == null && !flyer()) return;
        final String k = kit;
        NPCLifePlugin.later(5, () -> {
            if (!getNPC().isSpawned()) return;
            Kit kk = NPCLifePlugin.get().kits().get(k);
            if (kk != null) KitManager.apply(getNPC(), kk);
            else if (flyer() && getNPC().getEntity() instanceof org.bukkit.entity.Player pl) ElytraGear.ensure(pl);
        });
    }

    void setEnabled(boolean on) {
        this.enabled = on;
        if (on) { ensureCenter(); if (getNPC().isSpawned()) NPCLifePlugin.get().brains().register(this); }
        else brain.standDown();
    }

    void applyPersonality(Personality np) {
        this.p = np; this.personalityName = np.name;
        if (np.radius > 0) this.radius = np.radius;
    }

    void setRadius(double r) { this.radius = Math.max(1, r); }

    double effectiveRadius() {
        double cap = NPCLifePlugin.get().getConfig().getDouble("max-wander-radius", 100);
        return Math.min(radius, cap);
    }

    /** Distance from the centre after which the NPC is sent home (0 = disabled). */
    double homeDistance() {
        if (army) return 0;                      // soldiers go wherever the fight / march takes them
        if (homeDist < 0) return NPCLifePlugin.get().getConfig().getDouble("return-distance", 40);
        return homeDist;
    }
    void setHomeDistance(double d) { this.homeDist = d; }

    Location center() {
        if (!hasCenter) return null;
        World w = Bukkit.getWorld(cWorld);
        return w == null ? null : new Location(w, cx, cy, cz);
    }

    void setCenter(Location l) { hasCenter = true; cWorld = l.getWorld().getName(); cx = l.getX(); cy = l.getY(); cz = l.getZ(); }

    void ensureCenter() {
        if (!hasCenter && getNPC().isSpawned()) setCenter(getNPC().getEntity().getLocation());
    }

    // ---- sequences
    private Location seqOrigin() {
        if (!hasSo) return null;
        World w = Bukkit.getWorld(soWorld);
        return w == null ? null : new Location(w, sox, soy, soz);
    }

    void playSequence(String name, boolean loop, boolean combine) {
        seqName = name; seqLoop = loop; seqCombine = combine;
        if (getNPC().isSpawned()) {
            Location l = getNPC().getEntity().getLocation();
            hasSo = true; soWorld = l.getWorld().getName(); sox = l.getX(); soy = l.getY(); soz = l.getZ();
        }
        resumeSequence();
    }

    void stopSequence() { seqName = null; brain.stopSequence(); }

    void resumeSequence() {
        if (seqName == null || !getNPC().isSpawned()) return;
        List<String> steps = NPCLifePlugin.get().sequences().get(seqName);
        if (steps == null) return;
        Location o = seqOrigin();
        brain.startSequence(steps, seqLoop, seqCombine, o != null ? o : getNPC().getEntity().getLocation());
    }

    @Override public void onAttach() {
        if (getNPC().isSpawned()) { ensureCenter(); NPCLifePlugin.get().brains().register(this); }
    }
    private long awayAt = -1;                    // out of the world since then, but it's coming back
    private boolean unloaded;
    private int bodies;

    /**
     * Out of the world, but not for good: Citizens takes an NPC out for a moment to give it a new name or skin, or the land it stands
     * on isn't loaded right now. It keeps its place in a march, ring or retreat. (A dead one doesn't.)
     */
    boolean away() { return awayAt >= 0 && !getNPC().isSpawned() && (unloaded || awayBriefly()); }
    boolean awayBriefly() { return awayAt >= 0 && !getNPC().isSpawned() && NPCLifePlugin.get().brains().now() - awayAt < 60; }
    /** Goes up every time it gets a new body: whatever it was looking at has to be set again. */
    int bodies() { return bodies; }

    private MountSpec mount;
    /** Its horse, or null: a soldier on foot. */
    MountSpec mountSpec() { return mount; }
    /** A horse for it (null = none any more). */
    void setMount(MountSpec m, boolean fresh) { mount = m; brain.mount.update(fresh); }

    @Override public void onDespawn(DespawnReason why) {
        brain.mount.riderGone(why);
        awayAt = why == DespawnReason.DEATH || why == DespawnReason.REMOVAL ? -1 : NPCLifePlugin.get().brains().now();
        unloaded = why == DespawnReason.CHUNK_UNLOAD || why == DespawnReason.WORLD_UNLOAD;
        onDespawn();
    }
    @Override public void onSpawn() {
        awayAt = -1; bodies++; ensureCenter(); NPCLifePlugin.get().brains().register(this); brain.flight.thaw(); brain.mount.respawned(); applyKitLater();
        NPCLifePlugin.later(8, () -> Looks.dress(this));
        if (NPCLifePlugin.get().getConfig().getBoolean("clean-screen", false)) Looks.tag(this, "off");
        Poses.again(this);
        if (opt("lent") != null && (NPCLifePlugin.get().battle() == null || !NPCLifePlugin.get().battle().king(this))) {        // was a king when the server crashed
            if (opt("lent").contains("health")) setOpt("health", null);
            if (opt("lent").contains("glow")) Looks.glow(this, null);
            setOpt("lent", null);
        }
    }
    @Override public void onDespawn() { brain.flight.freeze(); brain.shutdown(); brain.clearSequenceState(); NPCLifePlugin.get().brains().unregister(this); }
    @Override public void onRemove() { awayAt = -1; brain.mount.riderGone(DespawnReason.REMOVAL); brain.shutdown(); brain.clearSequenceState(); NPCLifePlugin.get().brains().unregister(this); }

    @Override
    public void save(DataKey key) { key.setString("state", exportState()); }

    /** Everything this trait remembers, as text (also kept in NPCLife's own army backup). */
    String exportState() {
        YamlConfiguration y = new YamlConfiguration();
        y.set("enabled", enabled);
        y.set("radius", radius);
        y.set("home", homeDist);
        y.set("group", group);
        y.set("army", army); y.set("team", team); y.set("skill", skill); y.set("style", style); y.set("kit", kit); y.set("combat", combatMode); y.set("armyName", armyName); y.set("noDeaggro", noDeaggro); y.set("type", type);
        y.set("horse", mount == null ? null : mount.save());
        for (Map.Entry<String, Double> e : traps.entrySet()) y.set("traps." + e.getKey(), e.getValue());
        for (Map.Entry<String, String> e : opts.entrySet()) y.set("opt." + e.getKey(), e.getValue());
        y.set("personality", personalityName);
        if (hasCenter) { y.set("center.world", cWorld); y.set("center.x", cx); y.set("center.y", cy); y.set("center.z", cz); }
        y.set("seq.name", seqName); y.set("seq.loop", seqLoop); y.set("seq.combine", seqCombine);
        if (hasSo) { y.set("seq.origin.world", soWorld); y.set("seq.origin.x", sox); y.set("seq.origin.y", soy); y.set("seq.origin.z", soz); }
        List<String> hb = new ArrayList<>();
        for (Material m : hotbar) hb.add(m.name());
        y.set("hotbar", hb);
        p.write(y.createSection("p"));
        return y.saveToString();
    }

    @Override
    public void load(DataKey key) throws NPCLoadException {
        if (!key.keyExists("state")) return;
        importState(key.getString("state"));
    }

    void importState(String state) {
        YamlConfiguration y = new YamlConfiguration();
        try { y.loadFromString(state); } catch (InvalidConfigurationException ex) { return; }
        enabled = y.getBoolean("enabled", false);
        radius = y.getDouble("radius", 100);
        homeDist = y.getDouble("home", -1);
        group = y.getString("group", null);
        army = y.getBoolean("army", false); team = y.getString("team", null); skill = y.getDouble("skill", 0.5);
        style = y.getString("style", null); kit = y.getString("kit", null); combatMode = y.getString("combat", null); armyName = y.getString("armyName", null);
        noDeaggro = y.isBoolean("noDeaggro") ? y.getBoolean("noDeaggro") : null;
        type = SoldierType.parse(y.getString("type", SoldierType.NORMAL));
        if (type == null) type = SoldierType.NORMAL;
        mount = MountSpec.load(y.getString("horse", null));
        traps.clear();
        for (String k : TRAPS) if (y.isSet("traps." + k)) traps.put(k, y.getDouble("traps." + k));
        opts.clear();
        if (y.isConfigurationSection("opt")) for (String k : y.getConfigurationSection("opt").getKeys(false)) opts.put(k, y.getString("opt." + k));
        personalityName = y.getString("personality", "default");
        if (y.isConfigurationSection("center")) {
            hasCenter = true; cWorld = y.getString("center.world");
            cx = y.getDouble("center.x"); cy = y.getDouble("center.y"); cz = y.getDouble("center.z");
        }
        seqName = y.getString("seq.name", null);
        seqLoop = y.getBoolean("seq.loop", false);
        seqCombine = y.getBoolean("seq.combine", false);
        if (y.isConfigurationSection("seq.origin")) {
            hasSo = true; soWorld = y.getString("seq.origin.world");
            sox = y.getDouble("seq.origin.x"); soy = y.getDouble("seq.origin.y"); soz = y.getDouble("seq.origin.z");
        }
        hotbar.clear();
        for (String s : y.getStringList("hotbar")) { Material m = Material.matchMaterial(s); if (m != null) hotbar.add(m); }
        if (y.isConfigurationSection("p")) p = Personality.read(personalityName, y.getConfigurationSection("p"));
    }
}
