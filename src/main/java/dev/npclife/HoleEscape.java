package dev.npclife;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.SoundCategory;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.EnderPearl;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.WindCharge;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.util.Vector;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

/**
 * Gets an NPC out of a hole it can't walk or jump out of - in a fight, marching, surrounding, following, or just wandering.
 * It notices it has been stuck for a moment, checks that it really is boxed in (a small flood-fill of where it could walk),
 * then picks one way out: build out (pillar up), break out (dig a staircase), wind-charge out, or pearl out (pearls last).
 * If one way fails it tries another.
 */
final class HoleEscape {
    enum Mode { NONE, BUILD, DIG, WIND, PEARL }

    private final Brain b;
    private final Random rng = new Random();
    Mode mode = Mode.NONE;
    private final Set<Mode> failed = EnumSet.noneOf(Mode.class);
    private long started, stillSince = -1, nextSample, nextCheck, cooldown, waitUntil;
    private Location samplePos;
    private Vector dir = new Vector(1, 0, 0);
    private int prevSlot = -1, tries, phase;
    private float yawWant, pitchWant;
    private boolean aimOn;
    // build
    private int baseY;
    private boolean jumped;
    private long jumpAt;
    // dig
    private Block digBlock;
    private float digProgress;
    private long nextSwing;
    private int steps, stairFails;
    private Location goalHint;

    HoleEscape(Brain b) { this.b = b; }

    boolean active() { return mode != Mode.NONE; }

    private static double cfg(String k, double d) { return NPCLifePlugin.get().getConfig().getDouble("escape." + k, d); }
    private static boolean cfgB(String k, boolean d) { return NPCLifePlugin.get().getConfig().getBoolean("escape." + k, d); }

    /** Returns true while escaping (the brain and the fight AI stand aside). */
    boolean tick(Player p, long now, Location goal, boolean wantsToMove) {
        if (mode != Mode.NONE) return run(p, now, goal);
        if (!cfgB("enabled", true)) return false;
        if (now >= nextSample) {
            nextSample = now + 10;
            Location l = p.getLocation();
            boolean moved = samplePos == null || samplePos.getWorld() != l.getWorld()
                    || Math.hypot(l.getX() - samplePos.getX(), l.getZ() - samplePos.getZ()) > 0.6 || Math.abs(l.getY() - samplePos.getY()) > 0.9;
            samplePos = l;
            if (moved || !wantsToMove) stillSince = -1;
            else if (stillSince < 0) stillSince = now;
        }
        if (stillSince < 0 || now - stillSince < cfg("stuck-seconds", 2) * 20 || now < cooldown || now < nextCheck) return false;
        nextCheck = now + 20;
        if (!b.grounded() || p.isInWater() || !trapped(p.getLocation())) return false;
        failed.clear();
        tries = 0;
        begin(p, now, goal);
        return mode != Mode.NONE;
    }

    void abort(Player p) { if (mode != Mode.NONE) finish(p, false); }

    // ------------------------------------------------------------------ is it really boxed in?
    /** Flood-fills where a player could walk/jump/drop from here. Boxed in = can't get 5 blocks away. */
    static boolean trapped(Location l) {
        World w = l.getWorld();
        int sx = l.getBlockX(), sy = l.getBlockY(), sz = l.getBlockZ();
        if (!stand(w, sx, sy, sz)) return false;
        ArrayDeque<int[]> q = new ArrayDeque<>();
        Set<Long> seen = new HashSet<>();
        q.add(new int[]{sx, sy, sz});
        seen.add(key(sx, sy, sz));
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        while (!q.isEmpty()) {
            if (seen.size() > 500) return false;                                 // a big space: not a hole
            int[] c = q.poll();
            if (Math.abs(c[0] - sx) >= 5 || Math.abs(c[2] - sz) >= 5) return false;
            boolean headroom = free(w, c[0], c[1] + 2, c[2]);
            for (int[] d : dirs) {
                int nx = c[0] + d[0], nz = c[2] + d[1];
                if (!w.isChunkLoaded(nx >> 4, nz >> 4)) return false;
                for (int dy : new int[]{1, 0, -1, -2, -3}) {
                    int ny = c[1] + dy;
                    if (dy == 1 && !headroom) continue;
                    if (!stand(w, nx, ny, nz)) continue;
                    if (dy < 0 && !(free(w, nx, c[1], nz) && free(w, nx, c[1] + 1, nz))) continue;
                    long k = key(nx, ny, nz);
                    if (seen.add(k)) q.add(new int[]{nx, ny, nz});
                    break;
                }
            }
        }
        return true;
    }

