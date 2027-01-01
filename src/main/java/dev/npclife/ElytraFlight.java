package dev.npclife;

import org.bukkit.FluidCollisionMode;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Firework;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;

/**
 * Elytra flight for one NPC. Elytra on, a jump, a rocket, a steep climb, then it cruises well above the ground (climbing over or
 * turning away from anything in the way) and comes down on a clear spot, where the chestplate goes back on.
 * While it flies nothing else steers the NPC: marches, rings, fights and so on only tell it where to go.
 */
final class ElytraFlight {
    private enum Phase { OFF, PREP, JUMP, CRUISE, LAND, SMASH, DOWN }

    /** A place in the air that moves, and that it keeps to exactly: its slot in a formation, a figure of an air show. Null = it's over. */
    interface Rail {
        Vector at(double tick);
        /** It leads right down to the ground on purpose: only what really stands in the way counts, not the ground ahead. */
        default boolean down() { return false; }
    }

    private final Brain b;
    final Random rng = new Random();
    final AirStrike strike;
    private Phase phase = Phase.OFF;
    long now;
    private long phaseAt, nextAt, readyAt, walkUntil, rocketAt, softUntil, spotAt, lookAt, evadeUntil, evadeAgain, noHopUntil, noFlyUntil, pushedAt, nearSince, airSince, chestAt, scanAt, flipAt;

    Location goal;                              // where it's going
    private Location spot;                      // the clear bit of ground it will come down on
    private double wider;                       // no clear ground near the goal: looks this much further out
    Entity chase;                               // an enemy it flies to (the goal follows it)
    boolean stay;                       // doesn't land at the goal (more waypoints to come / the one it follows is in the air)
    double stayY = Double.NaN;                  // ... at this height (NaN = the normal height above the ground)
    private boolean resting;                    // has to come down now, whatever the march or ring wants; they carry on afterwards
    private boolean landing;                    // told to come down
    private boolean settle;                     // where it lands is its new home
    private boolean outbound;                   // flying away from the spot to get room to turn in

    Location ring;                              // circling: round here ...
    double ringR, ringH;
    private long ringUntil;                     // ... until then (Long.MAX_VALUE = until told to land)
    private boolean ringFight;                  // ... and goes down on enemies it sees
    private int ringDir = 1;

    double yaw, pitch, speed;
    private double cruiseY, height, phaseShift, evadeYaw, evadePitch;
    private double climb, glide;                // how steep it goes up, how flat it comes down: a bit different every time
    private int climbTicks;
    private boolean hop;                        // a quick low hop in a fight

    // everyone flies in his own way: a bit faster or slower, sharper or wider turns, more or less weaving, saving rockets or burning them ...
    private final double pacey = 0.9 + rng.nextDouble() * 0.2, agile = 0.8 + rng.nextDouble() * 0.45, weave = 2 + Math.pow(rng.nextDouble(), 1.5) * 13,
            weaveTime = 22 + rng.nextDouble() * 34, saver = rng.nextDouble();
    private int runUp, trick, trickSide = 1;    // ... with a few steps' run-up or not, and something for the fun of it now and then
    private long trickAt, trickUntil, wanderAt, crossUntil;
    private double wr = 1, wh = 1, wrTo = 1, whTo = 1, crossA;   // circling: closer in, further out, higher, lower, sometimes right across
    private Firework rocket;
    private double lastYaw = Double.NaN, lean, flare;    // the nose leads into a turn, so the body banks - that's how the game draws a player who turns
    private long leapUntil;                     // jumped off an edge: a dive first, wings open, no rocket
    private boolean exact;                      // it lands on exactly that spot (a lookout), not somewhere near it
    private Rail rail;
    private boolean locked;                     // in its place on the rail
    private long lockAgain;
    private boolean beat;                       // on guard duty: no hurry, looks around and down
    private Vector lastPos;
    private long landTime = 20 * 6;             // how long this landing may take before it goes round again
    private int blocked, pushes, rounds, offLevel, heldBefore = -1;
    private double best;                        // closest it got to the goal so far ...
    private long bestAt;                        // ... and when
    private Location bestFor;

    /** An order that couldn't start yet (eating, under a roof, mid-jump ...): tried again for a while. */
    private Runnable pending;
    private long pendingUntil, pendingAt, keptUntil;
    private Runnable kept;
    /** What /npcx army fly told it to do. If it comes down somewhere else by accident it tries again, a few times. */
    private Runnable order, redo;
    private int orderTries, redoFor;

    ElytraFlight(Brain b) { this.b = b; strike = new AirStrike(this, b); }

    static double cfg(String k, double d) { return NPCLifePlugin.get().getConfig().getDouble("elytra." + k, d); }

    boolean active() { return phase != Phase.OFF; }
    boolean circling() { return active() && ring != null; }
    /** Told to fly, and waiting for a chance to take off. */
    boolean waiting() { return pending != null; }
    boolean landing() { return phase == Phase.LAND || phase == Phase.DOWN || (active() && landing); }
    boolean gliding() { return phase == Phase.CRUISE || phase == Phase.LAND; }
    /** No fall / wall damage: it's flying, or just came down. */
    boolean soft() { return active() || now() < softUntil; }
    void softFor(int ticks) { softUntil = Math.max(softUntil, now() + ticks); }

    void log(String line) { if (b.combat().logOn) CombatLog.write(b.npc(), now(), line); }
    private static String at(Location l) { return l == null ? "-" : l.getBlockX() + "," + l.getBlockY() + "," + l.getBlockZ(); }
    private static long now() { return NPCLifePlugin.get().brains().now(); }
    private World world() { Entity e = b.body(); return e == null ? null : e.getWorld(); }
    private void set(Phase p) { phase = p; phaseAt = now(); }
    private long frozenAt = -1;
    private Location frozenLoc;

    /** Under the roof of a world like the Nether it's all caves, walls and lava: nobody flies in there, they walk. On top of that roof it's open sky. */
    static boolean roofed(Location l) { return l.getWorld().hasCeiling() && l.getY() < l.getWorld().getLogicalHeight() - 1; }

    // ------------------------------------------------------------------ asking for a flight
    /** Far enough to be worth flying? */
    boolean worth(Location to) {
        Entity e = b.body();
        if (e == null || !b.isFlyer() || b.mount.has() || to == null || to.getWorld() != e.getWorld()) return false;   // on a horse: rides
        Location at = e.getLocation();
        if (roofed(at) || roofed(to)) return false;
        if (flat(at, to) >= cfg("min-distance", 40)) return true;
        // close by, but up on a tower / down a cliff: nobody walks there
        double up = cfg("min-height-difference", 8);
        return up > 0 && now() >= noHopUntil && Math.abs(to.getY() - at.getY()) >= up && Brain.feetOnBlock(e) && footing(to);
    }

    /** Is there anything to land on at about that height, there or a few steps from it? (In a crowd not everyone's place is on the tower itself.) */
    static boolean footing(Location to) {
        for (double r = 0; r <= 7; r += 2.3)
            for (int i = 0, n = r == 0 ? 1 : 8; i < n; i++) {
                Location g = Ground.standable(to.getWorld(), to.getX() + Math.cos(i * Math.PI / 4) * r, to.getZ() + Math.sin(i * Math.PI / 4) * r, to.getBlockY());
                if (g != null && Math.abs(g.getY() - to.getY()) <= 4) return true;
            }
        return false;
    }

    /** Flies there and lands, or changes course if it's already flying. False = it can't fly right now, so walk. */
    boolean flyTo(Location to, Entity enemy) { return go(to, enemy, false, Double.NaN); }

    /** The same, but stays in the air when it gets there (there's another waypoint after this one). */
    boolean flyOver(Location to) { return go(to, null, true, Double.NaN); }

    /** Flies along with someone who is in the air: a loose swarm round and a little behind them, at their pace. ang / r = its place in the ring. */
    boolean flyWith(Location leader, double ang, double r) {
        track(leader);
        double out = 2 + r * 2, back = pace < MOVING ? 0 : Math.min(9, pace * 8) / pace;   // further apart than on the ground
        double x = Math.cos(ang) * out - vx * back, z = Math.sin(ang) * out - vz * back, d = Math.hypot(x, z);
        if (d < 7) { x = d < 0.1 ? 7 : x * 7 / d; z = z * 7 / Math.max(0.1, d); }   // never right in the leader's face
        return go(leader.clone().add(x, 0, z), null, true, leader.getY() + 2 + Math.sin(phaseShift * 7) * 5);
    }

    /** Nothing special any more: no formation, no guard duty, no attack plan. */
    private void plain() { hunting = false; rail = null; locked = false; beat = false; exact = false; curious = null; strike.stop(); }

    /** Keeps to a moving place in the air: takes off, catches up with it and stays in it. False = not in the air yet (it will be, as soon as it can). */
    boolean ride(Rail r) {
        if (rail == r && active()) return true;
        Vector v = r.at(now());
        World w = world();
        if (v == null || w == null || !b.isFlyer()) return false;
        if (!active() && !takeOff(true, null)) { later(() -> ride(r)); return false; }
        plain();
        pending = null; order = null; orderGoal = null;
        rail = r; lockAgain = 0;
        goal = v.toLocation(w); chase = null; stay = true; stayY = v.getY(); ring = null; landing = false; resting = false; spot = null;
        if (phase == Phase.LAND) set(Phase.CRUISE);
        return true;
    }
    boolean riding() { return active() && rail != null; }
    boolean on(Rail r) { return rail == r; }
    /** In its place in the formation (not still on its way there). */
    boolean inPlace() { return active() && rail != null && locked; }

    /** On guard duty: flies on to the next point of its round, in no hurry, looking about. The one after that comes before it gets there. */
    boolean beat(Location to, double y) {
        if (to.getWorld() != world() || !b.isFlyer()) return false;
        if (!active() && !takeOff(true, to)) return false;
        if (phase == Phase.DOWN || phase == Phase.SMASH) return true;
        plain();
        beat = true;
        pending = null; order = null; orderGoal = null;
        goal = to.clone(); chase = null; stay = true; stayY = y; ring = null; landing = false; resting = false; spot = null;
        if (phase == Phase.LAND) set(Phase.CRUISE);
        return true;
    }
    boolean onBeat() { return active() && beat; }

    /** Lands on exactly that spot: a lookout on a tower, a roof, a hilltop. */
    boolean perch(Location to) {
        if (!active() || phase == Phase.DOWN || phase == Phase.SMASH || to.getWorld() != world()) return false;
        plain();
        exact = true;
        goal = to.clone(); chase = null; stay = false; stayY = Double.NaN; ring = null; landing = false; spot = null; spotAt = 0; wider = 0; offLevel = 0; outbound = false;
        if (phase == Phase.LAND) set(Phase.CRUISE);
        return true;
    }

    /** Someone down there it keeps an eye on while it flies its round. */
    void watch(Entity e) { curious = e; }
    private Entity curious;

    final Wake wake = new Wake();               // the track it has flown, for whoever flies in formation with it

    private static final double MOVING = 0.35;
    double vx() { return vx; }
    double vz() { return vz; }
    private double vx, vz, pace;                // which way and how fast the one it flies with (or hunts in the air) is going, in blocks per tick
    private Location seen;
    private long seenAt;

    private void track(Location l) {
        long n = now(), dt = n - seenAt;
        if (seen != null && dt == 0) return;
        if (seen == null || dt > 30 || seen.getWorld() != l.getWorld() || flat(seen, l) > dt * 4) { vx = 0; vz = 0; }   // starts, or it teleported
        else {
            double k = Math.min(0.5, dt * 0.08);
            vx += ((l.getX() - seen.getX()) / dt - vx) * k;
            vz += ((l.getZ() - seen.getZ()) / dt - vz) * k;
        }
        pace = Math.hypot(vx, vz);
        seen = l.clone(); seenAt = n;
    }

