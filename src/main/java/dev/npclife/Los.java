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

    /** Can a melee hit travel from attacker to victim? Webs, trapdoors and any solid block in between stop it. */
    /** Is any part of this entity inside a cobweb (feet or head block)? */
    static boolean inWeb(Entity e) {
        Block f = e.getLocation().getBlock();
        return f.getType() == Material.COBWEB || f.getRelative(0, 1, 0).getType() == Material.COBWEB;
    }

    /**
     * Can a melee hit travel from attacker to victim? Never through a cobweb: not if the victim stands in one, not if the
     * attacker's eyes are in one, and not if one is anywhere in between. Trapdoors and solid blocks in between stop it too.
     */
    static boolean clearForAttack(Entity from, Entity to) {
        World w = from.getWorld();
        if (w != to.getWorld()) return false;
        if (inWeb(to)) return false;
        Location a = from instanceof LivingEntity la ? la.getEyeLocation() : from.getLocation().add(0, 1.6, 0);
        if (a.getBlock().getType() == Material.COBWEB) return false;
        Location b = to.getLocation().add(0, to.getHeight() * 0.6, 0);
        Vector d = b.toVector().subtract(a.toVector());
        double len = d.length();
        if (len < 0.3) return true;
        d.multiply(1.0 / len);
        Block startB = a.getBlock(), endB = b.getBlock(), last = null;
        for (double st = 0.1; st < len; st += 0.2) {
            int x = (int) Math.floor(a.getX() + d.getX() * st), y = (int) Math.floor(a.getY() + d.getY() * st), z = (int) Math.floor(a.getZ() + d.getZ() * st);
            if (!w.isChunkLoaded(x >> 4, z >> 4)) return false;
            Block blk = w.getBlockAt(x, y, z);
            if (blk.equals(last)) continue;
            last = blk;
            if (blk.getType() == Material.COBWEB) return false;                     // a web anywhere on the way - even right at either player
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
