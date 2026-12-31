package dev.npclife;

import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.PriorityQueue;

/**
 * The way over the land: round pits, gorges, cliffs, houses and lakes, across a river, up a slope where it can be walked. For a column on
 * the march, and for anyone who has got stuck somewhere. Looks at the surface only, two blocks at a time, and only so far ahead - from there
 * on it's planned again on the way.
 */
final class Route {
    /** How far ahead a whole column looks, and how far somebody alone. */
    static final int COLUMN = 80, ALONE = 40;
    private static final float NEW = -9999f, NONE = -9998f;
    private static final double UP = 1.1, DOWN = 3.2;

    private final World w;
    private final int reach, side, x0, z0;                                             // the window, and its corner
    private final float[] height;
    private final boolean[] water;

    private Route(World w, int cx, int cz, int reach) {
        this.w = w; this.reach = reach;
        side = reach * 2 + 9;
        height = new float[side * side];
        water = new boolean[side * side];
        x0 = cx - side / 2; z0 = cz - side / 2;
        java.util.Arrays.fill(height, NEW);
    }

    private record Node(int x, int z, double f) { }

    /**
     * The points to walk along from there to that place, or as far as it can see in that direction. Null = it can't tell (underground, or
     * there's no way over the land): then it's straight on.
     */
    static List<Vector> plan(World w, double fx, double fy, double fz, Location to, int reach) {
        if (w.hasCeiling()) return null;
        long t0 = System.nanoTime();
        try { return look(w, fx, fy, fz, to, reach); }
        finally { busyUntil = NPCLifePlugin.get().brains().now() + Math.min(60, (System.nanoTime() - t0) / 400_000); }   // a hard one (nothing but cliffs) takes a few milliseconds: then nobody plans for a bit
    }

    private static long busyUntil;
    /** Everyone takes turns, so a crowd in front of a gorge doesn't slow the server down. */
    static boolean ready(long now) { return now >= busyUntil; }

    private static List<Vector> look(World w, double fx, double fy, double fz, Location to, int reach) {
        int sx = (int) Math.floor(fx), sz = (int) Math.floor(fz);
        Route r = new Route(w, sx, sz, reach);
        double h0 = r.h(sx, sz);
        if (h0 == NONE || Math.abs(h0 - fy) > 6) {                                      // a tree or a wall right there: starts beside it
            boolean ok = false;
            for (int i = 0; i < 24 && !ok; i++) {
                int x = sx + (int) Math.round(Math.cos(i * 0.8) * (1 + i / 6)), z = sz + (int) Math.round(Math.sin(i * 0.8) * (1 + i / 6));
                if (r.h(x, z) != NONE && Math.abs(r.h(x, z) - fy) <= 6) { sx = x; sz = z; ok = true; }
            }
            if (!ok) return null;
        }
        return r.search(sx, sz, to.getX(), to.getZ());
    }

    private int at(int x, int z) {
        int i = x - x0, j = z - z0;
        return i < 0 || j < 0 || i >= side || j >= side ? -1 : i * side + j;
    }

