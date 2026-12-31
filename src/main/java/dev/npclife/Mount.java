package dev.npclife;

import com.destroystokyo.paper.entity.Pathfinder;
import io.papermc.paper.entity.TeleportFlag;
import net.citizensnpcs.api.ai.EntityTarget;
import net.citizensnpcs.api.ai.Navigator;
import net.citizensnpcs.api.ai.NavigatorParameters;
import net.citizensnpcs.api.ai.PathStrategy;
import net.citizensnpcs.api.ai.TargetType;
import net.citizensnpcs.api.ai.event.CancelReason;
import net.citizensnpcs.api.event.DespawnReason;
import net.citizensnpcs.api.npc.NPC;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.SoundCategory;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.AbstractHorse;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.Function;

/**
 * A soldier's horse, and how it rides it. The game leaves a saddled horse with a "player" on it to that player's own client, which an NPC
 * doesn't have, so the horse is ridden from here: gaits, a turning circle, round obstacles, over fences and ditches, through water.
 * While it's in the saddle Brain.navigator() is this horse's, so marches, rings, retreats, fights and strolls all ride by themselves.
 */
final class Mount {
    private final Brain b;
    private final Random rng = new Random();
    final Nav nav = new Nav();
    final MountedFight fight;

    private AbstractHorse horse;
    private boolean inSaddle;
    private boolean down;                       // told to stay on foot; the horse waits
    private boolean lost;                       // its horse was killed: on foot until it's given another
    private boolean died;                       // the soldier itself: it comes back with a new horse
    private double savedHealth = -1;            // the horse's, while it's put away (flying, land not loaded)
    private long now, summonAt, footUntil, calledAt = -1, seatAt;

    // riding
    private double yaw, speed;                  // where it's heading, blocks per tick
    private Location steerTo;
    private double steerSpeed;
    private long steerAt = -10, hurtUntil, airUntil, sideUntil, avoidSince = -1, checkAt, pathAt, pathUntil, glanceAt, apartAt;
    private int side = 1, stuck, pathIdx;
    private double heading, apart, brake = 1;
    private List<Location> path;                // the exact way there, block by block (the game's own pathfinder)
    private List<Location> route;               // a longer way round over the land, roughly (see Route)
    private int routeIdx;
    private long routeUntil;
    private void forget() { path = null; route = null; }
    private long noLandUntil;                   // the land around tells nothing (a cave, walled in)
    private long tightUntil, routeAt;           // among trees and rocks: every step is worked out exactly
    private Location checkPos, parkAt;
    private float parkYaw, glance, glanceNow;
    private long parkUntil = -1;

    Mount(Brain b) { this.b = b; this.fight = new MountedFight(this, b); }

    // ------------------------------------------------------------------ state
    /** Gets about on horseback (it has a horse and isn't told to stay on foot). */
    boolean has() { return b.trait().mountSpec() != null && !lost && !down; }
    boolean riding() { return inSaddle && horse != null; }
    boolean lost() { return lost; }
    boolean down() { return down; }
    AbstractHorse horse() { return horse; }
    Brain rider() { return b; }
    double yaw() { return yaw; }
    double speed() { return speed; }
    /** Flat out, in blocks per tick. No two horses are exactly as fast. */
    double gallop() { MountSpec s = b.trait().mountSpec(); return (s == null ? 10 : s.speed) / 20.0 * (0.94 + Math.floorMod(b.npc().getUniqueId().hashCode(), 1000) / 1000.0 * 0.12); }

    private World world() { Entity e = b.body(); return e == null ? null : e.getWorld(); }
    private static MountManager mounts() { return NPCLifePlugin.get().mounts(); }
    private void log(String s) { b.combat().log(s); }

    // ------------------------------------------------------------------ every tick
    void tick(Player p, long tick) {
        now = tick;
        MountSpec spec = b.trait().mountSpec();
        if (spec == null && horse == null) return;
        if (horse != null && (horse.isDead() || !horse.isValid())) lose();
        boolean was = inSaddle;
        inSaddle = horse != null && horse.equals(p.getVehicle());
        if (was && !inSaddle) thrown(p);
        if (spec == null) { if (horse != null) putAway(false); return; }
        if (b.flight.active()) { putAway(true); summonAt = now + 40 + rng.nextInt(40); return; }   // up in the air: the horse is back once it's landed
        if (horse == null) {
            if (lost || down || now < summonAt || p.isDead() || p.isInWater() || p.isInsideVehicle() || !Brain.feetOnBlock(p) || b.flight.waiting()) return;
            summonAt = now + 40;
            if (b.combat().foeWithin(5)) return;                                     // not in the middle of a melee
            summon(p, spec);
            return;
        }
        if (inSaddle) ride(p);
        else onFoot(p);
    }

    /** Gets (back) on, or calls the horse over. */
    private void onFoot(Player p) {
        if (down || now < footUntil || p.isDead()) { drive(null, 0); return; }
        if (horse.getWorld() != p.getWorld()) { putAway(true); return; }
        double d = horse.getLocation().distance(p.getLocation());
        if (d < 3 && now >= seatAt) {
            seatAt = now + 10;
            if (!p.isInWater() && !b.combat().foeWithin(3.5) && room(p.getLocation()) != null) { seat(p); return; }
        }
        if (calledAt < 0) calledAt = now;
        if (d > 32 || now - calledAt > 20 * 7) {                                  // too far, or it can't get here: it's just there
            Location at = room(p.getLocation());
            calledAt = now;
            if (at != null) { at.setYaw(p.getLocation().getYaw()); horse.teleport(at); speed = 0; forget(); }
            return;
        }
        drive(p.getLocation(), d > 6 ? gallop() * 0.8 : 0.2);
    }

    private void summon(Player p, MountSpec spec) {
        Location at = room(p.getLocation());
        if (at == null) return;                                                  // no room for a horse here (indoors, a cave)
        at.setYaw(p.getLocation().getYaw());
        horse = mounts().spawn(at, spec, this);
        if (horse == null) { summonAt = now + 200; return; }
        if (savedHealth > 0) horse.setHealth(Math.min(savedHealth, horse.getHealth()));
        savedHealth = -1;
        calledAt = -1;
        seat(p);
    }

