package dev.npclife;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;

/**
 * In a real body of water (a river, a lake, any pool of 4x4 or more) the first thing an NPC does is get out:
 * it picks the nearest bit of dry land - on its way somewhere, the shore on that side - swims there at the surface and climbs out.
 * No fighting, no shield on the way.
 * Small puddles and 1-2 block water don't count.
 */
final class WaterEscape {
    private final Brain b;
    private long nextCheck, nextPick, started;
    private boolean active;
    private Location shore;

    WaterEscape(Brain b) { this.b = b; }

    boolean active() { return active; }

    private long crossUntil;
    private double closest;

    /** On its way somewhere and a river or a lake is in the way: it's about to get in and swim across (see Walker#wade). */
    void cross(long now) { crossUntil = now + 60; nextCheck = Math.min(nextCheck, now); }

    /** Returns true while swimming out (the fight AI and the rest stand aside). */
    boolean tick(Player p, long now, Location goal) {
        if (!NPCLifePlugin.get().getConfig().getBoolean("water-escape", true)) return false;
        if (!p.isInWater() && !(active && inWaterish(p))) { stop(); return false; }
        if (!active) {
            if (now < nextCheck) return false;
            nextCheck = now + 10;
            if (now >= crossUntil && !bigWater(p.getLocation())) return false;
            active = true;
            started = now;
            closest = Double.MAX_VALUE;
            nextPick = 0;
            b.combat().log("WATER: in a big body of water - getting out first");
            if (b.combat().shieldUp) b.combat().lowerShield();
        }
        if (goal != null && goal.getWorld() == p.getWorld()) {                               // a wide lake: as long as it's getting closer it keeps swimming
            double left = Math.hypot(goal.getX() - p.getLocation().getX(), goal.getZ() - p.getLocation().getZ());
            if (left < closest - 4) { closest = left; started = now; }
        }
        if (now - started > 20 * 40) { stop(); nextCheck = now + 200; return false; }        // couldn't get out: give up for a while
        if (now >= nextPick || shore == null) { shore = findShore(p.getLocation(), goal); nextPick = now + 20; }
        if (shore == null) { stop(); nextCheck = now + 100; return false; }
        if (b.navigator().isNavigating()) b.navigator().cancelNavigation();
        Location here = p.getLocation();
        Vector to = shore.toVector().subtract(here.toVector());
        double flat = Math.hypot(to.getX(), to.getZ());
        Vector dir = flat > 0.01 ? new Vector(to.getX() / flat, 0, to.getZ() / flat) : new Vector(0, 0, 0);
        float yaw = (float) Math.toDegrees(Math.atan2(-dir.getX(), dir.getZ()));
        HeadUtil.apply(p, yaw, 8f, false);                                                   // looks where it's swimming
        Vector v = p.getVelocity();
        double speed = p.isSprinting() ? 0.2 : 0.16;
        if (!p.isSprinting()) p.setSprinting(true);
        v.setX(v.getX() + (dir.getX() * speed - v.getX()) * 0.5);
        v.setZ(v.getZ() + (dir.getZ() * speed - v.getZ()) * 0.5);
        boolean submerged = p.getEyeLocation().getBlock().getType() == Material.WATER;
        if (flat < 1.6 && shore.getY() > here.getY() - 0.2) v.setY(Math.max(v.getY(), 0.42));   // at the edge: climb out
        else if (submerged) v.setY(Math.max(v.getY(), 0.1));                                  // swim up to the surface
        else if (v.getY() < 0) v.setY(0.02);                                                  // stay at the surface
        p.setVelocity(v);
        return true;
    }

    private void stop() {
        if (active) b.combat().log("WATER: out of the water");
        active = false;
        shore = null;
    }

    private static boolean inWaterish(Player p) {
        Material m = p.getLocation().getBlock().getType();
        return m == Material.WATER || p.getLocation().clone().subtract(0, 0.2, 0).getBlock().getType() == Material.WATER;
    }

    /** A pool of water at least 4x4 (16+ water blocks in a 7x7 around it at feet level or just below), or deep water. */
    static boolean bigWater(Location l) {
        World w = l.getWorld();
        int x = l.getBlockX(), y = l.getBlockY(), z = l.getBlockZ(), n = 0;
        for (int dx = -3; dx <= 3; dx++)
            for (int dz = -3; dz <= 3; dz++) {
                if (!w.isChunkLoaded((x + dx) >> 4, (z + dz) >> 4)) continue;
                if (w.getBlockAt(x + dx, y, z + dz).getType() == Material.WATER || w.getBlockAt(x + dx, y - 1, z + dz).getType() == Material.WATER) n++;
            }
        if (n >= 16) return true;
        int depth = 0;
        for (int dy = 0; dy < 4 && w.getBlockAt(x, y - dy, z).getType() == Material.WATER; dy++) depth++;
        return depth >= 3 && n >= 9;
    }