    /**
     * In a fight the elytra is how an elytra soldier gets about: to an enemy out of reach, after one that runs, up to one on a tower or
     * in the air. False = it goes on foot.
     */
    boolean after(Entity foe) {
        Entity e = b.body();
        if (e == null || foe == null || !b.isFlyer() || b.mount.has() || foe.getWorld() != e.getWorld()) return false;
        Location at = e.getLocation(), to = foe.getLocation();
        if (!active()) {
            boolean out = flat(at, to) >= cfg("fight-distance", 14) || (Math.abs(to.getY() - at.getY()) >= 5 && now() >= noHopUntil)
                    || (foe instanceof LivingEntity le && le.isGliding());
            if (!out || now() < readyAt || roofed(at) || roofed(to)) return false;
            if (!takeOff(false, to, now() >= bigUntil && flat(at, to) < 60)) return false;
        }
        return go(to, foe, false, Double.NaN);
    }

    private final double flair = rng.nextDouble();   // some never leave a fight on the ground, others are up again all the time
    private long againAt;

    /** In the middle of a fight on the ground: up, and at them once more out of the air. */
    boolean again(Entity foe) {
        Entity e = b.body();
        long n = now();
        if (active() || n < againAt || foe == null || e == null || !b.isFlyer() || b.mount.has() || foe.getWorld() != e.getWorld()) return false;
        if (againAt == 0) { againAt = n + 60 + rng.nextInt(160); return false; }
        againAt = n + 40;
        if (flair > cfg("up-again", 0.65) || n < readyAt || roof || AirStrike.up(foe) || b.trait().airStyle().equals("land") || flat(e.getLocation(), foe.getLocation()) > 20 || !AirStrike.open(foe.getLocation())) return false;
        if (!takeOff(true, null, true)) return false;
        plain();
        goal = foe.getLocation(); chase = foe; stay = false; stayY = Double.NaN; ring = null; landing = false; order = null; orderGoal = null;
        strike.begin(foe, false, true);
        log("ELYTRA up again for another attack on " + foe.getName());
        return true;
    }

    private boolean hunting;                    // a dogfight: stays up there, and only goes for others who fly

    /** A dogfight: after that one, as long as he's in the air. False = it can't take off right now. */
    boolean hunt(Entity foe) {
        if (!active() && !takeOff(true, null)) return false;
        if (phase == Phase.DOWN || phase == Phase.SMASH) return true;
        plain();
        pending = null; order = null; orderGoal = null;
        hunting = true;
        goal = foe.getLocation(); chase = foe; stay = true; stayY = goal.getY() + 2; ring = null; landing = false; resting = false; spot = null; scanAt = 0;
        if (phase == Phase.LAND) set(Phase.CRUISE);
        return true;
    }

    private long tumbleUntil;
    private int tumbleSide;

    /** Hit in the air: sometimes it loses control for a moment and spins down before it catches itself. */
    void hitInAir() {
        if (!gliding() || rail != null || now < tumbleUntil + 60 || rng.nextDouble() > cfg("tumble-chance", 0.3) || !(b.body() instanceof Player p)) return;
        if (p.getWorld().rayTraceBlocks(p.getLocation(), new Vector(0, -1, 0), 14, FluidCollisionMode.ALWAYS, true) != null) return;   // too low for that
        strike.stop();
        dropRocket();
        tumbleUntil = now + 14 + rng.nextInt(14);
        tumbleSide = rng.nextBoolean() ? 1 : -1;
        log("ELYTRA hit: tumbling");
    }

    /** A retreat: takes to the air if it's more than a few steps. */
    boolean flyOff(Location to) {
        Entity e = b.body();
        if (e == null || !b.isFlyer() || b.mount.has() || to.getWorld() != e.getWorld()) return false;
        if (!active() && (flat(e.getLocation(), to) < cfg("fight-distance", 14) || roofed(e.getLocation()) || roofed(to) || !takeOff(false, to, true))) return false;
        return go(to, null, false, Double.NaN);
    }

    /** Could it take off right now? */
    boolean canGo() { return !active() && !roof && now() >= readyAt && now() >= nextAt; }

    /** The next take-off is an attack order: high and steep, with everything they have. */
    void bigTakeOff() { bigUntil = now() + 20 * 10; }
    private long bigUntil;

    /** Out of a fight through the air, to heal: 25 to 40 blocks off. False = it can't (then it opens a gap some other way). */
    boolean getAway(Entity foe) {
        Entity e = b.body();
        if (e == null || foe == null || active() || !b.isFlyer() || b.mount.has() || now() < readyAt || foe.getWorld() != e.getWorld()) return false;
        Location at = e.getLocation();
        Vector v = at.toVector().subtract(foe.getLocation().toVector()).setY(0);
        if (v.lengthSquared() < 0.01) v = new Vector(rng.nextDouble() - 0.5, 0, rng.nextDouble() - 0.5);
        v.normalize();
        for (int i = 0; i < 6; i++) {
            Vector d = v.clone().rotateAroundY((rng.nextDouble() - 0.5) * (0.8 + i * 0.5)).multiply(26 + rng.nextDouble() * 14);
            Location to = Ground.nearest(at.getWorld(), at.getX() + d.getX(), at.getZ() + d.getZ(), at.getBlockY());
            if (to == null || roofed(to) || edge(at, to)) continue;
            if (!takeOff(true, to, true)) return false;
            plain();
            goal = to; chase = null; stay = false; stayY = Double.NaN; ring = null; landing = false; order = null; orderGoal = null;
            log("ELYTRA gets away to heal");
            return true;
        }
        return false;
    }

    private boolean go(Location to, Entity enemy, boolean stayUp, double atY) {
        if (to == null || to.getWorld() == null || !b.isFlyer() || to.getWorld() != world()) return false;
        if (enemy != null && enemy == chase && active() && strike.on()) return true;      // it's already going for them, in its own way
        if (roofed(to)) { if (active()) land(); return active(); }                   // down there on foot
        if (active()) {
            if (resting || phase == Phase.DOWN || phase == Phase.SMASH) return true;   // comes down first
            if (phase == Phase.LAND && spot != null && (stayUp || flat(spot, to) > 24)) { set(Phase.CRUISE); spot = null; }   // it goes on: pulls up again
            if (goal == null || goal.getWorld() != to.getWorld() || goal.distanceSquared(to) > 9) { if (phase != Phase.LAND) spot = null; wider = 0; offLevel = 0; }
        } else {
            if (!stayUp && !worth(to)) return false;
            if (now() < (enemy != null ? readyAt : walkUntil)) return false;     // in a fight it stays on the ground for a bit; a march goes straight on
            if (!takeOff(false, to)) return false;
        }
        boolean fresh = enemy != null && enemy != chase;
        plain();
        goal = to.clone(); chase = enemy; stay = stayUp; stayY = atY; ring = null; landing = false; order = null; orderGoal = null;
        if (fresh) strike.begin(enemy, hop);
        return true;
    }

    /** Circles round a spot, like a patrol over a castle. seconds <= 0 = until told to land. False = will take off as soon as it can. */
    boolean circle(Location c, double radius, double h, double seconds, boolean fight) {
        orderTries = 0;
        return circle(c, radius, h, seconds <= 0 ? Long.MAX_VALUE : now() + (long) (seconds * 20), fight);
    }

    private boolean circle(Location c, double radius, double h, long until, boolean fight) { return circle(c, radius, h, until, fight, false); }

    private boolean circle(Location c, double radius, double h, long until, boolean fight, boolean over) {
        ringC = c.clone(); ringBase = radius;
        if (c.getWorld() != world() || !b.isFlyer() || until - now() < 40 || roofed(c)) return false;
        if (!active() && !takeOff(true, null)) { later(() -> circle(ringC, ringBase, h, until, fight, over)); return false; }
        pending = null;
        plain();
        order = () -> circle(ringC, ringBase, h, until, fight, over);
        orderGoal = null;
        vulture = over;
        ring = c.clone(); goal = c.clone(); spot = null; chase = null; stay = false; landing = false; resting = false;
        ringK = 0.75 + rng.nextDouble() * 0.5;
        ringR = radius * ringK;
        ringH = h * (0.7 + rng.nextDouble() * 0.7);
        ringUntil = until;
        ringFight = fight;
        ringDir = rng.nextDouble() < 0.85 ? 1 : -1;
        if (phase == Phase.LAND) set(Phase.CRUISE);
        return true;
    }

    /** Circles over a group like a vulture: lower and slower, looking down on them, and it doesn't attack. The centre moves along with them (ringTo). */
    boolean hover(Location c, double radius, double h) { orderTries = 0; return circle(c, radius, h, Long.MAX_VALUE, false, true); }

    /** Whoever it circles over has moved, or spread out. */
    void ringTo(Location c, double radius) {
        ringC = c.clone(); ringBase = radius;
        if (ring == null || ring.getWorld() != c.getWorld()) return;
        track(c);
        ring = ringC; goal = ringC; ringR = ringBase * ringK;
    }
    private double ringBase, ringK = 1;
    private Location ringC;
    private boolean vulture;

    /** An order to fly to a spot, however close it is. False = will take off as soon as it can (from under a roof it goes on foot until it's outside). */
    boolean order(Location to) { orderTries = 0; return orderTo(to); }

    private boolean orderTo(Location to) {
        if (!b.isFlyer() || to.getWorld() != world()) return false;
        if (!active() && !takeOff(true, to)) {
            later(() -> orderTo(to));
            goTo = to;
            if (roof) onFoot();
            return false;
        }
        pending = null;
        order = () -> orderTo(to);
        orderGoal = to;
        resting = false;
        settle = true;
        plain();
        if (phase == Phase.LAND) set(Phase.CRUISE);
        goal = to.clone(); chase = null; stay = false; ring = null; landing = false; spot = null; wider = 0; offLevel = 0;
        return true;
    }

    private void later(Runnable r) { pending = r; pendingUntil = now() + 20 * 15; pendingAt = now() + 5; goTo = null; }

    private Location goTo, orderGoal;           // where the waiting order / the order it's flying for takes it
    private boolean roof;                       // no way up from where it stood when it last tried: a building, a cave, the Nether
    boolean covered() { return !active() && roof; }

    /** Walks there instead; like any march, it takes to the air on the way as soon as it can (and it's still far). */
    private String why = "";                    // what kept it on the ground when it last tried
    private void onFoot() {
        Location to = goTo;
        pending = null; goTo = null;
        if (to != null) log("ELYTRA: can't take off here (" + why + ") - on foot to " + at(to));
        if (to != null) NPCLifePlugin.get().march().walk(b.trait(), to);
    }

    /** A teammate calls for help, or a charge order: whatever it's flying for, it goes down on this enemy. */
    void callDown(Entity v, boolean ordered) {
        pending = null;
        if (!active() || v == null || v.getWorld() != world() || (circling() && !ringFight && !ordered)) return;
        if (resting || phase == Phase.DOWN || phase == Phase.SMASH) return;
        boolean above = ring != null || beat || rail != null;
        ring = null;
        if (go(v.getLocation(), v, false, Double.NaN) && above && !strike.on()) {                    // from up there most of them drop on them like a bird of prey; a few swing out wide and come in flat
            double r = rng.nextDouble();
            if (r < 0.88) { stoopAt = now() + (r < 0.3 ? 5 + rng.nextInt(9) : 0); stoopUp = r < 0.3; stoopPace = 0.85 + rng.nextDouble() * 0.4; }
        }
    }

    private long stoopAt = -1;                  // when the dive starts ...
    private boolean stoopUp, stoop;             // ... after pulling up for a moment first, maybe
    private double stoopPace = 1;