    /** How high up someone stands there (on water: its surface). NONE = nobody can be there. */
    private float h(int x, int z) {
        int k = at(x, z);
        if (k < 0) return NONE;
        if (height[k] != NEW) return height[k];
        float v = NONE;
        if (w.isChunkLoaded(x >> 4, z >> 4)) {
            int y = w.getHighestBlockYAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES);
            Block b = w.getBlockAt(x, y, z);
            for (int i = 0; i < 24 && !b.isLiquid() && (Tag.LOGS.isTagged(b.getType()) || Tag.LEAVES.isTagged(b.getType()) || b.isPassable()); i++) b = b.getRelative(0, -1, 0);   // under a tree
            Material m = b.getType();
            if (m == Material.WATER) { water[k] = true; v = b.getY() + 0.9f; }
            else if (!b.isLiquid() && !b.isPassable() && m != Material.MAGMA_BLOCK && m != Material.CACTUS && !Tag.CAMPFIRES.isTagged(m)
                    && !Ground.portal(b.getRelative(0, 1, 0).getType()) && b.getRelative(0, 1, 0).getType() != Material.FIRE) v = b.getY() + (float) Math.min(1.5, Math.max(0.1, b.getBoundingBox().getMaxY() - b.getY()));
        }
        return height[k] = v;
    }

    private boolean wet(int x, int z) { int k = at(x, z); return k >= 0 && water[k]; }

    /** One block further on: a step up, or a few down. */
    private boolean step(int ax, int az, int bx, int bz) {
        double a = h(ax, az), b = h(bx, bz);
        if (a == NONE || b == NONE) return false;
        return b - a <= UP + (wet(ax, az) ? 0.3 : 0) && a - b <= (wet(bx, bz) ? 5 : DOWN);
    }

    /** How awkward it is there: next to a drop, a wall or lava. */
    private double rough(int x, int z) {
        double h = h(x, z), n = 0;
        for (int dx = -2; dx <= 2; dx += 2)
            for (int dz = -2; dz <= 2; dz += 2) {
                if (dx == 0 && dz == 0) continue;
                double o = h(x + dx, z + dz);
                if (o == NONE) n += 1; else if (Math.abs(o - h) > 3.5) n += 0.8; else if (Math.abs(o - h) > 2.1) n += 0.2;
            }
        return n;
    }

    /**
     * How close to the goal will do. It may be cut off from the land around it (a tower, a roof, a deep hole): then the foot of it is the
     * place to go to, and there's no point in searching everything for a way up.
     */
    private double near(double tx, double tz) {
        int gx = (int) Math.floor(tx), gz = (int) Math.floor(tz), g = at(gx, gz);
        if (g < 0) return 3;                                                          // too far off to see
        if (h(gx, gz) == NONE) return 5;
        boolean[] seen = new boolean[side * side];
        java.util.ArrayDeque<Integer> q = new java.util.ArrayDeque<>();
        q.add(g); seen[g] = true;
        double far = 0;
        for (int n = 0; !q.isEmpty(); n++) {
            if (n > 60) return 3;                                                     // open land
            int k = q.poll(), cx = x0 + k / side, cz = z0 + k % side;
            far = Math.max(far, Math.hypot(cx - gx, cz - gz));
            for (int dx = -2; dx <= 2; dx += 2)
                for (int dz = -2; dz <= 2; dz += 2) {
                    int bx = cx + dx, bz = cz + dz, j = at(bx, bz);
                    if (j < 0) return 3;
                    if (seen[j] || !step(bx, bz, cx + dx / 2, cz + dz / 2) || !step(cx + dx / 2, cz + dz / 2, cx, cz)) continue;
                    seen[j] = true; q.add(j);
                }
        }
        return far + 5;
    }

    private List<Vector> search(int sx, int sz, double tx, double tz) {
        int size = side * side, most = Math.min(3600, reach * 25);
        double near = near(tx, tz);
        double[] cost = new double[size];
        int[] from = new int[size];
        java.util.Arrays.fill(cost, Double.MAX_VALUE);
        PriorityQueue<Node> open = new PriorityQueue<>((a, b) -> Double.compare(a.f, b.f));
        int s = at(sx, sz), end = -1, best = s, n = 0;
        cost[s] = 0; from[s] = -1;
        double left0 = Math.hypot(tx - sx - 0.5, tz - sz - 0.5), bestLeft = left0;
        open.add(new Node(sx, sz, left0));
        while (!open.isEmpty() && n++ < most) {
            Node c = open.poll();
            int k = at(c.x, c.z);
            double left = Math.hypot(tx - c.x - 0.5, tz - c.z - 0.5);
            if (c.f > cost[k] + left + 1e-6) continue;                                   // found a shorter way to it meanwhile
            if (left < bestLeft && !water[k]) { bestLeft = left; best = k; }
            if (left < near || (left0 > reach && !water[k] && Math.max(Math.abs(c.x - sx), Math.abs(c.z - sz)) >= reach - 3)) { end = k; break; }
            for (int dx = -2; dx <= 2; dx += 2)
                for (int dz = -2; dz <= 2; dz += 2) {
                    if (dx == 0 && dz == 0) continue;
                    int bx = c.x + dx, bz = c.z + dz, j = at(bx, bz);
                    if (j < 0 || !step(c.x, c.z, c.x + dx / 2, c.z + dz / 2) || !step(c.x + dx / 2, c.z + dz / 2, bx, bz)) continue;
                    double d = dx != 0 && dz != 0 ? 2.83 : 2;
                    double g = cost[k] + d * (water[j] ? 1.9 : 1) + (water[j] && !water[k] ? 4 : 0) + Math.abs(h(bx, bz) - h(c.x, c.z)) * 0.5 + rough(bx, bz) * 0.6;
                    if (g < cost[j] - 1e-6) { cost[j] = g; from[j] = k; open.add(new Node(bx, bz, g + Math.hypot(tx - bx - 0.5, tz - bz - 0.5))); }
                }
        }
        if (end < 0) { if (bestLeft > left0 - 6) return null; end = best; }              // walled in, or the goal can't be reached: as close as it gets
        List<Integer> way = new ArrayList<>();
        for (int k = end; k >= 0; k = from[k]) way.add(k);
        Collections.reverse(way);
        // straight where the land allows it, instead of from square to square
        List<Vector> out = new ArrayList<>();
        int i = 0;
        while (i < way.size() - 1) {
            int j = Math.min(way.size() - 1, i + 14);
            while (j > i + 1 && !straight(way.get(i), way.get(j))) j--;
            out.add(point(way.get(j)));
            i = j;
        }
        return out.isEmpty() ? null : out;
    }

    private Vector point(int k) { int x = x0 + k / side, z = z0 + k % side; return new Vector(x + 0.5, h(x, z), z + 0.5); }

    /** Could everyone walk straight from one to the other, without a ledge right beside the way? */
    private boolean straight(int a, int b) {
        int ax = x0 + a / side, az = z0 + a % side, bx = x0 + b / side, bz = z0 + b % side, px = ax, pz = az;
        double d = Math.hypot(bx - ax, bz - az);
        for (double s = 1; s <= d; s += 0.7) {
            int x = (int) Math.floor(ax + 0.5 + (bx - ax) / d * s), z = (int) Math.floor(az + 0.5 + (bz - az) / d * s);
            if (x == px && z == pz) continue;
            if (!step(px, pz, x, z) || wet(x, z) != wet(ax, az) || rough(x, z) > 1.7) return false;
            px = x; pz = z;
        }
        return true;
    }
}