    private static long key(int x, int y, int z) { return ((long) x & 0x3FFFFFF) << 38 | ((long) z & 0x3FFFFFF) << 12 | (y & 0xFFF); }

    private static boolean free(World w, int x, int y, int z) {
        Block bl = w.getBlockAt(x, y, z);
        return bl.isPassable() && bl.getType() != Material.LAVA && bl.getType() != Material.COBWEB;
    }

    private static boolean stand(World w, int x, int y, int z) {
        Block floor = w.getBlockAt(x, y - 1, z);
        return (floor.getType().isSolid() || floor.getType() == Material.WATER) && free(w, x, y, z) && free(w, x, y + 1, z);
    }

    // ------------------------------------------------------------------ choosing a way out
    private void begin(Player p, long now, Location goal) {
        PlayerInventory inv = p.getInventory();
        Location here = p.getLocation();
        Vector want = goal != null && goal.getWorld() == here.getWorld() ? goal.toVector().subtract(here.toVector()).setY(0) : new Vector(rng.nextDouble() - 0.5, 0, rng.nextDouble() - 0.5);
        if (want.lengthSquared() < 0.01) want = new Vector(1, 0, 0);
        dir = want.normalize();
        goalHint = goal;
        stairFails = 0;
        boolean build = !failed.contains(Mode.BUILD) && blockSlot(inv) >= 0 && free(here.getWorld(), here.getBlockX(), here.getBlockY() + 2, here.getBlockZ());
        boolean dig = !failed.contains(Mode.DIG) && digDir(p) != null;
        boolean wind = !failed.contains(Mode.WIND) && !lavaThere(here, dir) && Gear.findSlot(inv, Material.WIND_CHARGE) >= 0 && p.getCooldown(Material.WIND_CHARGE) <= 0
                && free(here.getWorld(), here.getBlockX(), here.getBlockY() + 2, here.getBlockZ());
        boolean pearl = !failed.contains(Mode.PEARL) && Gear.findSlot(inv, Material.ENDER_PEARL) >= 0 && p.getCooldown(Material.ENDER_PEARL) <= 0;
        List<Mode> pick = new ArrayList<>();
        List<Double> wts = new ArrayList<>();
        if (build) { pick.add(Mode.BUILD); wts.add(cfg("weight-build", 1.0)); }
        if (dig) { pick.add(Mode.DIG); wts.add(cfg("weight-break", 1.0)); }
        if (wind) { pick.add(Mode.WIND); wts.add(cfg("weight-wind", 0.8)); }
        if (pearl && pick.isEmpty()) { pick.add(Mode.PEARL); wts.add(1.0); }      // pearls are the last resort (they conserve them)
        else if (pearl) { pick.add(Mode.PEARL); wts.add(cfg("weight-pearl", 0.15)); }
        if (pick.isEmpty()) { cooldown = now + 100; return; }
        double sum = 0;
        for (double x : wts) sum += x;
        double r = rng.nextDouble() * sum;
        Mode m = pick.get(pick.size() - 1);
        for (int i = 0; i < pick.size(); i++) { r -= wts.get(i); if (r <= 0) { m = pick.get(i); break; } }
        mode = m;
        started = now;
        phase = 0;
        steps = 0;
        jumped = false;
        digBlock = null;
        aimOn = false;
        waitUntil = now + 3 + rng.nextInt(6);                                    // a moment to "realise" it is stuck
        prevSlot = inv.getHeldItemSlot();
        b.combat().log("ESCAPE hole: " + m);
        if (b.navigator().isNavigating()) b.navigator().cancelNavigation();
        b.setManualSprint(false);
        b.setTravelJump(false);
    }

