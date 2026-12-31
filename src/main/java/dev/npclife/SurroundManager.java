package dev.npclife;

import net.citizensnpcs.api.ai.Navigator;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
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
        Entity leader;
        final net.citizensnpcs.api.npc.NPC leaderNpc;   // the leader is an NPC: it gets a new body whenever its skin or name changes
        long lostAt = -1;
        final List<LifeTrait> members;
        final Map<Integer, Slot> slots = new HashMap<>();
        final Map<Integer, Long> retargetAt = new HashMap<>();
        final Map<Integer, Boolean> jumpy = new HashMap<>();
        final Map<Integer, Long> setOff = new HashMap<>();                       // everyone reacts in his own time
        Location was;                                                            // where its middle was a moment ago
        boolean going;                                                           // the leader is on the move
        final UUID starter;
        final boolean follow;                 // follow: the ring moves with the leader. surround: it stays where it was formed
        final Location anchor;                // surround: the middle of the ring (the leader can walk out - nobody stops them)
        final double size;                    // inner ring radius from the command (0 = config / automatic)
        int lastCount;
        double floorR = 4.5;
        long driftAt, nextEatAt;
        Ring(Entity leader, List<LifeTrait> members, UUID starter, boolean follow, double size) {
            this.leaderNpc = net.citizensnpcs.api.CitizensAPI.getNPCRegistry().getNPC(leader);
            this.leader = leader; this.members = members; this.starter = starter; this.follow = follow; this.size = size;
            this.anchor = follow ? null : leader.getLocation().clone();
        }
        Location center() { return follow || anchor == null ? leader.getLocation() : anchor; }
        String key() { return follow ? "follow" : "surround"; }
    }

    private final NPCLifePlugin plugin;
    private final List<Ring> rings = new ArrayList<>();
    private final Random rng = new Random();
    private BukkitTask task;

    SurroundManager(NPCLifePlugin plugin) { this.plugin = plugin; }

    int start(CommandSender s, Entity leader, List<LifeTrait> soldiers) { return start(s, leader, soldiers, false, 0); }

    private double cfg(Ring r, String k, double d) {
        return plugin.getConfig().getDouble(r.key() + "." + k, plugin.getConfig().getDouble("surround." + k, d));
    }

    /** follow=true: the soldiers gather round the leader and come along wherever it goes (still no attacking). */
    int start(CommandSender s, Entity leader, List<LifeTrait> soldiers, boolean follow, double size) {
        List<LifeTrait> members = new ArrayList<>();
        for (LifeTrait t : soldiers)
            if (t.getNPC().isSpawned() && t.getNPC().getEntity() != leader && t.getNPC().getEntity().getWorld() == leader.getWorld()) members.add(t);
        if (members.isEmpty()) return 0;
        plugin.release(members, null);                                           // one job at a time: leave any other ring / march / retreat / line-up
        Ring r = new Ring(leader, members, s instanceof Player p ? p.getUniqueId() : null, follow, size);
        r.nextEatAt = plugin.brains().now() + 60 + rng.nextInt(120);
        for (LifeTrait t : members) {
            Brain b = t.brain();
            b.combat().suppressed = true;                                        // never hits or targets anyone while surrounding / following
            b.eatManaged = true;                                                 // the ring lets them eat one at a time
            b.scriptBegin();
            r.jumpy.put(t.getNPC().getId(), rng.nextDouble() < 0.85);            // most sprint-jump to their spot
            r.setOff.put(t.getNPC().getId(), plugin.brains().now() + rng.nextInt(28));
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

    /** Re-lays every active ring of this kind with the current settings (after /npcx army surround|follow set ...). */
    int reshape(boolean follow) {
        int n = 0;
        for (Ring r : rings) if (r.follow == follow) { assign(r); n++; }
        return n;
    }

    /** Stops only surround rings (follow=false) or only follow groups (follow=true). Returns how many soldiers were freed. */
    int stop(boolean follow, List<LifeTrait> who) {
        int n = 0;
        for (Iterator<Ring> it = rings.iterator(); it.hasNext();) {
            Ring r = it.next();
            if (r.follow != follow) continue;
            if (who != null) {                                                       // only these leave, the others close up
                int was = n;
                for (LifeTrait t : who) if (r.members.remove(t)) { free(t); n++; }
                if (r.members.isEmpty()) it.remove(); else if (n > was) assign(r);
                continue;
            }
            n += r.members.size();
            end(r);
            it.remove();
        }
        if (rings.isEmpty() && task != null) { task.cancel(); task = null; }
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
        b.eatManaged = false;
        b.flight.newOrder();                                                     // flying along: comes down
        if (t.getNPC().isSpawned() && b.navigator().isNavigating()) b.navigator().cancelNavigation();
        b.setManualSprint(false);
        b.stopLook();
        b.scriptEnd();
    }

    private void end(Ring r) { for (LifeTrait t : r.members) free(t); }

    // ------------------------------------------------------------------ the loose ring
    /** Lays out a fresh, imperfect ring for however many soldiers are left. */
    /** 0 = a neat, even circle; 1 = very loose and uneven. */
    private double mess(Ring r) { return Math.max(0, Math.min(1, cfg(r, "messiness", 0.2))); }

    private void assign(Ring r) {
        List<LifeTrait> in = present(r);
        int n = in.size();
        r.lastCount = n;
        r.slots.clear();
        List<Slot> slots = new ArrayList<>();
        double m = mess(r);
        double gap = Math.max(0.8, cfg(r, "spacing", 1.7)) * (1 + (rng.nextDouble() - 0.5) * 0.3 * m);   // blocks between neighbours on a ring
        boolean horses = in.stream().anyMatch(t -> t.brain().mount.has());
        if (horses) gap = Math.max(gap, 2.3);                                    // a horse needs more room than a man
        double minR = cfg(r, "min-radius", r.follow ? 2.5 : 3.5) + (horses ? 1.5 : 0), maxR = Math.max(minR, cfg(r, "max-radius", r.follow ? 7.0 : 10.0));
        double fixed = r.size > 0 ? r.size : cfg(r, "radius", 0);
        double radius = fixed > 0 ? fixed + (rng.nextDouble() - 0.5) * 1.6 * m
                : Math.max(minR, Math.min(maxR, n * gap / (2 * Math.PI))) + rng.nextDouble() * 2.4 * m;   // sized to fit them shoulder to shoulder
        double floorR = Math.max(1.5, Math.min(radius - 0.3, cfg(r, "min-distance", r.follow ? 2.0 : 3.0)));
        double ringGap = Math.max(cfg(r, "ring-gap", 2.0), horses ? 3.2 : 0);
        int left = n;
        while (left > 0) {
            int cap = Math.max(3, (int) (2 * Math.PI * radius / gap));
            int k = Math.min(left, cap);
            if (left - k > 0 && left - k < 3) k = left;                          // no ring of just 1-2 stragglers: squeeze them in
            double base = rng.nextDouble() * Math.PI * 2;
            double[] w = new double[k];                                          // uneven spacing (how uneven = messiness)
            double sum = 0;
            for (int i = 0; i < k; i++) { w[i] = 1 + (rng.nextDouble() - 0.5) * 1.6 * m; sum += w[i]; }
            double acc = 0;
            for (int i = 0; i < k; i++) {
                Slot sl = new Slot();
                acc += w[i];
                sl.ang = base + (acc / sum) * Math.PI * 2 + (rng.nextDouble() - 0.5) * 0.3 * m;
                sl.r = radius + (rng.nextDouble() - 0.5) * 3.6 * m + (rng.nextDouble() < 0.24 * m ? (rng.nextBoolean() ? 1.3 : -1.0) : 0);   // a few step out of line
                sl.r = Math.max(floorR, sl.r);
                slots.add(sl);
            }
            left -= k;
            radius += ringGap + rng.nextDouble() * 1.2 * m;                      // next ring further out
        }
        // give each soldier the slot whose angle is closest to where it already stands (nobody crosses through the middle)
        r.floorR = floorR;
        Location c = r.center();
        List<LifeTrait> byAngle = new ArrayList<>(in);
        byAngle.sort(Comparator.comparingDouble(t -> angleOf(c, where(t, c))));
        slots.sort(Comparator.comparingDouble(sl -> norm(sl.ang)));
        int shift = bestShift(c, byAngle, slots);
        for (int i = 0; i < byAngle.size(); i++) r.slots.put(byAngle.get(i).getNPC().getId(), slots.get((i + shift) % slots.size()));
        r.driftAt = plugin.brains().now() + 200 + rng.nextInt(200);
    }

    /** The members that are in the world (or back in a moment). The others were left behind where nothing is loaded; they fall in again when they're back. */
    private static List<LifeTrait> present(Ring r) {
        List<LifeTrait> in = new ArrayList<>();
        for (LifeTrait t : r.members) if (t.getNPC().isSpawned() || t.awayBriefly()) in.add(t);
        return in;
    }

    private static Location where(LifeTrait t, Location orElse) {
        Location l = t.getNPC().isSpawned() ? t.getNPC().getEntity().getLocation() : t.getNPC().getStoredLocation();
        return l == null ? orElse : l;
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
                double d = Math.abs(norm(slots.get((i + s) % n).ang) - angleOf(c, where(ts.get(i), c)));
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
            if (r.leaderNpc != null && !r.leader.isValid()) {
                if (r.leaderNpc.isSpawned() && r.leaderNpc.getEntity().isValid()) { r.leader = r.leaderNpc.getEntity(); r.lostAt = -1; }
                else if (r.lostAt < 0) { r.lostAt = now; continue; }
                else if (now - r.lostAt < 60) continue;                          // back in a moment?
            }
            if (!r.leader.isValid() || r.leader.isDead()) { end(r); it.remove(); notify(r, "The leader is gone - the soldiers stand down."); continue; }
            if (r.follow && r.leaderNpc == null && r.leader instanceof Player lp && !lp.isOnline()) { end(r); it.remove(); continue; }
            for (Iterator<LifeTrait> mi = r.members.iterator(); mi.hasNext();) {
                LifeTrait t = mi.next();
                if (t.away()) continue;                                          // has its place back as soon as it's in the world again
                if (!t.getNPC().isSpawned() || t.getNPC().getEntity().getWorld() != r.center().getWorld()) { free(t); mi.remove(); }
            }
            if (r.members.isEmpty()) { it.remove(); continue; }
            List<LifeTrait> in = present(r);
            if (in.size() != r.lastCount) assign(r);                             // someone fell (or came back): re-randomize for the soldiers there are
            in.removeIf(t -> !t.getNPC().isSpawned());
            if (now >= r.driftAt) {                                              // the ring slowly shifts - nobody stands perfectly still in line
                double m = mess(r);
                for (Slot sl : r.slots.values()) {
                    if (rng.nextDouble() < 0.7 * m) sl.ang += (rng.nextDouble() - 0.5) * 0.5 * m;
                    if (rng.nextDouble() < 0.5 * m) sl.r = Math.max(r.floorR, sl.r + (rng.nextDouble() - 0.5) * 1.6 * m);
                }
                r.driftAt = now + 160 + rng.nextInt(240);
            }
            eatTurns(r, in, now);
            Location mid = r.center();
            r.going = r.follow && r.was != null && r.was.getWorld() == mid.getWorld() && Math.hypot(mid.getX() - r.was.getX(), mid.getZ() - r.was.getZ()) > 0.3;
            r.was = mid.clone();
            for (LifeTrait t : in) drive(r, t, now);
        }
        if (rings.isEmpty() && task != null) { task.cancel(); task = null; }
    }

    /** The leader is in the air: gliding, or flying (creative) well above the ground. */
    private static boolean upThere(Entity leader) {
        if (leader instanceof LivingEntity le && le.isGliding()) return true;
        if (!(leader instanceof Player p) || !p.isFlying()) return false;
        Location l = p.getLocation();
        return l.getWorld().rayTraceBlocks(l, new org.bukkit.util.Vector(0, -1, 0), 8, org.bukkit.FluidCollisionMode.ALWAYS, true) == null;
    }

    private void drive(Ring r, LifeTrait t, long now) {
        Slot sl = r.slots.get(t.getNPC().getId());
        if (sl == null) return;
        Brain b = t.brain();
        Entity e = t.getNPC().getEntity();
        Location c = r.center(), here = e.getLocation();
        if (t.flyer()) {
            Location to = new Location(c.getWorld(), c.getX() + Math.cos(sl.ang) * sl.r, c.getY(), c.getZ() + Math.sin(sl.ang) * sl.r);
            if (b.flight.active() || !b.escaping()) {
                if (r.follow && upThere(r.leader)) { if (b.flight.flyWith(c, sl.ang, sl.r)) return; }       // the leader flies: so do they
                else if ((b.flight.active() || b.flight.worth(to)) && b.flight.flyTo(to, null)) return;
            }
        }
        if (b.escaping()) return;                                                // climbing out of a hole first
        World w = c.getWorld();
        double tx = c.getX() + Math.cos(sl.ang) * sl.r, tz = c.getZ() + Math.sin(sl.ang) * sl.r;
        double d = Math.hypot(here.getX() - tx, here.getZ() - tz);
        double fromLeader = Math.hypot(here.getX() - c.getX(), here.getZ() - c.getZ());
        Navigator nav = b.navigator();
        double tol = 0.6 + 1.4 * mess(r);                                        // how close to its spot counts as "in place"
        boolean ride = b.mount.riding();
        if (now < r.setOff.getOrDefault(t.getNPC().getId(), 0L)) return;
        if (!r.going && d < (ride ? 2.2 : tol) && fromLeader >= r.floorR - 0.6) {     // in place: stop and watch the leader
            if (nav.isNavigating()) nav.cancelNavigation();
            b.setManualSprint(false);
            b.setTravelJump(false);
            if (ride) {                                                          // turns its horse towards the leader, not all of them exactly
                Location at = Ground.standable(w, tx, tz, c.getBlockY());
                if (at != null) b.mount.park(new Location(w, tx, at.getY(), tz), (float) Mount.yawOf(c.getX() - tx, c.getZ() - tz) + (t.getNPC().getId() * 37 % 41 - 20));
            }
            if (now >= r.retargetAt.getOrDefault(t.getNPC().getId(), 0L)) {
                r.retargetAt.put(t.getNPC().getId(), now + 200 + rng.nextInt(200));   // keeps watching - doesn't keep re-aiming its head
                if (r.leader.getWorld() == here.getWorld() && r.leader.getLocation().distance(here) < 40) b.manualLookEntity(r.leader);
                else b.stopLook();
            }
            return;
        }
        boolean along = r.going && d < 14;                                       // the leader walks: goes along with him, at his pace
        if (!along && now < r.retargetAt.getOrDefault(t.getNPC().getId(), 0L) && nav.isNavigating()) return;
        r.retargetAt.put(t.getNPC().getId(), now + 10 + rng.nextInt(10));
        Location goal = Ground.standable(w, tx, tz, c.getBlockY());
        if (goal == null) goal = Ground.standable(w, tx + (rng.nextDouble() - 0.5) * 3, tz + (rng.nextDouble() - 0.5) * 3, c.getBlockY());
        if (goal == null && r.follow && !w.hasCeiling() && w.isChunkLoaded((int) Math.floor(tx) >> 4, (int) Math.floor(tz) >> 4))   // the leader is up in the air: keeps up on the ground below
            goal = Ground.standable(w, tx, tz, w.getHighestBlockYAt((int) Math.floor(tx), (int) Math.floor(tz)) + 1);
        if (goal == null) return;
        if (along) { goal.setX(tx); goal.setZ(tz); }
        boolean far = d > 8;
        nav.getLocalParameters().speedModifier(far ? 1.3f : 1.0f);
        nav.getLocalParameters().distanceMargin(Math.min(0.8, tol * 0.6));
        nav.getLocalParameters().range((float) Math.max(30.0, d * 1.5));
        nav.setTarget(b.way(goal));
        b.setManualSprint(far);
        b.setTravelJump(far && r.jumpy.getOrDefault(t.getNPC().getId(), true));   // most sprint-jump there - no pearls wasted on getting into position
    }

    /** Nobody eats at the same time as anyone else in the ring: one hungry soldier now and then, in a random order. */
    private void eatTurns(Ring r, List<LifeTrait> in, long now) {
        if (now < r.nextEatAt) return;
        for (LifeTrait t : in) if (t.brain().eatingNow()) { r.nextEatAt = now + 20; return; }
        List<LifeTrait> hungry = new ArrayList<>();
        for (LifeTrait t : in) if (t.brain().hungry() && !t.brain().escaping()) hungry.add(t);
        if (hungry.isEmpty()) { r.nextEatAt = now + 40; return; }
        hungry.get(rng.nextInt(hungry.size())).brain().eatNow();
        double min = cfg(r, "eat-gap-min-seconds", 6), max = Math.max(min, cfg(r, "eat-gap-max-seconds", 20));
        r.nextEatAt = now + 44 + (long) ((min + rng.nextDouble() * (max - min)) * 20);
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