    private void seat(Player p) {
        if (b.navigator().isNavigating()) b.navigator().cancelNavigation();
        b.setManualSneak(false);
        p.setSprinting(false);
        inSaddle = horse.addPassenger(p);
        yaw = heading = horse.getLocation().getYaw(); speed = 0; forget(); calledAt = -1; checkPos = null; stuck = 0; airUntil = 0;
        nav.stop();
        b.saddled();
    }

    /** It isn't on its horse any more: a spear knocked it off, or it got off. */
    private void thrown(Player p) {
        nav.stop();
        forget();
        lance(false);
        p.setFallDistance(0f);
        if (footUntil < now + 20) footUntil = now + 20 + rng.nextInt(30);
        b.saddled();
    }

    /** Off the horse. away = the horse is put away until it's needed again; otherwise it stands there and waits. */
    void stepOff(boolean away) {
        if (horse == null) return;
        lance(false);
        Entity e = b.body();
        if (e != null && horse.equals(e.getVehicle())) { horse.removePassenger(e); e.setFallDistance(0f); }
        inSaddle = false;
        nav.stop();
        forget();
        footUntil = now + 20 * 12;
        if (away) putAway(true);
        b.saddled();
    }

    private void putAway(boolean keepHealth) {
        if (horse == null) return;
        Entity e = b.body();
        if (e != null && horse.equals(e.getVehicle())) { lance(false); horse.removePassenger(e); e.setFallDistance(0f); }
        savedHealth = keepHealth && horse.isValid() && !horse.isDead() ? horse.getHealth() : -1;
        gone();
        b.saddled();
    }

    private void gone() {
        AbstractHorse h = horse;
        horse = null; inSaddle = false; forget(); speed = 0; airUntil = 0;
        nav.stop();
        if (h == null) return;
        mounts().forget(h);
        if (h.isValid() && !h.isDead()) h.remove();
    }

    private void lose() {
        lance(false);
        boolean killed = horse.isDead();
        savedHealth = -1;
        gone();
        if (killed) { lost = true; log("HORSE killed - on foot now"); }
        else summonAt = now + 40;                                                 // taken away by something else: gets it back
        b.saddled();
    }

    // ------------------------------------------------------------------ orders
    /** New gear for its horse, or another horse altogether. fresh = also if it had lost its horse, or had been told to stay on foot. */
    void update(boolean fresh) {
        if (fresh) { lost = false; down = false; summonAt = 0; footUntil = 0; savedHealth = -1; }
        MountSpec spec = b.trait().mountSpec();
        if (horse == null || !horse.isValid()) return;
        if (spec == null || horse.getType() != spec.entity()) { putAway(false); summonAt = 0; return; }
        spec.dress(horse, fresh);
        mounts().showSaddle(horse);
    }

    void stayDown(boolean v) {
        if (v) { stepOff(false); down = true; } else { down = false; footUntil = 0; summonAt = 0; }
    }

    /** The soldier left the world. */
    void riderGone(DespawnReason why) {
        died = why == DespawnReason.DEATH;
        if (horse == null) return;
        lance(false);
        if (b.body() instanceof Player p && p.isInWorld() && p.isInsideVehicle()) p.leaveVehicle();   // while it's still there (else the server grumbles in the console about each of them)
        if (why == DespawnReason.PENDING_RESPAWN) { inSaddle = false; nav.stop(); forget(); return; }   // back in a moment with a new name or skin: gets straight back on
        if (died && horse.isValid() && !horse.isDead()) {
            AbstractHorse h = horse;
            horse = null; inSaddle = false; forget(); speed = 0;
            nav.stop();
            mounts().stray(h, b.trait().mountSpec());
            return;
        }
        putAway(true);
    }

    void respawned() {
        if (died) { lost = false; died = false; savedHealth = -1; }
        summonAt = 0; calledAt = -1; footUntil = 0; seatAt = 0;
        now = NPCLifePlugin.get().brains().now();
    }

    /** Moves the soldier, horse and all. */
    void teleport(Location to) {
        if (riding() && horse.isValid()) {
            Location at = room(to);
            if (at == null) at = to.clone();
            at.setYaw(to.getYaw());
            if (horse.getWorld() == to.getWorld() && horse.teleport(at, PlayerTeleportEvent.TeleportCause.PLUGIN, TeleportFlag.EntityState.RETAIN_PASSENGERS)) {
                yaw = heading = at.getYaw(); speed = 0; forget(); checkPos = null; stuck = 0; airUntil = 0;
                nav.stop();
                return;
            }
        }
        if (horse != null) { putAway(true); summonAt = 0; footUntil = 0; }
        b.npc().teleport(to, PlayerTeleportEvent.TeleportCause.PLUGIN);
    }

    /** The horse was hit: lets the knock play out. */
    void hurt() { hurtUntil = now + 3; }

    // ------------------------------------------------------------------ riding
    /** The fight says where to ride and how fast, this tick. */
    void steer(Location to, double v) { steerTo = to; steerSpeed = v; steerAt = now; }

    /** Stands on its exact place in a line-up, facing that way. True once it does. */
    boolean park(Location at, float face) {
        parkAt = at; parkYaw = face; parkUntil = now + 6;
        return horse != null && horse.getWorld() == at.getWorld() && flat(horse.getLocation(), at) < 0.5 && Math.abs(HeadUtil.wrap((float) (face - yaw))) < 10;
    }

    private void ride(Player p) {
        p.setFallDistance(0f);
        if (p.isSneaking()) b.setManualSneak(false);
        if (p.isSprinting()) p.setSprinting(false);
        if (horse.isEating()) horse.setEating(false);
        if (steerAt >= now - 1) drive(steerTo, steerSpeed);
        else if (now <= parkUntil && parkAt.getWorld() == horse.getWorld() && flat(horse.getLocation(), parkAt) < 2.5) parked();
        else if (nav.isNavigating()) follow();
        else drive(null, 0);
        if (horse == null || !inSaddle) return;                                  // got off in there
        if (!b.combat().engaged() && !b.looking()) {                              // looks where it rides, with a glance to the side now and then
            if (now >= glanceAt) { glance = glance == 0 && rng.nextDouble() < 0.5 ? (rng.nextFloat() - 0.5f) * 90 : 0; glanceAt = now + (glance == 0 ? 60 + rng.nextInt(160) : 15 + rng.nextInt(30)); }
            glanceNow += (glance - glanceNow) * 0.12f;
            HeadUtil.apply(p, HeadUtil.wrap((float) yaw + glanceNow), 4f, false);
        } else glanceNow = 0;
    }