    private void finish(Player p, boolean ok) {
        Mode was = mode;
        mode = Mode.NONE;
        stillSince = -1;
        aimOn = false;
        if (digBlock != null) { damage(digBlock, -1, p); digBlock = null; }
        if (p.isValid() && prevSlot >= 0 && prevSlot <= 8) p.getInventory().setHeldItemSlot(prevSlot);
        prevSlot = -1;
        long now = NPCLifePlugin.get().brains().now();
        if (ok || !p.isValid()) { cooldown = now + 40; return; }
        failed.add(was);
        if (++tries < 4 && trapped(p.getLocation())) { begin(p, now, goalHint); if (mode != Mode.NONE) return; }
        cooldown = now + 200;
    }

    private boolean run(Player p, long now, Location goal) {
        if (!p.isValid() || p.isDead()) { mode = Mode.NONE; return false; }
        if (b.navigator().isNavigating()) b.navigator().cancelNavigation();
        if (aimOn) HeadUtil.apply(p, yawWant, pitchWant, false);
        if (now < waitUntil) return true;
        if (now - started > cfg("give-up-seconds", 20) * 20) { finish(p, false); return true; }
        switch (mode) {
            case BUILD -> build(p, now);
            case DIG -> dig(p, now);
            case WIND -> wind(p, now);
            case PEARL -> pearl(p, now);
            default -> { }
        }
        return mode != Mode.NONE;
    }

    private void look(Vector d) {
        if (d.lengthSquared() < 1e-4) return;
        d = d.clone().normalize();
        yawWant = (float) Math.toDegrees(Math.atan2(-d.getX(), d.getZ()));
        pitchWant = (float) Math.toDegrees(-Math.asin(Math.max(-1, Math.min(1, d.getY()))));
        aimOn = true;
    }

    private void lookAt(Player p, Location at) { look(at.toVector().subtract(p.getEyeLocation().toVector())); }

    private boolean out(Player p) { return b.grounded() && !trapped(p.getLocation()); }

    // ------------------------------------------------------------------ build out: pillar up
    private static int blockSlot(PlayerInventory inv) {
        int s = Gear.placeableSlot(inv);
        return s >= 0 ? s : Gear.findSlot(inv, Gear::solidBlock);
    }

    private void build(Player p, long now) {
        PlayerInventory inv = p.getInventory();
        Location l = p.getLocation();
        World w = l.getWorld();
        if (phase == 0) {
            int s = blockSlot(inv);
            if (s < 0) { finish(p, false); return; }
            Gear.hold(inv, s);
            yawWant = l.getYaw(); pitchWant = 88f; aimOn = true;                  // looks straight down, like a real pillar-up
            phase = 1;
            waitUntil = now + 3;
            return;
        }
        if (!jumped) {
            if (out(p)) { finish(p, true); return; }
            if (steps >= (int) cfg("max-pillar", 14) || blockSlot(inv) < 0) { finish(p, false); return; }
            if (!free(w, l.getBlockX(), l.getBlockY() + 2, l.getBlockZ())) { finish(p, false); return; }   // a ceiling: try another way
            if (!b.grounded()) return;
            baseY = l.getBlockY();
            b.hop();
            jumped = true;
            jumpAt = now;
            return;
        }
        Block feet = w.getBlockAt(l.getBlockX(), baseY, l.getBlockZ());
        if (l.getY() >= baseY + 1.0 && feet.isPassable() && !feet.isLiquid()) {
            if (!Cleanup.spare(feet)) { finish(p, false); return; }                 // a sign or the like: that stays
            int s = blockSlot(inv);
            if (s < 0) { finish(p, false); return; }
            Gear.hold(inv, s);
            ItemStack held = inv.getItemInMainHand();
            if (Gear.isAir(held)) { finish(p, false); return; }
            BlockData old = feet.getBlockData();
            feet.setType(held.getType());
            Gear.consume(inv, inv.getHeldItemSlot(), 1);
            p.swingMainHand();
            w.playSound(feet.getLocation().add(0.5, 0.5, 0.5), feet.getBlockData().getSoundGroup().getPlaceSound(), SoundCategory.BLOCKS, 1f, 0.8f);
            if (cfgB("remove-placed-blocks", true)) {
                long ttl = (long) (Combat.cfg("cleanup-seconds", 60) * 20);
                Cleanup.trackReplace(feet, old, ttl);
            }
            steps++;
            jumped = false;
            waitUntil = now + 2;
            return;
        }
        if (now - jumpAt > 14 && b.grounded()) {                                 // the jump didn't get high enough: once more
            jumped = false;
            if (++phase > 6) finish(p, false);
        }
    }

