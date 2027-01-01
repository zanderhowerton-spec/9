package dev.npclife;

import net.citizensnpcs.api.CitizensAPI;
import net.citizensnpcs.api.npc.NPC;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.BoundingBox;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Takes. A scene remembers where everybody stood, which way he looked, what he had on him and how he was. Reset puts everyone back to
 * exactly that - the dead ones too - and clears away what was dropped, so it can be filmed again. They wait in their places until
 * they're told what to do.
 */
final class SceneManager {
    private record Actor(UUID id, Location at, double health, int food, float sat, Kit had) { }

    static final class Scene {
        final String name;
        final World world;
        final List<Actor> actors = new ArrayList<>();
        final Map<UUID, Location> players = new LinkedHashMap<>();                  // real players who take part: only where they stood
        long savedAt;
        Scene(String name, World world) { this.name = name; this.world = world; }
    }

    private final NPCLifePlugin plugin;
    private final Map<String, Scene> scenes = new LinkedHashMap<>();
    private final List<Scene> extra = new ArrayList<>();                             // those of a battle
    private final List<Scene> busy = new ArrayList<>();

    SceneManager(NPCLifePlugin plugin) { this.plugin = plugin; }

    // ------------------------------------------------------------------ saving
    Scene capture(String name, Collection<LifeTrait> who, Collection<? extends Player> players) {
        Scene sc = null;
        for (LifeTrait t : who) {
            if (!t.getNPC().isSpawned() || !(t.getNPC().getEntity() instanceof Player p)) continue;
            if (sc == null) sc = new Scene(name, p.getWorld());
            if (p.getWorld() != sc.world) continue;
            Location at = p.getLocation();
            if (t.brain().flight.active()) { Location g = Ground.nearest(sc.world, at.getX(), at.getZ(), at.getBlockY()); if (g != null) { g.setYaw(at.getYaw()); at = g; } }
            at.setPitch(Math.max(-30, Math.min(30, at.getPitch())));
            PlayerInventory inv = p.getInventory();
            Kit k = new Kit();
            System.arraycopy(Looks.clean(KitManager.copy(inv.getStorageContents())), 0, k.storage, 0, 36);
            System.arraycopy(Looks.clean(KitManager.copy(inv.getArmorContents())), 0, k.armor, 0, 4);
            ItemStack left = plugin.torches().real(t, inv.getItemInOffHand());
            k.offhand = Gear.isAir(left) ? null : left.clone();
            for (int i = 0; i < k.storage.length; i++) if (Props.is(k.storage[i])) k.storage[i] = Props.real(t) == null ? null : Props.real(t).clone();
            sc.actors.add(new Actor(t.getNPC().getUniqueId(), at, p.getHealth(), p.getFoodLevel(), p.getSaturation(), k));
        }
        if (sc != null) { for (Player p : players) if (p.getWorld() == sc.world) sc.players.put(p.getUniqueId(), p.getLocation()); sc.savedAt = plugin.brains().now(); }
        return sc;
    }

    void keep(Scene sc) { if (sc != null && !extra.contains(sc)) extra.add(sc); }
    void drop(Scene sc) { extra.remove(sc); }

    /** Somebody who belongs to a scene doesn't leave for good when he dies: he's needed for the next take. */
    boolean holds(LifeTrait t) {
        UUID id = t.getNPC().getUniqueId();
        for (Scene s : scenes.values()) for (Actor a : s.actors) if (a.id.equals(id)) return true;
        for (Scene s : extra) for (Actor a : s.actors) if (a.id.equals(id)) return true;
        return false;
    }

    // ------------------------------------------------------------------ what lies about
    private static NamespacedKey key() { return new NamespacedKey(NPCLifePlugin.get(), "loot"); }
    private static long lootTick = -1;
    private static final List<Location> lootAt = new ArrayList<>();

    /** A soldier has just died there: what drops there right now is his. */
    static void died(Location at) {
        long now = NPCLifePlugin.get().brains().now();
        if (lootTick != now) { lootTick = now; lootAt.clear(); }
        lootAt.add(at);
    }

    static void dropped(Item it) {
        if (lootTick != NPCLifePlugin.get().brains().now()) return;
        for (Location l : lootAt) if (l.getWorld() == it.getWorld() && l.distanceSquared(it.getLocation()) < 9) { mark(it); return; }
    }

    /** That's from a soldier, not from a player: cleared away for the next take. */
    static void mark(Item it) { if (it != null) it.getPersistentDataContainer().set(key(), PersistentDataType.BYTE, (byte) 1); }

