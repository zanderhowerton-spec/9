package dev.npclife;

import org.bukkit.FluidCollisionMode;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.List;

/**
 * Placing blocks the way a player's game does it: what counts is the block (and the side of it) the crosshair is on, at most
 * 4.5 blocks away, with nobody standing in front of it. The new block goes next to that side - nowhere else.
 */
final class Crosshair {
    static final double REACH = 4.5;

    /** One right click: the block that is clicked, which side of it, the exact spot, and the cell where the new block ends up. */
    static final class Click {
        final Block on, cell;
        final BlockFace side;
        final Vector at;
        Click(Block on, BlockFace side, Block cell, Vector at) { this.on = on; this.side = side; this.cell = cell; this.at = at; }
    }

    private static final BlockFace[] SIX = {BlockFace.DOWN, BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST, BlockFace.UP};
    private static final double[] GRID = {-0.46, -0.4, -0.3, -0.15, 0, 0.15, 0.3, 0.4, 0.46};

    /** What a right click would do this very moment. Null: no block in reach, or somebody is in front of it. */
    static Click now(Player me, float yaw, float pitch) {
        Vector eye = me.getEyeLocation().toVector();
        return trace(me.getWorld(), eye, Combat.dirOf(yaw, pitch), REACH, bodies(me, eye, 0));
    }

    /** Would a click on exactly this spot (still) put a block into that cell? */
    static boolean works(Player me, Vector eye, Vector at, Block cell) {
        Vector d = at.clone().subtract(eye);
        double len = d.length();
        if (len < 0.05 || len > REACH) return false;
        Click k = trace(me.getWorld(), eye, d.multiply(1 / len), Math.min(REACH, len + 0.55), bodies(me, eye, 0.03));
        return k != null && k.cell.equals(cell);
    }

    /**
     * Where the crosshair has to go so that a click puts a block into this cell: a spot on the side of a block next to it that this eye
     * can see. Out of all of them the one with the most room around it, not too far from where it's looking already.
     */
    static Click find(Player me, Vector eye, Block cell, float yaw, float pitch) {
        if (!free(cell)) return null;
        World w = cell.getWorld();
        Vector mid = new Vector(cell.getX() + 0.5, cell.getY() + 0.5, cell.getZ() + 0.5), look = Combat.dirOf(yaw, pitch);
        if (mid.distanceSquared(eye) > (REACH + 0.9) * (REACH + 0.9)) return null;
        List<BoundingBox> bodies = bodies(me, eye, 0.03);
        boolean plant = !cell.getType().isAir();                                  // grass: a click on the grass itself does it
        Click best = null;
        double top = -1e9;
        int n = GRID.length;
        for (BlockFace f : SIX) {
            Block on = cell.getRelative(f);
            if (!plant && (on.isReplaceable() || on.isLiquid())) continue;        // nothing there to click on
            Vector out = new Vector(f.getModX(), f.getModY(), f.getModZ()), plane = mid.clone().add(out.clone().multiply(0.5));
            if (plane.clone().subtract(eye).dot(out) <= 0.03) continue;           // it's behind that side
            Vector u = f.getModY() != 0 ? new Vector(1, 0, 0) : new Vector(0, 1, 0), v = f.getModX() != 0 || f.getModY() != 0 ? new Vector(0, 0, 1) : new Vector(1, 0, 0);
            Click[][] seen = new Click[n][n];
            for (int i = 0; i < n; i++)
                for (int j = 0; j < n; j++) {
                    Vector d = plane.clone().add(u.clone().multiply(GRID[i])).add(v.clone().multiply(GRID[j])).subtract(eye);
                    double len = d.length();
                    if (len > REACH || len < 0.05) continue;
                    Click k = trace(w, eye, d.multiply(1 / len), Math.min(REACH, len + 0.55), bodies);
                    if (k != null && k.cell.equals(cell)) seen[i][j] = k;
                }
            for (int i = 0; i < n; i++)
                for (int j = 0; j < n; j++) {
                    if (seen[i][j] == null) continue;
                    int room = 0;
                    for (int a = -1; a <= 1; a++) for (int b = -1; b <= 1; b++)
                        if (i + a >= 0 && i + a < n && j + b >= 0 && j + b < n && seen[i + a][j + b] != null) room++;
                    double s = room * 0.6 - Math.toDegrees(look.angle(seen[i][j].at.clone().subtract(eye))) / 9.0;
                    if (s > top) { top = s; best = seen[i][j]; }
                }
        }
        return best;
    }

    /** Can a block go in here at all (air, or a plant that gives way)? */
    static boolean free(Block b) {
        Material m = b.getType();
        return m.isAir() || (b.isReplaceable() && !b.isLiquid() && m != Material.FIRE && m != Material.SOUL_FIRE);
    }

    /** Is any body in there? (Webs may go where somebody stands, solid blocks can't.) */
    static boolean taken(Block b) {
        BoundingBox box = BoundingBox.of(b);
        for (Entity e : b.getWorld().getNearbyEntities(box)) if (e instanceof LivingEntity && !e.isDead() && e.getBoundingBox().overlaps(box)) return true;
        return false;
    }

    private static Click trace(World w, Vector eye, Vector dir, double reach, List<BoundingBox> bodies) {
        RayTraceResult r = w.rayTraceBlocks(new Location(w, eye.getX(), eye.getY(), eye.getZ()), dir, reach, FluidCollisionMode.NEVER, false);
        if (r == null || r.getHitBlock() == null || r.getHitBlockFace() == null) return null;
        double d = r.getHitPosition().distance(eye);
        for (BoundingBox b : bodies) if (b.contains(eye) || b.rayTrace(eye, dir, d) != null) return null;     // the crosshair is on somebody
        Block on = r.getHitBlock();
        return new Click(on, r.getHitBlockFace(), on.isReplaceable() ? on : on.getRelative(r.getHitBlockFace()), r.getHitPosition());
    }

    private static List<BoundingBox> bodies(Player me, Vector eye, double margin) {
        List<BoundingBox> out = new ArrayList<>();
        double r = REACH + 0.5;
        for (Entity e : me.getWorld().getNearbyEntities(BoundingBox.of(eye, r, r, r))) {
            if (e == me || !(e instanceof LivingEntity) || e.isDead() || e == me.getVehicle()) continue;
            if (e instanceof Player p && p.getGameMode() == GameMode.SPECTATOR) continue;
            out.add(margin > 0 ? e.getBoundingBox().expand(margin) : e.getBoundingBox());
        }
        return out;
    }
}
