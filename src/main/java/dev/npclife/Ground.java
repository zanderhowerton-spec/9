package dev.npclife;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;

/** Finds a standable spot (solid floor, two free blocks above) in a column. */
final class Ground {
    /** Nether portal, end portal, end gateway. */
    static boolean portal(Material m) { return m == Material.NETHER_PORTAL || m == Material.END_PORTAL || m == Material.END_GATEWAY; }

    /** Any portal block within r blocks sideways (and from 1 below to 2 above). */
    static boolean nearPortal(World w, int x, int y, int z, int r) {
        for (int dx = -r; dx <= r; dx++) for (int dz = -r; dz <= r; dz++) {
            if (!w.isChunkLoaded((x + dx) >> 4, (z + dz) >> 4)) continue;
            for (int dy = -1; dy <= 2; dy++) if (portal(w.getBlockAt(x + dx, y + dy, z + dz).getType())) return true;
        }
        return false;
    }

    static Location standable(World w, double x, double z, int y0) {
        int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
        if (!w.isChunkLoaded(bx >> 4, bz >> 4)) return null;
        int[] order = {0, 1, -1, 2, -2, 3, -3, 4, -4, 5, -5, 6, -6};
        for (int dy : order) {
            int y = y0 + dy;
            if (y < w.getMinHeight() + 1 || y > w.getMaxHeight() - 3) continue;
            Block floor = w.getBlockAt(bx, y - 1, bz), feet = w.getBlockAt(bx, y, bz), head = w.getBlockAt(bx, y + 1, bz);
            if (!floor.getType().isSolid() || floor.getType() == Material.MAGMA_BLOCK || !feet.isPassable() || feet.isLiquid() || !head.isPassable() || head.isLiquid()) continue;
            if (nearPortal(w, bx, y, bz, 2)) return null;                       // never send anyone next to a portal
            return new Location(w, bx + 0.5, y, bz + 0.5);
        }
        return null;
    }

    /** A real spot to stand on as close to there as possible (up to 12 blocks away): at that height, else on the surface. Null if there's none. */
    static Location nearest(World w, double x, double z, int y0) {
        for (int ring = 0; ring <= 12; ring += 2) {
            int n = ring == 0 ? 1 : 8 + ring;
            for (int i = 0; i < n; i++) {
                double a = Math.PI * 2 * i / n, px = x + Math.cos(a) * ring, pz = z + Math.sin(a) * ring;
                Location l = standable(w, px, pz, y0);
                int bx = (int) Math.floor(px), bz = (int) Math.floor(pz);
                if (l == null && !w.hasCeiling() && w.isChunkLoaded(bx >> 4, bz >> 4))
                    l = standable(w, px, pz, w.getHighestBlockYAt(bx, bz, org.bukkit.HeightMap.MOTION_BLOCKING_NO_LEAVES) + 1);
                if (l != null) return l;
            }
        }
        return null;
    }

    /** The same height as before, there or right beside it (a tree may stand on the very spot): ground at most {@code dy} higher or lower. Null = none. */
    static Location around(World w, double x, double z, double y, double dy) {
        for (double r = 0; r <= 3; r += 1.5)
            for (int i = 0, n = r == 0 ? 1 : 6; i < n; i++) {
                double a = Math.PI * 2 * i / n + r;
                Location l = standable(w, x + Math.cos(a) * r, z + Math.sin(a) * r, (int) Math.floor(y));
                if (l != null && Math.abs(l.getY() - y) <= dy) return l;
            }
        return null;
    }

    /** The height of the land there: no treetops, no trunks. NaN = water, lava, the void, or not loaded. */
    static double land(World w, double x, double z) {
        int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
        if (!w.isChunkLoaded(bx >> 4, bz >> 4)) return Double.NaN;
        int y = w.getHighestBlockYAt(bx, bz, org.bukkit.HeightMap.MOTION_BLOCKING_NO_LEAVES);
        Block b = w.getBlockAt(bx, y, bz);
        for (int i = 0; i < 24 && (org.bukkit.Tag.LOGS.isTagged(b.getType()) || org.bukkit.Tag.LEAVES.isTagged(b.getType()) || b.isPassable()) && !b.isLiquid(); i++) b = b.getRelative(0, -1, 0);
        return b.isLiquid() || b.isPassable() ? Double.NaN : b.getY() + 1;
    }