    // ------------------------------------------------------------------ break out: dig a staircase towards where it wants to go
    private Vector digDir(Player p) {
        Location l = p.getLocation();
        World w = l.getWorld();
        int x = l.getBlockX(), y = l.getBlockY(), z = l.getBlockZ();
        List<int[]> order = new ArrayList<>();
        int[][] card = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        for (int[] c : card) order.add(c);
        order.sort((a2, b2) -> Double.compare(-(b2[0] * dir.getX() + b2[1] * dir.getZ()), -(a2[0] * dir.getX() + a2[1] * dir.getZ())));
        for (int[] c : order) {
            if (!diggable(p, w.getBlockAt(x, y + 2, z))) continue;
            if (!diggable(p, w.getBlockAt(x + c[0], y + 1, z + c[1])) || !diggable(p, w.getBlockAt(x + c[0], y + 2, z + c[1]))) continue;
            if (!footing(w, x + c[0], y, z + c[1])) continue;                       // a sheer drop, or lava down there
            return new Vector(c[0], 0, c[1]);
        }
        return null;
    }

    /** Something to step onto there: a stair, or a floor a few blocks down that isn't lava. */
    private static boolean footing(World w, int x, int y, int z) {
        for (int i = 0; i <= 4; i++) {
            Block f = w.getBlockAt(x, y - i, z);
            if (f.getType() == Material.LAVA || f.getType() == Material.MAGMA_BLOCK) return false;
            if (!f.isPassable() || f.isLiquid()) return true;
        }
        return false;
    }

    /** Lava anywhere along the next few blocks that way? */
    private static boolean lavaThere(Location l, Vector d) {
        World w = l.getWorld();
        for (double s = 1; s <= 8; s += 1) {
            int x = (int) Math.floor(l.getX() + d.getX() * s), z = (int) Math.floor(l.getZ() + d.getZ() * s);
            if (!w.isChunkLoaded(x >> 4, z >> 4)) return true;
            for (int y = l.getBlockY() + 2; y > l.getBlockY() - 12; y--) {
                Block f = w.getBlockAt(x, y, z);
                if (f.getType() == Material.LAVA) return true;
                if (!f.isPassable() || f.isLiquid()) break;
            }
        }
        return false;
    }

    /** It's swimming in lava with no way out nearby: a pearl gets it out, if it has one. False = no pearl, or nowhere to throw it. */
    boolean lavaPearl(Player p, long now, Location goal) {
        if (mode != Mode.NONE || now < lavaAt || Gear.findSlot(p.getInventory(), Material.ENDER_PEARL) < 0 || p.getCooldown(Material.ENDER_PEARL) > 0) return false;
        lavaAt = now + 40;
        Vector want = goal != null && goal.getWorld() == p.getWorld() ? goal.toVector().subtract(p.getLocation().toVector()).setY(0) : new Vector();
        dir = want.lengthSquared() < 0.01 ? new Vector(1, 0, 0).rotateAroundY(rng.nextDouble() * 6.28) : want.normalize();
        if (pearlSpot(p) == null) return false;
        goalHint = goal;
        mode = Mode.PEARL; started = now; phase = 0; tries = 3; aimOn = false; waitUntil = now + 1;
        prevSlot = p.getInventory().getHeldItemSlot();
        lavaAt = now + 110;                                                          // one at a time: a high lob is in the air for a while
        b.combat().log("LAVA: pearls out");
        return true;
    }
    private long lavaAt;

