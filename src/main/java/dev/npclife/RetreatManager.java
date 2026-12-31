package dev.npclife;

import net.citizensnpcs.api.ai.Navigator;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.EnderPearl;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * Retreat: the soldiers turn away from the enemy and get out - mostly sprint-jumping, some throw a pearl when an enemy is
 * right on them. They don't fight on the way (only something right on top of them for a while after they arrive).
 */
final class RetreatManager {
    private static final class Runner {
        final LifeTrait t;
        Location goal;
        boolean jumpy, pearled;
        long retargetAt, pearlAt = -1, setOff;
        Location pearlSpot;
        int prevSlot = -1;
        Runner(LifeTrait t) { this.t = t; }
    }

    private static final class Retreat {
        final List<Runner> runners = new ArrayList<>();
        final UUID starter;
        final long started;
        long nextEatAt;
        Retreat(UUID starter, long started) { this.starter = starter; this.started = started; }
    }

    private final NPCLifePlugin plugin;
    private final List<Retreat> retreats = new ArrayList<>();
    private final Random rng = new Random();
    private BukkitTask task;

    RetreatManager(NPCLifePlugin plugin) { this.plugin = plugin; }

    private double cfg(String k, double d) { return plugin.getConfig().getDouble("retreat." + k, d); }

    /**
     * Starts a retreat. Enemies = the given entities, or (if empty) every hostile near the soldiers. Returns how many retreat.
     */
    int start(CommandSender s, List<LifeTrait> soldiers, List<Entity> enemies, double distance) {
        List<LifeTrait> members = new ArrayList<>();
        for (LifeTrait t : soldiers) if (t.getNPC().isSpawned()) members.add(t);
        if (members.isEmpty()) return 0;
        plugin.release(members, null);
        World w = members.get(0).getNPC().getEntity().getWorld();
        members.removeIf(t -> t.getNPC().getEntity().getWorld() != w);
        // where are we, where are they?
        double cx = 0, cz = 0;
        for (LifeTrait t : members) { Location l = t.getNPC().getEntity().getLocation(); cx += l.getX(); cz += l.getZ(); }
        cx /= members.size(); cz /= members.size();
        List<Entity> foes = new ArrayList<>();
        for (Entity e : enemies) if (e.isValid() && e.getWorld() == w) foes.add(e);
        if (foes.isEmpty()) {
            for (LifeTrait t : members) {
                Entity h = t.brain().combat().target;
                if (h == null) h = t.brain().combat().nearestHostile(cfg("detect-range", 64));
                if (h != null && h.getWorld() == w && !foes.contains(h)) foes.add(h);
            }
        }
        Vector away;
        if (!foes.isEmpty()) {
            double fx = 0, fz = 0;
            for (Entity e : foes) { fx += e.getLocation().getX(); fz += e.getLocation().getZ(); }
            fx /= foes.size(); fz /= foes.size();
            away = new Vector(cx - fx, 0, cz - fz);
        } else if (s instanceof Player p && p.getWorld() == w) {                 // nobody hostile found: away from whoever gave the order
            away = new Vector(cx - p.getLocation().getX(), 0, cz - p.getLocation().getZ());
        } else away = new Vector(rng.nextDouble() - 0.5, 0, rng.nextDouble() - 0.5);
        if (away.lengthSquared() < 0.01) away = new Vector(rng.nextDouble() - 0.5, 0, rng.nextDouble() - 0.5);
        away.normalize();
        Vector side = new Vector(-away.getZ(), 0, away.getX());

        long now = plugin.brains().now();
        Retreat r = new Retreat(s instanceof Player p ? p.getUniqueId() : null, now);
        r.nextEatAt = now + 20L * 20;
        int n = 0;
        for (LifeTrait t : members) {
            Location here = t.getNPC().getEntity().getLocation();
            Location goal = null;
            for (int k = 0; k < 10 && goal == null; k++) {                      // keeps its place in the group, everyone a bit different
                double d = distance * (0.85 + rng.nextDouble() * 0.3) + k * 2;
                double sx = (rng.nextDouble() - 0.5) * 8;
                double x = here.getX() + away.getX() * d + side.getX() * sx, z = here.getZ() + away.getZ() * d + side.getZ() * sx;
                goal = Ground.safe(w, x, z, here.getBlockY(), false);
                if (goal == null) goal = Ground.standable(w, x, z, here.getBlockY());
            }
            if (goal == null) continue;
            Runner u = new Runner(t);
            u.goal = goal;
            u.jumpy = rng.nextDouble() < cfg("sprint-jump-chance", 0.85);
            u.setOff = now + rng.nextInt(14);                                    // some turn and run at once, some a moment later
            r.runners.add(u);
            Brain b = t.brain();
            b.combat().suppressed = true;                                        // turns its back and runs: no fighting on the way
            b.eatManaged = true;
            b.scriptBegin();
            n++;
        }
        if (r.runners.isEmpty()) return 0;
        retreats.add(r);
        if (task == null) task = Bukkit.getScheduler().runTaskTimer(plugin, this::step, 1L, 2L);
        return n;
    }