    /** Wings back and straight down on them - if it's high enough and nothing is in between. */
    private void stoop(Location at) {
        stoopAt = -1;
        if (chase == null || phase != Phase.CRUISE) return;
        Location to = chase.getLocation();
        double drop = at.getY() - to.getY();
        if (drop < 7 || flat(at, to) > drop * 2 + 10) return;                       // too low or too far out for that: the normal way
        Location s = clearGround(to, 2, at.getY());
        if (s == null || Math.abs(s.getY() - to.getY()) > 5 || !lineClear(at, s)) return;
        spot = s; stoop = true; outbound = false;
        dropRocket();
        landTime = 20 * 6 + (long) at.distance(s);
        set(Phase.LAND);
        log("ELYTRA dives on " + chase.getName() + " from " + (int) drop + " blocks up");
    }

    /** Stops whatever it's flying for and comes down close to where it is. */
    void land() {
        pending = null; orderGoal = null;
        Entity e = b.body();
        if (!active() || e == null || frozen()) return;
        if (phase == Phase.DOWN || phase == Phase.SMASH) { redo = null; order = null; return; }
        plain();
        if (phase == Phase.PREP) { chestAt = now() + 2; set(Phase.DOWN); return; }  // hasn't left yet
        ring = null; stay = false; chase = null; landing = true; order = null;
        if (phase == Phase.LAND) return;
        Location at = e.getLocation();
        double s = surface(at.getWorld(), at.getX(), at.getZ(), at.getY()), drop = Double.isNaN(s) ? 10 : Math.max(3, at.getY() - s), r = Math.toRadians(yaw);
        goal = at.clone().add(-Math.sin(r) * drop, 0, Math.cos(r) * drop);          // a bit further on: a glide down, not a spiral
        if (!Double.isNaN(s)) goal.setY(s);
        spot = null; wider = 0; offLevel = 0;
    }

    /** Another order took over (or its march / ring ended): comes down, unless that order sends it on. */
    void newOrder() { orderGoal = null; if (active() || pending != null) land(); }

    /** The place it lands becomes its home (where it respawns). */
    void settleWhenDown() { settle = true; }

    /**
     * Citizens takes an NPC out of the world and puts it straight back whenever its skin or name changes (skins load a few seconds
     * after spawning, so that's often). The flight - or the wait for take-off - simply goes on from there.
     */
    boolean freeze() {
        kept = pending; keptUntil = pendingUntil;
        keptPost = orderGoal; keptAt = now();
        if (!active() || !(b.body() instanceof Player p) || p.isDead() || p.getHealth() <= 0) return false;
        frozenAt = now();
        frozenLoc = p.getLocation();
        return true;
    }

    boolean frozen() { return frozenAt >= 0; }
    private Location keptPost;
    private long keptAt;

    /** It's back in the world. */
    void thaw() {
        if (kept != null && now() < keptUntil) { pending = kept; pendingUntil = keptUntil; pendingAt = now() + 10; }
        kept = null;
        if (orderGoal == null && now() - keptAt <= 100) orderGoal = keptPost;        // that's still its post
        keptPost = null;
        if (frozenAt < 0) return;
        Entity e = b.body();
        boolean on = now() - frozenAt <= 100 && e instanceof Player && e.getWorld() == frozenLoc.getWorld() && e.getLocation().distance(frozenLoc) < 12;
        frozenAt = -1;
        if (!on) {                                                                  // that was a real despawn (its chunk was unloaded, say): starts again on the ground
            boolean up = gliding() || phase == Phase.JUMP;
            off();
            if (up && e instanceof Player p) toGround(p);
            return;
        }
        lastPos = null; blocked = 0; rocket = null; rocketAt = Math.min(rocketAt, now() + 5);
        softFor(100);
        if (gliding()) { Player p = (Player) e; ElytraGear.ensure(p); ElytraGear.wearElytra(p); p.setGliding(true); steer(p); }
    }

    /** Drops everything at once (teleported, despawned, shut down): no flight, chestplate on. */
    void abort() {
        pending = null; order = null; redo = null; orderGoal = null;
        if (!active()) return;
        softFor(200);
        if (b.body() instanceof Player p && p.isValid()) {
            p.setGliding(false);
            p.setFallDistance(0f);
            ElytraGear.wearChestplate(p);
            holdWeapon(p);
            if (!b.isFlyer()) ElytraGear.takeBack(p);
        }
        off();
    }

    /** The server is stopping: straight down to the ground, so nobody is saved in mid-air. */
    void setDown() {
        if (!(b.body() instanceof Player p) || !active()) return;
        boolean up = gliding() || phase == Phase.JUMP;
        abort();
        if (up) toGround(p);
    }

    private void toGround(Player p) {
        Location at = p.getLocation(), s = null;
        for (int r = 0; r < 12 && s == null; r += 3) s = clearGround(at, r, at.getY());
        if (s == null) return;
        s.setYaw(at.getYaw());
        p.teleport(s);
        try { b.npc().getOrAddTrait(net.citizensnpcs.trait.CurrentLocation.class).setLocation(s); }      // that's where Citizens saves it
        catch (Throwable ex) { /* it drops down (unhurt) after the restart instead */ }
    }

    private void off() {
        dropRocket();
        set(Phase.OFF);
        goal = null; spot = null; chase = null; ring = null; stay = false; stayY = Double.NaN; lastPos = null; blocked = 0; wider = 0;
        readyAt = now() + (long) (cfg("fight-cooldown-seconds", 2.5) * 20);
        vulture = false; headOn = false; stoop = false; stoopAt = -1; leapUntil = 0;
        plain();
        walkUntil = resting ? readyAt : now() + 10;
        resting = false; landing = false; settle = false;
    }

    /** For its plan of attack: round and round that spot (null = no more). */
    void orbit(Location c, double r, double h) {
        if (c == null) { ring = null; vulture = false; return; }
        ring = c.clone(); goal = ring; ringR = r; ringH = h; ringBase = r; ringK = 1; ringC = ring;
        vulture = true;
    }

    /** ... and for its end: down beside them. */
    void comeDown() {
        stay = false; stayY = Double.NaN; ring = null; vulture = false; spot = null; spotAt = 0; wider = 0; bestFor = null; bestAt = now; outbound = false; rounds = 0;
        if (chase != null) goal = chase.getLocation();
    }

    /** Wings folded: the chestplate goes on, and it drops. */
    void fold(Player p) {
        dropRocket();
        p.setGliding(false);
        ElytraGear.wearChestplate(p);
        Gear.holdMaterial(p.getInventory(), Material.MACE);
        set(Phase.SMASH);
        p.setVelocity(dir(yaw, pitch).multiply(speed));
        log("ELYTRA folds its wings above " + (chase == null ? "-" : chase.getName()));
    }

    void cutRocket() { dropRocket(); }

    /** Something else comes into its hand: remembers what it held before the rockets, to go back to that on the ground. */
    void keepHand(Player p) { if (heldBefore < 0) heldBefore = p.getInventory().getHeldItemSlot(); }

    /** Its crosshair goes on them (chest height) for that many ticks. */
    void aimAt(Player p, Entity e, int ticks) {
        Vector v = e.getLocation().toVector().add(new Vector(0, e.getHeight() * 0.6, 0)).subtract(p.getEyeLocation().toVector());
        aim((float) yawOf(v.getX(), v.getZ()), (float) Math.toDegrees(-Math.atan2(v.getY(), Math.hypot(v.getX(), v.getZ()))), ticks);
        if (phase == Phase.SMASH) HeadUtil.apply(p, aimYaw, aimPitch, false);
    }

    private void dropRocket() {
        if (rocket != null && rocket.isValid()) rocket.remove();
        rocket = null;
    }

    private boolean takeOff(boolean ordered, Location to) { return takeOff(ordered, to, false); }

    /** quick = in the middle of a fight: at once, low and flat. */
    private boolean takeOff(boolean ordered, Location to, boolean quick) {
        long n = now();
        why = "not yet";
        if (n < nextAt || (n < noFlyUntil && !ordered)) return false;
        why = "in water";
        if (!(b.body() instanceof Player p) || p.isDead() || p.isInWater()) return false;
        why = "busy";
        if (b.mount.riding()) { if (ordered) { b.mount.stepOff(true); roof = false; } return false; }   // told to fly: gets off its horse first
        if (p.isInsideVehicle() || b.eatingNow()) return false;
        if (!Brain.feetOnBlock(p) || Los.inWeb(p) || b.combat().util.busy()) return false;
        Location at = p.getLocation();
        roof = roofed(at) || !openSky(p);
        if (to != null && edge(at, to)) { nextAt = n + 40; return false; }          // the world isn't loaded that way: no point
        why = "a roof";
        if (roof) { nextAt = n + 30 + rng.nextInt(20); return false; }            // walks, looks again later
        ElytraGear.refill(p);
        if (Gear.count(p.getInventory(), Material.FIREWORK_ROCKET) == 0 || (!ElytraGear.wearing(p) && Gear.findSlot(p.getInventory(), Material.ELYTRA) < 0)) { nextAt = n + 200; return false; }
        fresh(at, n);
        runUp = !quick && rng.nextDouble() < 0.45 ? 5 + rng.nextInt(8) : 0;
        if (quick) { hop = true; height = 8 + rng.nextDouble() * 5; climb = -(36 + rng.nextDouble() * 12); climbTicks = 6 + rng.nextInt(4); }
        set(Phase.PREP);
        nextAt = n + (quick ? 1 + rng.nextInt(4) : 3 + Math.max(runUp, (int) (Math.pow(rng.nextDouble(), 1.3) * Math.max(1, cfg("takeoff-spread-seconds", 1.5) * 20))));   // a crowd goes up in a wave, not all in one tick
        return true;
    }

    /** A new flight: everyone flies it a bit differently. */
    private void fresh(Location at, long n) {
        now = n;
        height = cfg("height", 22) * (0.75 + rng.nextDouble() * 0.7);
        phaseShift = rng.nextDouble() * 6.28;
        climb = -(52 + rng.nextDouble() * 18);
        climbTicks = 11 + rng.nextInt(7);
        glide = 1.2 + rng.nextDouble() * 0.9;
        hop = false; lag = 3 + rng.nextInt(5); headOn = false; lastYaw = Double.NaN; lean = 0; flare = 0; leapUntil = 0; scan = scanTo = scanV = 0; scanAgain = 0;
        goal = at.clone(); spot = null; spotAt = 0; wider = 0; blocked = 0; lastPos = null; evadeUntil = 0; nearSince = n; rocket = null; rocketAt = 0; cruiseY = Double.NaN; pushes = 0; rounds = 0; offLevel = 0; outbound = false; bestFor = null; bestAt = n;
        if (b.combat().shieldUp) b.combat().lowerShield();
        if (b.navigator().isNavigating()) b.navigator().cancelNavigation();
    }