    /** Rides to where the march, the ring or whatever else wants it. If that place itself moves on, it rides along at the same pace. */
    private void follow() {
        Location at = horse.getLocation(), to = nav.spot(0);
        if (to == null || to.getWorld() != at.getWorld()) { nav.stop(); drive(null, 0); return; }
        double d = flat(at, to), pace = nav.pace(), v;
        boolean moving = pace > 0.04;
        if (!moving && d < Math.max(1.0, nav.params.distanceMargin())) { nav.stop(); drive(null, 0); return; }
        double most = b.manualSprint() || b.travelling() || pace > 0.2 ? gallop() : 0.2158 * Math.max(0.4, nav.params.speedModifier());
        if (!moving) v = Math.max(0.08, 0.06 + d * 0.06);                          // slows down before it stops
        else v = Math.max(0, pace + ((to.getX() - at.getX()) * nav.gx + (to.getZ() - at.getZ()) * nav.gz) / pace * 0.05);
        drive(moving ? nav.spot(14) : to, Math.min(v, most));
    }

    private void parked() {
        Location at = horse.getLocation();
        double dx = parkAt.getX() - at.getX(), dz = parkAt.getZ() - at.getZ(), d = Math.hypot(dx, dz);
        yaw = heading = HeadUtil.wrap((float) (yaw + clamp(HeadUtil.wrap((float) (parkYaw - yaw)) * 0.3, 7)));
        horse.setRotation((float) yaw, 0f);
        speed = 0;
        if (d < 0.12 || !horse.isOnGround() || horse.isRearing()) return;
        double v = Math.min(0.11, d * 0.25);                                      // a step to the side, not a whole turn round
        horse.setVelocity(new Vector(dx / d * v, horse.getVelocity().getY(), dz / d * v));
    }

    /** One tick of riding towards a place (null = comes to a stop). */
    private void drive(Location to, double v) {
        if (horse == null || !horse.isValid()) return;
        Location at = horse.getLocation();
        if (horse.isRearing() || now < hurtUntil) { speed *= 0.85; return; }      // reared up / knocked about: lets it
        boolean wet = horse.isInWater(), air = !horse.isOnGround() && !wet;
        if (air && now < airUntil) { move(speed); return; }                       // over a fence: straight on
        if (airUntil > 0 && !air && now > airUntil - 34) airUntil = 0;             // landed
        if (to == null || to.getWorld() != at.getWorld() || v < 0.01) {
            checkPos = null; stuck = 0; avoidSince = -1;
            java.util.Arrays.fill(trail, null);
            if (to == null) route = null;
            if (speed <= 0.02) { speed = 0; if (wet) move(0); return; }
            speed = Math.max(0, speed - 0.045);
            move(speed);
            return;
        }
        double d = flat(at, to);
        toBottom = to.getY() < at.getY() - 2.5 && d < 20;
        if (!air && !wet && !toBottom && tipping(at)) return;
        Location goal = stage(at, to, d), aim = along(at, goal, goal == to ? d : flat(at, goal));
        double want = now < breakUntil ? breakOut : d < 0.05 ? yaw : yawOf(aim.getX() - at.getX(), aim.getZ() - at.getZ());
        if ((now & 1) == (b.npc().getId() & 1) && !air) {                        // looks ahead every other tick
            double need = Math.min(Math.max(1.5, flat(at, aim)), Math.max(4, speed * 13 + 2.5));
            Ahead a = look(at, want, need);
            if (a.water && !wet && route == null && d > 8 && wayRound(at, to, d)) return;   // water ahead: is there a way round it, or is it shorter to swim?
            if (a.free >= need - 0.5) { heading = want; if (now > sideUntil) avoidSince = -1; }
            else if (a.jump > 0 && Math.abs(HeadUtil.wrap((float) (want - yaw))) < 18 && !wet && !(leaps >= 2 && now < leapAt + 100 && flat(at, leapFrom) < 3)) {   // (jumped at that twice already, for nothing)
                heading = want;
                v = Math.max(v, 0.3);
                if (a.free <= Math.max(speed, 0.2) * 4 + 0.9) { leap(a); return; }
            } else {
                double way = around(at, want, Math.min(need, 7));
                sideUntil = now + 30;
                if (avoidSince < 0) avoidSince = now;
                boolean land = route == null && d > 8 && now > noLandUntil;           // the lie of the land first (the exact way to something far off often ends at the next cliff)
                if (land && (now - avoidSince > 14 || Double.isNaN(way) || Math.abs(HeadUtil.wrap((float) (way - want))) > 60) && wayRound(at, to, d)) return;   // a pond, a gorge, a wall: no small matter
                if (path == null && now >= pathAt && (now - avoidSince > (land ? 60 : route == null ? 25 : 6) || !land && Double.isNaN(way))) findPath(goal);
                if (Double.isNaN(way)) { heading = want; v = Math.min(v, a.free < 1.5 ? 0.06 : 0.14); }   // nowhere to go: feels its way
                else heading = way;
                v = Math.min(v, Math.max(0.16, a.free * 0.09));                       // not into it at full tilt
            }
        }
        if (now >= apartAt) { apartAt = now + 3; keepApart(at); }
        double turn = HeadUtil.wrap((float) (heading + (d > 4 ? apart : 0) - yaw)), ab = Math.abs(turn), sharp = air ? 2 : speed < 0.1 ? 14 : speed < 0.3 ? 10 : 7;
        if (!air && !wet && speed > 0.1) {                                        // rounds a bend, but would run on over a ledge or into a wall: reins it in
            double stand = speed * 5 + 1.3;
            Ahead f = look(at, yaw, stand);
            if (f.free < stand - 0.6 && !(f.jump > 0 && ab < 18)) { speed *= f.hole ? 0.5 : 0.7; sharp = 20; v = Math.min(v, f.free < 1 ? 0.1 : 0.2); }
        }
        yaw = HeadUtil.wrap((float) (yaw + clamp(turn * 0.4, sharp)));
        if (ab > 100) v = Math.min(v, 0.12); else if (ab > 50) v = Math.min(v, 0.24);   // slows down to turn
        if (d > 4) v *= brake;
        if (wet) v = Math.min(v, 0.16);
        double meant = v;
        if (!air && !wet && !toBottom && speed + v > 0 && edge(at)) { speed = 0; v = 0; }   // not over the edge, however slowly: turns round first
        speed += v > speed ? Math.min(v - speed, 0.025) : Math.max(v - speed, -0.05);
        move(speed);
        progress(at, to, d, goal, meant);
    }