    /** Air, or a block it may break: not bedrock-like, not too slow with its best tool, and no lava/water behind it. */
    private boolean diggable(Player p, Block bl) {
        if (bl.isPassable() && !bl.isLiquid()) return true;
        if (bl.isLiquid()) return false;
        Material m = bl.getType();
        if (m.getHardness() < 0 || m == Material.BEDROCK || m == Material.BARRIER || m.name().contains("COMMAND") || m == Material.END_PORTAL_FRAME
                || m == Material.REINFORCED_DEEPSLATE || !Cleanup.spare(bl)) return false;   // chests, barrels, furnaces, beds, doors ...: hands off
        for (int[] d : new int[][]{{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, 0, 1}, {0, 0, -1}}) {
            Material n = bl.getRelative(d[0], d[1], d[2]).getType();
            if (n == Material.LAVA || n == Material.WATER) return false;
        }
        return breakTicks(p, bl) <= cfg("max-break-ticks", 100);
    }

    private static int toolSlot(PlayerInventory inv, Block bl) {
        Material m = bl.getType();
        String suf = Tag.MINEABLE_PICKAXE.isTagged(m) ? "_PICKAXE" : Tag.MINEABLE_AXE.isTagged(m) ? "_AXE" : Tag.MINEABLE_SHOVEL.isTagged(m) ? "_SHOVEL"
                : Tag.MINEABLE_HOE.isTagged(m) ? "_HOE" : null;
        if (suf == null) return -1;
        String[] tiers = {"NETHERITE", "DIAMOND", "IRON", "STONE", "GOLDEN", "WOODEN"};
        for (String t : tiers) {
            Material tm = Material.matchMaterial(t + suf);
            if (tm == null) continue;
            int s = Gear.findSlot(inv, tm);
            if (s >= 0) return s;
        }
        return -1;
    }

    private static int breakTicks(Player p, Block bl) {
        PlayerInventory inv = p.getInventory();
        int was = inv.getHeldItemSlot();
        int tool = toolSlot(inv, bl);
        float speed;
        if (tool >= 0 && tool <= 8) { inv.setHeldItemSlot(tool); speed = bl.getBreakSpeed(p); inv.setHeldItemSlot(was); }
        else speed = bl.getBreakSpeed(p);
        if (tool > 8) speed = Math.max(speed, bl.getBreakSpeed(p) * 4f);          // a tool deeper in the inventory: rough estimate
        return speed <= 0 ? Integer.MAX_VALUE : (int) Math.ceil(1.0 / speed);
    }

    private void damage(Block bl, float progress, Player src) {
        for (Player v : bl.getWorld().getPlayers()) {
            if (v.getLocation().distanceSquared(bl.getLocation()) > 64 * 64) continue;
            try { v.sendBlockDamage(bl.getLocation(), Math.max(0f, progress), src); } catch (Throwable ignored) { /* older API */ }
        }
    }