    /**
     * Fell off something high, or was knocked off: opens its wings on the way down, like a player would, and lands. If it stood where it
     * had been ordered to fly, it goes back up afterwards.
     */
    boolean fell(Player p, long tick) {
        if (active() || p.getVelocity().getY() > -0.6 || !b.isFlyer() || frozen() || tick < letFall) return false;
        Location at = p.getLocation();
        if (p.isDead() || p.isInWater() || p.isInsideVehicle() || p.isClimbing() || roofed(at) || Brain.feetOnBlock(p) || Los.inWeb(p)) return false;
        if (at.getWorld().rayTraceBlocks(at, new Vector(0, -1, 0), 12, FluidCollisionMode.ALWAYS, true) != null) return false;   // not that deep (a jump in a fight, say)
        if (!ElytraGear.wearElytra(p)) return false;
        fresh(at, tick);
        heldBefore = p.getInventory().getHeldItemSlot();
        yaw = at.getYaw(); pitch = 50; speed = 0.8;
        airSince = tick - climbTicks;                                               // no steep climb, straight into a glide
        rocketAt = tick + 5;
        double r = Math.toRadians(yaw), s = surface(at.getWorld(), at.getX(), at.getZ(), at.getY()), on = Double.isNaN(s) ? 10 : Math.min(25, at.getY() - s);
        goal = at.clone().add(-Math.sin(r) * on, 0, Math.cos(r) * on);
        if (!Double.isNaN(s)) goal.setY(s);
        chase = null; ring = null; stay = false; stayY = Double.NaN; resting = false; settle = false; landing = true;
        set(Phase.CRUISE);
        if (orderGoal != null && orderTries < 3 && orderGoal.getWorld() == at.getWorld() && flat(orderGoal, at) < 40 && orderGoal.getY() > s + 5) {
            Location post = orderGoal;
            orderTries++;
            redo = () -> orderTo(post);
            redoFor = 20 * 20;
        }
        log("ELYTRA fell from " + at(at) + ": wings open");
        p.setGliding(true);
        steer(p);
        return true;
    }
    private long letFall;

    /** Begins high up in the sky: wings open at once, head down, along that path. */
    boolean plunge(Rail r) {
        if (!(b.body() instanceof Player p) || p.isDead() || !b.isFlyer() || p.isInsideVehicle() || frozen() || r.at(now()) == null) return false;
        if (active()) abort();
        ElytraGear.ensure(p); ElytraGear.refill(p);
        if (!ElytraGear.wearElytra(p)) return false;
        long n = now();
        Location at = p.getLocation();
        pending = null; order = null; orderGoal = null; redo = null;
        fresh(at, n);
        plain();
        heldBefore = p.getInventory().getHeldItemSlot();
        yaw = at.getYaw(); pitch = 70; speed = 0.4;
        airSince = n - climbTicks;
        rocketAt = n + 300;
        chase = null; ring = null; stay = true; stayY = at.getY(); resting = false; settle = false; landing = false;
        rail = r; locked = true; lockAgain = 0;
        set(Phase.CRUISE);
        b.launched(20);
        p.setGliding(true);
        steer(p);
        log("ELYTRA jumps out of the sky at " + at(at));
        return true;
    }