    /** Half over an edge already: a step back onto firm ground before anything else. */
    private boolean tipping(Location at) {
        World w = at.getWorld();
        int h = (int) Math.floor(at.getY() + 0.3);
        if (ground(w, at.getBlockX(), at.getBlockZ(), h) >= h - 2) return false;
        double best = 999, bx = 0, bz = 0;
        for (int i = 0; i < 8; i++) {
            double a = Math.toRadians(i * 45), dx = -Math.sin(a), dz = Math.cos(a), off = Math.abs(HeadUtil.wrap((float) (i * 45 - heading)));
            int g = ground(w, (int) Math.floor(at.getX() + dx * 0.9), (int) Math.floor(at.getZ() + dz * 0.9), h);
            if (g >= h - 1 && g <= h + 1 && off < best) { best = off; bx = dx; bz = dz; }
        }
        if (best > 900) return false;                                             // nothing firm anywhere: then down it goes
        speed = 0;
        horse.setVelocity(new Vector(bx * 0.13, horse.getVelocity().getY(), bz * 0.13));
        return true;
    }

    /** Right in front of its hooves it goes a long way down (or there's lava)? */
    private boolean edge(Location at) {
        double r = Math.toRadians(yaw);
        int h = (int) Math.floor(at.getY() + 0.3);
        for (double s = 0.45; s < 1.1 + speed; s += 0.45) {
            int g = ground(at.getWorld(), (int) Math.floor(at.getX() - Math.sin(r) * s), (int) Math.floor(at.getZ() + Math.cos(r) * s), h);
            if (g == HOLE || g == BAD) return true;
            if (g < SPECIAL) return false;
            if (g <= h - 3 && look(at, yaw, s + 0.5).hole) return true;              // it couldn't get out of there again
            h = g;
        }
        return false;
    }

    private void move(double v) {
        double r = Math.toRadians(yaw), y = horse.getVelocity().getY();
        if (horse.isInWater()) {                                                  // swims: head above the water
            boolean deep = horse.getLocation().add(0, 1.0, 0).getBlock().isLiquid();
            y = deep ? Math.max(y, Math.min(0.12, y + 0.06)) : Math.max(y, -0.03);
            double up = v > 0.05 ? bank(-Math.sin(r), Math.cos(r)) : 0;            // scrambles up the bank
            if (up > 0) y = Math.max(y, up > 1.1 ? 0.42 : 0.3);
        }
        horse.setRotation((float) yaw, 0f);
        horse.setVelocity(new Vector(-Math.sin(r) * v, y, Math.cos(r) * v));
    }

    /** Swimming right up against a bank it can get onto: how far up that is. 0 = no bank. */
    private double bank(double fx, double fz) {
        Location at = horse.getLocation();
        int h = (int) Math.floor(at.getY() + 0.3);
        double up = 0;
        for (double o : LINES) {
            int x = (int) Math.floor(at.getX() + fx * 1.15 - fz * o), z = (int) Math.floor(at.getZ() + fz * 1.15 + fx * o);
            int g = ground(at.getWorld(), x, z, h);
            if (g == WALL) g = ground(at.getWorld(), x, z, h + 1);
            if (g > at.getY() + 0.3 && g <= at.getY() + 2.1 && !at.getWorld().getBlockAt(x, g - 1, z).isLiquid()) up = Math.max(up, g - at.getY());
        }
        return up;
    }

    /** Horses side by side: each keeps a little clear of the others, and doesn't run up on the one in front. */
    private void keepApart(Location at) {
        double push = 0, r = Math.toRadians(yaw), fx = -Math.sin(r), fz = Math.cos(r);
        brake = 1;
        for (Mount o : mounts().all()) {
            if (o == this || o.horse == null || o.horse.getWorld() != at.getWorld()) continue;
            Location l = o.horse.getLocation();
            double dx = l.getX() - at.getX(), dz = l.getZ() - at.getZ(), dd = dx * dx + dz * dz;
            if (dd > 9 || dd < 0.0001 || Math.abs(l.getY() - at.getY()) > 2) continue;
            double dist = Math.sqrt(dd), on = dx * fx + dz * fz, right = dx * -fz + dz * fx;   // how far ahead, how far to its right
            if (dist < 2.2) push += (right > 0 ? -1 : 1) * (2.2 - dist) * 14;
            if (on > 0.8 && Math.abs(right) < 0.9 && o.speed < speed + 0.02) brake = Math.min(brake, 0.45 + dist * 0.15);
        }
        apart = clamp(push, 16);
    }

    private int leaps;                          // in a row from the same spot
    private long leapAt;
    private Location leapFrom;

    /** A jump high enough for what's in the way, and fast enough to come down behind it. */
    private void leap(Ahead a) {
        leaps = leapFrom != null && leapFrom.getWorld() == horse.getWorld() && now < leapAt + 100 && flat(horse.getLocation(), leapFrom) < 1.5 ? leaps + 1 : 1;
        leapFrom = horse.getLocation(); leapAt = now;
        double can = most(), up = 0.45;
        int ticks = 0;
        while (up < 1.2) {
            double y = 0, v = up, top = 0;
            ticks = 0;
            do { y += v; v = (v - 0.08) * 0.98; top = Math.max(top, y); ticks++; } while (y > a.land && ticks < 60 || v > 0);
            if (top >= a.jump && a.over / ticks <= Math.max(gallop(), 0.32) || top >= can + 0.4) break;
            up += 0.02;
        }
        double least = Math.min(Math.max(gallop(), 0.32), a.over / Math.max(1, ticks)), r = Math.toRadians(yaw);
        speed = Math.max(speed, least);
        Location at = horse.getLocation();
        int h = (int) Math.floor(at.getY() + 0.3 + a.land), was = h;
        for (double s = a.over + 0.6; s < speed * ticks + 1.2 && speed > least; s += 0.6) {   // at a gallop it flies further than it has to: not into the next hole
            int g = ground(at.getWorld(), (int) Math.floor(at.getX() - Math.sin(r) * s), (int) Math.floor(at.getZ() + Math.cos(r) * s), was);
            if (g >= SPECIAL && g >= h - 3) { was = g; continue; }
            speed = Math.max(least, Math.min(speed, (s - 1.2) / ticks));
            break;
        }
        horse.setVelocity(new Vector(-Math.sin(r) * speed, up, Math.cos(r) * speed));
        horse.getWorld().playSound(horse.getLocation(), "entity.horse.jump", SoundCategory.NEUTRAL, 0.5f, 1f);
        airUntil = now + 40;
        log("HORSE jumps " + Combat.fmt(a.jump) + " high, " + Combat.fmt(a.over) + " far");
    }

