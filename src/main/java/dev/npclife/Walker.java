package dev.npclife;

import net.citizensnpcs.api.ai.EntityTarget;
import net.citizensnpcs.api.ai.Navigator;
import net.citizensnpcs.api.ai.NavigatorParameters;
import net.citizensnpcs.api.ai.PathStrategy;
import net.citizensnpcs.api.ai.TargetType;
import net.citizensnpcs.api.ai.event.CancelReason;
import net.citizensnpcs.api.npc.NPC;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.Function;

/**
 * An NPC's legs. Wherever the way is clear it walks, runs and sprint-jumps by itself, with exactly the acceleration, friction and jumps of
 * a real player: a smooth line instead of a zigzag from block to block, and no stopping dead every time it gets a new destination.
 * Citizens' pathfinder only takes over where the way isn't clear - round a house, through a door, up a ladder, through water - and as soon
 * as the next stretch lies open, the NPC goes on by itself again.
 */
final class Walker implements Navigator {
    private final Brain b;
    private final Random rng = new Random();
    final NavigatorParameters params = new NavigatorParameters().speedModifier(1f).distanceMargin(1).range(30);

    private Location target;                    // where it's going ...
    private Entity entity;                      // ... or whom it follows
    private boolean legs;                       // on its own legs (otherwise Citizens' pathfinder has it)
    private boolean pending;                    // needs a path, but it's in mid-air: once it's down
    private boolean paused;
    private double gx, gz;                      // how fast the place it goes to moves itself (its place in a column on the march)
    private long setAt = -1000, now;
    private List<Location> corners;             // the way round something: the points it can reach in a straight line, one after the other
    private int corner;
    private double run, hopAt = -1, gone;       // which way it runs; how far off the next step up is
    private long checkAt, lookAt, noLegsUntil, hopUntil, groundUntil, stuckAt, landedAt;
    private Location stuckPos;
    private int stuck;
    private boolean air;

    // everyone has his own way of running
    private final double sway = 1 + rng.nextDouble() * 4, swayTime = 22 + rng.nextDouble() * 45, swayPhase = rng.nextDouble() * 6.28;
    private final double skip = 0.01 + Math.pow(rng.nextDouble(), 2) * 0.09, early = rng.nextDouble();
    private float nod = 3 + rng.nextFloat() * 5;

    Walker(Brain b) { this.b = b; }

    private Navigator body() { return b.npc().getNavigator(); }
    private static long clock() { return NPCLifePlugin.get().brains().now(); }
    /** Running by itself right now? (Then nothing else turns its body.) */
    boolean legs() { return legs; }

    /** Which way it's really going to walk: the next corner of its way, not the goal behind three walls. Null = it stands. */
    Location next(Location at) {
        if (target == null) return null;
        if (legs) return corners != null ? corners.get(corner) : aim();
        List<Location> way = path(body(), at.getWorld());
        int near = -1;
        double bd = 4;
        for (int i = 0; i < way.size(); i++) { double d = flat(at, way.get(i)); if (d < bd) { bd = d; near = i; } }
        return near < 0 ? null : way.get(Math.min(way.size() - 1, near + 1));
    }

    // ------------------------------------------------------------------ every tick
    void tick(Player p, long tick) {
        now = tick;
        if (now < dropUntil && !paused && over(p)) return;
        if (paused || (target == null && entity == null) || p.isInLava()) return;
        if (entity != null) {
            if (!entity.isValid() || entity.getWorld() != p.getWorld()) { stop(); return; }
            if (target == null || now % 3 == 0) target = entity.getLocation();
        }
        if (target.getWorld() != p.getWorld() || p.isInsideVehicle()) { stop(); return; }
        nearer(p);
        if (legs) stride(p); else guided(p);
    }

    /** Citizens has it. Can it go on by itself again? */
    private void guided(Player p) {
        boolean ground = Brain.feetOnBlock(p);
        if (pending) { if (ground || p.isInWater() || p.isClimbing()) guide(p); return; }
        Navigator c = body();
        if (now >= dryAt) {                                                         // isn't getting anywhere, and there's water in the way: swims across
            Location at = p.getLocation();
            boolean still = dryPos != null && dryPos.getWorld() == at.getWorld() && flat(dryPos, at) < 0.6;
            dryPos = at; dryAt = now + 20;
            if (still && ground && (roundabout(p) || wade(p))) return;
        }
        if (!c.isNavigating()) {                                                    // got there, or there's no way
            if (stage != null && ground) {                                          // that stretch is done - or there's no way to that spot: tries one a bit to the side
                boolean got = flat(p.getLocation(), stage) < 3;
                if (got && tries > 2 && (tries & 1) == 0) side = -side;                 // keeps to that side
                tries = got ? 0 : tries + 1;
                if (tries < TURNS.length) { guide(p); return; }
                tries = 0; stage = null; stageAgain = now + 60;
            }
            if (ground && route != null) { passed(p.getLocation()); if (route != null && flat(p.getLocation(), aim()) > 1.6) { if (!wade(p)) route = null; else return; } if (target != null) { guide(p); return; } }
            if (ground && flat(p.getLocation(), target) > Math.max(2.5, params.distanceMargin() + 1) && (roundabout(p) || wade(p))) return;
            stop();
            return;
        }
        if (c.getLocalParameters().speedModifier() != params.speedModifier()) c.getLocalParameters().speedModifier(params.speedModifier());
        if (hopping() && !p.isSprinting()) p.setSprinting(true);
        if (now < lookAt || now < noLegsUntil || !ground || p.isInWater() || p.isClimbing()) return;
        lookAt = now + 3 + rng.nextInt(3);
        Location at = p.getLocation();
        passed(at);
        if (reaches(at, aim())) { take(p, null, 0); return; }
        List<Location> way = path(c, p.getWorld());
        int k = furthest(at, way, 0);
        if (k >= 0 && flat(at, way.get(k)) > 2.2) take(p, way, k);
    }

