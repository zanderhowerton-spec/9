package dev.npclife;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * A battle in the air: the elytra soldiers of two sides take off and hunt each other up there, with bows and swords. Nobody lands until
 * the time is up or one side has nobody left.
 */
final class DogfightManager {
    private static final class Fight {
        final List<List<LifeTrait>> sides;
        final String[] names;
        final Location c;
        final Player prey;                                                          // a player instead of a second army
        final long until;
        final UUID starter;
        final Map<Integer, Long> tryAt = new HashMap<>(), seat = new HashMap<>();
        boolean met;
        Fight(List<LifeTrait> a, List<LifeTrait> b, Player prey, String na, String nb, Location c, long until, UUID starter) { sides = List.of(a, b); this.prey = prey; names = new String[]{na, nb}; this.c = c; this.until = until; this.starter = starter; }
    }

    private final NPCLifePlugin plugin;
    private final List<Fight> fights = new ArrayList<>();
    private final Random rng = new Random();
    private BukkitTask task;

    DogfightManager(NPCLifePlugin plugin) { this.plugin = plugin; }
    private long now() { return plugin.brains().now(); }

    static final String USAGE = "/npcx army dogfight <enemyTeam|enemyArmy|player> [seconds=60] [team=<yours>|army=<yours>]   |   dogfight stop   (only the elytra soldiers of both sides take part)";

    void command(CommandSender s, String[] a, ArmyCommand army) {
        Map<String, String> opt = ArmyCommand.options(a, 2);
        if (a.length < 3 || a[2].contains("=")) { LifeCommand.err(s, USAGE); return; }
        if (List.of("stop", "off", "end", "land").contains(a[2].toLowerCase(Locale.ROOT))) {
            int n = 0;
            for (Fight f : new ArrayList<>(fights)) { n += f.sides.get(0).size() + f.sides.get(1).size(); end(f); }
            LifeCommand.say(s, n > 0 ? "The dogfight is over, <white>" + n + "</white> soldier(s) land." : "There's no dogfight going on.");
            return;
        }
        for (String k : opt.keySet()) if (!List.of("seconds", "team", "army").contains(k)) { LifeCommand.err(s, "Unknown setting '" + k + "'. " + USAGE); return; }
        double secs;
        try { secs = Math.max(5, Math.min(3600, Double.parseDouble(opt.getOrDefault("seconds", "60")))); } catch (NumberFormatException ex) { LifeCommand.err(s, "seconds= must be a number."); return; }
        List<LifeTrait> mine = plugin.squads().flyers(s, a, opt, army);
        if (mine == null) return;
        Player prey = Bukkit.getPlayerExact(a[2]);
        List<LifeTrait> theirs = new ArrayList<>();
        if (prey == null) {
            theirs.addAll(army.armyMembers(a[2]));
            theirs.removeAll(mine);
            theirs.removeIf(t -> !t.flyer() || !t.getNPC().isSpawned() || t.getNPC().getEntity().getWorld() != mine.get(0).getNPC().getEntity().getWorld());
            if (theirs.isEmpty()) { LifeCommand.err(s, "No elytra soldiers called '" + a[2] + "' are here. Both sides need them: /npcx army type elytra team=" + a[2]); return; }
        } else if (prey.getWorld() != mine.get(0).getNPC().getEntity().getWorld()) { LifeCommand.err(s, a[2] + " is in another world."); return; }
        String na = mine.get(0).team() != null ? mine.get(0).team() : mine.get(0).armyName();
        plugin.release(mine, null);
        plugin.release(theirs, null);
        List<Entity> all = new ArrayList<>();
        for (LifeTrait t : mine) all.add(t.getNPC().getEntity());
        for (LifeTrait t : theirs) all.add(t.getNPC().getEntity());
        Fight f = new Fight(mine, theirs, prey, na, a[2].toLowerCase(Locale.ROOT), LineupManager.middle(all, all.get(0).getWorld()), now() + (long) (secs * 20), s instanceof Player p ? p.getUniqueId() : null);
        for (List<LifeTrait> side : f.sides) for (LifeTrait t : side) { Brain b = t.brain(); b.combat().suppressed = true; b.eatManaged = true; b.scriptBegin(); f.tryAt.put(t.getNPC().getId(), now() + rng.nextInt(30)); }
        fights.add(f);
        if (task == null) task = Bukkit.getScheduler().runTaskTimer(plugin, this::step, 1L, 5L);
        LifeCommand.say(s, "Dogfight! <white>" + mine.size() + "</white> against <white>" + (prey != null ? prey.getName() : theirs.size() + "") + "</white>, for " + (int) secs + " seconds or until one side is down. <gray>/npcx army dogfight stop</gray>");
    }