    private void dig(Player p, long now) {
        Location l = p.getLocation();
        World w = l.getWorld();
        if (phase == 0) {                                                        // pick the side to dig towards
            Vector d = digDir(p);
            if (d == null) { finish(p, false); return; }
            dir = d;
            phase = 1;
        }
        if (phase == 2) {                                                        // stepping up onto the next stair
            if (now - jumpAt < 3) return;
            Vector v = p.getVelocity();
            v.setX(dir.getX() * 0.22); v.setZ(dir.getZ() * 0.22);
            p.setVelocity(v);
            if (b.grounded() && now - jumpAt > 5) {
                steps++;
                if (out(p)) { finish(p, true); return; }
                if (steps >= (int) cfg("max-dig-steps", 10)) { finish(p, false); return; }
                phase = 0;
                waitUntil = now + 2 + rng.nextInt(3);
            } else if (now - jumpAt > 25) { phase = 0; if (++stairFails > 6) finish(p, false); }
            return;
        }
        int x = l.getBlockX(), y = l.getBlockY(), z = l.getBlockZ();
        int dx = dir.getBlockX(), dz = dir.getBlockZ();
        Block[] need = {w.getBlockAt(x, y + 2, z), w.getBlockAt(x + dx, y + 1, z + dz), w.getBlockAt(x + dx, y + 2, z + dz)};
        Block next = null;
        for (Block bl : need) if (!bl.isPassable()) { next = bl; break; }
        if (next == null) {                                                      // the way up is open: jump onto the stair
            if (!b.grounded()) return;
            Block floor = w.getBlockAt(x + dx, y, z + dz);
            if (!footing(w, x + dx, y, z + dz)) { failed.add(Mode.DIG); finish(p, false); return; }
            if (!floor.getType().isSolid()) {                                   // no step to stand on: walk/drop instead
                Vector v = p.getVelocity();
                v.setX(dx * 0.22); v.setZ(dz * 0.22);
                p.setVelocity(v);
                jumpAt = now; phase = 2;
                return;
            }
            look(new Vector(dx, 0.1, dz));
            b.hop();
            jumpAt = now;
            phase = 2;
            return;
        }
        if (!diggable(p, next)) { failed.add(Mode.DIG); finish(p, false); return; }
        PlayerInventory inv = p.getInventory();
        if (digBlock == null || !digBlock.equals(next)) {
            digBlock = next;
            digProgress = 0;
            int tool = toolSlot(inv, next);
            if (tool >= 0) Gear.hold(inv, tool);
        }
        lookAt(p, next.getLocation().add(0.5, 0.5, 0.5));
        float speed = next.getBreakSpeed(p);
        if (speed <= 0) { finish(p, false); return; }
        digProgress += speed;
        if (now >= nextSwing) { p.swingMainHand(); nextSwing = now + 4; }
        damage(next, Math.min(0.99f, digProgress), p);
        if (digProgress < 1f) return;
        BlockData old = next.getBlockData();
        w.spawnParticle(Particle.BLOCK, next.getLocation().add(0.5, 0.5, 0.5), 30, 0.3, 0.3, 0.3, old);
        w.playSound(next.getLocation().add(0.5, 0.5, 0.5), old.getSoundGroup().getBreakSound(), SoundCategory.BLOCKS, 1f, 0.8f);
        damage(next, -1, p);
        next.setType(Material.AIR);
        if (cfgB("restore-broken-blocks", true)) Cleanup.trackReplace(next, old, (long) (cfg("restore-seconds", 120) * 20));
        digBlock = null;
        waitUntil = now + 1 + rng.nextInt(2);
    }

