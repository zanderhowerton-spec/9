package dev.npclife;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.Openable;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.util.Vector;

/** Line of sight where trapdoors always count as full blocks and closed doors/gates block too. */
final class Los {
    static boolean sees(Entity from, Entity to) {
        World w = from.getWorld();
        if (w != to.getWorld()) return false;
        Location a = from instanceof LivingEntity la ? la.getEyeLocation() : from.getLocation().add(0, 1.6, 0);
        Location b = to instanceof LivingEntity lb ? lb.getEyeLocation() : to.getLocation().add(0, 1.0, 0);
        Vector d = b.toVector().subtract(a.toVector());
        double len = d.length();
        if (len < 0.5) return true;
        d.multiply(1.0 / len);
        Block startB = a.getBlock(), endB = b.getBlock(), last = null;
        double step = Math.max(0.3, len / 60.0);                 // long sight lines (up to 150 blocks) are sampled more coarsely
        for (double st = 0.3; st < len; st += step) {
            int x = (int) Math.floor(a.getX() + d.getX() * st), y = (int) Math.floor(a.getY() + d.getY() * st), z = (int) Math.floor(a.getZ() + d.getZ() * st);
            if (!w.isChunkLoaded(x >> 4, z >> 4)) return false;
            Block blk = w.getBlockAt(x, y, z);
            if (blk.equals(last) || blk.equals(startB) || blk.equals(endB)) continue;
            last = blk;
            if (blocksSight(blk)) return false;
        }
        return true;
    }

    /** Is any part of this entity inside a cobweb (feet or head block)? */
    static boolean inWeb(Entity e) {
        Block f = e.getLocation().getBlock();
        return f.getType() == Material.COBWEB || f.getRelative(0, 1, 0).getType() == Material.COBWEB;
    }

    /** Fully covered by webs: feet AND upper body are inside web blocks, so there is nothing left to hit. */
    static boolean bubbled(Entity e) {
        if (!inWeb(e)) return false;
        Location l = e.getLocation();
        for (double f : HEIGHTS) if (l.clone().add(0, e.getHeight() * f, 0).getBlock().getType() != Material.COBWEB) return false;
        return true;
    }

    private static final double[] HEIGHTS = {0.95, 0.86, 0.77, 0.68, 0.58, 0.46, 0.34, 0.22, 0.1};

    /** Can a melee hit travel from attacker to victim? Never through a cobweb, trapdoor or solid block - see attackPoint. */
    static boolean clearForAttack(Entity from, Entity to) { return attackPoint(from, to) != null; }

    /**
     * Where a melee hit can land, or null if it can't. A web only covers its own block (like in vanilla): someone with a web at
     * their feet can still be hit on the part that sticks out of it. The way there must not touch a web, and nothing can be hit
     * from inside a web at eye height. Someone covered by webs from head to toe can't be hit at all.
     */
    static Vector attackPoint(Entity from, Entity to) {
        if (from.getWorld() != to.getWorld()) return null;
        Location a = from instanceof LivingEntity la ? la.getEyeLocation() : from.getLocation().add(0, 1.6, 0);
        if (a.getBlock().getType() == Material.COBWEB) return null;
        Vector eye = a.toVector();
        if (!inWeb(to)) {
            Vector mid = to.getLocation().add(0, to.getHeight() * 0.6, 0).toVector();
            return clearLine(from.getWorld(), eye, mid) ? mid : null;
        }
        org.bukkit.util.BoundingBox bb = to.getBoundingBox();
        double x = Math.max(bb.getMinX(), Math.min(bb.getMaxX(), eye.getX())), z = Math.max(bb.getMinZ(), Math.min(bb.getMaxZ(), eye.getZ()));
        java.util.List<Vector> open = new java.util.ArrayList<>();
        for (double f : HEIGHTS) {
            Vector v = new Vector(x, bb.getMinY() + bb.getHeight() * f, z);
            if (clearLine(from.getWorld(), eye, v)) open.add(v);
        }
        return open.isEmpty() ? null : open.get(open.size() / 2);                   // the middle of what sticks out
    }

    /** Nothing in the way between two points: no web at all, no trapdoor / solid block except the ones the points are in. */
    static boolean clearLine(World w, Vector a, Vector b) {
        Vector d = b.clone().subtract(a);
        double len = d.length();
        if (w.getBlockAt(b.getBlockX(), b.getBlockY(), b.getBlockZ()).getType() == Material.COBWEB) return false;
        if (len < 0.3) return true;
        d.multiply(1.0 / len);
        Block startB = w.getBlockAt(a.getBlockX(), a.getBlockY(), a.getBlockZ()), endB = w.getBlockAt(b.getBlockX(), b.getBlockY(), b.getBlockZ()), last = null;
        for (double st = 0.1; st < len; st += 0.1) {
            int x = (int) Math.floor(a.getX() + d.getX() * st), y = (int) Math.floor(a.getY() + d.getY() * st), z = (int) Math.floor(a.getZ() + d.getZ() * st);
            if (!w.isChunkLoaded(x >> 4, z >> 4)) return false;
            Block blk = w.getBlockAt(x, y, z);
            if (blk.equals(last)) continue;
            last = blk;
            if (blk.getType() == Material.COBWEB) return false;                     // a web anywhere on the way
            if (blk.equals(startB) || blk.equals(endB)) continue;                   // standing in a doorway is fine
            if (!blk.isPassable() || blocksSight(blk)) return false;
        }
        return true;
    }

    static boolean blocksSight(Block b) {
        Material m = b.getType();
        if (m.isAir()) return false;
        if (Tag.TRAPDOORS.isTagged(m)) return true;
        if (Tag.DOORS.isTagged(m) || Tag.FENCE_GATES.isTagged(m)) return !(b.getBlockData() instanceof Openable o && o.isOpen());
        return m.isOccluding();
    }
}