    private void step() {
        long now = now();
        for (Fight f : new ArrayList<>(fights)) {
            for (List<LifeTrait> side : f.sides) side.removeIf(t -> { if (t.getNPC().isSpawned() || t.away()) return false; free(t, false); return true; });
            List<LifeTrait> a = f.sides.get(0), b = f.sides.get(1);
            boolean over = a.isEmpty() || (f.prey == null ? b.isEmpty() : !f.prey.isOnline() || f.prey.isDead());
            if (over || now >= f.until) {
                Player p = f.starter == null ? null : Bukkit.getPlayer(f.starter);
                if (p != null) LifeCommand.say(p, over && !a.isEmpty() ? "<white>" + f.names[0] + "</white> wins the dogfight, <white>" + a.size() + "</white> still flying." : over && !b.isEmpty() ? "<white>" + f.names[1] + "</white> wins the dogfight, <white>" + b.size() + "</white> still flying."
                        : "Time's up: " + f.names[0] + " <white>" + a.size() + "</white>, " + f.names[1] + " <white>" + (f.prey != null ? 1 : b.size()) + "</white> left.");
                end(f);
                continue;
            }
            for (int k = 0; k < 2; k++) for (LifeTrait t : f.sides.get(k)) if (t.getNPC().isSpawned()) fly(f, t, f.sides.get(1 - k), now);
        }
        if (fights.isEmpty() && task != null) { task.cancel(); task = null; }
    }

    private void fly(Fight f, LifeTrait t, List<LifeTrait> foes, long now) {
        int id = t.getNPC().getId();
        ElytraFlight fl = t.brain().flight;
        if (!t.flyer() || now < f.tryAt.getOrDefault(id, 0L)) return;
        if (fl.active() && fl.chase != null && AirStrike.up(fl.chase)) {
            if (now < f.seat.getOrDefault(id, 0L)) return;                          // on somebody's tail - now and then it picks another one
            f.seat.put(id, now + 20 * (8 + rng.nextInt(14)));
            if (rng.nextDouble() < 0.6) return;
        }
        Location at = t.getNPC().getEntity().getLocation();
        Entity best = null;
        double bd = 1e9;
        for (LifeTrait o : foes) {
            if (!o.getNPC().isSpawned() || !AirStrike.up(o.getNPC().getEntity())) continue;
            int on = 0;
            for (LifeTrait m : f.sides.get(0)) if (m != t && m.brain().flight.chase == o.getNPC().getEntity()) on++;
            for (LifeTrait m : f.sides.get(1)) if (m != t && m.brain().flight.chase == o.getNPC().getEntity()) on++;
            double d = o.getNPC().getEntity().getLocation().distance(at) + on * 25 + rng.nextDouble() * 30;
            if (d < bd) { bd = d; best = o.getNPC().getEntity(); }
        }
        if (f.prey != null && foes.isEmpty() && f.prey.isGliding()) best = f.prey;
        if (best != null) { if (fl.hunt(best)) { f.seat.put(id, now + 20 * (8 + rng.nextInt(14))); f.met = true; } else f.tryAt.put(id, now + 15 + rng.nextInt(20)); return; }
        // nobody up there yet: takes off, and circles over the place
        double ang = Math.atan2(at.getZ() - f.c.getZ(), at.getX() - f.c.getX()) + 0.9, r = 32;
        Location c = f.prey != null ? f.prey.getLocation() : f.c, to = c.clone().add(Math.cos(ang) * r, 0, Math.sin(ang) * r);
        double top = SquadManager.top(c.getWorld(), to.getX(), to.getZ());
        if (!fl.beat(to, Math.max(c.getY(), Double.isNaN(top) ? c.getY() : top) + 26 + id % 7)) f.tryAt.put(id, now + 15 + rng.nextInt(20));
    }

    private void end(Fight f) {
        for (List<LifeTrait> side : f.sides) { for (LifeTrait t : side) free(t, true); side.clear(); }
        fights.remove(f);
    }

    private void free(LifeTrait t, boolean down) {
        Brain b = t.brain();
        b.combat().suppressed = false;
        b.eatManaged = false;
        if (down) b.flight.newOrder();
        b.stopLook();
        b.scriptEnd();
    }

    void release(List<LifeTrait> ts) {
        for (Fight f : fights) for (List<LifeTrait> side : f.sides) for (LifeTrait t : ts) if (side.remove(t)) free(t, true);
    }

    void stopAll() { for (Fight f : new ArrayList<>(fights)) end(f); if (task != null) { task.cancel(); task = null; } }
}
