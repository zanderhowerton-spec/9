package dev.npclife;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/** Removes blocks NPCs placed in fights (webs, bridges) and restores blocks they replaced (ice under their feet). */
final class Cleanup {
    private static final class Entry {
        final Location loc; final Material expect; final long due; final BlockData restore;
        Entry(Location loc, Material expect, long due, BlockData restore) { this.loc = loc; this.expect = expect; this.due = due; this.restore = restore; }
    }

    private static final List<Entry> list = new ArrayList<>();

    static void track(Block b, long ttlTicks) {
        list.add(new Entry(b.getLocation(), b.getType(), NPCLifePlugin.get().brains().now() + ttlTicks, null));
    }

    /** The block was REPLACED: put the original block data back later instead of leaving air. */
    static void trackReplace(Block b, BlockData original, long ttlTicks) {
        list.add(new Entry(b.getLocation(), b.getType(), NPCLifePlugin.get().brains().now() + ttlTicks, original));
    }

    private static void undo(Entry e) {
        Block b = e.loc.getBlock();
        if (b.getType() != e.expect) return;
        if (e.restore != null) b.setBlockData(e.restore, false); else b.setType(Material.AIR);
    }

    static void tick(long now) {
        for (Iterator<Entry> it = list.iterator(); it.hasNext();) {
            Entry e = it.next();
            if (e.due > now) continue;
            if (e.loc.getWorld() == null) { it.remove(); continue; }
            if (!e.loc.getWorld().isChunkLoaded(e.loc.getBlockX() >> 4, e.loc.getBlockZ() >> 4)) continue;
            undo(e);
            it.remove();
        }
    }

    static void flush() {
        for (Entry e : list) {
            if (e.loc.getWorld() == null || !e.loc.getWorld().isChunkLoaded(e.loc.getBlockX() >> 4, e.loc.getBlockZ() >> 4)) continue;
            undo(e);
        }
        list.clear();
    }
}
