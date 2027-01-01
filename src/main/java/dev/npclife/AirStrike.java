package dev.npclife;

import org.bukkit.FluidCollisionMode;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

import java.util.List;
import java.util.Random;

/**
 * How an elytra soldier goes for someone on the ground. Plainly down beside them - or low and fast past them with sword or spear and up
 * again for another run, out of the sky with a mace, or round and round above them with the bow. In the air it also shoots at, and
 * hits, whoever it's chasing up there.
 */
final class AirStrike {
    static final List<String> STYLES = List.of("mix", "land", "pass", "mace", "bow");

    private enum Way { NONE, PASS, MACE, BOW }
    private enum Step { SETUP, RUN, OUT }

    private final ElytraFlight f;
    private final Brain b;
    private final Random rng;

    private Way way = Way.NONE;
    private Step step = Step.SETUP;
    private int left, failed;                   // runs / arrows still to go; runs that came to nothing
    private long since, begun, checkAt, outFor;
    private double bearing, dist, up, side, outYaw;   // where the next run starts: that way from them, that far out, that high up
    private boolean hit, lance;
    private double fall;                        // how far it has come down with the mace
    private long drawAt = -1, drawFor, nextShot, aimAt, meleeAt;
    private Vector shot;

    /** What it wants right now: where to point, how fast, how hard to turn, a rocket. */
    double yaw, pitch, top = 1.45, turn = 6, push;
    boolean rocket;

    AirStrike(ElytraFlight f, Brain b) { this.f = f; this.b = b; this.rng = f.rng; }

    boolean on() { return way != Way.NONE; }
    /** Right on top of them: what's in the way is checked here, not by the normal flying. */
    boolean running() { return step == Step.RUN && (way == Way.PASS || way == Way.MACE); }
    /** Nothing special at the moment: normal speed, normal rockets. */
    boolean slow() { return step == Step.SETUP || way == Way.BOW; }
    boolean lancing() { return lance; }
    /** Something else than rockets in its hands. */
    boolean busy() { return drawAt >= 0 || running(); }

    // ------------------------------------------------------------------ which way
    /** Makes a plan for this attack. False = the plain way. */
    boolean begin(Entity foe, boolean quick) { return begin(foe, quick, false); }

    /** must = not the plain way, whatever it takes. */
    boolean begin(Entity foe, boolean quick, boolean must) {
        stop();
        if (!(b.body() instanceof Player p) || foe == null || up(foe) || !open(foe.getLocation())) return false;
        PlayerInventory inv = p.getInventory();
        boolean blade = Weapons.bestSlot(inv, Weapons.Kind.SWORD) >= 0 || Weapons.bestSlot(inv, Weapons.Kind.AXE) >= 0, spear = Weapons.bestSlot(inv, Weapons.Kind.SPEAR) >= 0,
                mace = Gear.findSlot(inv, Material.MACE) >= 0, bow = armed(inv);
        double land = 1, pass = spear ? 1.6 : blade ? 0.55 : 0, drop = mace ? 2 : 0, shoot = bow ? 0.5 : 0;
        if (must) land = 0;
        if (quick) { pass *= 0.5; shoot *= 0.4; }                                   // a quick hop in the middle of a fight
        switch (b.trait().airStyle()) {                                             // told to do it one way: always that way, if it has what it takes
            case "land" -> { if (!must) return false; }
            case "pass" -> { if (pass > 0) land = drop = shoot = 0; }
            case "mace" -> { if (drop > 0) land = pass = shoot = 0; }
            case "bow" -> { if (shoot > 0) land = pass = drop = 0; }
            default -> { }
        }
        if (pass + drop + shoot <= 0) return false;
        double r = rng.nextDouble() * (land + pass + drop + shoot) - land;
        if (r < 0) return false;
        start(r < pass ? Way.PASS : r < pass + drop ? Way.MACE : Way.BOW, p.getLocation(), foe.getLocation());
        return on();
    }