    private static final double[] TURNS = {0, 22, -22, 45, -45, 70, -70, 95, -95};   // (first to the side it last went round something)
    private int side = 1;
    private Location stage;                       // the end of this stretch: Citizens only finds its way so far through a wood, and not at all into a tree
    private int tries;
    private long stageAgain, bestAt, bestLook;
    private double best = Double.MAX_VALUE, routeBest;
    private Location bestPos;
    private long nearAt;
    private int routeSeen;

    /** That way it only got to the brink of some lava: next time it sets off in another direction. */
    void turnedBack() {
        long n = clock();
        other = n < skipUntil ? (other + 1) % TURNS.length : 1;
        skipUntil = n + 80;
        route = null;
    }
    private int other;
    private long skipUntil;

    /** A spot to stand on some way on in that direction (or the place itself, when it isn't far). */
    private Location stretch(Location at) {
        Location a = aim();
        double dx = a.getX() - at.getX(), dz = a.getZ() - at.getZ(), d = Math.hypot(dx, dz);
        if (now < stageAgain || (d < 16 && route == null)) return a;
        double yaw = yawOf(dx, dz);
        if (now < skipUntil) tries = Math.max(tries, other);
        if (tries == 0 && Ground.wet(at.getWorld(), at.getX() + dx / d * Math.min(d, 13), at.getZ() + dz / d * Math.min(d, 13), at.getBlockY()))
            for (double f = Math.min(d, 13) - 3; f > 2; f -= 3) {                      // down to the water's edge
                Location g = Ground.around(at.getWorld(), at.getX() + dx / d * f, at.getZ() + dz / d * f, at.getY(), 5);
                if (g != null && flat(at, g) > 1.2) return g;
            }
        for (; tries < TURNS.length; tries++) {
            double r = Math.toRadians(yaw + TURNS[tries] * side), f = Math.min(d, tries > 4 ? 8 : 13);
            Location g = Ground.around(at.getWorld(), at.getX() - Math.sin(r) * f, at.getZ() + Math.cos(r) * f, at.getY(), 5);
            if (g != null && flat(at, g) > 1.2) return g;
        }
        return a;
    }

    /** Open water right ahead on the way there? */
    private boolean shore(Location at, Location to) {
        double dx = to.getX() - at.getX(), dz = to.getZ() - at.getZ(), d = Math.hypot(dx, dz);
        if (d < 8) return false;
        for (double f : new double[]{4, 7, 10}) if (f < d) if (Ground.wet(at.getWorld(), at.getX() + dx / d * f, at.getZ() + dz / d * f, at.getBlockY())) return true;
        return false;
    }

    /** Is that stretch still roughly the way to there? */
    private boolean onCourse(Location at, Location l) {
        if (stage == null || flat(at, l) < 16) return false;
        return Math.abs(HeadUtil.wrap((float) (yawOf(stage.getX() - at.getX(), stage.getZ() - at.getZ()) - yawOf(l.getX() - at.getX(), l.getZ() - at.getZ())))) < 100;
    }

    /** Running to and fro in front of something without getting any nearer? Then it has a good look for a longer way round. */
    private void nearer(Player p) {
        if (now < bestLook) return;
        bestLook = now + 20;
        if (route != null) {
            double r = flat(p.getLocation(), aim());
            if (routeAt != routeSeen || r < routeBest - 1.5) { routeSeen = routeAt; routeBest = r; bestAt = now; }
            else if (now - bestAt > 100 && !Brain.feetOnBlock(p)) bestLook = now + 1;   // (when it lands)
            else if (now - bestAt > 100) { route = null; bestAt = now; best = Double.MAX_VALUE; routeNext = 0; if (!roundabout(p)) guide(p); }
            return;
        }
        Location at = p.getLocation();
        double d = flat(at, target);
        boolean moved = bestPos == null || bestPos.getWorld() != at.getWorld() || flat(bestPos, at) > (high(p) ? 14 : 6) || now - nearAt > 60;   // (its goal may be moving on as fast as it does)
        nearAt = now;
        if (moved || d < best - 2 || (d < 8 && Math.abs(target.getY() - at.getY()) < 4) || now - bestAt > 400) { best = d; bestAt = now; bestPos = at; }
        else if (now - bestAt > (high(p) ? 70 : 100) && !Brain.feetOnBlock(p)) bestLook = now + 1;
        else if (now - bestAt > (high(p) ? 70 : 100)) { bestAt = now; best = d; if (!(high(p) && dropDown(p)) && !roundabout(p)) dropDown(p); }
    }