    int stopAll() {
        int n = 0;
        for (Retreat r : retreats) for (Runner u : r.runners) { free(u, false); n++; }
        retreats.clear();
        if (task != null) { task.cancel(); task = null; }
        return n;
    }

    /** These stop running (null = everybody). */
    int stop(List<LifeTrait> who) {
        if (who == null) return stopAll();
        int n = 0;
        for (Retreat r : retreats) for (Runner u : r.runners) if (who.contains(u.t)) n++;
        release(who);
        return n;
    }

    void release(List<LifeTrait> ts) {
        for (Retreat r : retreats)
            for (Iterator<Runner> it = r.runners.iterator(); it.hasNext();) {
                Runner u = it.next();
                if (ts.contains(u.t)) { free(u, false); it.remove(); }
            }
        retreats.removeIf(r -> r.runners.isEmpty());
    }

    private static Brain b(Runner u) { return u.t.brain(); }

    private void free(Runner u, boolean arrived) {
        Brain b = u.t.brain();
        b.combat().suppressed = false;
        b.eatManaged = false;
        b.flight.newOrder();
        if (arrived) b.combat().calmUntil = plugin.brains().now() + (long) (cfg("calm-seconds", 30) * 20);   // doesn't run straight back in
        if (u.t.getNPC().isSpawned()) {
            if (b.navigator().isNavigating()) b.navigator().cancelNavigation();
            Entity e = u.t.getNPC().getEntity();
            if (u.prevSlot >= 0 && e instanceof Player p) p.getInventory().setHeldItemSlot(u.prevSlot);
        }
        b.setManualSprint(false);
        b.stopLook();
        b.scriptEnd();
    }

    private void step() {
        long now = plugin.brains().now();
        double timeout = cfg("max-seconds", 60) * 20;
        for (Iterator<Retreat> it = retreats.iterator(); it.hasNext();) {
            Retreat r = it.next();
            for (Iterator<Runner> ri = r.runners.iterator(); ri.hasNext();) {
                Runner u = ri.next();
                if (u.t.away() && now - r.started <= timeout) continue;          // back in a moment
                if (!u.t.getNPC().isSpawned()) { free(u, false); ri.remove(); continue; }
                Entity e = u.t.getNPC().getEntity();
                Location here = e.getLocation();
                if (here.getWorld() != u.goal.getWorld()) { free(u, false); ri.remove(); continue; }
                double d = Math.hypot(here.getX() - u.goal.getX(), here.getZ() - u.goal.getZ());
                if ((d < 2.5 && u.pearlAt < 0 && !b(u).flight.active()) || now - r.started > timeout) { free(u, true); ri.remove(); continue; }
                drive(u, e, here, d, now);
            }
            if (r.runners.isEmpty()) {
                it.remove();
                if (r.starter != null) { Player p = Bukkit.getPlayer(r.starter); if (p != null) LifeCommand.say(p, "The retreat is over - the soldiers regroup."); }
            }
        }
        if (retreats.isEmpty() && task != null) { task.cancel(); task = null; }
    }

