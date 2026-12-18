package dev.npclife;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;

/**
 * In a real body of water (a river, a lake, any pool of 4x4 or more) the first thing an NPC does is get out:
 * it picks the nearest bit of dry land, swims there at the surface and climbs out. No fighting, no shield on the way.
 * Small puddles and 1-2 block water don't count.
 */
final class WaterEscape {
    private final Brain b;
    private long nextCheck, nextPick, started;
    private boolean active;
    private Location shore;

    WaterEscape(Brain b) { this.b = b; }

    boolean active() { return active; }

    /** Returns true while swimming out (the fight AI and the rest stand aside). */
    boolean tick(Player p, long now) {
        if (!NPCLifePlugin.get().getConfig().getBoolean("water-escape", true)) return false;
        if (!p.isInWater() && !(active && inWaterish(p))) { stop(); return false; }
        if (!active) {
            if (now < nextCheck) return false;
            nextCheck = now + 10;
            if (!bigWater(p.getLocation())) return false;
            active = true;
            started = now;
            nextPick = 0;
            b.combat().log("WATER: in a big body of water - getting out first");
            if (b.combat().shieldUp) b.combat().lowerShield();
        }
        if (now - started > 20 * 40) { stop(); nextCheck = now + 200; return false; }        // couldn't get out: give up for a while
        if (now >= nextPick || shore == null) { shore = findShore(p.getLocation()); nextPick = now + 20; }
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

    /** The closest dry spot to stand on (solid ground, not water, room for a player), within 24 blocks. */
    private static Location findShore(Location from) {
        World w = from.getWorld();
        int fx = from.getBlockX(), fy = from.getBlockY(), fz = from.getBlockZ();
        Location best = null;
        double bestD = Double.MAX_VALUE;
        for (int r = 1; r <= 24; r++) {
            for (int dx = -r; dx <= r; dx++)
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                    int x = fx + dx, z = fz + dz;
                    if (!w.isChunkLoaded(x >> 4, z >> 4)) continue;
                    for (int y = fy + 3; y >= fy - 3; y--) {
                        Block floor = w.getBlockAt(x, y - 1, z), feet = w.getBlockAt(x, y, z), head = w.getBlockAt(x, y + 1, z);
                        if (!floor.getType().isSolid() || feet.isLiquid() || head.isLiquid() || !feet.isPassable() || !head.isPassable()) continue;
                        if (floor.getType() == Material.MAGMA_BLOCK || floor.getType() == Material.CACTUS || Ground.portal(feet.getType())) continue;
                        double d = Math.hypot(dx, dz) + Math.abs(y - fy) * 0.7;
                        if (d < bestD) { bestD = d; best = new Location(w, x + 0.5, y, z + 0.5); }
                        break;
                    }
                }
            if (best != null && r >= bestD) break;                                           // nothing closer can come further out
        }
        return best;
    }
}