    /** Up on something - a treetop, a roof, a wall? */
    private static boolean high(Player p) {
        Location at = p.getLocation();
        if (at.getWorld().hasCeiling()) return false;
        double land = Ground.land(at.getWorld(), at.getX(), at.getZ());
        return !Double.isNaN(land) && at.getY() - land > 3.2;
    }

    private double dropYaw, dropFrom;
    private long dropUntil;

    /** To the edge and over it. False = it's down there. */
    private boolean over(Player p) {
        boolean ground = Brain.feetOnBlock(p);
        if (p.isInWater() || p.isInLava() || p.isClimbing() || p.isInsideVehicle() || (ground && p.getLocation().getY() < dropFrom - 1.6)) {
            dropUntil = 0; best = Double.MAX_VALUE; legs = false;
            if (target != null) guide(p);
            return false;
        }
        run = dropYaw;
        if (ground) {
            double r = Math.toRadians(dropYaw);
            Vector v = p.getVelocity();
            v.setX(v.getX() - Math.sin(r) * 0.098); v.setZ(v.getZ() + Math.cos(r) * 0.098);
            p.setVelocity(v);
        }
        if (b.combat().engaged()) p.setRotation((float) run, p.getLocation().getPitch()); else HeadUtil.apply(p, (float) run, 25f, false);
        return true;
    }

    /** The only way on is down: goes to the edge that suits it best and drops - as far as a player would, and never into lava. */
    private boolean dropDown(Player p) {
        Location at = p.getLocation();
        World w = at.getWorld();
        double want = yawOf(target.getX() - at.getX(), target.getZ() - at.getZ()), low = Double.MAX_VALUE, pick = 0;
        boolean up = high(p);
        int most = up ? 9 : 6;
        if (!up && (w.hasCeiling() || Ground.underground(at))) return false;            // in a cave it only gets them deeper in
        for (int i = 0; i < 16; i++) {
            double turn = (i + 1) / 2 * 22.5 * ((i & 1) == 0 ? 1 : -1), r = Math.toRadians(want + turn), fx = -Math.sin(r), fz = Math.cos(r), dry = clear(at, fx, fz, 8);
            if (dry >= 8) continue;
            double from = level;
            int x = (int) Math.floor(at.getX() + fx * (dry + 1)), z = (int) Math.floor(at.getZ() + fz * (dry + 1)), y = (int) Math.floor(from + 0.01);
            if (!w.isChunkLoaded(x >> 4, z >> 4) || !w.getBlockAt(x, y, z).isPassable() || !w.getBlockAt(x, y + 1, z).isPassable()) continue;
            int deep = 0;
            for (int k = 1; k <= most && deep == 0; k++) {
                Block f = w.getBlockAt(x, y - k, z);
                if (bad(f.getType()) || f.getType() == Material.LAVA || f.getType() == Material.MAGMA_BLOCK) break;
                if (f.getType() == Material.WATER || !f.isPassable()) deep = k;
            }
            if (deep < 2 || p.getHealth() < deep - 4 + 7) continue;                   // (that would hurt too much)
            double cost = Math.abs(turn) / 25 + dry * 0.3 + deep * 0.5;
            if (cost < low) { low = cost; pick = want + turn; }
        }
        if (low == Double.MAX_VALUE) return false;
        legs = true; pending = false; corners = null; route = null; hopAt = -1; stuckPos = null; stuck = 0;
        dropYaw = pick; dropFrom = at.getY(); dropUntil = now + 60; run = pick;
        if (body().isNavigating()) { Vector v = p.getVelocity(); body().cancelNavigation(); p.setVelocity(v); }
        b.combat().log("DOWN: drops off here");
        return true;
    }

    private List<Location> route;                 // a longer way round (see Route), point by point
    private int routeAt;
    private long routeNext;
    private int noWay;
    private Location noWayTo;

    /** Where it's making for right now: the next point of its way round, or the place itself. */
    private Location aim() { return route != null ? route.get(routeAt) : target; }

    /** Ticks off the points of its way round it has got to. */
    private void passed(Location at) {
        if (route == null) return;
        while (routeAt < route.size() && flat(at, route.get(routeAt)) < 1.7 && Math.abs(route.get(routeAt).getY() - at.getY()) < 2.5) routeAt++;
        if (routeAt >= route.size() || (now % 20 == 0 && flat(at, target) < 18 && reaches(at, target))) route = null;
    }