    /** Room to climb out: free straight up, and at a slant in at least one direction. */
    private static boolean openSky(Player p) {
        World w = p.getWorld();
        Location eye = p.getEyeLocation();
        if (eye.getY() > w.getMaxHeight() - 30) return false;
        if (w.rayTraceBlocks(eye, new Vector(0, 1, 0), 14, FluidCollisionMode.ALWAYS, true) != null) return false;
        for (int i = 0; i < 8; i++) {
            double a = i * Math.PI / 4;
            if (w.rayTraceBlocks(eye, new Vector(Math.cos(a) * 0.5, 0.87, Math.sin(a) * 0.5), 22, FluidCollisionMode.ALWAYS, true) == null) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ every tick
    /** An order that's still waiting for a chance to take off. */
    void retry(long tick) {
        if (pending == null || tick < pendingAt) return;
        Runnable r = pending;
        long until = pendingUntil;
        if (!b.isFlyer()) { pending = null; return; }
        if (tick > until) { onFoot(); return; }                                      // no chance to take off: on foot then
        pending = null;
        r.run();
        if (pending != null) pendingUntil = until;                                 // still can't: keeps its deadline
    }

    /** On the ground: an elytra soldier has its things and wears its chestplate (e.g. after a restart). */
    void idle(Player p, long tick) {
        if (!b.isFlyer()) return;
        if (tick % 40 != b.npc().getId() % 40 || active()) return;
        ElytraGear.refill(p);
        if (ElytraGear.wearing(p) && Brain.feetOnBlock(p)) ElytraGear.wearChestplate(p);
    }

    /** Returns true while this NPC is flying (everything else stands aside). */
    boolean tick(Player p, long tick) {
        now = tick;
        if (!active()) return false;
        if (p.isDead()) { off(); return false; }
        if (goal == null || goal.getWorld() != p.getWorld()) { abort(); return false; }
        if (b.navigator().isNavigating()) b.navigator().cancelNavigation();
        p.setFallDistance(0f);
        switch (phase) {
            case PREP -> {
                if (now < nextAt) { if (nextAt - now <= runUp) runUp(p); return true; }
                p.setSprinting(false);
                if (!ElytraGear.wearElytra(p)) { off(); return false; }
                heldBefore = p.getInventory().getHeldItemSlot();
                Gear.holdMaterial(p.getInventory(), Material.FIREWORK_ROCKET);
                Vector to = goal.toVector().subtract(p.getLocation().toVector());
                yaw = clearYaw(p, (to.getX() * to.getX() + to.getZ() * to.getZ() < 4 ? p.getLocation().getYaw() : yawOf(to.getX(), to.getZ())) + (rng.nextDouble() - 0.5) * 24);
                pitch = -20;
                if (!hop && rng.nextDouble() < 0.85) {                              // on a tower or a cliff: jumps off it and dives, instead of burning a rocket
                    double off = ledge(p, yaw, beat);
                    if (!Double.isNaN(off)) { yaw = off; leapUntil = now + 24 + rng.nextInt(14); pitch = 5; }
                }
                HeadUtil.apply(p, (float) yaw, (float) pitch, false);
                b.launched(60);
                p.setVelocity(leapUntil > now ? dir(yaw, 0).multiply(0.5).setY(0.42) : new Vector(0, 0.5, 0));
                set(Phase.JUMP);
            }
            case JUMP -> {
                boolean leap = leapUntil > now;
                if (now - phaseAt < (leap ? 8 : 5)) { if (leap) p.setVelocity(dir(yaw, 0).multiply(0.5).setY(p.getVelocity().getY())); return true; }   // up off the ground, then spread the wings
                p.setGliding(true);
                speed = leap ? 0.6 : 0.5;
                pitch = leap ? 12 : climb;
                airSince = leap ? now - climbTicks : now;
                set(Phase.CRUISE);
                log("ELYTRA take-off -> " + (ring != null ? "circling " + at(ring) : at(goal)) + (chase != null ? " (" + chase.getName() + ")" : ""));
                if (leap) rocketAt = now + 30; else fire(p);
                steer(p);
            }
            case CRUISE, LAND -> fly(p);
            case SMASH -> {
                if (strike.smash(p)) return true;
                softFor(60);
                chestAt = now + 1;
                set(Phase.DOWN);
            }
            case DOWN -> {
                if (!Brain.feetOnBlock(p) && ElytraGear.wearing(p) && !p.isInWater() && deepBelow(p)) {   // slid off a wall or a ledge: wings open again
                    p.setGliding(true);
                    speed = 0.5; pitch = 25; lastPos = null; blocked = 0;
                    spot = null; spotAt = 0; landing = true; stay = false; ring = null;
                    if (goal == null || flat(goal, p.getLocation()) > 40) goal = p.getLocation();
                    set(Phase.CRUISE);
                    steer(p);
                    return true;
                }
                if (now < chestAt || (!Brain.feetOnBlock(p) && now - phaseAt < 40)) return true;
                if (goal != null && Math.abs(goal.getY() - p.getLocation().getY()) >= cfg("min-height-difference", 8)) noHopUntil = now + 20 * 30;   // couldn't get to that height: doesn't keep trying
                ElytraGear.wearChestplate(p);                                     // on the ground: chestplate back on, weapon in hand
                holdWeapon(p);
                if (!b.isFlyer()) ElytraGear.takeBack(p);                         // became a normal soldier on the way
                if (settle) b.trait().setCenter(p.getLocation());
                Entity foe = chase;
                Runnable again = redo;
                redo = null;
                off();
                if (again != null) { log("ELYTRA: not there yet - goes on in a moment"); pending = again; goTo = orderGoal; pendingAt = now + 10; pendingUntil = now + redoFor; }
                b.combat().landed(foe);
                return false;
            }
            default -> { return false; }
        }
        return active();
    }

    /** A few running steps before the jump. */
    private void runUp(Player p) {
        Location at = p.getLocation();
        Vector to = goal.toVector().subtract(at.toVector());
        if (nextAt - now == runUp) yaw = to.getX() * to.getX() + to.getZ() * to.getZ() < 4 ? at.getYaw() : yawOf(to.getX(), to.getZ()) + (rng.nextDouble() - 0.5) * 30;
        Vector on = dir(yaw, 0);
        if (!Brain.feetOnBlock(p) || edgy(at.clone().add(on)) || !at.clone().add(on).getBlock().isPassable() || !at.clone().add(on.clone().multiply(1.8)).getBlock().isPassable()) return;
        HeadUtil.apply(p, (float) yaw, 0, false);
        if (!p.isSprinting()) p.setSprinting(true);
        p.setVelocity(p.getVelocity().add(on.multiply(0.127)));
    }

    private void holdWeapon(Player p) {
        if (heldBefore >= 0 && p.getInventory().getItemInMainHand().getType() == Material.FIREWORK_ROCKET) p.getInventory().setHeldItemSlot(heldBefore);
        heldBefore = -1;
    }

    private void fly(Player p) {
        World w = p.getWorld();
        Location at = p.getLocation();
        if (!ElytraGear.wearing(p)) { ElytraGear.ensure(p); if (!ElytraGear.wearElytra(p)) { abort(); return; } }   // got a new kit in mid-air
        if (now % 200 == 0) ElytraGear.repair(p);
        if (now - airSince > 12 && (strike.running() ? Brain.feetOnBlock(p) : touching(p, at))) { if (!pushOff(p, at)) touchDown(p); return; }
        if (p.isInWater()) { touchDown(p); return; }
        if (!p.isGliding()) p.setGliding(true);

        // is it really getting anywhere? (a wall, a corner, a crowd)
        if (lastPos != null) {
            double went = at.toVector().distance(lastPos);
            if (went < speed * 0.3) { blocked++; speed = Math.max(0.45, speed * 0.8); } else blocked = Math.max(0, blocked - 2);
            if (blocked == 8 || blocked == 30) { double[] o = around(p, yaw + 180); evadeYaw = o[0]; evadePitch = o[1]; evadeUntil = now + 14; }   // bumped into something: turns away
            if (blocked > 60) {                                                      // can't get out of there: down to the ground, and no more flying for a while
                log("ELYTRA stuck - dropping down");
                Runnable again = orderTries < 3 ? order : null;
                Location post = orderGoal;
                abort();
                noFlyUntil = now + 20 * 20;
                letFall = now + 120;
                if (again != null) { orderTries++; pending = again; goTo = orderGoal = post; pendingAt = now + 100; pendingUntil = now + 20 * 25; }
                return;
            }
        }
        lastPos = at.toVector();
        if (now - airSince > cfg("max-air-seconds", 120) * 20 && ring == null && !(stay && !Double.isNaN(stayY)) && !resting) rest(true);

        wake.add(now, at.toVector());
        if (now < tumbleUntil) {                                                   // spinning down
            if ((now & 3) == 0 && at.getWorld().rayTraceBlocks(at, new Vector(0, -1, 0), 9, FluidCollisionMode.ALWAYS, true) != null) tumbleUntil = 0;
            yaw = HeadUtil.wrap((float) (yaw + 27 * tumbleSide));
            pitch += (58 - pitch) * 0.2;
            speed += (0.75 - speed) * 0.2;
            HeadUtil.apply(p, (float) yaw, (float) pitch, false);
            p.setVelocity(new Vector(-Math.sin(Math.toRadians(yaw)) * 0.28, -0.62, Math.cos(Math.toRadians(yaw)) * 0.28));
            b.launched(20);
            if ((now & 1) == 0) p.getWorld().spawnParticle(Particle.LARGE_SMOKE, at.getX(), at.getY() + 0.5, at.getZ(), 2, 0.15, 0.1, 0.15, 0.01, null, true);
            smoke(p, at);
            return;
        }
        targets(p, at);
        if (!active() || phase == Phase.SMASH) return;
        if (rail != null && phase == Phase.CRUISE && now - airSince >= climbTicks && keepToRail(p, at)) return;
        // not getting any closer to where it's going (a cave, a walled-in goal): comes down here and walks, instead of flying about lost
        if (ring != null || stay || resting || phase == Phase.LAND) bestAt = now;
        else {
            if (bestFor != goal) { if (bestFor == null || bestFor.getWorld() != goal.getWorld() || flat(bestFor, goal) > 6) { best = Double.MAX_VALUE; bestAt = now; } bestFor = goal; }
            double left = flat(at, goal) + Math.max(0, goal.getY() - at.getY());   // still climbing up to it counts as getting closer
            if (left < best - 3) { best = left; bestAt = now; }
            if (now - bestAt > 20 * 20) { log("ELYTRA: getting no closer - landing here"); rest(false); noFlyUntil = now + 20 * 30; return; }
        }

        double dx, dz;
        if (ring != null) {
            // a loose swarm, not satellites: everyone's own circle is a bit off-centre and keeps growing and shrinking
            double cx = ring.getX() + Math.cos(phaseShift * 5) * ringR * 0.18, cz = ring.getZ() + Math.sin(phaseShift * 5) * ringR * 0.18;
            if (now >= wanderAt) {
                wanderAt = now + 120 + rng.nextInt(260);
                wrTo = 0.65 + rng.nextDouble() * 0.7; whTo = 0.75 + rng.nextDouble() * 0.5;
                if (rng.nextDouble() < 0.2) { crossUntil = now + 40 + rng.nextInt(50); crossA = Math.atan2(at.getZ() - cz, at.getX() - cx) + Math.PI + (rng.nextDouble() - 0.5); }
                else if (rng.nextDouble() < 0.07) ringDir = -ringDir;
            }
            wr += (wrTo - wr) * 0.012; wh += (whTo - wh) * 0.012;
            double r = ringR * wr * (1 + 0.12 * Math.sin(now / 90.0 + phaseShift * 2));
            double a = now < crossUntil ? crossA : Math.atan2(at.getZ() - cz, at.getX() - cx) + ringDir * Math.min(1.0, 9 / Math.max(6, r));
            dx = cx + Math.cos(a) * r - at.getX();
            dz = cz + Math.sin(a) * r - at.getZ();
        } else {
            Location to = spot != null ? spot : goal;
            dx = to.getX() - at.getX(); dz = to.getZ() - at.getZ();
        }
        boolean with = ring == null && stay && !Double.isNaN(stayY) && !beat && !strike.on();   // flying along with someone, or on the tail of an enemy in the air
        double keep = 0;                                                           // the speed it takes to stay with them
        if (with) {
            if (pace < MOVING) keep = 0.8 + (Math.hypot(dx, dz) - 14) * 0.03;
            else {
                keep = pace + (dx * vx + dz * vz) / pace * 0.04;                   // behind its place: faster; ahead of it: slower
                dx += vx * 22; dz += vz * 22;                                      // heads for where they're going to be, not for where they are
            }
            keep = Math.max(hunting ? 0.95 : 0.7, Math.min(2.3, keep));
        }
        if (with && chase != null && phase == Phase.CRUISE) strike.tail(p, at, chase);   // arrows, or the sword if it gets that close
        double flat = Math.hypot(dx, dz), wantYaw = flat < 0.5 ? yaw : yawOf(dx, dz), wantPitch;
        if (phase == Phase.CRUISE && now % 10 == 0 && flat > 16) {
            double f = Math.min(1, EDGE / flat);
            if (!open(w, at.getX() + dx * f, at.getZ() + dz * f)) {                 // the world isn't loaded (or ends) further on
                if (ring != null) { if (now >= flipAt) { flipAt = now + 100; ringDir = -ringDir; } }
                else { log("ELYTRA: the world isn't loaded ahead - landing here"); rest(true); return; }
            }
        }
        if (Double.isNaN(cruiseY) || now % 4 == b.npc().getId() % 4) cruiseY = cruiseHeight(w, at, dx, dz, flat);

        boolean boosting = rocket != null && rocket.isValid();
        if (phase != Phase.LAND) stoop = false;
        if (stoopAt >= 0 && now >= stoopAt) { stoop(at); if (stoop) { dx = spot.getX() - at.getX(); dz = spot.getZ() - at.getZ(); flat = Math.hypot(dx, dz); wantYaw = flat < 0.5 ? yaw : yawOf(dx, dz); boosting = false; } }
        if (phase == Phase.CRUISE) {
            double err = cruiseY - at.getY();
            wantYaw += Math.sin(now / weaveTime + phaseShift) * Math.min(weave, flat / 8);    // nobody flies along a ruler
            // on a rocket it climbs; without one it glides and slowly sinks, until it's time for the next rocket
            wantPitch = Math.max(boosting ? -58 : 3, Math.min(32, -Math.toDegrees(Math.atan2(boosting ? err + 3 : err, 24))));
            if (now - airSince < climbTicks) { wantPitch = climb; wantYaw = yaw; }   // a steep climb straight off the ground
            else if (now < leapUntil) {                                            // off the edge: dives, then pulls out of it
                wantYaw = yaw;
                wantPitch = leapUntil - now > 11 ? 42 : -4;
                if ((now & 1) == 0 && at.getWorld().rayTraceBlocks(at, new Vector(0, -1, 0), 7, FluidCollisionMode.ALWAYS, true) != null) leapUntil = 0;
            }
            else if (strike.on()) { strike.steer(p, at, wantYaw, wantPitch); wantYaw = strike.yaw; wantPitch = strike.pitch; if (!active() || phase != Phase.CRUISE) return; }
            else if (ring == null) {
                if (stay ? flat < 12 && !(with && pace >= MOVING) : spot == null && flat < 20) wantYaw = yaw + 5 * ringDir;   // waiting up there: circles instead of standing in the air
                if (!stay) {
                    if (spot == null && now >= spotAt) findSpot(at);
                    double near = spot == null ? 99 : flat(spot, at), drop = spot == null ? 0 : at.getY() - spot.getY();
                    if (near > 40 || drop < 3) nearSince = now;
                    if (spot != null && now - airSince > (hop ? 10 : 20)) {
                        double off = Math.abs(HeadUtil.wrap((float) (yawOf(spot.getX() - at.getX(), spot.getZ() - at.getZ()) - yaw)));
                        boolean in = near >= drop * 0.65 && near < Math.max(10, drop * glide) && off < 40;   // a normal glide down, straight ahead of it
                        boolean dive = near < 5 && drop > 4 && now - nearSince > 25;                         // between walls, or it took off right here: from above, straight down
                        // already beside it and not pointing at it: flies out a bit first and then turns in, or it would circle round it forever
                        if (!outbound && near < 20 && off > 55) outbound = true;
                        if (outbound && (near > 27 || now < evadeUntil)) outbound = false;
                        if (outbound) wantYaw = yaw;
                        if (now - nearSince > 20 * 12) { exact = false; spot = null; spotAt = 0; wider += 8; nearSince = now; }   // just can't get in there: another spot
                        else if ((in || dive) && lineClear(at, spot)) {
                            dropRocket();                                           // no thrust while coming down
                            boosting = false;
                            landTime = 20 * 6 + (long) (at.distance(spot) * 1.5);   // a dive from high up takes longer
                            set(Phase.LAND);
                            log("ELYTRA " + (in ? "coming down on " : "diving on ") + at(spot));
                        }
                    }
                }
            }
            if (stoopAt >= 0 && stoopUp) { wantPitch = -28; wantYaw = yaw; }         // pulls up for a moment, then tips over
            if (now >= trickAt) {                                                  // a swoop, a sharp turn or an extra rocket now and then
                boolean first = trickAt == 0;
                trickAt = now + 100 + rng.nextInt(420);
                if (!first && phase == Phase.CRUISE && !with && !strike.on() && now - airSince > 60 && now >= evadeUntil && at.getY() > cruiseY - 5 && (ring != null || flat > 60)) {
                    trick = 1 + rng.nextInt(3); trickSide = rng.nextBoolean() ? 1 : -1; trickUntil = now + 9 + rng.nextInt(13);
                }
            }
            if (phase == Phase.CRUISE && now < trickUntil && now >= evadeUntil) switch (trick) {
                case 1 -> wantPitch = 26;
                case 2 -> wantYaw = yaw + trickSide * 28;
                default -> { wantPitch = -30; if (!boosting && now >= rocketAt - 30) fire(p); }
            }
            shake(at);
            if (now < breakUntil && now >= evadeUntil && now - airSince >= climbTicks && !strike.running()) {   // someone's on its tail: breaks away, hard
                wantYaw = yaw + breakSide * 40;
                wantPitch = breakPitch;
                if (breakPitch < 0 && !boosting && now >= rocketAt - 30) fire(p);
            }
            boolean slow = with && speed < keep - 0.15;                             // the one it flies with is getting away
            if (strike.on()) { if (strike.rocket && !boosting && now >= rocketAt - 34) { strike.rocket = false; fire(p); } else if (strike.slow() && !boosting && now >= rocketAt && (speed < 0.75 || err > 6)) fire(p); }
            else if (phase == Phase.CRUISE && !boosting && now >= leapUntil && now >= rocketAt - (slow ? 35 : 0) && (slow || speed < (with ? 0.7 : vulture || beat ? 0.62 : 0.8) || err > 6)) fire(p);
        } else {                                                                   // coming down on the spot
            double drop = at.getY() - spot.getY(), off = Math.abs(HeadUtil.wrap((float) (wantYaw - yaw)));
            wantPitch = Math.max(-10, Math.min(87, Math.toDegrees(Math.atan2(drop - 0.2, Math.max(0.1, flat)))));
            if ((now - phaseAt > landTime || (flat < 10 && off > 80 && drop < flat * 1.2)) && now >= lookAt) {   // going to miss it: the clear ground right ahead will do
                lookAt = now + 10;
                if (drop > 7 && rounds < 2 && !resting) { rounds++; nearSince = now; set(Phase.CRUISE); steer(p); return; }   // missed it and still high up: goes round again
                double r = Math.toRadians(yaw), ahead = Math.max(3, drop * 0.8);
                Location s = clearGround(new Location(w, at.getX() - Math.sin(r) * ahead, spot.getY(), at.getZ() + Math.cos(r) * ahead), 2, at.getY());
                if (s != null) spot = s;
            }
            if (now - phaseAt > landTime + 20 * 9) { wantPitch = 45; wantYaw = yaw + 8; }        // still up: spirals down where it is
        }

        // something in the way?
        if ((now & 1) == 0 && !(phase == Phase.LAND && flat < 12) && !strike.running()) {
            double look = 6 + speed * 15, d = clear(p, yaw, pitch, look);
            boolean hit = d < look && !(phase == Phase.LAND && d > at.distance(spot) - 4);
            if (!hit && now >= evadeUntil && now - evadeUntil < 40 && clear(p, wantYaw, Math.min(wantPitch, 0), 14) < 14) {   // still alongside the wall it turned away from: doesn't turn back into it
                evadeUntil = now + 4;
                evadePitch = Math.max(evadePitch, -12);
            }
            if (hit && (now >= evadeUntil || (d < 9 && now >= evadeAgain))) {
                double[] o = around(p, yaw);
                evadeYaw = o[0]; evadePitch = o[1];
                evadeUntil = now + 8;
                evadeAgain = now + 4;
                log("ELYTRA obstacle in " + (int) d + " blocks: turning " + (int) HeadUtil.wrap((float) (evadeYaw - yaw)) + ", pitch " + (int) evadePitch);
                if (evadePitch < -15 && !boosting && now >= rocketAt - 10) fire(p);
            }
        }
        if (now < evadeUntil) { wantYaw = evadeYaw; wantPitch = evadePitch; }

        boosting = rocket != null && rocket.isValid();
        double turn = (now < evadeUntil ? 11 : now < breakUntil ? 10 : strike.on() && phase == Phase.CRUISE ? strike.turn : phase == Phase.LAND ? (pitch > 60 ? 16 : stoop ? 13 : 8) : with || (ring == null && !stay && flat < 30) ? 7.5 : 5 * agile) * (now < trickUntil && trick == 2 ? 1.5 : 1);   // tighter turns when it's nearly there
        yaw = HeadUtil.wrap((float) (yaw + clamp(HeadUtil.wrap((float) (wantYaw - yaw)) * 0.35, turn)));
        pitch += clamp((wantPitch - pitch) * 0.3, now < evadeUntil || phase == Phase.LAND ? 10 : 5);

        double sin = Math.sin(Math.toRadians(pitch)), top = cfg("speed", 1.45) * pacey, cap = Math.max(1.7, top + 0.2), floor = 0.5;   // sin > 0 = nose down
        if (with) { top = keep; cap = Math.max(0.9, keep + 0.25); }                // as fast as the one it flies with
        if (beat) { top = Math.min(top, cfg("patrol-speed", 0.95) * pacey); cap = top + 0.12; }
        if (strike.on() && phase == Phase.CRUISE && !strike.slow()) { top = strike.top; cap = top + 0.1; }
        if (vulture && ring != null && Math.hypot(at.getX() - ring.getX(), at.getZ() - ring.getZ()) < ringR + 25) { top = Math.min(top, Math.max(0.95, pace + 0.55)); cap = top + 0.1; }   // in no hurry - unless the ones below are
        if (boosting) speed += (top - speed) * 0.13;
        else speed += (strike.on() && phase == Phase.CRUISE ? strike.push : 0) + sin * (sin > 0 ? 0.05 : 0.06) - (with && speed > keep + 0.1 ? 0.03 : 0.006);
        if (phase == Phase.CRUISE && ring == null && !stay && spot != null && flat < 45 && now - airSince > climbTicks) cap = Math.min(cap, 1.05);   // nearly there: no need to race
        if (phase == Phase.LAND) { cap = stoop ? Math.min(cfg("dive-speed", 2.3), 0.45 + at.distance(spot) * 0.06) * stoopPace : Math.min(pitch > 60 ? 0.85 : 1.2, 0.42 + at.distance(spot) * 0.035); floor = 0.4; }   // slows down before it touches the ground
        if (stoop && phase == Phase.LAND) speed += 0.02;                            // tucks its wings in
        if (phase == Phase.LAND && now - evadeUntil < 40) cap = Math.min(cap, 0.7);   // tight in there: slower, so it can turn
        speed = speed > cap ? Math.max(cap, speed - 0.09) : Math.max(floor, speed);
        steer(p);
        if (boosting) trail(p, at);
        smoke(p, at);
    }

    /** Has to come down here, whatever its march or ring wants; they carry on once it's on the ground. */
    private void rest(boolean goOn) {
        Runnable again = goOn ? order : null;
        Location post = orderGoal;
        land();
        resting = true;
        if (again != null) { orderGoal = post; redo = again; redoFor = 20 * 60 * 10; }                // an order to fly far: goes on after a rest / as soon as the world is loaded further on
    }

    private void steer(Player p) {
        Location at = p.getLocation();
        if (beat && curious != null && (!curious.isValid() || curious.getWorld() != at.getWorld() || flat(curious.getLocation(), at) > 70)) curious = null;
        Location w = chase != null && chase.isValid() && chase.getWorld() == at.getWorld() ? chase.getLocation() : vulture && ring != null ? ring : beat && curious != null ? curious.getLocation() : null;
        // like a player it looks into the turn and the flight follows, so it leans over to that side; before it touches the ground it pulls its nose up and brakes
        double rate = Double.isNaN(lastYaw) ? 0 : HeadUtil.wrap((float) (yaw - lastYaw));
        lastYaw = yaw;
        if (Math.abs(rate) > 60) rate = 0;
        boolean thrust = rocket != null && rocket.isValid();
        lean += (clamp(rate * (thrust ? 3.5 : 7.5), thrust ? 24 : 44) - lean) * 0.35;
        boolean brake = phase == Phase.LAND && spot != null && pitch > 0 && at.getY() - spot.getY() < 4.5 && flat(at, spot) < 7;
        flare += ((brake ? -28 - pitch : beat ? (w != null ? 13 : Math.abs(scan) * 0.25) : 0) - flare) * (brake ? 0.3 : 0.08);
        float nose = (float) Math.max(-80, Math.min(88, pitch + flare)), ahead = HeadUtil.wrap((float) (yaw + lean));
        if (now <= aimUntil) { headOn = false; HeadUtil.apply(p, aimYaw, aimPitch, false); }
        else if (w != null) HeadUtil.fly(p, ahead, nose, head(at, w));
        else if (beat) HeadUtil.fly(p, ahead, nose, HeadUtil.wrap((float) (ahead + lookAbout())));
        else { headOn = false; HeadUtil.apply(p, ahead, nose, false); }
        p.setVelocity(dir(yaw, pitch).multiply(speed));
        b.launched(20);
    }

    /** Puts its crosshair exactly there for a moment: a shot, a hit in passing. */
    void aim(float y, float pi, int ticks) { aimYaw = y; aimPitch = pi; aimUntil = now + ticks; }
    private long aimUntil = -1;
    private float aimYaw, aimPitch;

    private double scan, scanTo, scanV;
    private long scanAgain;

    /** On guard: its head goes slowly from side to side, with a good look ahead in between. */
    private double lookAbout() {
        if (now >= scanAgain) {
            scanAgain = now + 30 + rng.nextInt(64);
            scanTo = scanTo != 0 && rng.nextDouble() < 0.45 ? 0 : (rng.nextBoolean() ? 1 : -1) * (16 + rng.nextDouble() * 36);
        }
        scanV += (clamp((scanTo - scan) * 0.12, 3.4) - scanV) * 0.3;
        scan += scanV;
        return scan;
    }

    /** In formation: goes with its place, and slides back into it if it's off. False = it isn't there yet, so it flies there the normal way. */
    private boolean keepToRail(Player p, Location at) {
        Vector a = rail.at(now), n = rail.at(now + 1);
        if (a == null || n == null) { rail = null; locked = false; return false; }
        Vector step = n.subtract(a), off = a.clone().subtract(at.toVector());
        vx = step.getX(); vz = step.getZ(); pace = Math.hypot(vx, vz);
        seen = null;
        goal = a.toLocation(at.getWorld()); stayY = a.getY();
        double d = off.length(), fast = step.length();
        if (!locked) {
            if (now < lockAgain || d > 6 + speed * 3) return false;
            locked = true;
        }
        double look = 3 + fast * 5;
        if (d > 26 || blocked > 5 || (rail.down() ? wall(at.getWorld()) : (now & 1) == 0 && fast > 0.1 && clear(p, yawOf(step.getX(), step.getZ()), Math.toDegrees(-Math.asin(step.getY() / fast)), look) < look)) { locked = false; lockAgain = now + 30; return false; }
        Vector v = step.add(limit(off.multiply(0.14), 0.45)), is = dir(yaw, pitch).multiply(speed);
        v = is.add(limit(v.subtract(is), 0.17));
        speed = v.length();
        if (speed > 0.08) {
            pitch = Math.toDegrees(-Math.asin(Math.max(-1, Math.min(1, v.getY() / speed))));
            if (Math.hypot(v.getX(), v.getZ()) > 0.06) yaw = yawOf(v.getX(), v.getZ());
        }
        boolean boosting = rocket != null && rocket.isValid();
        if (!boosting && !quiet && now >= rocketAt && (v.getY() > 0.1 || rng.nextDouble() < 0.02)) { fire(p); rocketAt += 30; }
        steer(p);
        if (boosting) trail(p, at);
        smoke(p, at);
        return true;
    }
    private boolean wall(World w) {
        for (int k = 2; k <= 14; k += 4) { Vector q = rail.at(now + k); if (q != null && !w.getBlockAt(q.getBlockX(), (int) Math.floor(q.getY() + 0.2), q.getBlockZ()).isPassable()) return true; }
        return false;
    }

    /** Out of the sky and onto its feet, right here. */
    boolean alight() {
        if (!active() || phase == Phase.DOWN || phase == Phase.SMASH || phase == Phase.PREP || !(b.body() instanceof Player p)) return false;
        plain();
        landing = true; order = null; redo = null; goal = p.getLocation(); chase = null; ring = null; stay = false;
        touchDown(p);
        return true;
    }
    boolean quiet;                              // no rockets while it's in its place

    private static Vector limit(Vector v, double max) { double l = v.length(); return l > max ? v.multiply(max / l) : v; }

    /** A direction close to the wanted one in which it can jump off and dive: nothing in the way, and deep enough. NaN = there's none. */
    private static double ledge(Player p, double want, boolean any) {
        Location at = p.getLocation();
        next:
        for (double dy : new double[]{0, 30, -30, 60, -60, 95, -95, 130, -130, 180}) {
            if (Math.abs(dy) > 100 && !any) break;
            Vector d = dir(want + dy, 0);
            for (double st : new double[]{3.5, 6, 10, 15}) {
                double s = surface(at.getWorld(), at.getX() + d.getX() * st, at.getZ() + d.getZ() * st, at.getY());
                if (Double.isNaN(s) || at.getY() - s < 12) continue next;
            }
            if (clear(p, want + dy, 0, 8) >= 8 && clear(p, want + dy, 30, 18) >= 18) return want + dy;
        }
        return Double.NaN;
    }

    // ------------------------------------------------------------------ coloured smoke
    org.bukkit.Color tint;                      // the colour of a show or a formation (null = its own, if it has one)
    private Vector puffAt;
    static int smokers;                         // how many are trailing smoke this tick and the one before (lots of them: less of it each)
    private static int smokersNow;
    private static long smokeTick;

    private void smoke(Player p, Location at) {
        org.bukkit.Color c = tint != null ? tint : Paint.trail(b.trait(), now);
        if (c == null) { puffAt = null; return; }
        if (smokeTick != now) { smokers = smokeTick == now - 1 ? smokersNow : 0; smokersNow = 0; smokeTick = now; }
        smokersNow++;
        if (smokers > 45 && ((now + b.npc().getId()) & 1) == 0) return;
        Vector v = at.toVector().add(new Vector(0, 0.3, 0)).subtract(dir(yaw, pitch).multiply(0.9));
        double d = puffAt == null ? 99 : puffAt.distance(v), gap = smokers > 45 ? 1.6 : smokers > 20 ? 1.0 : 0.6;
        int n = d > 9 ? 1 : Math.max(1, Math.min(6, (int) Math.round(d / gap)));
        var dust = new Particle.DustOptions(c, (float) cfg("trail-size", 2.4));
        for (int i = 1; i <= n; i++) {
            Vector q = d > 9 ? v : puffAt.clone().add(v.clone().subtract(puffAt).multiply(i / (double) n));
            p.getWorld().spawnParticle(Particle.DUST, q.getX(), q.getY(), q.getZ(), 1, 0.02, 0.02, 0.02, 0, dust, true);
        }
        puffAt = v;
    }

    private final java.util.ArrayDeque<Vector> eyes = new java.util.ArrayDeque<>();
    private boolean headOn;
    private double headYaw, headV, headErr;
    private long headErrAt, glanceUntil;
    private int lag = 5;

    /**
     * Its head keeps track of the enemy it flies after, the way a player keeps an eye on someone: a moment late, a bit off, never
     * further round than a neck goes - and now and then it looks where it's flying.
     */
    private float head(Location at, Location w) {
        if (!headOn) { headOn = true; headYaw = yaw; headV = 0; headErrAt = 0; glanceUntil = 0; eyes.clear(); }
        eyes.addLast(w.toVector());
        while (eyes.size() > lag) eyes.removeFirst();
        if (now >= headErrAt) {
            headErrAt = now + 10 + rng.nextInt(18);
            headErr = Math.max(-14, Math.min(14, rng.nextGaussian() * 7));
            if (now >= glanceUntil && rng.nextDouble() < 0.15) glanceUntil = now + 8 + rng.nextInt(14);
        }
        Vector v = eyes.peekFirst();
        double rel = HeadUtil.wrap((float) (yawOf(v.getX() - at.getX(), v.getZ() - at.getZ()) + headErr - yaw));
        if (now < glanceUntil || Math.abs(rel) > 130) rel = 0;                       // looks ahead (they're behind it: it has to turn round first)
        headV += (clamp(HeadUtil.wrap((float) (yaw + clamp(rel, 65) - headYaw)) * 0.3, 12) - headV) * 0.45;
        headYaw = yaw + clamp(HeadUtil.wrap((float) (headYaw + headV - yaw)), 72);
        return HeadUtil.wrap((float) headYaw);
    }

    private long breakUntil, shakeAt, hunterAt = -1000;
    private double breakSide, breakPitch;
    private ElytraFlight hunter;

    /** An enemy flyer right behind it: a hard turn, a dive or a pull-up to get rid of him. */
    private void shake(Location at) {
        if (now < shakeAt) return;
        shakeAt = now + 8 + rng.nextInt(8);
        if (hunter == null || now - hunterAt > 20 || !hunter.gliding() || !(hunter.b.body() instanceof Player h) || h.getWorld() != at.getWorld()) return;
        Vector to = h.getLocation().toVector().subtract(at.toVector());
        double d = to.length();
        if (d > 26 || d < 0.5 || to.multiply(1 / d).dot(dir(yaw, 0)) > -0.3) return;   // not close, or not behind it
        if (rng.nextDouble() > 0.6) return;
        boolean low = at.getWorld().rayTraceBlocks(at, new Vector(0, -1, 0), 16, FluidCollisionMode.ALWAYS, true) != null;
        breakSide = (rng.nextBoolean() ? 1 : -1) * (0.5 + rng.nextDouble() * 0.5);
        breakPitch = low || rng.nextDouble() < 0.5 ? -18 - rng.nextDouble() * 22 : 20 + rng.nextDouble() * 18;
        breakUntil = now + 14 + rng.nextInt(16);
        shakeAt = breakUntil + 20 + rng.nextInt(50);
    }

    /** Follows a moving enemy, ends a timed patrol, and goes down on enemies it sees while patrolling. */
    private void targets(Player p, Location at) {
        if (now < scanAt) return;
        if (chase != null) {
            scanAt = now + 5;
            if (!chase.isValid() || chase.isDead() || chase.getWorld() != p.getWorld()) {
                strike.stop(); chase = null; stay = false; stayY = Double.NaN;
                if (hunting) { stay = true; stayY = at.getY(); return; }
                Entity next = b.trait().combatOn() && !b.combat().suppressed && phase == Phase.CRUISE && !resting && !landing ? b.combat().foeFor(p, cfg("patrol-attack-range", 60)) : null;
                if (next != null) { log("ELYTRA: that one's down, now " + next.getName()); go(next.getLocation(), next, false, Double.NaN); }
                return;
            }
            Location c = chase.getLocation();
            boolean up = chase instanceof LivingEntity le && le.isGliding();         // it's flying too: stays on its tail until it lands
            track(c);
            if (strike.on()) {
                if (up) strike.stop();
                else { scanAt = now + 1; return; }                                  // its own plan of attack
            }
            if (up && !resting) {
                Combat oc = Combat.of(chase);
                if (oc != null) { ElytraFlight o = oc.brain.flight; if (o.hunter != this || now - o.hunterAt > 20) o.hunter = this; o.hunterAt = now; }
                if (phase == Phase.LAND) set(Phase.CRUISE);
                boolean bow = AirStrike.armed(p.getInventory());
                double back = bow ? 6 : 1;                                           // with a bow a bit behind him, with a sword right up to him
                double land = surface(c.getWorld(), c.getX(), c.getZ(), c.getY());
                stay = true; stayY = Math.min(c.getY() + (bow ? 2 : 0.3), Double.isNaN(land) ? 1e6 : land + 46); spot = null;   // (they'd push each other up into the clouds)
                goal = pace < MOVING ? c : c.clone().subtract(vx / pace * back, 0, vz / pace * back);
            }
            else if (hunting) { chase = null; stay = true; stayY = Math.max(at.getY(), c.getY() + 12); goal = c; }   // he's down: whoever runs the dogfight finds it another one
            else {
                double eta = Math.min(35, flat(at, c) / Math.max(0.6, speed));
                Location there = pace < 0.12 ? c : c.clone().add(vx * eta * 0.8, 0, vz * eta * 0.8);   // they run: goes down where they're going to be
                if (phase == Phase.CRUISE && (stay || goal.distanceSquared(there) > 16)) { stay = false; stayY = Double.NaN; goal = there; spot = null; spotAt = 0; }
                else if (stoop && phase == Phase.LAND && spot != null && flat(spot, there) > 3.5 && at.getY() - spot.getY() > 5) {   // they move: stays on them all the way down
                    Location s = clearGround(there, 1.5, at.getY());
                    if (s != null && Math.abs(s.getY() - c.getY()) <= 5) spot = s;
                }
                else if (phase == Phase.LAND && !resting && spot != null && flat(spot, there) > 9 && at.getY() - spot.getY() > 4 && rounds < 3) { rounds++; set(Phase.CRUISE); goal = there; spot = null; spotAt = 0; }
            }
        } else if (ring != null) {
            if (now >= ringUntil) {
                Location c = ring;
                land();
                goal = new Location(c.getWorld(), c.getX() + (rng.nextDouble() - 0.5) * ringR, c.getY(), c.getZ() + (rng.nextDouble() - 0.5) * ringR);
                return;
            }
            scanAt = now + 20 + rng.nextInt(20);
            if (!ringFight || !b.trait().combatOn() || b.combat().suppressed) return;
            Entity foe = b.combat().foeFor(p, cfg("patrol-attack-range", 60));
            if (foe != null) { log("ELYTRA patrol: going down on " + foe.getName()); ring = null; go(foe.getLocation(), foe, false, Double.NaN); }
        }
    }

    // ------------------------------------------------------------------ rockets
    private void fire(Player p) {
        if (strike.busy()) { rocketAt = Math.max(rocketAt, now + 4); return; }       // its hands are full
        if (Gear.count(p.getInventory(), Material.FIREWORK_ROCKET) <= 1) ElytraGear.refill(p);
        int s = Gear.findSlot(p.getInventory(), Material.FIREWORK_ROCKET);
        if (s < 0) { rocketAt = now + 200; if (phase == Phase.CRUISE && !landing) rest(false); return; }   // out of rockets: glides down
        if (p.getInventory().getItemInMainHand().getType() != Material.FIREWORK_ROCKET) {   // rockets in hand, like a player
            if (heldBefore < 0) heldBefore = p.getInventory().getHeldItemSlot();
            if (Gear.hold(p.getInventory(), s)) s = p.getInventory().getHeldItemSlot();
        }
        ItemStack one = p.getInventory().getItem(s).clone();
        one.setAmount(1);
        try { rocket = p.fireworkBoost(one); } catch (IllegalStateException ex) { rocket = null; }
        if (rocket == null) { rocketAt = now + 10; return; }
        Gear.consume(p.getInventory(), s, 1);
        p.swingMainHand();
        rocketAt = now + 38 + (int) (saver * 24) + rng.nextInt(16);
    }

    /** The rocket's own sparks are only drawn close by; these can be seen from far away as well. */
    private void trail(Player p, Location at) {
        if ((now & 1) != 0 || !NPCLifePlugin.get().getConfig().getBoolean("elytra.particles", true)) return;
        Vector back = dir(yaw, pitch).multiply(-0.6);
        p.getWorld().spawnParticle(Particle.FIREWORK, at.getX() + back.getX(), at.getY() + 0.4 + back.getY(), at.getZ() + back.getZ(), 1, 0.1, 0.1, 0.1, 0.03, null, true);
    }

    // ------------------------------------------------------------------ geometry
    private static double flat(Location a, Location c) { return Math.hypot(a.getX() - c.getX(), a.getZ() - c.getZ()); }
    static double clamp(double v, double m) { return Math.max(-m, Math.min(m, v)); }
    static double yawOf(double dx, double dz) { return Math.toDegrees(Math.atan2(-dx, dz)); }

    private static Vector dir(double yaw, double pitch) {
        double y = Math.toRadians(yaw), q = Math.toRadians(pitch);
        return new Vector(-Math.sin(y) * Math.cos(q), -Math.sin(q), Math.cos(y) * Math.cos(q));
    }

    /** It can fly there: the world is loaded there, and it's inside the world border. */
    private static boolean open(World w, double x, double z) {
        return w.isChunkLoaded((int) Math.floor(x) >> 4, (int) Math.floor(z) >> 4) && w.getWorldBorder().isInside(new Location(w, x, 64, z));
    }

    /** The world isn't loaded far enough in that direction to fly there (nobody is close enough). */
    private static boolean edge(Location at, Location to) {
        double d = flat(at, to), f = Math.min(1, EDGE / Math.max(1, d));
        return !open(at.getWorld(), at.getX() + (to.getX() - at.getX()) * f, at.getZ() + (to.getZ() - at.getZ()) * f);
    }
    private static final double EDGE = 64;

    /** On the ground at the edge of the loaded world with a flight still to go: stays there until someone comes closer. */
    boolean waitsFor(Location to) {
        Entity e = b.body();
        return e != null && !active() && worth(to) && edge(e.getLocation(), to);
    }

    /** How far it's free in that direction (up to max), as wide as its wings and as tall as its body. Unloaded land counts as a wall. */
    private static double clear(Player p, double yaw, double pitch, double max) {
        World w = p.getWorld();
        Vector d = dir(yaw, pitch);
        Location a = p.getLocation();
        for (double st = 8; st <= max; st += 8)
            if (!w.isChunkLoaded((int) Math.floor(a.getX() + d.getX() * st) >> 4, (int) Math.floor(a.getZ() + d.getZ() * st) >> 4)) { max = st - 8; break; }
        double best = max, y = Math.toRadians(yaw), sx = Math.cos(y) * 0.9, sz = Math.sin(y) * 0.9;
        Location mid = a.clone().add(0, 0.4, 0);
        for (Location from : new Location[]{mid, a.clone().add(sx, 0.4, sz), a.clone().add(-sx, 0.4, -sz), a.clone().add(0, 1.2, 0), a.clone().add(0, -0.1, 0)}) {
            if (from != mid && !from.getBlock().isPassable()) continue;             // brushing a wall or a ceiling: that point is inside it, and would make every direction look blocked
            RayTraceResult r = w.rayTraceBlocks(from, d, Math.max(0.5, best), FluidCollisionMode.ALWAYS, true);
            if (r != null) best = Math.min(best, r.getHitPosition().distance(from.toVector()));
        }
        return best;
    }

    /** The best way round an obstacle: up and over if that's free, else the freest side. */
    private static double[] around(Player p, double yaw) {
        double bestS = Double.NEGATIVE_INFINITY, by = yaw, bp = -50;
        for (double pi : new double[]{-35, -58, -5, 25, 50})
            for (double dy : new double[]{0, 35, -35, 75, -75, 120, -120}) {
                double s = clear(p, yaw + dy, pi, 24) - Math.abs(dy) * 0.06 - (pi > 0 ? 3 + pi * 0.08 : 0);
                if (s > bestS) { bestS = s; by = yaw + dy; bp = pi; }
            }
        return new double[]{by, bp};
    }

    private static double clearYaw(Player p, double want) {
        for (double dy : new double[]{0, 40, -40, 80, -80, 130, -130, 180}) if (clear(p, want + dy, -60, 20) >= 20) return want + dy;
        return want;
    }

    /** Top of the land there (treetops, roofs and water included). NaN = void or not loaded. */
    private static double surface(World w, double x, double z, double fromY) {
        int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
        if (!w.isChunkLoaded(bx >> 4, bz >> 4)) return Double.NaN;
        int y = w.getHighestBlockYAt(bx, bz, HeightMap.MOTION_BLOCKING);
        return y < w.getMinHeight() ? Double.NaN : y + 1;
    }

    private double cruiseHeight(World w, Location at, double dx, double dz, double flat) {
        double len = Math.max(0.01, flat), top = Double.NEGATIVE_INFINITY;
        for (double st = 0; st <= Math.min(72, flat + 8); st += 6) {
            double s = surface(w, at.getX() + dx / len * st, at.getZ() + dz / len * st, at.getY());
            if (!Double.isNaN(s)) top = Math.max(top, s);
        }
        double h;
        if (top == Double.NEGATIVE_INFINITY) h = ring != null ? ring.getY() + ringH : Math.max(at.getY(), goal.getY() + 10);   // nothing but void: keeps its height
        else if (ring != null) h = Math.max(top + 6, ring.getY() + ringH * wh * (1 + 0.15 * Math.sin(now / 75.0 + phaseShift * 3)));
        else if (stay && !Double.isNaN(stayY)) h = Math.max(top + 5, stayY);
        else h = top + (stay ? height : Math.min(height, (hop ? 4 : 7) + flat * 0.2)) + Math.sin(now / (weaveTime * 1.9) + phaseShift * 5) * Math.min(3, flat * 0.05);   // a short hop stays lower
        return Math.min(h, w.getMaxHeight() - 8);
    }

    // ------------------------------------------------------------------ landing
    /** Spots other soldiers are about to land on (block -> until when), so a crowd doesn't come down on one block. */
    private static final Map<Long, Long> taken = new HashMap<>();

    /** Picks where to come down near the goal; looks further and further out if there's nothing (a lake, a forest, the void). */
    private void findSpot(Location at) {
        spotAt = now + 15 + rng.nextInt(10);
        if (flat(at, goal) > 150) return;                                          // still a long way off
        if (exact) { spot = goal.clone(); return; }
        spot = clearGround(goal, (chase != null ? 3 : 0) + wider, at.getY());        // next to an enemy, not on its head
        if (spot != null && Math.abs(spot.getY() - goal.getY()) > 5 && offLevel++ < 8) {   // a tower, a wall: its place up there, not on the ground beside it
            Location l = level(goal);
            if (l != null) {
                spot = clearGround(l, 0, at.getY());
                if (spot == null || Math.abs(spot.getY() - goal.getY()) > 5) { spot = null; return; }   // nothing free up there this moment: looks again
            }
        }
        if (spot == null && flat(at, goal) < 60) {
            wider += 9;
            if (wider > 110) { wider = 0; if (landing && now - phaseAt > 20 * 40) { spot = goal.clone(); } }   // really nothing anywhere: down it goes
        }
    }

    /** The nearest ground at the goal's own height (the goal may lie just off the edge of a tower or a wall). Null = there is none near it. */
    private Location level(Location to) {
        double a0 = rng.nextDouble() * Math.PI * 2;
        for (int r = 0; r <= 12; r += 2)
            for (int i = 0, n = r == 0 ? 1 : 8 + r; i < n; i++) {
                double a = a0 + Math.PI * 2 * i / n, x = to.getX() + Math.cos(a) * r, z = to.getZ() + Math.sin(a) * r, s = surface(to.getWorld(), x, z, to.getY());
                if (Math.abs(s - to.getY()) <= 5) return new Location(to.getWorld(), x, s, z);
            }
        return null;
    }

    /** Clear open ground at least minR from there, at about the same height if possible: not water, lava, a treetop, beside a portal, or taken. */
    private Location clearGround(Location to, double minR, double fromY) {
        World w = to.getWorld();
        Location any = null, brink = null;
        long n = now();
        if (taken.size() > 400) taken.values().removeIf(t -> t < n);
        for (int i = 0; i < 26; i++) {
            double r = i == 0 && minR == 0 ? 0 : minR + i * 0.5 + rng.nextDouble() * 2, a = rng.nextDouble() * Math.PI * 2;
            double x = to.getX() + Math.cos(a) * r, z = to.getZ() + Math.sin(a) * r, s = surface(w, x, z, fromY);
            if (Double.isNaN(s)) continue;
            int bx = (int) Math.floor(x), bz = (int) Math.floor(z), y = (int) Math.floor(s + 0.01);
            Long t = taken.get(key(bx, bz));
            if (t != null && t > n) continue;
            if (w.getHighestBlockYAt(bx, bz, HeightMap.MOTION_BLOCKING_NO_LEAVES) + 1 != y) continue;   // a treetop
            Location l = Ground.safe(w, x, z, y, true);
            if (l == null || Math.abs(l.getY() - y) > 1) continue;
            if (Math.abs(l.getY() - to.getY()) <= 5) {
                if (!edgy(l)) { any = l; brink = null; break; }
                if (brink == null) brink = l;                                       // right at the edge of a drop
            } else if (any == null) any = l;                                        // clear, but on a roof / much lower: only if nothing better turns up
        }
        if (brink != null) any = brink;
        if (any != null) taken.put(key(any.getBlockX(), any.getBlockZ()), n + 100);
        return any;
    }

    /** Right at the edge of a drop: someone bumps into it, and down it goes. */
    private static boolean edgy(Location l) {
        for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) if (drop(l, d[0], d[1])) return true;
        return false;
    }

    /** No floor (or wall) within three blocks down, that far to the side. */
    private static boolean drop(Location l, double dx, double dz) {
        World w = l.getWorld();
        int x = (int) Math.floor(l.getX() + dx), z = (int) Math.floor(l.getZ() + dz), y = l.getBlockY();
        if (!w.isChunkLoaded(x >> 4, z >> 4)) return false;
        for (int i = 0; i <= 3; i++) { org.bukkit.block.Block bl = w.getBlockAt(x, y - i, z); if (!bl.isPassable() || bl.isLiquid()) return false; }
        return true;
    }

    private static long key(int x, int z) { return ((long) x << 32) ^ (z & 0xffffffffL); }

    private static boolean deepBelow(Player p) {
        return p.getWorld().rayTraceBlocks(p.getLocation().add(0, 0.1, 0), new Vector(0, -1, 0), 4, FluidCollisionMode.ALWAYS, true) == null;
    }

    private boolean touching(Player p, Location at) {
        if (pitch < -12 && phase != Phase.LAND) return false;                      // climbing
        if (Brain.feetOnBlock(p)) return true;
        return at.getWorld().rayTraceBlocks(at.clone().add(0, 0.1, 0), new Vector(0, -1, 0), 0.75, FluidCollisionMode.NEVER, true) != null;
    }

    /**
     * Touched something. Down in a treetop (nobody can walk down from there), or it only brushed a wall, a roof or a hill on the way
     * to somewhere else: pushes off again. False = this is where it lands.
     */
    private boolean pushOff(Player p, Location at) {
        if (now - pushedAt > 200) pushes = 0;
        if (pushes >= 5) return false;
        boolean leaves = false, onTheWay = false;
        for (double dy : new double[]{0.2, 0.9, 1.6}) if (Tag.LEAVES.isTagged(at.clone().subtract(0, dy, 0).getBlock().getType())) leaves = true;
        if (!landing && !resting) {
            if (phase == Phase.CRUISE) onTheWay = ring != null || stay || flat(at, goal) > 12 || Math.abs(at.getY() - goal.getY()) > 5;
            else onTheWay = flat(at, spot) > (chase != null ? 20 : 14) || Math.abs(at.getY() - spot.getY()) > 5;
        }
        if (!leaves && !onTheWay) return false;
        double out = Double.NaN;
        for (double dy : new double[]{0, 40, -40, 80, -80, 130, -130, 180}) if (clear(p, yaw + dy, -60, 9) >= 9) { out = yaw + dy; break; }
        if (Double.isNaN(out)) return false;                                        // no room to get away
        pushes++;
        pushedAt = now;
        log(leaves ? "ELYTRA in a treetop: off again" : "ELYTRA touched something on the way: off again");
        set(Phase.CRUISE);
        spot = null; spotAt = 0; outbound = false;
        if (leaves) wider += 4;
        speed = 0.7; pitch = -58; yaw = HeadUtil.wrap((float) out);
        climbTicks = 9; airSince = now;                                             // like a fresh take-off, without the jump
        evadeUntil = 0;
        fire(p);
        steer(p);
        return true;
    }

    /** Nothing between it and the spot, so it can go straight down to it. */
    private boolean lineClear(Location at, Location to) {
        Vector v = to.toVector().add(new Vector(0, 0.6, 0)).subtract(at.toVector());
        double len = v.length();
        if (len < 4) return true;
        return at.getWorld().rayTraceBlocks(at, v.multiply(1 / len), len - 1, FluidCollisionMode.NEVER, true) == null;
    }

    private void touchDown(Player p) {
        Location at = p.getLocation();
        dropRocket();
        p.setGliding(false);
        p.setFallDistance(0f);
        Vector on = dir(yaw, 0);
        p.setVelocity(on.clone().multiply(drop(at, on.getX() * 1.3, on.getZ() * 1.3) ? 0 : Math.min(0.25, speed * 0.4)).setY(-0.15));   // a step or two to run it out, but not over an edge
        HeadUtil.apply(p, (float) yaw, 5f, false);
        softFor(60);
        if ((stoop || speed > 0.8) && !p.isInWater()) {                              // came in hard: dust, and it goes down on its knees for a moment
            org.bukkit.block.Block g = at.clone().subtract(0, 0.4, 0).getBlock();
            if (!g.isPassable()) p.getWorld().spawnParticle(Particle.BLOCK, at.getX(), at.getY() + 0.1, at.getZ(), 18, 0.35, 0.05, 0.35, 0.08, g.getBlockData());
            p.getWorld().playSound(at, "entity.player.small_fall", org.bukkit.SoundCategory.PLAYERS, 0.8f, 0.9f + rng.nextFloat() * 0.2f);
            b.duck(5 + rng.nextInt(4));
        }
        chestAt = now + 2 + rng.nextInt(4);
        if (redo == null && !landing && !resting && order != null && orderTries < 3 && (ring != null || spot == null || flat(at, spot) > 9 || Math.abs(at.getY() - spot.getY()) > 5)) {
            redo = order;                                                           // came down by accident: tries again
            redoFor = 20 * 20;
            orderTries++;
        }
        log("ELYTRA landed at " + at(p.getLocation()) + (spot != null ? " (aimed for " + at(spot) + ")" : "") + " after " + (now - airSince) / 20 + " s" + (p.isInWater() ? " IN WATER" : ""));
        set(Phase.DOWN);
    }
}