    private double breakOut;
    private long breakUntil;

    private double most() { MountSpec s = b.trait().mountSpec(); return s == null ? 1.6 : s.jump; }

    private final List<Location> shun = new ArrayList<>();   // where it hasn't got through lately
    private long shunUntil;
    private final Location[] trail = new Location[5];
    private int trailAt;

    /** Is it getting anywhere? */
    private void progress(Location at, Location to, double d, Location goal, double v) {
        if (now < checkAt) return;
        checkAt = now + 20;
        boolean moved = checkPos == null || checkPos.getWorld() != at.getWorld() || flat(checkPos, at) > 0.8;
        checkPos = at.clone();
        trail[trailAt++ % trail.length] = checkPos;
        Location was = trail[trailAt % trail.length];                              // where it was four seconds ago
        if (was != null && was.getWorld() == at.getWorld() && d > 10 && v > 0.1 && flat(was, at) < 6 && now >= routeAt) {   // to and fro, and gets no further: some other way then
            if (now > shunUntil) shun.clear();
            shunUntil = now + 400;
            if (route != null) shun.add(route.get(Math.min(routeIdx, route.size() - 1)));
            shun.add(at.clone());
            while (shun.size() > 6) shun.remove(0);
            forget();
            wayRound(at, to, d);
        }
        if (moved || v < 0.05 || d < 1.5) { if (moved) stuck = Math.max(0, stuck - 1); return; }
        stuck++;
        side = -side;
        sideUntil = now + 40;
        double st = Math.min(flat(at, goal), 7), on = yawOf(goal.getX() - at.getX(), goal.getZ() - at.getZ());
        tightUntil = now + 100;
        if (stuck == 1 && path != null && look(at, on, st).free >= st - 0.5) { path = null; pathAt = now + 50; return; }   // hangs on something on the way round, and straight on it's clear by now
        if (stuck == 2) {
            path = null;
            if (route == null && d > 8 && wayRound(at, to, d)) return;
            findPath(goal);
            if (path == null) { route = null; wayRound(at, to, d); }
        }
        if (stuck == 4 || stuck == 5) {                                            // backs out to where there's the most room, then tries again
            double most = 0, dir = yaw;
            for (int i = 0; i < 12; i++) { double t = rng.nextInt(8) + i * 30, f = look(at, t, 6).free - Math.abs(HeadUtil.wrap((float) (t - on))) / 90; if (f > most) { most = f; dir = t; } }
            breakOut = dir; breakUntil = now + 22; forget(); pathAt = now + 24;
        }
        if (stuck == 3 && horse.isOnGround() && !look(at, yaw, 3.6).hole) { Ahead a = new Ahead(); a.jump = 1.3; a.over = 3; leap(a); }
        if (stuck >= 6) {                                                       // no way through for a horse: goes on foot, the horse waits here
            stuck = 0;
            log("HORSE can't get through at " + at.getBlockX() + "," + at.getBlockY() + "," + at.getBlockZ() + " (to " + to.getBlockX() + "," + to.getBlockY() + "," + to.getBlockZ() + ", " + (horse.isInWater() ? "in water, " : "") + (path == null ? "no path" : "path of " + path.size()) + ", ahead " + Combat.fmt(look(at, yawOf(to.getX() - at.getX(), to.getZ() - at.getZ()), 6).free) + ") - on foot");
            if (inSaddle) stepOff(false);
        }
    }

    // ------------------------------------------------------------------ what's ahead
    private static final class Ahead {
        double free;                            // that far it's clear
        double jump;                            // > 0: it can jump what's there; this high
        double over;                            // ... and comes down this far on ...
        double land;                            // ... this much higher (or lower)
        boolean hole;                           // a drop, or something nasty
        boolean water;                          // it would have to swim
    }
    private static final int WALL = Integer.MIN_VALUE, HOLE = WALL + 1, BAD = WALL + 2, SPECIAL = WALL + 10;
    private static final double[] LINES = {0, 0.65, -0.65};

    /** How far a horse with its rider can run straight in that direction, and whether it can jump whatever stops it. */
    private Ahead look(Location at, double dir, double max) {
        World w = at.getWorld();
        double r = Math.toRadians(dir), fx = -Math.sin(r), fz = Math.cos(r);
        if (now < tightUntil) return sweep(w, at, fx, fz, max);
        Ahead a = new Ahead();
        a.free = max;
        int h = (int) Math.floor(at.getY() + 0.3), before = h;
        boolean swims = horse.isInWater();                                        // so far: out of the water it gets up a bank one block higher than on land
        double down = -1;                                                        // where it would go down further than it could get up again: it has to lead on from there
        for (double s = 0.9; s <= max + 0.01 || down > 0 && s - down < 5.4; s += 0.9) {
            int next = SPECIAL, stop = 0;
            for (double o : LINES) {
                int x = (int) Math.floor(at.getX() + fx * s - fz * o), z = (int) Math.floor(at.getZ() + fz * s + fx * o), g = ground(w, x, z, h);
                if (g == WALL && swims && ground(w, x, z, h + 1) == h + 2) g = h + 2;
                if (g < SPECIAL) { if (stop == 0 || g == BAD) stop = g; } else next = Math.max(next, g);
            }
            if (stop == 0 && next > h && !headroom(w, at, fx, fz, s, h)) stop = WALL;   // a step up, but twigs right over its back
            if (stop == 0 && down > 0 && s - down < 5.4 && cave(w, at.getX() + fx * s, at.getZ() + fz * s, next)) stop = WALL;
            if (stop == 0) {
                if (next <= h - 3 && down < 0 && !toBottom) { down = s; before = h; }
                if (swims) swims = w.getBlockAt((int) Math.floor(at.getX() + fx * s), next - 1, (int) Math.floor(at.getZ() + fz * s)).isLiquid();
                if (!a.water && s <= max + 0.01) a.water = w.getBlockAt((int) Math.floor(at.getX() + fx * s), next - 1, (int) Math.floor(at.getZ() + fz * s)).isLiquid();
                h = next;
                continue;
            }
            if (down > 0 && s - down < 5.4) { a.free = down - 0.9; a.hole = true; hurdle(w, at, fx, fz, down, before, a); return a; }   // a pit: not in there
            a.free = s - 0.9;
            a.hole = stop != WALL;
            hurdle(w, at, fx, fz, s, h, a);
            return a;
        }
        return a;
    }