    /** Stuck: looks at the lie of the land and picks a way round. False = there's none (or it's underground), or it looked only just now. */
    private boolean roundabout(Player p) {
        if (now < routeNext || route != null || target == null) return false;
        if (!Route.ready(now)) return false;                                         // a whole crowd is stuck: one after the other
        Location at = p.getLocation();
        if (flat(at, target) < 4 || Ground.underground(at) || high(p)) return false;    // (up on a roof there's no land to walk on: see nearer)
        List<Vector> way = Route.plan(at.getWorld(), at.getX(), at.getY(), at.getZ(), target, Route.ALONE);
        if (noWayTo == null || noWayTo.getWorld() != target.getWorld() || flat(noWayTo, target) > 8) noWay = 0;
        routeNext = now + 80L * (1 << Math.min(3, noWay));                            // no way there: doesn't keep looking
        if (way == null) { noWay++; noWayTo = target.clone(); return false; }
        route = new ArrayList<>();
        for (Vector v : way) route.add(new Location(at.getWorld(), v.getX(), v.getY(), v.getZ()));
        routeAt = 0; routeSeen = -1; bestAt = now;
        b.combat().log("WAY round: " + route.size() + " points");
        passed(at);
        if (route == null) return false;
        noLegsUntil = 0;
        if (reaches(at, aim())) take(p, null, 0); else if (!wade(p)) guide(p);
        return true;
    }

    private long dryAt, wadeUntil;
    private Location dryPos;
    private double wadeYaw;

    /**
     * Water bars the way: walks down to it and in, straight towards where it wants to go. From there it swims (see WaterEscape). False = there's
     * no water right ahead, or no way down to it.
     */
    private boolean wade(Player p) {
        Location at = p.getLocation();
        double dx = aim().getX() - at.getX(), dz = aim().getZ() - at.getZ(), d = Math.hypot(dx, dz);
        if (d < 3 || !NPCLifePlugin.get().getConfig().getBoolean("water-escape", true)) return false;
        double yaw = yawOf(dx, dz);
        for (double turn : new double[]{0, 25, -25, 50, -50}) {
            double r = Math.toRadians(yaw + turn), fx = -Math.sin(r), fz = Math.cos(r), max = Math.min(d, 7), dry = clear(at, fx, fz, max);
            if (dry >= max) continue;
            if (!wet(at, fx, fz, dry + 0.8, level) || !wet(at, fx, fz, dry + 1.8, level)) continue;
            legs = true; pending = false; corners = null; hopAt = -1; stuckPos = null; stuck = 0;
            wadeYaw = yaw + turn; wadeUntil = now + 60; run = wadeYaw;
            if (body().isNavigating()) { Vector v = p.getVelocity(); body().cancelNavigation(); p.setVelocity(v); }
            b.water.cross(now);
            return true;
        }
        return false;
    }

    /** Open water there, at most four blocks further down (and nothing on top of it, and no lava). */
    private static boolean wet(Location at, double fx, double fz, double s, double from) {
        World w = at.getWorld();
        int x = (int) Math.floor(at.getX() + fx * s), z = (int) Math.floor(at.getZ() + fz * s);
        if (!w.isChunkLoaded(x >> 4, z >> 4)) return false;
        for (int y = (int) Math.floor(from + 1.5); y >= from - 4; y--) {
            Block f = w.getBlockAt(x, y, z);
            if (f.getType() == Material.WATER) return true;
            if (!f.isPassable() || f.isLiquid() || bad(f.getType())) return false;
        }
        return false;
    }

    /** On its own legs from here. */
    private void take(Player p, List<Location> way, int k) {
        if (!legs) {
            if (body().isNavigating()) { Vector v = p.getVelocity(); body().cancelNavigation(); p.setVelocity(v); }
            Vector v = p.getVelocity();
            run = Math.hypot(v.getX(), v.getZ()) > 0.05 ? yawOf(v.getX(), v.getZ()) : p.getLocation().getYaw();
            stuckPos = null; stuck = 0;
        }
        if (way != null && tries > 2 && (tries & 1) == 0) side = -side;
        legs = true; pending = false; tries = 0;
        corners = way; corner = k;
        checkAt = 0; hopAt = -1;
    }

    /** Asks Citizens for a way there. */
    private void guide(Player p) {
        legs = false; corners = null; hopAt = -1;
        if (!Brain.feetOnBlock(p) && !p.isInWater() && !p.isClimbing()) { pending = true; return; }   // in mid-air there's no path: once it's down
        pending = false;
        lookAt = now + 2;
        Navigator c = body();
        NavigatorParameters d = c.getDefaultParameters();
        float range = d.range(), speed = d.speedModifier();
        double margin = d.distanceMargin();
        Vector v = p.getVelocity();
        if (tries == 0 && shore(p.getLocation(), aim())) {
            if (route == null && roundabout(p)) return;                             // swims across, or goes round it: whichever is quicker
            if (wade(p)) return;
        }
        Location a = aim(), to = stretch(p.getLocation());
        stage = to == a ? null : to;
        d.range((float) Math.max(params.range(), p.getLocation().distance(to) * 1.5)).speedModifier(params.speedModifier()).distanceMargin(route != null || stage != null ? 1 : params.distanceMargin());
        try { c.setTarget(to); }
        finally { d.range(range).speedModifier(speed).distanceMargin(margin); }
        p.setVelocity(v);                                                           // (Citizens stops it dead every time it gets a new destination)
    }