    private void start(Way w, Location at, Location t) {
        way = w; step = Step.SETUP; failed = 0;
        begun = since = f.now = NPCLifePlugin.get().brains().now();
        checkAt = f.now + 2;
        left = w == Way.PASS ? 1 + rng.nextInt(3) : w == Way.BOW ? 3 + rng.nextInt(4) : 1;
        up = w == Way.MACE ? 24 + rng.nextDouble() * 10 : w == Way.BOW ? 11 + rng.nextDouble() * 7 : 12 + rng.nextDouble() * 7;
        dist = w == Way.BOW ? 15 + rng.nextDouble() * 9 : 28 + rng.nextDouble() * 12;
        nextShot = f.now + 30 + rng.nextInt(30);
        if (w == Way.PASS && !place(at, t)) { way = Way.NONE; return; }
        f.goal = t.clone(); f.stay = true; f.stayY = t.getY() + up;
        f.log("ELYTRA attack: " + w + (left > 1 ? " x" + left : ""));
    }

    void stop() {
        if (lance) lower();
        if (drawAt >= 0) letGo();
        if (way == Way.BOW) f.orbit(null, 0, 0);
        way = Way.NONE; step = Step.SETUP; push = 0; rocket = false;
    }

    /** Done with that: down beside them, and on foot from there. */
    private void finish() {
        stop();
        f.comeDown();
        yaw = f.yaw; pitch = f.pitch;
    }

    static boolean up(Entity e) { return e instanceof LivingEntity le && le.isGliding(); }

    /** Open sky over them (no roof, no treetop)? */
    static boolean open(Location t) {
        World w = t.getWorld();
        int x = t.getBlockX(), z = t.getBlockZ();
        return w.isChunkLoaded(x >> 4, z >> 4) && !ElytraFlight.roofed(t) && w.getHighestBlockYAt(x, z, HeightMap.MOTION_BLOCKING) <= t.getY() + 1.5;
    }

    private static boolean free(World w, Vector a, Vector c) {
        Vector v = c.clone().subtract(a);
        double len = v.length();
        return len < 1 || w.rayTraceBlocks(a.toLocation(w), v.multiply(1 / len), len, FluidCollisionMode.ALWAYS, true) == null;
    }

    /** Nothing between it and them (chest height). */
    private static boolean free(Location at, Location t) { return free(at.getWorld(), at.toVector().add(new Vector(0, 0.3, 0)), t.toVector().add(new Vector(0, 1.25, 0))); }