    private void drive(Runner u, Entity e, Location here, double d, long now) {
        Brain b = u.t.brain();
        if (b.escaping() || now < u.setOff) return;
        if (u.pearlAt < 0 && b.flight.flyOff(u.goal)) return;                   // elytra soldier: flies off
        if (u.pearlAt >= 0) { pearlTick(u, e, now); return; }
        // an enemy right on it: some throw ONE pearl away (they conserve pearls - most just run)
        if (!u.pearled && !b.combat().wings(e) && e instanceof Player p && d > 12) {
            Entity foe = b.combat().nearestHostile(cfg("pearl-if-enemy-within", 7));
            if (foe != null && Gear.findSlot(p.getInventory(), Material.ENDER_PEARL) >= 0 && p.getCooldown(Material.ENDER_PEARL) <= 0) {
                u.pearled = true;                                                // decides once
                if (rng.nextDouble() < cfg("pearl-chance", 0.35)) {
                    Location spot = pearlSpot(p, u.goal);
                    if (spot != null) { startPearl(u, p, spot, now); return; }
                }
            }
        }
        Navigator nav = b.navigator();
        if (now < u.retargetAt && nav.isNavigating()) return;
        u.retargetAt = now + 20 + rng.nextInt(10);
        nav.getLocalParameters().speedModifier(1.3f);
        nav.getLocalParameters().distanceMargin(1.0);
        nav.getLocalParameters().range((float) Math.max(40.0, d * 1.5));
        Location step = u.goal;
        if (d > 30) {                                                           // long way: path in legs of ~25 blocks
            Vector v = u.goal.toVector().subtract(here.toVector()).setY(0).normalize().multiply(25);
            Location leg = Ground.standable(here.getWorld(), here.getX() + v.getX(), here.getZ() + v.getZ(), here.getBlockY());
            if (leg != null) step = leg;
        }
        nav.setTarget(b.way(step));
        b.setManualSprint(true);
        b.setTravelJump(u.jumpy);
    }

    private Location pearlSpot(Player p, Location goal) {
        Location here = p.getLocation();
        Vector dir = goal.toVector().subtract(here.toVector()).setY(0);
        if (dir.lengthSquared() < 0.01) return null;
        dir.normalize();
        for (int k = 0; k < 8; k++) {
            Vector dd = dir.clone().rotateAroundY((k % 2 == 0 ? 1 : -1) * (k / 2) * 0.3);
            double dist = 18 + rng.nextInt(10);
            Location spot = Ground.safe(here.getWorld(), here.getX() + dd.getX() * dist, here.getZ() + dd.getZ() * dist, here.getBlockY(), true);
            if (spot != null && Ballistics.solve(p.getEyeLocation().toVector(), spot.toVector().add(new Vector(0, 0.3, 0)), 1.5, 0.03, 0.99) != null) return spot;
        }
        return null;
    }

    private void startPearl(Runner u, Player p, Location spot, long now) {
        PlayerInventory inv = p.getInventory();
        if (u.prevSlot < 0) u.prevSlot = inv.getHeldItemSlot();
        Gear.holdMaterial(inv, Material.ENDER_PEARL);
        u.pearlSpot = spot;
        u.pearlAt = now + 6 + rng.nextInt(5);                                    // turns round first
        if (u.t.brain().navigator().isNavigating()) u.t.brain().navigator().cancelNavigation();
    }

    private void pearlTick(Runner u, Entity e, long now) {
        if (!(e instanceof Player p)) { u.pearlAt = -1; return; }
        Vector dir = Ballistics.solve(p.getEyeLocation().toVector(), u.pearlSpot.toVector().add(new Vector(0, 0.3, 0)), 1.5, 0.03, 0.99);
        if (dir == null) { u.pearlAt = -1; return; }
        Vector n = dir.clone().normalize();
        HeadUtil.apply(p, (float) Math.toDegrees(Math.atan2(-n.getX(), n.getZ())), (float) Math.toDegrees(-Math.asin(Math.max(-1, Math.min(1, n.getY())))), false);
        if (now < u.pearlAt) return;
        if (p.getInventory().getItemInMainHand().getType() == Material.ENDER_PEARL) {
            p.launchProjectile(EnderPearl.class, n.multiply(1.5));
            p.getWorld().playSound(p.getLocation(), "entity.ender_pearl.throw", SoundCategory.PLAYERS, 0.5f, 0.4f / (rng.nextFloat() * 0.4f + 0.8f));
            Gear.consume(p.getInventory(), p.getInventory().getHeldItemSlot(), 1);
            p.setCooldown(Material.ENDER_PEARL, 20);
            p.swingMainHand();
        }
        if (u.prevSlot >= 0) { final int ps = u.prevSlot; NPCLifePlugin.later(8, () -> { if (p.isValid()) p.getInventory().setHeldItemSlot(ps); }); u.prevSlot = -1; }
        u.pearlAt = -1;
        u.retargetAt = now + 30;                                                 // wait for the pearl to land before pathing again
    }

    boolean busy(LifeTrait t) {
        for (Retreat r : retreats) for (Runner u : r.runners) if (u.t == t) return true;
        return false;
    }

    Map<String, Integer> status() {
        Map<String, Integer> m = new HashMap<>();
        int n = 0;
        for (Retreat r : retreats) n += r.runners.size();
        m.put("running", n);
        return m;
    }
}
