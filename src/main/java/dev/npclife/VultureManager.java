package dev.npclife;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * Vultures: elytra soldiers circle over a group of enemies, looking down on them, and move along with them. They don't attack until
 * they're told to (/npcx army attack) - then they come down on them one after the other.
 */
final class VultureManager {
    private static final class Flock {
        final String prey;                                                          // a team, an army or a player
        final List<LifeTrait> members;
        final Map<Integer, Long> dive = new HashMap<>(), again = new HashMap<>();
        final Map<Integer, Entity> victim = new HashMap<>();
        final UUID starter;
        final double radius, height;
        final World world;
        Location centre;
        double spread;
        long lostAt = -1;
        Flock(String prey, List<LifeTrait> members, UUID starter, double radius, double height, Location centre) {
            this.prey = prey; this.members = members; this.starter = starter; this.radius = radius; this.height = height; this.centre = centre; this.world = centre.getWorld();
        }
    }

    private final NPCLifePlugin plugin;
    private final List<Flock> flocks = new ArrayList<>();
    private final Random rng = new Random();
    private BukkitTask task;

    VultureManager(NPCLifePlugin plugin) { this.plugin = plugin; }

    private double cfg(String k, double d) { return plugin.getConfig().getDouble("vultures." + k, d); }

    void command(CommandSender s, String[] a, ArmyCommand army) {
        String usage = "/npcx army vultures <enemyTeam|enemyArmy|player> [radius=18] [height=25] [team=<yours>|army=<yours>|all]   |   army vultures stop";
        if (a.length < 3 || a[2].contains("=")) { LifeCommand.err(s, usage); return; }
        Map<String, String> opt = ArmyCommand.options(a, 3);
        if (List.of("stop", "off", "land", "end").contains(a[2].toLowerCase(Locale.ROOT))) {
            int n = stop(army.picked(s, a, opt));
            LifeCommand.say(s, n > 0 ? "<white>" + n + "</white> soldier(s) stop circling and come down." : "Nobody is circling over anyone.");
            return;
        }
        List<LifeTrait> ts = army.orLed(s, a, opt);
        int before = ts.size();
        ts.removeIf(t -> !t.flyer() || !t.getNPC().isSpawned());
        if (ts.isEmpty()) { LifeCommand.err(s, "No elytra soldiers there. Make some: /npcx army type elytra team=<name>   or   /npcx army spawn 50 <team> type=elytra"); return; }
        List<Entity> prey = plugin.brains().group(a[2]);
        for (LifeTrait t : ts) prey.remove(t.getNPC().getEntity());
        if (prey.isEmpty()) { LifeCommand.err(s, "No team, army or player called '" + a[2] + "' is in the world right now."); return; }
        double radius, height;
        try {
            radius = Math.max(8, Math.min(80, Double.parseDouble(opt.getOrDefault("radius", String.valueOf(cfg("radius", 18))))));
            height = Math.max(8, Math.min(100, Double.parseDouble(opt.getOrDefault("height", String.valueOf(cfg("height", 25))))));
        } catch (NumberFormatException ex) { LifeCommand.err(s, "radius= and height= must be numbers."); return; }
        World w = ts.get(0).getNPC().getEntity().getWorld();
        ts.removeIf(t -> t.getNPC().getEntity().getWorld() != w);
        prey.removeIf(e -> e.getWorld() != w);
        if (prey.isEmpty()) { LifeCommand.err(s, "They're in another world."); return; }
        Location from = LineupManager.middle(new ArrayList<>(ts.stream().map(t -> t.getNPC().getEntity()).toList()), w);
        prey.sort(Comparator.comparingDouble(e -> e.getLocation().distanceSquared(from)));
        Flock f = new Flock(a[2].toLowerCase(Locale.ROOT), ts, s instanceof Player p ? p.getUniqueId() : null, radius, height, prey.get(0).getLocation());
        if (ElytraFlight.roofed(f.centre)) { LifeCommand.err(s, "There's a roof over this whole world: too tight to circle in here."); return; }
        look(f, true);
        plugin.release(ts, null);
        for (LifeTrait t : ts) {
            Brain b = t.brain();
            b.combat().suppressed = true;                                           // only circles; no attacking until the order comes
            b.eatManaged = true;
            b.scriptBegin();
            b.flight.hover(f.centre, f.radius + f.spread, f.height);
        }
        flocks.add(f);
        if (task == null) task = Bukkit.getScheduler().runTaskTimer(plugin, this::step, 5L, 5L);
        LifeCommand.say(s, "<white>" + ts.size() + "</white> elytra soldier(s) circle over <white>" + a[2] + "</white> and wait"
                + (before > ts.size() ? " (" + (before - ts.size()) + " without an elytra stay where they are)" : "") + ". Attack: <white>/npcx army attack</white>, call them down: <white>/npcx army vultures stop</white>");
    }

