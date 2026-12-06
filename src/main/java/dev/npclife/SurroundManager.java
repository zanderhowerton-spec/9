package dev.npclife;

import net.citizensnpcs.api.ai.Navigator;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * Surround: soldiers gather around the enemy leader in a loose, imperfect ring and hold there WITHOUT attacking.
 *  - The ring is never perfect: uneven gaps, everyone at a slightly different distance, the odd soldier standing a step
 *    forward or back, and it slowly shifts. With many soldiers it becomes 2-3 loose rings.
 *  - It never crowds the leader: the inner ring starts several blocks out (more with more soldiers).
 *  - Whenever a soldier falls (or leaves), the ring is re-randomized for the soldiers that are left.
 *  - Soldiers follow the leader if they move, and sprint-jump to get to their spot when it is far.
 */
final class SurroundManager {
    private static final class Slot { double ang, r; }

    private static final class Ring {
        final Entity leader;
        final List<LifeTrait> members;
        final Map<Integer, Slot> slots = new HashMap<>();
        final Map<Integer, Long> retargetAt = new HashMap<>();
        final Map<Integer, Boolean> jumpy = new HashMap<>();
        final UUID starter;
        int lastCount;
        long driftAt;
        Ring(Entity leader, List<LifeTrait> members, UUID starter) { this.leader = leader; this.members = members; this.starter = starter; }
    }

    private final NPCLifePlugin plugin;
    private final List<Ring> rings = new ArrayList<>();
    private final Random rng = new Random();
    private BukkitTask task;

    SurroundManager(NPCLifePlugin plugin) { this.plugin = plugin; }

    int start(CommandSender s, Entity leader, List<LifeTrait> soldiers) {
        List<LifeTrait> members = new ArrayList<>();
        for (LifeTrait t : soldiers)
            if (t.getNPC().isSpawned() && t.getNPC().getEntity() != leader && t.getNPC().getEntity().getWorld() == leader.getWorld()) members.add(t);
        if (members.isEmpty()) return 0;
        release(members);                                                        // one job at a time: leave any other ring / march
        plugin.march().release(members);
        Ring r = new Ring(leader, members, s instanceof Player p ? p.getUniqueId() : null);
        for (LifeTrait t : members) {
            Brain b = t.brain();
            b.combat().suppressed = true;                                        // never hits or targets anyone while surrounding
            b.scriptBegin();
            r.jumpy.put(t.getNPC().getId(), rng.nextDouble() < 0.85);            // most sprint-jump to their spot
        }
        assign(r);
        rings.add(r);
        if (task == null) task = Bukkit.getScheduler().runTaskTimer(plugin, this::step, 2L, 4L);
        return members.size();
    }

    int stopAll() {
        int n = rings.size();
        for (Ring r : new ArrayList<>(rings)) end(r);
        rings.clear();
        if (task != null) { task.cancel(); task = null; }
        return n;
    }

    /** Takes these soldiers out of any ring (another job takes over). */
    void release(List<LifeTrait> ts) {
        for (Ring r : rings) for (LifeTrait t : ts) if (r.members.remove(t)) free(t);
        rings.removeIf(r -> r.members.isEmpty());
    }

    private void free(LifeTrait t) {
        Brain b = t.brain();
        b.combat().suppressed = false;
        if (t.getNPC().isSpawned() && b.navigator().isNavigating()) b.navigator().cancelNavigation();
        b.setManualSprint(false);
        b.stopLook();
        b.scriptEnd();
    }

    private void end(Ring r) { for (LifeTrait t : r.members) free(t); }

    // ------------------------------------------------------------------ the loose ring
    /** Lays out a fresh, imperfect ring for however many soldiers are left. */
    private void assign(Ring r) {
        int n = r.members.size();
        r.lastCount = n;
        r.slots.clear();
        List<Slot> slots = new ArrayList<>();
        double gap = 2.3 + rng.nextDouble() * 0.9;                               // blocks between neighbours on a ring
        double radius = Math.max(5.0, Math.min(9.0, n * gap / (2 * Math.PI))) + rng.nextDouble() * 1.2;   // never in the leader's face
        int left = n;
        while (left > 0) {
            int cap = Math.max(4, (int) (2 * Math.PI * radius / gap));
            int k = Math.min(left, cap);
            double base = rng.nextDouble() * Math.PI * 2;
            // uneven spacing: random weights instead of equal steps, so gaps differ
            double[] w = new double[k];
            double sum = 0;
            for (int i = 0; i < k; i++) { w[i] = 0.6 + rng.nextDouble() * 0.8; sum += w[i]; }
            double acc = 0;
            for (int i = 0; i < k; i++) {
                Slot sl = new Slot();
                acc += w[i];
                sl.ang = base + (acc / sum) * Math.PI * 2 + (rng.nextDouble() - 0.5) * 0.15;
                sl.r = radius + (rng.nextDouble() - 0.5) * 1.8 + (rng.nextDouble() < 0.12 ? (rng.nextBoolean() ? 1.3 : -1.0) : 0);   // a few step out of line
                sl.r = Math.max(4.5, sl.r);
                slots.add(sl);
            }
            left -= k;
            radius += 2.8 + rng.nextDouble() * 1.2;                              // next (looser) ring
        }
        // give each soldier the slot whose angle is closest to where it already stands (nobody crosses through the middle)
        Location c = r.leader.getLocation();
        List<LifeTrait> byAngle = new ArrayList<>(r.members);
        byAngle.sort(Comparator.comparingDouble(t -> angleOf(c, t.getNPC().getEntity().getLocation())));
        slots.sort(Comparator.comparingDouble(sl -> norm(sl.ang)));
        int shift = bestShift(c, byAngle, slots);
        for (int i = 0; i < byAngle.size(); i++) r.slots.put(byAngle.get(i).getNPC().getId(), slots.get((i + shift) % slots.size()));
        r.driftAt = plugin.brains().now() + 200 + rng.nextInt(200);
    }