    /** Where someone stands out in the open there, however high or low that is. Null = nowhere (water, a treetop with nothing under it, a roofed world). */
    static Location surface(World w, double x, double z) {
        int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
        if (w.hasCeiling() || !w.isChunkLoaded(bx >> 4, bz >> 4)) return null;
        return standable(w, x, z, w.getHighestBlockYAt(bx, bz, org.bukkit.HeightMap.MOTION_BLOCKING_NO_LEAVES) + 1);
    }

    /** Open water at about that height (nothing to stand on)? */
    static boolean wet(World w, double x, double z, int y0) {
        int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
        if (!w.isChunkLoaded(bx >> 4, bz >> 4)) return false;
        for (int y = y0 + 3; y >= y0 - 5; y--) {
            Block b = w.getBlockAt(bx, y, bz);
            if (b.getType() == Material.WATER) return true;
            if (!b.isPassable()) return false;
        }
        return false;
    }

    /** In a cave, a mine, the Nether. (Treetops overhead don't count.) */
    static boolean underground(Location l) {
        World w = l.getWorld();
        int y = l.getBlockY();
        if (y >= w.getHighestBlockYAt(l.getBlockX(), l.getBlockZ(), org.bukkit.HeightMap.MOTION_BLOCKING_NO_LEAVES) - 5) return false;
        double land = land(w, l.getX(), l.getZ());
        return Double.isNaN(land) || y < land - 6;
    }

    /** Like standable(), but never next to lava/fire, and not deep underground (caves) unless allowCave. */
    static Location safe(World w, double x, double z, int y0, boolean allowCave) {
        Location l = standable(w, x, z, y0);
        if (l == null) return null;
        int bx = l.getBlockX(), by = l.getBlockY(), bz = l.getBlockZ();
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
            if (!w.isChunkLoaded((bx + dx) >> 4, (bz + dz) >> 4)) continue;
            for (int dy = -2; dy <= 1; dy++) {
                Material m = w.getBlockAt(bx + dx, by + dy, bz + dz).getType();
                if (m == Material.LAVA || m == Material.FIRE || m == Material.SOUL_FIRE || m == Material.MAGMA_BLOCK) return null;
            }
        }
        if (!allowCave && underground(l)) return null;
        return l;
    }

    /**
     * A spot for a crowd member: solid floor, a 3x3 footprint that is 3 blocks tall and completely free (at least 2 blocks of air
     * around the NPC, nothing cramped), no water or lava in or under that footprint, and no lava nearby.
     */
    static Location crowdSpot(World w, double x, double z, int y0) {
        Location l = standable(w, x, z, y0);
        if (l == null) return null;
        int bx = l.getBlockX(), by = l.getBlockY(), bz = l.getBlockZ();
        for (int dx = -2; dx <= 2; dx++) for (int dz = -2; dz <= 2; dz++) {
            if (!w.isChunkLoaded((bx + dx) >> 4, (bz + dz) >> 4)) return null;
            boolean inner = Math.abs(dx) <= 1 && Math.abs(dz) <= 1;
            for (int dy = -1; dy <= 3; dy++) {
                Block b = w.getBlockAt(bx + dx, by + dy, bz + dz);
                Material m = b.getType();
                if (m == Material.LAVA || m == Material.FIRE || m == Material.SOUL_FIRE || m == Material.MAGMA_BLOCK) return null;
                if (inner && dy == -1 && b.isLiquid()) return null;                      // water/lava under the footprint
                if (inner && dy >= 0 && dy <= 2 && (!b.isPassable() || b.isLiquid())) return null;   // 3x3x3 of free air around it
            }
        }
        return l;
    }
}