    // ------------------------------------------------------------------ on its own legs
    private void stride(Player p) {
        Location at = p.getLocation();
        boolean ground = Brain.feetOnBlock(p);
        if (now < wadeUntil && !p.isClimbing()) {                                    // down to the water and in
            if (p.isInWater()) { wadeUntil = 0; legs = false; pending = true; b.water.cross(now); return; }
            double r = Math.toRadians(wadeYaw);
            run = wadeYaw;
            if (ground) { Vector v = p.getVelocity(); v.setX(v.getX() - Math.sin(r) * 0.098); v.setZ(v.getZ() + Math.cos(r) * 0.098); p.setVelocity(v); }
            HeadUtil.apply(p, (float) run, 10f, false);
            return;
        }
        if (p.isInWater() || (p.isClimbing() && !ground)) { guide(p); return; }
        passed(at);
        double pace = corners == null && route == null ? pace() : 0;
        boolean moving = pace > 0.03;
        Location to = corners != null ? corners.get(corner) : moving ? spot(0) : aim();
        double dx = to.getX() - at.getX(), dz = to.getZ() - at.getZ(), d = Math.hypot(dx, dz);
        if (corners != null && d < 0.9) {                                           // round the corner
            if (corner + 1 >= corners.size()) { corners = null; checkAt = 0; }
            else { corner++; if (ground) checkAt = 0; }
            to = corners != null ? corners.get(corner) : aim();
            dx = to.getX() - at.getX(); dz = to.getZ() - at.getZ(); d = Math.hypot(dx, dz);
        }
        if (corners == null && route == null && !moving && d < Math.max(0.3, params.distanceMargin())) { stop(); return; }   // there
        boolean hop = hopping();

        if (ground && now >= checkAt) {                                             // looks where it's going
            checkAt = now + 2 + rng.nextInt(2);
            if (corners != null) {
                if (reaches(at, aim())) corners = null;
                else { int k = furthest(at, corners, corner); if (k > corner) corner = k; }
                to = corners != null ? corners.get(corner) : aim();
                dx = to.getX() - at.getX(); dz = to.getZ() - at.getZ(); d = Math.hypot(dx, dz);
            }
            double need = Math.min(d, hop ? 8 : 4);
            if (d > 0.4) {
                double free = clear(at, dx / d, dz / d, need);
                hopAt = step; gone = 0;
                if (free < need - 0.55) { if (free < 1.2) noLegsUntil = now + 12; guide(p); return; }
            }
        }
        if (moving) { Location on = spot(10); dx = on.getX() - at.getX(); dz = on.getZ() - at.getZ(); }

        // which way
        double want = Math.hypot(dx, dz) < 0.05 ? run : yawOf(dx, dz);
        if (d > 5) want += Math.sin(now / swayTime + swayPhase) * sway;             // nobody runs along a ruler
        double turn = HeadUtil.wrap((float) (want - run));
        run = HeadUtil.wrap((float) (run + (ground ? clamp(turn * 0.45, 26) : clamp(turn * 0.3, 8))));   // hardly turns in mid-air
        double r = Math.toRadians(run), fx = -Math.sin(r), fz = Math.cos(r), off = Math.abs(turn);

        // how fast
        double m = Math.max(0.05, params.speedModifier());
        if (moving && !(hop && d > 3)) m = Math.min(m * 1.12, Math.max(0, pace + (dx * gx + dz * gz) / pace * 0.09 - pace * 0.9) / WALK);   // keeps its place at the same pace
        if (ground && off > 75) m *= 0.35;                                          // turns round first

        Vector v = p.getVelocity();
        double before = Math.hypot(v.getX(), v.getZ());
        if (ground) {
            if (air) { air = false; landedAt = now; if (rng.nextDouble() < skip) groundUntil = now + 2 + rng.nextInt(6); }   // lands, and now and then runs a few steps before the next jump
            double slip = p.getLocation().subtract(0, 0.5, 0).getBlock().getType().getSlipperiness(), a = 0.098 * m * (slip > 0.6 ? 0.216 / (slip * slip * slip) : 1);
            v.setX(v.getX() + fx * a); v.setZ(v.getZ() + fz * a);
            boolean up = hopAt >= 0 && hopAt - gone - 0.3 <= Math.max(before, 0.12) * 3.2 + 0.12;
            if (up && off < 60) { v.setY(0.42); hopAt = -1; air = true; b.launched(8); }   // a step up
            else if (hop && now >= groundUntil && off < 35 && d > 2.8 + early && roomToJump(at, fx, fz) && lands(at, fx, fz)) {
                if (!p.isSprinting()) p.setSprinting(true);
                v.setY(0.42);
                v.setX(v.getX() + fx * 0.2); v.setZ(v.getZ() + fz * 0.2);              // the push forward a sprint-jump gives
                air = true;
                b.launched(8);
            }
        } else {
            air = true;
            double a = (p.isSprinting() ? 0.0255 : 0.0196) * Math.min(1, m);
            v.setX(v.getX() + fx * a); v.setZ(v.getZ() + fz * a);
        }
        if (ground && v.getY() < 0.1) brink(at, v);
        p.setVelocity(v);
        gone += before;

        // which way it looks: where it's running, unless it's looking at something
        if (b.looking() || b.combat().engaged()) p.setRotation((float) run, at.getPitch());
        else { if (now % 60 == b.npc().getId() % 60) nod = 1 + rng.nextFloat() * 8; HeadUtil.apply(p, (float) run, at.getPitch() + (nod - at.getPitch()) * 0.1f, false); }

        if (stuckPos == null || now >= stuckAt) {                                    // is it getting anywhere?
            boolean still = stuckPos != null && stuckPos.getWorld() == at.getWorld() && flat(stuckPos, at) < Math.min(0.5, m * 0.8) && m > 0.15;
            stuck = still ? stuck + 1 : 0;
            stuckPos = at; stuckAt = now + 12;
            if (stuck >= 2) { stuck = 0; noLegsUntil = now + 50; if (!roundabout(p)) guide(p); }
        }
    }
    private static final double WALK = 0.2158;