    private boolean toBottom;                   // what it rides to lies down there itself

    private static boolean cave(World w, double x, double z, int y) {
        if (w.hasCeiling()) return false;
        double land = Ground.land(w, x, z);
        return !Double.isNaN(land) && y < land - 4;
    }

    /** The same, but exact: pushes its own box along bit by bit, up steps and down again, the way the game will. */
    private Ahead sweep(World w, Location at, double fx, double fz, double max) {
        double half = horse.getWidth() / 2 - 0.01, tall = horse.getHeight() - 0.02, x = at.getX(), y = at.getY() + 0.01, z = at.getZ();
        Ahead a = new Ahead();
        a.free = max;
        for (double t = 0; t < max; t += 0.3) {
            double nx = x + fx * 0.3, nz = z + fz * 0.3, ny = y;
            if (hits(w, nx, y, nz, half, tall)) {
                if (hits(w, x, y + 1, z, half, tall) || hits(w, nx, y + 1, nz, half, tall)) {
                    a.free = t;
                    hurdle(w, at, fx, fz, t + 0.9, (int) Math.floor(y + 0.3), a);
                    return a;
                }
                ny = y + 1;
            }
            double low = ny;
            boolean water = false;
            while (low > y - 4.4 && !water && !hits(w, nx, low - 0.5, nz, half, 0.5)) { low -= 0.5; water = w.getBlockAt((int) Math.floor(nx), (int) Math.floor(low), (int) Math.floor(nz)).isLiquid(); }
            if (!water && low <= y - 4.4 || nasty(w, nx, low, nz, half)) { a.free = t; a.hole = true; return a; }
            if (!hits(w, nx, low - 0.06, nz, half, 0.06)) { if (!hits(w, nx, low - 0.25, nz, half, 0.25)) low -= 0.25; if (!hits(w, nx, low - 0.12, nz, half, 0.12)) low -= 0.12; }
            x = nx; y = low; z = nz;
        }
        return a;
    }
    private static boolean hits(World w, double x, double y, double z, double half, double tall) { return w.hasCollisionsIn(new BoundingBox(x - half, y, z - half, x + half, y + tall, z + half)); }
    private static boolean nasty(World w, double x, double y, double z, double half) {
        for (int i = 0; i < 5; i++) {
            int bx = (int) Math.floor(x + (i == 4 ? 0 : (i & 1) == 0 ? half : -half)), bz = (int) Math.floor(z + (i == 4 ? 0 : (i & 2) == 0 ? half : -half)), by = (int) Math.floor(y + 0.3);
            if (bad(w.getBlockAt(bx, by, bz).getType()) || bad(w.getBlockAt(bx, by + 1, bz).getType())) return true;
            Material under = w.getBlockAt(bx, by - 1, bz).getType();
            if (under == Material.LAVA || under == Material.MAGMA_BLOCK || under == Material.CACTUS || Tag.CAMPFIRES.isTagged(under)) return true;
        }
        return false;
    }

    /** Can it get up that step? Its whole body goes up where its chest touches the block - so there must be room above its back as well. */
    private boolean headroom(World w, Location at, double fx, double fz, double s, int h) {
        double half = horse.getWidth() / 2 - 0.02, tall = horse.getHeight() - 0.05;
        for (double t = Math.max(0, s - 2.1); t <= s; t += 0.2) {
            double x = at.getX() + fx * t, z = at.getZ() + fz * t;
            if (!w.hasCollisionsIn(new BoundingBox(x + fx * 0.2 - half, h + 0.05, z + fz * 0.2 - half, x + fx * 0.2 + half, h + 0.95, z + fz * 0.2 + half))) continue;
            return !w.hasCollisionsIn(new BoundingBox(x - half, h + 1.05, z - half, x + half, h + 1 + tall, z + half));
        }
        return true;
    }

    /** A fence, a hedge, a ledge or a ditch: low and narrow enough to jump, over its whole width? */
    private void hurdle(World w, Location at, double fx, double fz, double s, int h, Ahead a) {
        double can = most(), high = 0, over = 0, land = 0, wide = 0;
        int floor = Integer.MAX_VALUE;
        for (double o : LINES) {
            double top = 0, first = -1;
            boolean landed = false;
            for (double far = s; far <= s + 5.6; far += 0.6) {
                int x = (int) Math.floor(at.getX() + fx * far - fz * o), z = (int) Math.floor(at.getZ() + fz * far + fx * o);
                int g = ground(w, x, z, h);
                if (g >= h - 3) {
                    if (first < 0) { if (far > s + 1.4) { landed = true; break; } continue; }   // this side of it is clear anyway
                    landed = true;
                    floor = Math.min(floor, g);
                    over = Math.max(over, far + 0.9); land = Math.max(land, g - h); wide = Math.max(wide, far - first);
                    break;
                }
                if (first < 0) first = far;
                if (far - first > 4.2) return;
                if (g == BAD) { top = Math.max(top, 0.5); continue; }                 // a strip of lava, a web: over it
                if (can >= 2.1 && g == WALL && ground(w, x, z, h + 1) == h + 2) {      // up onto a ledge
                    landed = true;
                    top = Math.max(top, 2.0); over = Math.max(over, far + 0.9); land = Math.max(land, 2); wide = Math.max(wide, far - first);
                    break;
                }
                double hi = 0;
                for (int k = 0; k <= 4; k++) { Block bl = w.getBlockAt(x, h + k, z); if (!bl.isPassable()) hi = k + (tall(bl.getType()) ? 1.5 : 1); }
                top = Math.max(top, hi);
                if (top > can - 0.05) return;
            }
            if (!landed) return;
            high = Math.max(high, top);
        }
        if (over == 0) return;
        if (floor < Integer.MAX_VALUE && !toBottom)
            for (double far = over; far < over + 2.8; far += 0.7) {                 // and not right into the next hole
                int g = ground(w, (int) Math.floor(at.getX() + fx * far), (int) Math.floor(at.getZ() + fz * far), floor);
                if (g == HOLE || g == BAD || g >= SPECIAL && g <= floor - 3) return;
                if (g < SPECIAL) break;
                floor = g;
            }
        a.jump = Math.max(high + 0.25, wide > 1.9 ? 1.1 : 0.9);
        a.over = over;
        a.land = land;
    }