    private static double norm(double a) { a %= Math.PI * 2; return a < 0 ? a + Math.PI * 2 : a; }
    private static double angleOf(Location c, Location l) { return norm(Math.atan2(l.getZ() - c.getZ(), l.getX() - c.getX())); }

    private int bestShift(Location c, List<LifeTrait> ts, List<Slot> slots) {
        int best = 0;
        double bestCost = Double.MAX_VALUE;
        int n = slots.size();
        for (int s = 0; s < n; s++) {
            double cost = 0;
            for (int i = 0; i < ts.size(); i++) {
                double d = Math.abs(norm(slots.get((i + s) % n).ang) - angleOf(c, ts.get(i).getNPC().getEntity().getLocation()));
                cost += Math.min(d, Math.PI * 2 - d);
            }
            if (cost < bestCost) { bestCost = cost; best = s; }
        }
        return best;
    }

    private void step() {
        long now = plugin.brains().now();
        for (Iterator<Ring> it = rings.iterator(); it.hasNext();) {
            Ring r = it.next();
            if (!r.leader.isValid() || r.leader.isDead()) { end(r); it.remove(); notify(r, "The leader is gone - the soldiers stand down."); continue; }
            for (Iterator<LifeTrait> mi = r.members.iterator(); mi.hasNext();) {
                LifeTrait t = mi.next();
                if (!t.getNPC().isSpawned() || t.getNPC().getEntity().getWorld() != r.leader.getWorld()) { free(t); mi.remove(); }
            }
            if (r.members.isEmpty()) { it.remove(); continue; }
            if (r.members.size() != r.lastCount) assign(r);                    // someone fell: re-randomize for the soldiers left
            if (now >= r.driftAt) {                                              // the ring slowly shifts - nobody stands perfectly still in line
                for (Slot sl : r.slots.values()) {
                    if (rng.nextDouble() < 0.35) sl.ang += (rng.nextDouble() - 0.5) * 0.25;
                    if (rng.nextDouble() < 0.25) sl.r = Math.max(4.5, sl.r + (rng.nextDouble() - 0.5) * 0.8);
                }
                r.driftAt = now + 160 + rng.nextInt(240);
            }
            for (LifeTrait t : r.members) drive(r, t, now);
        }
        if (rings.isEmpty() && task != null) { task.cancel(); task = null; }
    }

    private void drive(Ring r, LifeTrait t, long now) {
        Slot sl = r.slots.get(t.getNPC().getId());
        if (sl == null) return;
        Brain b = t.brain();
        Entity e = t.getNPC().getEntity();
        Location c = r.leader.getLocation(), here = e.getLocation();
        World w = c.getWorld();
        double tx = c.getX() + Math.cos(sl.ang) * sl.r, tz = c.getZ() + Math.sin(sl.ang) * sl.r;
        double d = Math.hypot(here.getX() - tx, here.getZ() - tz);
        double fromLeader = Math.hypot(here.getX() - c.getX(), here.getZ() - c.getZ());
        Navigator nav = b.navigator();
        if (d < 1.4 && fromLeader >= 4.0) {                                      // in place: stop and watch the leader
            if (nav.isNavigating()) nav.cancelNavigation();
            b.setManualSprint(false);
            b.setTravelJump(false);
            if (now >= r.retargetAt.getOrDefault(t.getNPC().getId(), 0L)) {
                r.retargetAt.put(t.getNPC().getId(), now + 40 + rng.nextInt(60));
                b.manualLookEntity(r.leader);
            }
            return;
        }
        if (now < r.retargetAt.getOrDefault(t.getNPC().getId(), 0L) && nav.isNavigating()) return;
        r.retargetAt.put(t.getNPC().getId(), now + 10 + rng.nextInt(10));
        Location goal = Ground.standable(w, tx, tz, c.getBlockY());
        if (goal == null) goal = Ground.standable(w, tx + (rng.nextDouble() - 0.5) * 3, tz + (rng.nextDouble() - 0.5) * 3, c.getBlockY());
        if (goal == null) return;
        boolean far = d > 8;
        nav.getLocalParameters().speedModifier(far ? 1.3f : 1.0f);
        nav.getLocalParameters().distanceMargin(0.8);
        nav.getLocalParameters().range((float) Math.max(30.0, d * 1.5));
        nav.setTarget(goal);
        b.setManualSprint(far);
        b.setTravelJump(far && r.jumpy.getOrDefault(t.getNPC().getId(), true));   // most sprint-jump there - no pearls wasted on getting into position
    }

    private void notify(Ring r, String msg) {
        if (r.starter == null) return;
        Player p = Bukkit.getPlayer(r.starter);
        if (p != null) LifeCommand.say(p, msg);
    }

    List<LifeTrait> membersAll() {
        List<LifeTrait> out = new ArrayList<>();
        for (Ring r : rings) out.addAll(r.members);
        return Collections.unmodifiableList(out);
    }
}