    /** Sprint-jumping: told to travel that way, or chasing someone. */
    private boolean hopping() { return b.travelling() || b.sprintJump() || now < hopUntil; }
    void hopFor(int ticks) { hopUntil = Math.max(hopUntil, clock() + ticks); }

    private double pace() { return entity != null || clock() - setAt > 30 ? 0 : Math.hypot(gx, gz); }
    /** Where the place it goes to will be in so many ticks. */
    private Location spot(int ticks) { double t = Math.min(24, now - setAt) + ticks; return target.clone().add(gx * t, 0, gz * t); }

    // ------------------------------------------------------------------ is the way clear?
    private double step = -1;                    // set by clear(): how far off the first step up is that takes a jump (-1 = none)

    /** Can it simply walk there in a straight line? (Far away: is at least the next stretch clear?) */
    private boolean reaches(Location at, Location to) {
        if (now < noLegsUntil || to == null) return false;
        double dx = to.getX() - at.getX(), dz = to.getZ() - at.getZ(), d = Math.hypot(dx, dz);
        if (d < 0.4) return Math.abs(to.getY() - at.getY()) < 1.3;
        double need = Math.min(d, 18);
        if (clear(at, dx / d, dz / d, need) < need - 0.55) return false;
        return d > 18 || Math.abs(level - to.getY()) < (entity != null || b.combat().engaged() ? 3 : 1.6);   // (someone in mid-air counts, too)
    }
    private double level;                        // set by clear(): how high up it would stand there

    private double clear(Location at, double fx, double fz, double max) {
        World w = at.getWorld();
        step = -1;
        level = base(at);
        double first = level;
        int[] lx = {Integer.MIN_VALUE, 0, 0}, lz = new int[3];
        double[] lv = new double[3];
        for (double s = 0.5; s <= max + 0.01; s += 0.5) {
            double next = Double.NEGATIVE_INFINITY;
            for (int i = 0; i < 3; i++) {
                double o = i == 0 ? 0 : i == 1 ? 0.3 : -0.3, px = at.getX() + fx * s - fz * o, pz = at.getZ() + fz * s + fx * o;
                int x = (int) Math.floor(px), z = (int) Math.floor(pz);
                double f = s > 0.5 && lx[i] == x && lz[i] == z && lv[i] == level ? level : floor(w, px, pz, x, z, level);
                if (Double.isNaN(f)) return s - 0.5;
                lx[i] = x; lz[i] = z; lv[i] = f;
                next = Math.max(next, f);
            }
            if (next - level > 0.61 && step < 0) step = s - 0.25;
            level = next;
        }
        return max;
    }

    /** The height it stands at, or (in mid-air) would come down on. */
    private static double base(Location at) {
        World w = at.getWorld();
        for (int y = (int) Math.floor(at.getY() + 0.01); y >= at.getBlockY() - 4; y--) {
            Block f = w.getBlockAt(at.getBlockX(), y, at.getBlockZ());
            if (f.isPassable()) continue;
            double top = y + top(f, at.getX() - at.getBlockX(), at.getZ() - at.getBlockZ());
            if (top <= at.getY() + 0.1) return top;
        }
        return at.getY();
    }

    /** The height it would stand at in that column, coming from there: a step up of one block, or three down. NaN = no way (a wall, a drop, water, lava, a web, too low ...). */
    private static double floor(World w, double px, double pz, int x, int z, double from) {
        if (!w.isChunkLoaded(x >> 4, z >> 4)) return Double.NaN;
        for (int y = (int) Math.floor(from + 1.02), low = (int) Math.floor(from - 3.3); y >= low; y--) {
            Block f = w.getBlockAt(x, y, z);
            Material m = f.getType();
            if (m.isAir()) continue;
            if (bad(m) || f.isLiquid()) return Double.NaN;
            if (f.isPassable()) continue;
            if (m == Material.MAGMA_BLOCK || Tag.CAMPFIRES.isTagged(m) || Tag.CLIMBABLE.isTagged(m)) return Double.NaN;
            double t = y + (m.isOccluding() ? 1 : top(f, px - x, pz - z));
            if (t > from + 1.02) return Double.NaN;
            for (int k = y + 1, hi = (int) Math.floor(Math.max(t, from) + 1.79); k <= hi; k++) {
                Block a = w.getBlockAt(x, k, z);
                Material am = a.getType();
                if (!am.isAir() && (bad(am) || a.isLiquid() || !a.isPassable())) return Double.NaN;
            }
            return t;
        }
        return Double.NaN;
    }