    private static boolean tall(Material m) { return Tag.FENCES.isTagged(m) || Tag.WALLS.isTagged(m) || Tag.FENCE_GATES.isTagged(m); }

    /** The level its hooves would stand on in that column, coming from level h: one step up to four down. */
    private int ground(World w, int x, int z, int h) {
        if (!w.isChunkLoaded(x >> 4, z >> 4)) return WALL;
        for (int y = h + 1; y >= h - 4; y--) {
            Block f = w.getBlockAt(x, y - 1, z);
            Material m = f.getType();
            if (m.isAir()) continue;
            if (y <= h && bad(m)) return BAD;
            if (f.isLiquid()) { if (y == h + 1) continue; return y; }                  // water: swims
            if (f.isPassable()) continue;
            if (m == Material.MAGMA_BLOCK || m == Material.CACTUS || Tag.CAMPFIRES.isTagged(m)) return BAD;
            if (y == h + 1 && tall(m)) return WALL;
            for (int k = 0; k < head; k++) {
                Block a = w.getBlockAt(x, y + k, z);
                Material am = a.getType();
                if (am.isAir()) continue;
                if (bad(am)) return BAD;
                if (!a.isPassable() && !(k >= 2 && Tag.LEAVES.isTagged(am))) return WALL;   // (twigs at head height: ducks through them)
            }
            if (y < h) for (int k = h; k <= h + 1; k++) if (!w.getBlockAt(x, k, z).isPassable()) return WALL;   // a branch in its way before it's down there
            return y;
        }
        return HOLE;
    }
    private int head = 3;                       // blocks of room it needs, rider included
    void size(MountSpec s) { head = s.kind.equals("camel") ? 4 : 3; }

    private static boolean bad(Material m) {
        return m == Material.LAVA || m == Material.FIRE || m == Material.SOUL_FIRE || m == Material.COBWEB || m == Material.POWDER_SNOW || m == Material.SWEET_BERRY_BUSH
                || m == Material.WITHER_ROSE || Ground.portal(m);
    }

    /** The nearest direction with a free way, keeping to the side it chose. NaN = none. */
    private double around(Location at, double want, double need) {
        if (now > sideUntil) side = rng.nextBoolean() ? 1 : -1;
        for (double off : new double[]{16, 32, 50, 72, 100, 135})
            for (int sg : new int[]{side, -side}) {
                if (sg != side && off < 50 && now <= sideUntil) continue;               // doesn't dither left and right in front of a wall
                if (look(at, want + off * sg, need).free >= need - 0.5) { side = sg; return HeadUtil.wrap((float) (want + off * sg)); }
            }
        return Double.NaN;
    }

    /** Asks the game's own pathfinder for a way round. */
    private void findPath(Location to) {
        pathAt = now + 40 + rng.nextInt(20);
        if (!horse.isOnGround() && !horse.isInWater()) return;
        Pathfinder.PathResult r;
        try { r = horse.getPathfinder().findPath(to); } catch (Throwable ex) { return; }
        if (r == null || r.getPoints().size() < 3) return;
        path = new ArrayList<>();
        double mid = (int) (horse.getWidth() + 1) * 0.5;                          // (the way for something two blocks wide goes along the seams)
        for (Location l : r.getPoints()) path.add(new Location(l.getWorld(), l.getBlockX() + mid, l.getY(), l.getBlockZ() + mid));
        pathIdx = 0;
        pathUntil = now + 160;
    }

    /** Cliffs, a gorge, a pit: looks at the lie of the land for a longer way round. */
    private boolean wayRound(Location at, Location to, double d) {
        if (now < routeAt || d < 5 || !Route.ready(now)) return false;
        if (Ground.underground(at)) { noLandUntil = now + 60; return false; }
        routeAt = now + 60;
        List<Vector> way = Route.plan(at.getWorld(), at.getX(), at.getY(), at.getZ(), to, Route.ALONE, most(), now > shunUntil ? List.of() : shun);
        StringBuilder pts = new StringBuilder();
        if (way != null) for (Vector v : way) pts.append(' ').append(v.getBlockX()).append(',').append(v.getBlockY()).append(',').append(v.getBlockZ());
        log("HORSE looks for a way round from " + at.getBlockX() + "," + at.getBlockY() + "," + at.getBlockZ() + " to " + to.getBlockX() + "," + to.getBlockY() + "," + to.getBlockZ() + ": " + (way == null ? "none" : "via" + pts));
        if (way == null) { noLandUntil = now + 100; return false; }
        path = null;
        route = new ArrayList<>();
        for (Vector v : way) route.add(v.toLocation(at.getWorld()));
        routeIdx = 0;
        routeUntil = now + 300;
        return true;
    }

    /** On a longer way round: the next point of it. Otherwise the goal itself. */
    private Location stage(Location at, Location to, double d) {
        if (route == null) return to;
        double left = flat(route.get(route.size() - 1), to);                       // from the end of it to the goal
        if (now > routeUntil || left > 12 + d * 0.5 && left > d - 4) { forget(); return to; }   // (the goal rides on as well: fine, as long as this still leads nearer to it)
        while (routeIdx < route.size() && (flat(at, route.get(routeIdx)) < 2
                || path == null && (now & 3) == 0 && routeIdx + 1 < route.size() && flat(at, route.get(routeIdx + 1)) < 12 && clear(at, route.get(routeIdx + 1)))) { routeIdx++; path = null; }
        if (routeIdx >= route.size()) { forget(); return to; }
        return route.get(routeIdx);
    }