    /**
     * Where to get out: looks round itself for the banks. With somewhere to go it's the one that gets it there soonest: it swims across a
     * river, not back to the bank it came from, and doesn't climb onto every little rock on the way. Null = there's no way out.
     */
    private static Location findShore(Location from, Location goal) {
        World w = from.getWorld();
        int fy = from.getBlockY();
        Location best = null;
        double bestD = Double.MAX_VALUE, gx = 0, gz = 0, gd = 0;
        if (goal != null && goal.getWorld() == w) { gx = goal.getX() - from.getX(); gz = goal.getZ() - from.getZ(); gd = Math.hypot(gx, gz); }
        boolean on = gd > 3;
        double a0 = on ? Math.atan2(gz, gx) : 0;
        for (int i = 0; i < 36; i++) {
            double a = a0 + Math.toRadians(i * 10), cx = Math.cos(a), cz = Math.sin(a);
            for (int s = 1; s <= 24; s++) {
                if (!on && s >= bestD) break;
                int x = (int) Math.floor(from.getX() + cx * s), z = (int) Math.floor(from.getZ() + cz * s);
                if (!w.isChunkLoaded(x >> 4, z >> 4)) break;
                int y = bank(w, x, z, fy);
                if (y == WET) continue;
                if (y == WALL) break;
                double d = s + Math.abs(y - fy) * 0.7;
                if (on) d = d * 1.05 + Math.hypot(goal.getX() - x - 0.5, goal.getZ() - z - 0.5) + wetAhead(w, x, y, z, goal) * 1.7;
                if (d < bestD) { bestD = d; best = new Location(w, x + 0.5, y, z + 0.5); }
                break;
            }
        }
        // no land further on within sight: straight on across the lake, not back to where it came from
        if (on && gd > 12 && (best == null || Math.hypot(goal.getX() - best.getX(), goal.getZ() - best.getZ()) > gd - 4)) {
            boolean open = true;
            for (int s = 2; s <= 20 && open; s += 2) {
                int x = (int) Math.floor(from.getX() + gx / gd * s), z = (int) Math.floor(from.getZ() + gz / gd * s);
                open = w.isChunkLoaded(x >> 4, z >> 4) && bank(w, x, z, fy) == WET;
            }
            if (open) return from.clone().add(gx / gd * 20, -3, gz / gd * 20);
        }
        return best != null ? best : anywhere(w, from, fy);
    }

    private static final int WET = Integer.MIN_VALUE, WALL = Integer.MAX_VALUE;

    /** What's in that column at the height it swims at: more water, a wall it can't climb out over, or a bank (the height it would stand at). */
    private static int bank(World w, int x, int z, int fy) {
        for (int y = fy + 2; y >= fy - 3; y--) {
            Block f = w.getBlockAt(x, y, z);
            Material m = f.getType();
            if (m == Material.WATER) return WET;
            if (m == Material.LAVA) return WALL;
            if (f.isPassable()) continue;
            if (!m.isSolid() || m == Material.MAGMA_BLOCK || m == Material.CACTUS) return WALL;
            Block feet = f.getRelative(0, 1, 0), head = f.getRelative(0, 2, 0);
            return y + 1 <= fy + 2 && feet.isPassable() && !feet.isLiquid() && head.isPassable() && !head.isLiquid() && !Ground.portal(feet.getType()) ? y + 1 : WALL;
        }
        return WET;                                                                     // a drop below the water: it gets there all the same
    }

    /** How much of the next eight blocks towards the goal is water again, seen from that bank? */
    private static int wetAhead(World w, int x, int y, int z, Location goal) {
        double dx = goal.getX() - x, dz = goal.getZ() - z, d = Math.hypot(dx, dz);
        int n = 0;
        for (int s = 1; s <= Math.min(8, d); s++) {
            int px = (int) Math.floor(x + 0.5 + dx / d * s), pz = (int) Math.floor(z + 0.5 + dz / d * s);
            if (!w.isChunkLoaded(px >> 4, pz >> 4)) break;
            for (int py = y + 1; py >= y - 2; py--) {
                Block f = w.getBlockAt(px, py, pz);
                if (f.getType() == Material.WATER) { n++; break; }
                if (!f.isPassable()) break;
            }
        }
        return n;
    }

    /** Steep banks all round: any dry spot near it, however it gets there. */
    private static Location anywhere(World w, Location from, int fy) {
        int fx = from.getBlockX(), fz = from.getBlockZ();
        for (int r = 1; r <= 16; r++)
            for (int dx = -r; dx <= r; dx++)
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r || !w.isChunkLoaded((fx + dx) >> 4, (fz + dz) >> 4)) continue;
                    for (int y = fy + 3; y >= fy - 3; y--) {
                        Block floor = w.getBlockAt(fx + dx, y - 1, fz + dz), feet = floor.getRelative(0, 1, 0), head = floor.getRelative(0, 2, 0);
                        if (!floor.getType().isSolid() || feet.isLiquid() || head.isLiquid() || !feet.isPassable() || !head.isPassable()) continue;
                        if (floor.getType() == Material.MAGMA_BLOCK || floor.getType() == Material.CACTUS || Ground.portal(feet.getType())) continue;
                        return new Location(w, fx + dx + 0.5, y, fz + dz + 0.5);
                    }
                }
        return null;
    }
}