    /** How high the surface of a block is at that point of it (a stair has two). Something thin that's higher than a step (a fence, a door, a pane) counts as a wall. */
    private static double top(Block f, double lx, double lz) {
        double here = 0, most = 0, x0 = 1, x1 = 0, z0 = 1, z1 = 0;
        for (BoundingBox s : f.getCollisionShape().getBoundingBoxes()) {
            most = Math.max(most, s.getMaxY());
            x0 = Math.min(x0, s.getMinX()); x1 = Math.max(x1, s.getMaxX()); z0 = Math.min(z0, s.getMinZ()); z1 = Math.max(z1, s.getMaxZ());
            if (lx >= s.getMinX() - 0.001 && lx <= s.getMaxX() + 0.001 && lz >= s.getMinZ() - 0.001 && lz <= s.getMaxZ() + 0.001) here = Math.max(here, s.getMaxY());
        }
        if (most > 0.61 && (x1 - x0 < 0.85 || z1 - z0 < 0.85)) return 9;
        return here > 0 ? here : most;
    }

    private static boolean bad(Material m) {
        return m == Material.LAVA || m == Material.FIRE || m == Material.SOUL_FIRE || m == Material.COBWEB || m == Material.POWDER_SNOW || m == Material.SWEET_BERRY_BUSH
                || m == Material.WITHER_ROSE || m == Material.CACTUS || m == Material.TRIPWIRE || Ground.portal(m);
    }

    /** A sprint-jump carries it more than four blocks: is there ground all the way? (Past the corner it's heading for there may be a cliff.) */
    private boolean lands(Location at, double fx, double fz) {
        double s = step, l = level;
        boolean ok = clear(at, fx, fz, 5) >= 4.4;
        step = s; level = l;
        return ok;
    }

    /** About to run over the edge of something deep: digs its heels in. */
    private static void brink(Location at, Vector v) {
        double sp = Math.hypot(v.getX(), v.getZ());
        if (sp < 0.08) return;
        World w = at.getWorld();
        double px = at.getX() + v.getX() / sp * (0.45 + sp), pz = at.getZ() + v.getZ() / sp * (0.45 + sp);
        int x = (int) Math.floor(px), z = (int) Math.floor(pz), y = (int) Math.floor(at.getY() + 0.01);
        if ((x == at.getBlockX() && z == at.getBlockZ()) || !w.isChunkLoaded(x >> 4, z >> 4)) return;
        for (int k = 1; k >= -5; k--) { Block f = w.getBlockAt(x, y + k, z); if (!f.isPassable() || f.getType() == Material.WATER) return; }
        v.setX(v.getX() * 0.25); v.setZ(v.getZ() * 0.25);
    }

    /** Nothing above it that it would bang its head on. */
    private static boolean roomToJump(Location at, double fx, double fz) {
        World w = at.getWorld();
        int y = (int) Math.floor(at.getY() + 0.01) + 2;
        for (double s : new double[]{0, 1.2, 2.4}) if (!w.getBlockAt((int) Math.floor(at.getX() + fx * s), y, (int) Math.floor(at.getZ() + fz * s)).isPassable()) return false;
        return true;
    }

    /** The points of the path Citizens found. */
    private static List<Location> path(Navigator c, World w) {
        List<Location> out = new ArrayList<>();
        PathStrategy s = c.getPathStrategy();
        Iterable<Vector> pts = s == null ? null : s.getPath();
        if (pts != null) for (Vector v : pts) out.add(new Location(w, v.getBlockX() + 0.5, v.getY(), v.getBlockZ() + 0.5));
        return out;
    }

    /** The furthest point of that way it can reach in a straight line. -1 = none. */
    private int furthest(Location at, List<Location> way, int from) {
        int near = -1;
        double bd = 9;
        for (int i = from; i < way.size(); i++) { double d = flat(at, way.get(i)); if (d < bd) { bd = d; near = i; } }
        if (near < 0) return -1;
        for (int k = Math.min(way.size() - 1, near + 14); k > near; k -= k - near > 8 ? 2 : 1) {
            Location q = way.get(k);
            double dx = q.getX() - at.getX(), dz = q.getZ() - at.getZ(), d = Math.hypot(dx, dz);
            if (d < 1.2) return -1;
            if (clear(at, dx / d, dz / d, d) >= d - 0.4 && Math.abs(level - q.getY()) < 1.1) return k;
        }
        return -1;
    }