    /** Picks the side to come from: the way in is free, and the way out behind them as well. The closer to where it is now the better. */
    private boolean place(Location at, Location t) {
        World w = t.getWorld();
        double now = Math.atan2(at.getZ() - t.getZ(), at.getX() - t.getX()), flip = rng.nextBoolean() ? 1 : -1;
        Vector c = t.toVector().add(new Vector(0, 1.25, 0));
        for (double d : new double[]{0, 0.5, -0.5, 1.05, -1.05, 1.7, -1.7, 2.4, -2.4, Math.PI}) {
            double a = now + d * flip + (rng.nextDouble() - 0.5) * 0.3, x = Math.cos(a), z = Math.sin(a);
            if (!w.isChunkLoaded((int) Math.floor(t.getX() + x * dist) >> 4, (int) Math.floor(t.getZ() + z * dist) >> 4)) continue;
            if (!free(w, c, t.toVector().add(new Vector(x * dist * 0.9, up * 0.9, z * dist * 0.9))) || !free(w, c, t.toVector().add(new Vector(-x * 20, 9, -z * 20)))) continue;
            bearing = a;
            return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ every tick
    /** yaw / pitch come in as the normal flying would have them (towards f.goal, at f.stayY). */
    void steer(Player p, Location at, double wantYaw, double wantPitch) {
        yaw = wantYaw; pitch = wantPitch; turn = 6; top = 1.45; push = 0;
        Entity foe = f.chase;
        if (foe == null) { stop(); return; }
        Location t = foe.getLocation();
        long now = f.now;
        if (now - begun > 20 * 50 || (now % 20 == 0 && step == Step.SETUP && !open(t))) { finish(); return; }
        if (step == Step.OUT) { out(at, t); return; }
        switch (way) {
            case PASS -> pass(p, at, foe, t);
            case MACE -> mace(p, at, foe, t);
            case BOW -> bow(p, at, foe, t);
            default -> { }
        }
    }

    private static double off(double a, double b) { return Math.abs(HeadUtil.wrap((float) (a - b))); }

    // ------------------------------------------------------------------ low and fast past them
    private void pass(Player p, Location at, Entity foe, Location t) {
        long now = f.now;
        double dx = t.getX() - at.getX(), dz = t.getZ() - at.getZ(), d = Math.hypot(dx, dz), h = at.getY() - t.getY();
        if (step == Step.SETUP) {
            if (now >= checkAt) {
                checkAt = now + 3;
                if (d > 16 && d < 50 && h > 4.5 && h < d * 0.9 && off(ElytraFlight.yawOf(dx, dz), f.yaw) < 50 && free(at, t)) {
                    step = Step.RUN; since = now; hit = false;
                    side = rng.nextBoolean() ? 1 : -1;
                    rocket = f.speed < 1.25;
                    draw(p, rng.nextDouble() < 0.8);
                    return;
                }
                if (now - since > 20 * 9) {                                          // can't get into position
                    since = now;
                    if (++failed > 2 || !place(at, t)) { finish(); return; }
                }
            }
            f.goal = d > 58 ? t.clone() : t.clone().add(Math.cos(bearing) * dist, 0, Math.sin(bearing) * dist);
            f.stayY = t.getY() + up;
            return;
        }
        double eta = Math.min(18, d / Math.max(0.7, f.speed)), px = t.getX() + f.vx() * eta, pz = t.getZ() + f.vz() * eta;   // where they're going to be
        double ox = px - at.getX(), oz = pz - at.getZ(), o = Math.max(0.01, Math.hypot(ox, oz)), wide = lance ? 0.15 : 0.9;
        double tx = ox - oz / o * side * wide, tz = oz + ox / o * side * wide, run = Math.hypot(tx, tz);
        yaw = ElytraFlight.yawOf(tx, tz);
        pitch = Math.max(-14, Math.min(48, Math.toDegrees(Math.atan2(h - 1.2 - Math.max(0, run - 7) * 0.13, Math.max(1.5, run * 0.55)))));   // steep at first, flat at the end
        turn = 9; top = lance ? 1.15 : 1.5;
        if (lance) {
            f.aimAt(p, foe, 1);
            if (!p.isHandRaised()) p.startUsingItem(EquipmentSlot.HAND);
            Nms.moving(p, Combat.dirOf((float) f.yaw, (float) f.pitch).multiply(f.speed));
        } else if (!hit && hit(p, foe)) hit = true;
        boolean past = (ox * -Math.sin(Math.toRadians(f.yaw)) + oz * Math.cos(Math.toRadians(f.yaw))) / o < 0.3 || (hit && d < 2);
        if (past || now - since > 90) { away(p); return; }
        if (now >= checkAt) { checkAt = now + 3; if (d > 4 && !free(at, t)) { failed++; away(p); } }
    }

    /** Pulls up and away from them. */
    private void away(Player p) {
        if (lance) lower();
        step = Step.OUT;
        since = f.now;
        outFor = 16 + rng.nextInt(12);
        outYaw = f.yaw + (rng.nextDouble() - 0.5) * 40;
        rocket = true;
        f.log("ELYTRA pulls up" + (hit ? " (hit them)" : "") + " " + Combat.fmt(f.speed * 20) + " b/s");
    }

    private void out(Location at, Location t) {
        yaw = outYaw; pitch = -36; turn = 6; top = 1.45;
        if (f.now - since < outFor) return;
        since = f.now;
        step = Step.SETUP;
        if (--left <= 0 || failed > 2) { finish(); return; }
        up = 12 + rng.nextDouble() * 7; dist = 28 + rng.nextDouble() * 12;
        if (way == Way.PASS && !place(at, t)) finish();
    }

    // ------------------------------------------------------------------ out of the sky
    private void mace(Player p, Location at, Entity foe, Location t) {
        long now = f.now;
        double h = at.getY() - t.getY();
        if (step == Step.SETUP) {
            double d = Math.hypot(t.getX() - at.getX(), t.getZ() - at.getZ());
            f.goal = t.clone().add(f.vx() * 10, 0, f.vz() * 10);
            f.stayY = t.getY() + up;
            if (d < 15 && h > Math.max(14, d * 1.1) && now >= checkAt) {
                checkAt = now + 3;
                if (free(at, t)) { step = Step.RUN; since = now; f.cutRocket(); draw(p, false); Gear.holdMaterial(p.getInventory(), Material.MACE); f.log("ELYTRA mace dive on " + foe.getName() + " from " + (int) h + " blocks up"); }
            }
            if (now - since > 20 * 16) finish();
            return;
        }
        double eta = Math.min(12, h / Math.max(0.8, f.speed)), ox = t.getX() + f.vx() * eta - at.getX(), oz = t.getZ() + f.vz() * eta - at.getZ(), d = Math.hypot(ox, oz);
        yaw = d < 0.8 ? f.yaw : ElytraFlight.yawOf(ox, oz);
        pitch = Math.min(88, Math.toDegrees(Math.atan2(h - 1, Math.max(0.05, d))));
        turn = 14; top = 2.3; push = 0.035;
        if (h < 6 + f.speed * 2.5 && d < 3.5) { fall = 0; since = now; f.fold(p); return; }   // just above them: wings in, mace up
        if (h < 5 || now - since > 90) { failed++; away(p); return; }
        if (now >= checkAt) { checkAt = now + 3; if (!free(at, t)) { failed++; away(p); } }
    }

    /** Wings folded, straight down on them. False = it's over: hit them, or it's on the ground. */
    boolean smash(Player p) {
        Entity foe = f.chase;
        long n = f.now - since;
        if (n > 50 || (n > 2 && Brain.feetOnBlock(p)) || p.isInWater()) return false;
        if (foe == null || !foe.isValid() || foe.isDead()) return true;              // (too late: it just comes down)
        Location at = p.getLocation(), t = foe.getLocation();
        Vector v = p.getVelocity();
        double h = at.getY() - t.getY(), vy = Math.max(-2.7, Math.min(v.getY(), -0.7) - 0.05), eta = Math.max(1, Math.min(7, h / -vy));
        double ox = t.getX() + f.vx() * eta - at.getX(), oz = t.getZ() + f.vz() * eta - at.getZ();
        p.setVelocity(new Vector(ElytraFlight.clamp(ox / eta, 0.6), vy, ElytraFlight.clamp(oz / eta, 0.6)));
        b.launched(20);
        fall -= vy;
        f.aimAt(p, foe, 0);
        if (near(p, foe) > 3.0) return h > -2;                                       // (fell past them)
        Combat c = b.combat();
        Vector on = Los.attackPoint(p, foe);
        if (on == null) return true;
        look(p, on);
        p.swingMainHand();
        p.setFallDistance((float) (fall + 6));
        b.launched(60);
        c.util.nativeAttack(p, foe);
        c.lastHitTick = f.now;
        f.log("HIT MACE from " + (int) (fall + 6) + " blocks up");
        return false;
    }

    // ------------------------------------------------------------------ arrows from above
    private void bow(Player p, Location at, Entity foe, Location t) {
        f.orbit(t, dist, up);
        if (!shoot(p, at, foe, 60)) { if (drawAt < 0 && !armed(p.getInventory())) finish(); return; }
        if (--left <= 0) {
            if (rng.nextDouble() < 0.35 && armed(p.getInventory())) { left = 2 + rng.nextInt(4); nextShot += 40; }
            else finish();
        }
    }

    static boolean armed(PlayerInventory inv) { return Gear.findSlot(inv, Material.BOW) >= 0 && Gear.count(inv, Weapons::isArrow) > 0; }

    /** Whoever it's after is in the air as well: arrows when they're ahead of it, the sword when it's right behind them. */
    void tail(Player p, Location at, Entity foe) {
        Vector to = foe.getLocation().toVector().subtract(at.toVector());
        double d = to.length();
        if (d < 0.1) return;
        double ahead = to.clone().multiply(1 / d).dot(Combat.dirOf((float) f.yaw, (float) f.pitch));
        if (d < 5 && ahead > 0.2 && f.now >= meleeAt) {
            if (drawAt >= 0) letGo();
            draw(p, false);
            if (hit(p, foe)) meleeAt = f.now + 16 + rng.nextInt(12);
        } else if (drawAt >= 0 || (d > 7 && d < 55 && ahead > 0.55 && armed(p.getInventory()))) shoot(p, at, foe, 60);
    }

    /** Draws the bow and lets go. True when an arrow is away. */
    private boolean shoot(Player p, Location at, Entity foe, double range) {
        long now = f.now;
        PlayerInventory inv = p.getInventory();
        if (drawAt < 0) {
            if (now < nextShot) return false;
            nextShot = now + 8;
            if (at.distance(foe.getLocation()) > range || !armed(inv) || !Los.sees(p, foe)) return false;
            f.keepHand(p);
            Gear.holdMaterial(inv, Material.BOW);
            drawAt = now;
            drawFor = 20 + rng.nextInt(7);
            aimAt = 0;
            shot = null;
            if (!AnimUtil.setUsingHeldItem(b.npc(), true)) AnimUtil.play(p, "START_USE_MAINHAND_ITEM");
            return false;
        }
        long since = now - drawAt;
        if (inv.getItemInMainHand().getType() != Material.BOW) { letGo(); return false; }
        if (since >= drawFor - 3) {
            if (now >= aimAt || shot == null) {
                aimAt = now + 3;
                CombatProfile pr = b.combat().prof;
                double skill = pr == null ? 0.5 : pr.skill, d = at.distance(foe.getLocation()), fly = d / 2.6;
                Vector v = foe instanceof LivingEntity ? new Vector(f.vx(), up(foe) ? foe.getVelocity().getY() : 0, f.vz()) : new Vector();
                Vector to = foe.getLocation().toVector().add(new Vector(0, foe.getHeight() * 0.6, 0)).add(v.multiply(fly * (0.45 + 0.55 * skill)));
                shot = Ballistics.solve(p.getEyeLocation().toVector(), to, 3.0, 0.05, 0.99);
                if (shot != null) { double s = (1 - skill) * 0.05 + 0.012; shot.add(new Vector((rng.nextDouble() - 0.5) * s, (rng.nextDouble() - 0.5) * s, (rng.nextDouble() - 0.5) * s)).normalize(); }
            }
            if (shot != null) f.aim((float) ElytraFlight.yawOf(shot.getX(), shot.getZ()), (float) Math.toDegrees(-Math.asin(shot.getY())), 1);
        }
        if (since < drawFor) return false;
        Vector s = shot;
        letGo();
        nextShot = now + 24 + rng.nextInt(34);
        if (s == null || !Los.sees(p, foe)) return false;
        Arrow a = p.launchProjectile(Arrow.class, s.clone().multiply(3.0));
        a.setCritical(true);
        a.setPickupStatus(AbstractArrow.PickupStatus.DISALLOWED);
        p.getWorld().playSound(at, "entity.arrow.shoot", SoundCategory.PLAYERS, 1f, 1.3f + rng.nextFloat() * 0.2f);
        int slot = Gear.findSlot(inv, Weapons::isArrow);
        if (slot >= 0) Gear.consume(inv, slot, 1);
        return true;
    }

    private void letGo() {
        drawAt = -1;
        AnimUtil.setUsingHeldItem(b.npc(), false);
        if (b.body() instanceof Player p) AnimUtil.play(p, "STOP_USE_ITEM");
    }

    // ------------------------------------------------------------------ weapons
    /** Weapon in hand instead of the rockets: the spear if it has one (lowered like a lance), or the sword. */
    private void draw(Player p, boolean spear) {
        PlayerInventory inv = p.getInventory();
        Weapons.Kind k = Weapons.kind(inv.getItemInMainHand());
        int s = Weapons.bestSlot(inv, Weapons.Kind.SPEAR), w = Weapons.bestSlot(inv, Weapons.Kind.SWORD);
        if (w < 0) w = Weapons.bestSlot(inv, Weapons.Kind.AXE);
        boolean sp = s >= 0 && (spear || w < 0);
        f.keepHand(p);
        if (k != (sp ? Weapons.Kind.SPEAR : Weapons.Kind.SWORD)) { int to = sp ? s : w; if (to >= 0) Gear.hold(inv, to); }
        lance = sp && way == Way.PASS;
    }

    private void lower() {
        lance = false;
        if (b.body() instanceof Player p) { if (p.isHandRaised()) p.clearActiveItem(); Nms.moving(p, new Vector()); }
    }

    /** How far its eyes are from the nearest bit of them. */
    private static double near(Player p, Entity foe) {
        Vector e = p.getEyeLocation().toVector();
        BoundingBox bb = foe.getBoundingBox();
        return e.distance(new Vector(Math.max(bb.getMinX(), Math.min(bb.getMaxX(), e.getX())), Math.max(bb.getMinY(), Math.min(bb.getMaxY(), e.getY())), Math.max(bb.getMinZ(), Math.min(bb.getMaxZ(), e.getZ()))));
    }

    private void look(Player p, Vector on) {
        Vector v = on.clone().subtract(p.getEyeLocation().toVector());
        float y = (float) ElytraFlight.yawOf(v.getX(), v.getZ()), pi = (float) Math.toDegrees(-Math.atan2(v.getY(), Math.hypot(v.getX(), v.getZ())));
        f.aim(y, pi, 2);
        p.setRotation(y, pi);
        Combat c = b.combat();
        c.me = p; c.yaw = y; c.pitch = pi;
    }

    /** One hit in passing: in reach, in front of it, nothing in between. Beginners miss now and then. */
    private boolean hit(Player p, Entity foe) {
        Combat c = b.combat();
        Weapons.Kind k = Weapons.kind(p.getInventory().getItemInMainHand());
        if (k == Weapons.Kind.NONE || k == Weapons.Kind.OTHER || k == Weapons.Kind.BOW) return false;
        if (near(p, foe) > Weapons.reach(k, Combat.cfg("reach", 3.0) * b.combat().longArms) - 0.05) return false;
        Vector on = Los.attackPoint(p, foe);
        if (on == null || on.clone().subtract(p.getEyeLocation().toVector()).normalize().dot(Combat.dirOf((float) f.yaw, (float) f.pitch)) < 0.15) return false;
        look(p, on);
        p.swingMainHand();
        double skill = c.prof == null ? 0.5 : c.prof.skill;
        if (rng.nextDouble() < (1 - skill) * 0.4) { f.log("SWING in passing: missed"); return true; }
        c.util.nativeAttack(p, foe);
        c.lastHitTick = f.now;
        f.log("HIT " + k + " in passing at " + Combat.fmt(f.speed * 20) + " b/s");
        return true;
    }
}