    /** Clears the set: what soldiers dropped, arrows they shot, webs and blocks they placed, the fallen. Nothing that belongs to a player. */
    private void sweep(Scene sc) {
        BoundingBox box = null;
        for (Actor a : sc.actors) { if (box == null) box = BoundingBox.of(a.at, 1, 1, 1); else box.union(a.at); }
        if (box == null) return;
        box.expand(90, 60, 90);
        long age = plugin.brains().now() - sc.savedAt;
        for (Entity e : sc.world.getNearbyEntities(box)) {
            if (e instanceof Item it ? it.getPersistentDataContainer().has(key(), PersistentDataType.BYTE)
                    : e instanceof AbstractArrow ar ? ar.getTicksLived() < age && (ar.getShooter() == null || (ar.getShooter() instanceof Entity sh && Combat.isNpc(sh)))
                    : e instanceof TNTPrimed) e.remove();
        }
        Cleanup.now(sc.world, box);
        Bodies.clear(sc.world, box);
    }

    // ------------------------------------------------------------------ everybody back
    boolean resetting(Scene sc) { return busy.contains(sc); }

    /** Puts everyone back in his place, alive and with what he had. ready gets how many are missing for good. */
    void reset(Scene sc, UUID starter, java.util.function.IntConsumer ready) {
        if (busy.contains(sc)) return;
        busy.add(sc);
        List<Actor> todo = new ArrayList<>(sc.actors);
        Map<LifeTrait, Actor> back = new LinkedHashMap<>();
        List<LifeTrait> all = new ArrayList<>();
        for (Actor a : sc.actors) { NPC n = CitizensAPI.getNPCRegistry().getByUniqueId(a.id); if (n != null && n.hasTrait(LifeTrait.class)) all.add(n.getOrAddTrait(LifeTrait.class)); }
        plugin.release(all, null);
        for (LifeTrait t : all) { Poses.end(t); t.brain().combat().dropTarget(); t.brain().combat().suppressed = true; }
        sweep(sc);
        for (Map.Entry<UUID, Location> e : sc.players.entrySet()) {                     // real players: back to their place and healthy, their things stay as they are
            Player p = Bukkit.getPlayer(e.getKey());
            if (p == null || p.isDead() || p.getWorld() != sc.world) continue;
            p.teleport(e.getValue());
            p.setHealth(p.getAttribute(Attribute.MAX_HEALTH) == null ? 20 : p.getAttribute(Attribute.MAX_HEALTH).getValue());
            p.setFoodLevel(20); p.setSaturation(8); p.setFireTicks(0); p.setFallDistance(0);
        }
        new BukkitRunnable() {
            int ticks, gone;
            long doneAt = -1;
            @Override public void run() {
                ticks++;
                int k = 0;
                for (Iterator<Actor> it = todo.iterator(); it.hasNext() && k < 8;) {
                    Actor a = it.next();
                    NPC n = CitizensAPI.getNPCRegistry().getByUniqueId(a.id);
                    if (n == null || !n.hasTrait(LifeTrait.class)) { gone++; it.remove(); continue; }
                    LifeTrait t = n.getOrAddTrait(LifeTrait.class);
                    if (!n.isSpawned()) {
                        if (ArmyCommand.bodyThere(n) && ticks < 80) continue;            // killed only just now
                        if (!n.spawn(a.at)) { if (ticks < 120) continue; gone++; it.remove(); continue; }
                    } else {
                        t.brain().flight.abort();
                        t.brain().combat().dropTarget();
                        t.brain().mount.teleport(a.at);
                    }
                    t.brain().combat().suppressed = true;
                    back.put(t, a);
                    it.remove();
                    k++;
                }
                if (!todo.isEmpty() && ticks < 300) return;
                if (doneAt < 0) { doneAt = ticks; return; }
                if (ticks - doneAt < 12) return;                                          // (a fresh body gets its kit a moment after it appears)
                cancel();
                busy.remove(sc);
                Map<LifeTrait, Location> places = new LinkedHashMap<>();
                for (Map.Entry<LifeTrait, Actor> e : back.entrySet()) { if (!e.getKey().getNPC().isSpawned()) continue; fresh(e.getKey(), e.getValue()); places.put(e.getKey(), e.getValue().at); }
                final int missing = gone;
                if (plugin.lineup().hold(starter, places, false, () -> { if (ready != null) ready.accept(missing); }) == null && ready != null) ready.accept(missing);
            }
        }.runTaskTimer(plugin, 1L, 1L);
    }