    private static double flat(Location a, Location c) { return Math.hypot(a.getX() - c.getX(), a.getZ() - c.getZ()); }
    private static double yawOf(double dx, double dz) { return Math.toDegrees(Math.atan2(-dx, dz)); }
    private static double clamp(double v, double m) { return Math.max(-m, Math.min(m, v)); }

    // ------------------------------------------------------------------ what everything else sees
    private void stop() {
        if (b.body() instanceof Player p && body().isNavigating()) { Vector v = p.getVelocity(); body().cancelNavigation(); p.setVelocity(v); }   // lets go of the keys: slows down like a player, doesn't freeze
        legs = false; pending = false; target = null; entity = null; corners = null; gx = 0; gz = 0; hopAt = -1; wadeUntil = 0; route = null; stage = null; tries = 0;
    }

    private void track(Location l) {
        long n = clock(), dt = n - setAt;
        if (target == null || entity != null || l.getWorld() != target.getWorld() || dt > 40) { gx = 0; gz = 0; }
        else if (dt > 0) {
            double vx = (l.getX() - target.getX()) / dt, vz = (l.getZ() - target.getZ()) / dt, k = Math.min(0.7, dt * 0.07);
            if (Math.hypot(vx, vz) > 0.8) { gx = 0; gz = 0; }                        // somewhere else altogether
            else { gx += (vx - gx) * k; gz += (vz - gz) * k; }
        }
        if (dt > 0 || target == null) setAt = n;
    }

    @Override public void setTarget(Location l) {
        if (l == null) { stop(); return; }
        if (!(b.body() instanceof Player p) || p.getWorld() != l.getWorld()) { stop(); if (b.body() != null) body().setTarget(l); return; }
        now = clock();
        boolean on = isNavigating() && entity == null, close = on && target.getWorld() == l.getWorld() && target.distanceSquared(l) < 2.5;
        track(l);
        entity = null;
        target = l.clone();
        if (route != null) {                                                       // on a longer way round: sticks to it as long as that still leads there
            Location end = route.get(route.size() - 1);
            if (!on || flat(end, l) > Math.max(12, flat(p.getLocation(), l) * 0.6)) route = null;
            else if (legs || body().isNavigating() || pending) return;
        }
        if (legs && (now < wadeUntil || now < dropUntil)) return;                   // is just getting into the water, or down from somewhere
        if (legs) {
            if (corners != null && (corners.get(corners.size() - 1).distanceSquared(l) < 25 || onCourse(p.getLocation(), l))) return;   // still the same way round
            if (!Brain.feetOnBlock(p)) { corners = null; checkAt = 0; return; }        // looks again when it lands
            if (reaches(p.getLocation(), l)) { corners = null; checkAt = 0; } else guide(p);
            return;
        }
        if (pending || (body().isNavigating() && (close && now - lookAt < 30 || onCourse(p.getLocation(), l)))) return;   // practically the same place: goes on
        if (!p.isInWater() && !p.isClimbing() && reaches(p.getLocation(), l)) take(p, null, 0);
        else guide(p);
    }

    @Override public void setTarget(Entity e, boolean aggressive) {
        if (e == null) { stop(); return; }
        setTarget(e.getLocation());
        if (isNavigating()) entity = e;
    }

    @Override public void cancelNavigation() { stop(); }
    @Override public void cancelNavigation(CancelReason r) { stop(); }
    @Override public boolean canNavigateTo(Location l) { return canNavigateTo(l, params); }
    @Override public boolean canNavigateTo(Location l, NavigatorParameters q) {
        Entity e = b.body();
        if (e == null || l.getWorld() != e.getWorld()) return false;
        now = clock();
        return reaches(e.getLocation(), l) || body().canNavigateTo(l, body().getDefaultParameters().clone().range(q.range()));
    }
    @Override public NavigatorParameters getDefaultParameters() { return body().getDefaultParameters(); }
    @Override public NavigatorParameters getLocalParameters() { return params; }
    @Override public EntityTarget getEntityTarget() { return body().getEntityTarget(); }
    @Override public NPC getNPC() { return b.npc(); }
    @Override public PathStrategy getPathStrategy() { return body().getPathStrategy(); }
    @Override public Location getTargetAsLocation() { return entity != null && entity.isValid() ? entity.getLocation() : target == null ? null : target.clone(); }
    @Override public TargetType getTargetType() { return entity != null ? TargetType.ENTITY : TargetType.LOCATION; }
    @Override public boolean isNavigating() { return !paused && (target != null || entity != null); }
    @Override public boolean isPaused() { return paused; }
    @Override public void setPaused(boolean v) { paused = v; body().setPaused(v); }
    @Override public void setStraightLineTarget(Entity e, boolean aggressive) { setTarget(e, aggressive); }
    @Override public void setStraightLineTarget(Location l) { setTarget(l); }
    @Override public void setTarget(Function<NavigatorParameters, PathStrategy> f) { stop(); body().setTarget(f); }
    @Override public void setTarget(Iterable<Vector> points) { stop(); body().setTarget(points); }
}