    /** Where the group is: the ones around the place they were last. */
    private void look(Flock f, boolean at) {
        List<Entity> all = plugin.brains().group(f.prey);
        for (LifeTrait t : f.members) if (t.getNPC().isSpawned()) all.remove(t.getNPC().getEntity());
        all.removeIf(e -> e.getWorld() != f.world);
        if (all.isEmpty()) { if (f.lostAt < 0) f.lostAt = plugin.brains().now(); return; }
        f.lostAt = -1;
        List<Entity> near = new ArrayList<>(all);
        near.removeIf(e -> Mount.flat(e.getLocation(), f.centre) > 70);
        if (near.isEmpty()) {                                                       // they got away from there (teleported, say): the closest ones
            all.sort(Comparator.comparingDouble(e -> Mount.flat(e.getLocation(), f.centre)));
            Location c = all.get(0).getLocation();
            near = new ArrayList<>(all);
            near.removeIf(e -> Mount.flat(e.getLocation(), c) > 70);
            at = true;
        }
        Location m = LineupManager.middle(near, f.world);
        double sum = 0;
        for (Entity e : near) sum += Mount.flat(e.getLocation(), m);
        double spread = Math.min(40, sum / near.size());
        if (at) { f.centre = m; f.spread = spread; }
        else {
            f.spread += (spread - f.spread) * 0.2;
            f.centre.add((m.getX() - f.centre.getX()) * 0.4, (m.getY() - f.centre.getY()) * 0.4, (m.getZ() - f.centre.getZ()) * 0.4);
        }
    }

    private void step() {
        long now = plugin.brains().now();
        for (Iterator<Flock> it = flocks.iterator(); it.hasNext();) {
            Flock f = it.next();
            look(f, false);
            if (f.lostAt >= 0 && now - f.lostAt > 100) {
                for (LifeTrait t : f.members) free(t, true);
                it.remove();
                Player p = f.starter == null ? null : Bukkit.getPlayer(f.starter);
                if (p != null) LifeCommand.say(p, "Nobody is left down there - the soldiers stop circling and land.");
                continue;
            }
            for (Iterator<LifeTrait> mi = f.members.iterator(); mi.hasNext();) {
                LifeTrait t = mi.next();
                int id = t.getNPC().getId();
                if (!t.getNPC().isSpawned()) { if (!t.away()) { free(t, false); mi.remove(); } continue; }
                if (!t.flyer() || t.getNPC().getEntity().getWorld() != f.world) { free(t, true); mi.remove(); continue; }
                ElytraFlight fl = t.brain().flight;
                Long go = f.dive.get(id);
                if (go != null && now >= go) {                                      // down on them
                    mi.remove();
                    Entity v = f.victim.get(id);
                    if (v == null || !v.isValid() || v.isDead()) v = pick(t, plugin.brains().group(f.prey));
                    free(t, v == null);
                    if (v != null) { if (!t.combatOn()) t.setCombatMode("on"); t.brain().combat().chargeAt(v); }
                    continue;
                }
                if (fl.circling() || fl.waiting()) fl.ringTo(f.centre, f.radius + f.spread);
                else if (!fl.active() && now >= f.again.getOrDefault(id, 0L)) {      // came down somewhere: up again
                    f.again.put(id, now + 60 + rng.nextInt(40));
                    fl.hover(f.centre, f.radius + f.spread, f.height);
                }
            }
            if (f.members.isEmpty()) it.remove();
        }
        idle();
    }

    /** One of the few nearest, so they don't all go for the same one. */
    private Entity pick(LifeTrait t, List<Entity> es) {
        Location at = t.getNPC().getEntity().getLocation();
        es.removeIf(e -> e.getWorld() != at.getWorld() || !e.isValid() || e.isDead());
        if (es.isEmpty()) return null;
        es.sort(Comparator.comparingDouble(e -> e.getLocation().distanceSquared(at)));
        return es.get(rng.nextInt(Math.min(6, es.size())));
    }

    /** They come down on the enemy. who = null: every flock; victims = null: whoever they're circling over. */
    int attack(List<LifeTrait> who, List<Entity> victims) {
        int n = 0;
        long now = plugin.brains().now();
        double secs = cfg("dive-seconds", 2.5);
        for (Flock f : flocks) {
            List<Entity> foes = victims != null ? victims : plugin.brains().group(f.prey);
            for (LifeTrait t : f.members) {
                int id = t.getNPC().getId();
                if (!t.getNPC().isSpawned() || f.dive.containsKey(id) || (who != null && !who.contains(t))) continue;
                Entity v = pick(t, new ArrayList<>(foes));
                if (v == null) continue;
                f.victim.put(id, v);
                f.dive.put(id, now + 1 + (long) (rng.nextDouble() * secs * 20));    // one after the other, not all in one tick
                n++;
            }
        }
        return n;
    }

    private void free(LifeTrait t, boolean down) {
        Brain b = t.brain();
        b.combat().suppressed = false;
        b.eatManaged = false;
        if (down) b.flight.newOrder();
        b.stopLook();
        b.scriptEnd();
    }

    boolean has(LifeTrait t) { for (Flock f : flocks) if (f.members.contains(t)) return true; return false; }

    void release(List<LifeTrait> ts) {
        for (Flock f : flocks) for (LifeTrait t : ts) if (f.members.remove(t)) free(t, true);
        flocks.removeIf(f -> f.members.isEmpty());
        idle();
    }

    private int stop(List<LifeTrait> who) {
        int n = 0;
        for (Flock f : flocks) for (LifeTrait t : new ArrayList<>(f.members)) if (who == null || who.contains(t)) { f.members.remove(t); free(t, true); n++; }
        flocks.removeIf(f -> f.members.isEmpty());
        idle();
        return n;
    }

    void stopAll() { stop(null); }

    private void idle() { if (flocks.isEmpty() && task != null) { task.cancel(); task = null; } }
}