    // ------------------------------------------------------------------ wind-charge out
    private void wind(Player p, long now) {
        switch (phase) {
            case 0 -> {                                                          // jump first: the charge goes off under the feet in the air
                if (!b.grounded()) return;
                yawWant = p.getLocation().getYaw(); pitchWant = 85f; aimOn = true;
                int s = Gear.findSlot(p.getInventory(), Material.WIND_CHARGE);
                if (s < 0) { finish(p, false); return; }
                Gear.hold(p.getInventory(), s);
                b.hop();
                jumpAt = now;
                phase = 1;
            }
            case 1 -> {
                if (now - jumpAt < 2) return;
                b.launched(80);
                p.launchProjectile(WindCharge.class, new Vector(0, -1.5, 0));
                throwSound(p, "entity.wind_charge.throw");
                Gear.consume(p.getInventory(), p.getInventory().getHeldItemSlot(), 1);
                p.setCooldown(Material.WIND_CHARGE, 10);
                p.swingMainHand();
                jumpAt = now;
                phase = 2;
            }
            case 2 -> {                                                          // in the air: drift over the rim towards where it wants to go
                if (now - jumpAt > 4 && now - jumpAt < 20) {
                    Vector v = p.getVelocity();
                    v.setX(v.getX() + (dir.getX() * 0.3 - v.getX()) * 0.3);
                    v.setZ(v.getZ() + (dir.getZ() * 0.3 - v.getZ()) * 0.3);
                    p.setVelocity(v);
                    look(dir.clone().setY(0));
                }
                if (now - jumpAt > 8 && b.grounded()) {
                    if (!trapped(p.getLocation())) finish(p, true);
                    else if (++steps < 2 && Gear.findSlot(p.getInventory(), Material.WIND_CHARGE) >= 0) { phase = 0; waitUntil = now + 10; }
                    else finish(p, false);
                } else if (now - jumpAt > 60) finish(p, !trapped(p.getLocation()));
            }
            default -> { }
        }
    }

    // ------------------------------------------------------------------ pearl out (last resort)
    private Location pearlSpot(Player p) {
        Location here = p.getLocation();
        for (int k = 0; k < 18; k++) {
            Vector d = dir.clone().rotateAroundY((k % 2 == 0 ? 1 : -1) * (k / 2) * 0.38);
            double dist = 6 + rng.nextInt(9) + (k > 9 ? rng.nextInt(6) : 0);
            Location spot = Ground.safe(here.getWorld(), here.getX() + d.getX() * dist, here.getZ() + d.getZ() * dist, here.getBlockY() + 4, true);
            if (spot == null || !level(spot) || trapped(spot)) continue;
            if (Ballistics.pearl(here.getWorld(), p.getEyeLocation().toVector(), spot) != null) return spot;
        }
        return null;
    }

    /** Not right at an edge. */
    private static boolean level(Location l) {
        for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
            Location n = Ground.standable(l.getWorld(), l.getX() + d[0], l.getZ() + d[1], l.getBlockY());
            if (n == null || Math.abs(n.getY() - l.getY()) > 1.1) return false;
        }
        return true;
    }

    private Location pearlTarget;

    private void pearl(Player p, long now) {
        if (phase == 0) {
            pearlTarget = pearlSpot(p);
            int s = Gear.findSlot(p.getInventory(), Material.ENDER_PEARL);
            if (pearlTarget == null || s < 0) { finish(p, false); return; }
            Gear.hold(p.getInventory(), s);
            Vector d = Ballistics.pearl(p.getWorld(), p.getEyeLocation().toVector(), pearlTarget);
            if (d == null) { finish(p, false); return; }
            look(d);
            phase = 1;
            waitUntil = now + 6 + rng.nextInt(4);                                // turns towards the throw first
            return;
        }
        if (phase == 1) {
            Vector d = Ballistics.pearl(p.getWorld(), p.getEyeLocation().toVector(), pearlTarget);
            if (d == null) { finish(p, false); return; }
            look(d);
            p.launchProjectile(EnderPearl.class, d.normalize().multiply(1.5));
            throwSound(p, "entity.ender_pearl.throw");
            Gear.consume(p.getInventory(), p.getInventory().getHeldItemSlot(), 1);
            p.setCooldown(Material.ENDER_PEARL, 20);
            p.swingMainHand();
            jumpAt = now;
            phase = 2;
            return;
        }
        if (now - jumpAt > 10 && !trapped(p.getLocation())) finish(p, true);
        else if (now - jumpAt > 50) finish(p, false);
    }

    private void throwSound(Entity p, String key) {
        p.getWorld().playSound(p.getLocation(), key, SoundCategory.PLAYERS, 0.5f, 0.4f / (rng.nextFloat() * 0.4f + 0.8f));
    }
}