    /** As he was: his things, his health, nothing burning, no arrows sticking in him. */
    private void fresh(LifeTrait t, Actor a) {
        if (!(t.getNPC().getEntity() instanceof Player p)) return;
        KitManager.apply(t.getNPC(), a.had);
        for (PotionEffect e : new ArrayList<>(p.getActivePotionEffects())) p.removePotionEffect(e.getType());
        double max = p.getAttribute(Attribute.MAX_HEALTH) == null ? 20 : p.getAttribute(Attribute.MAX_HEALTH).getValue();
        p.setHealth(Math.max(1, Math.min(max, a.health)));
        p.setAbsorptionAmount(0);
        p.setFoodLevel(a.food); p.setSaturation(a.sat);
        p.setFireTicks(0); p.setFreezeTicks(0); p.setArrowsInBody(0); p.setFallDistance(0);
        p.setNoDamageTicks(0);
        for (Material m : new Material[]{Material.SHIELD, Material.ENDER_PEARL, Material.WIND_CHARGE}) p.setCooldown(m, 0);
    }

    // ------------------------------------------------------------------ /npcx scene
    private static final String USAGE = "/npcx scene save <name> [team=..|army=..|all|radius=60]   |   scene reset [name]   |   scene list   |   scene delete <name>";

    void command(CommandSender s, String[] a, ArmyCommand army) {
        String sub = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "list";
        switch (sub) {
            case "save", "set", "start" -> {
                if (a.length < 3 || a[2].contains("=")) { LifeCommand.err(s, USAGE); return; }
                Map<String, String> opt = ArmyCommand.options(a, 3);
                List<LifeTrait> who = army.picked(s, a, opt);
                if (who == null) {                                                       // nobody named: everyone around
                    if (!(s instanceof Player p)) { LifeCommand.err(s, "From the console say who: team=, army= or all."); return; }
                    double r;
                    try { r = Math.max(5, Math.min(300, Double.parseDouble(opt.getOrDefault("radius", "80")))); } catch (NumberFormatException ex) { LifeCommand.err(s, "radius= must be a number."); return; }
                    who = new ArrayList<>();
                    for (LifeTrait t : plugin.brains().all()) if (t.getNPC().isSpawned() && t.getNPC().getEntity().getWorld() == p.getWorld() && t.getNPC().getEntity().getLocation().distance(p.getLocation()) <= r) who.add(t);
                }
                Scene sc = capture(a[2].toLowerCase(Locale.ROOT), who, List.of());
                if (sc == null || sc.actors.isEmpty()) { LifeCommand.err(s, "Nobody there to save."); return; }
                boolean was = scenes.put(sc.name, sc) != null;
                LifeCommand.say(s, "Scene <white>" + sc.name + "</white> " + (was ? "saved again" : "saved") + ": <white>" + sc.actors.size() + "</white> of them, where they stand and with what they have. Another take: <white>/npcx scene reset " + sc.name + "</white> <gray>(it's kept until the server restarts)</gray>");
            }
            case "reset", "back", "again", "take" -> {
                Scene sc = a.length > 2 ? scenes.get(a[2].toLowerCase(Locale.ROOT)) : scenes.isEmpty() ? null : new ArrayList<>(scenes.values()).get(scenes.size() - 1);
                if (sc == null) { LifeCommand.err(s, scenes.isEmpty() ? "No scene saved yet. " + USAGE : "There's no scene '" + a[2] + "'. Saved: " + String.join(", ", scenes.keySet())); return; }
                if (resetting(sc)) { LifeCommand.err(s, "They're on their way back already."); return; }
                reset(sc, s instanceof Player p ? p.getUniqueId() : null, gone -> LifeCommand.say(s, "Scene <white>" + sc.name + "</white>: everyone's back in his place" + (gone > 0 ? " <yellow>(" + gone + " don't exist any more)</yellow>" : "") + ". They wait for your orders - <white>/npcx army attack</white>, a march, or <white>/npcx army lineup stop</white> to let them go."));
                LifeCommand.say(s, "Back to the start of <white>" + sc.name + "</white> ...");
            }
            case "list" -> LifeCommand.say(s, scenes.isEmpty() ? "No scene saved. <gray>" + USAGE + "</gray>" : "Scenes: " + String.join(", ", scenes.values().stream().map(x -> "<white>" + x.name + "</white> (" + x.actors.size() + ")").toList()));
            case "delete", "remove" -> { if (a.length < 3) LifeCommand.err(s, USAGE); else if (scenes.remove(a[2].toLowerCase(Locale.ROOT)) == null) LifeCommand.err(s, "There's no scene '" + a[2] + "'."); else LifeCommand.say(s, "Scene '" + a[2] + "' deleted."); }
            default -> LifeCommand.err(s, USAGE);
        }
    }
    List<String> names() { return new ArrayList<>(scenes.keySet()); }
}