    /** The point it rides for right now: the next one of its path it can reach in a straight line, or the goal itself. */
    private Location along(Location at, Location to, double d) {
        if (path == null) return to;
        if (now > pathUntil || pathIdx >= path.size() || flat(path.get(path.size() - 1), to) > 12 + d * 0.5) { path = null; return to; }
        while (pathIdx < path.size() && flat(at, path.get(pathIdx)) < 1.7 && (pathIdx == path.size() - 1 || flat(at, path.get(pathIdx)) < 0.7 || clear(at, path.get(pathIdx + 1)))) pathIdx++;
        if (pathIdx >= path.size()) { path = null; return to; }
        if ((now & 3) == 0)
            for (int k = Math.min(path.size() - 1, pathIdx + 6); k > pathIdx; k--) {
                Location q = path.get(k);
                if (flat(at, q) < 12 && clear(at, q)) { pathIdx = k; break; }
            }
        return path.get(pathIdx);
    }

    private boolean clear(Location at, Location q) {
        double d = flat(at, q);
        Ahead a = look(at, yawOf(q.getX() - at.getX(), q.getZ() - at.getZ()), d);
        return a.free >= d - 0.5 && (!a.water || horse.isInWater());               // (no short cut through a pond)
    }

    /** Room for a horse with its rider there, or right next to it. Null = no. */
    static Location room(Location l) {
        World w = l.getWorld();
        for (int i = 0; i < 17; i++) {
            double a = i * Math.PI / 4, r = i == 0 ? 0 : i < 9 ? 1.6 : 3;
            Location g = Ground.standable(w, l.getX() + Math.cos(a) * r, l.getZ() + Math.sin(a) * r, l.getBlockY());
            if (g == null || Math.abs(g.getY() - l.getY()) > 3) continue;
            if (i == 0) { g.setX(l.getX()); g.setZ(l.getZ()); }
            boolean ok = true;
            for (double x : new double[]{-0.7, 0, 0.7}) for (double z : new double[]{-0.7, 0, 0.7}) for (int y = 0; y < 3 && ok; y++) {
                Block bl = w.getBlockAt((int) Math.floor(g.getX() + x), g.getBlockY() + y, (int) Math.floor(g.getZ() + z));
                if (!bl.isPassable() || bl.isLiquid() || bad(bl.getType())) ok = false;
            }
            if (ok) return g;
        }
        return null;
    }

    // ------------------------------------------------------------------ lance
    private boolean lancing;
    boolean lancing() { return lancing; }

    /** Couches a spear for the charge (holding right-click). The game itself works out the damage from how fast the horse is going. */
    void lance(boolean on) {
        if (!(b.body() instanceof Player p)) { lancing = false; return; }
        if (!on && !lancing) return;
        if (on && lancing && p.isHandRaised()) return;
        lancing = on;
        if (on) p.startUsingItem(EquipmentSlot.HAND);
        else if (p.isHandRaised()) p.clearActiveItem();
    }

    // ------------------------------------------------------------------ geometry
    static double flat(Location a, Location c) { return Math.hypot(a.getX() - c.getX(), a.getZ() - c.getZ()); }
    static double yawOf(double dx, double dz) { return Math.toDegrees(Math.atan2(-dx, dz)); }
    static double clamp(double v, double m) { return Math.max(-m, Math.min(m, v)); }

    // ------------------------------------------------------------------ the navigator everything else uses while it rides
    final class Nav implements Navigator {
        final NavigatorParameters params = new NavigatorParameters();
        private Location target;
        private Entity entity;
        private boolean paused;
        private double gx, gz;                                                  // how fast that place itself moves (its place in a column on the march)
        private long setAt;

        void stop() { target = null; entity = null; gx = 0; gz = 0; }
        double pace() { return entity != null ? 0 : Math.hypot(gx, gz); }

        /** Where that place will be in so many ticks. */
        Location spot(int ticks) {
            if (entity != null) return entity.isValid() ? entity.getLocation() : null;
            if (target == null) return null;
            double t = Math.min(24, now - setAt) + ticks;
            return target.clone().add(gx * t, 0, gz * t);
        }

        private void to(Location l, Entity e) {
            long dt = now - setAt;
            if (e != null || l == null || target == null || l.getWorld() != target.getWorld() || dt > 40) { gx = 0; gz = 0; }
            else if (dt > 0) {
                double vx = (l.getX() - target.getX()) / dt, vz = (l.getZ() - target.getZ()) / dt, k = Math.min(0.7, dt * 0.07);
                if (Math.hypot(vx, vz) > 1.2) { gx = 0; gz = 0; }                 // somewhere else altogether
                else { gx += (vx - gx) * k; gz += (vz - gz) * k; }
            }
            if (dt > 0 || target == null) setAt = now;
            target = l == null ? null : l.clone(); entity = e;
            if (path != null && route == null && target != null && flat(path.get(path.size() - 1), target) > 6) path = null;
        }

        @Override public void cancelNavigation() { stop(); }
        @Override public void cancelNavigation(CancelReason r) { stop(); }
        @Override public boolean canNavigateTo(Location l) { return true; }
        @Override public boolean canNavigateTo(Location l, NavigatorParameters p) { return true; }
        @Override public NavigatorParameters getDefaultParameters() { return params; }
        @Override public NavigatorParameters getLocalParameters() { return params; }
        @Override public EntityTarget getEntityTarget() { return null; }
        @Override public NPC getNPC() { return b.npc(); }
        @Override public PathStrategy getPathStrategy() { return null; }
        @Override public Location getTargetAsLocation() { return entity != null && entity.isValid() ? entity.getLocation() : target == null ? null : target.clone(); }
        @Override public TargetType getTargetType() { return entity != null ? TargetType.ENTITY : TargetType.LOCATION; }
        @Override public boolean isNavigating() { return !paused && (target != null || (entity != null && entity.isValid())); }
        @Override public boolean isPaused() { return paused; }
        @Override public void setPaused(boolean v) { paused = v; }
        @Override public void setStraightLineTarget(Entity e, boolean aggressive) { to(null, e); }
        @Override public void setStraightLineTarget(Location l) { to(l, null); }
        @Override public void setTarget(Entity e, boolean aggressive) { to(null, e); }
        @Override public void setTarget(Location l) { to(l, null); }
        @Override public void setTarget(Function<NavigatorParameters, PathStrategy> f) { /* not for horses */ }
        @Override public void setTarget(Iterable<Vector> points) { Vector last = null; for (Vector v : points) last = v; World w = world(); if (last != null && w != null) to(last.toLocation(w), null); }
    }
}
