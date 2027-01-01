package dev.npclife;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.TileState;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Levelled;
import org.bukkit.block.data.type.Bed;
import org.bukkit.block.data.type.Door;
import org.bukkit.block.data.type.Stairs;
import org.bukkit.block.data.type.TrapDoor;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.util.BoundingBox;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;

/**
 * Blocks NPCs put down in fights (webs, bridges, boxes, water) and blocks they dug away or swapped (ice under their feet): after a while
 * the spot is what it was before. Nothing stays behind: what can't be done yet - nobody near, somebody standing right there, the server
 * stopping - is done later, after a restart if need be.
 */
final class Cleanup {
    private record Spot(UUID world, int x, int y, int z) {
        static Spot of(Block b) { return new Spot(b.getWorld().getUID(), b.getX(), b.getY(), b.getZ()); }
    }

    /** is: what an NPC made of it. before: what it was (null = nothing there). */
    private record Entry(Material is, BlockData before, long due) { }

    private static final int MOST = 5000;                                          // as many as are kept over a restart
    private static final Map<Spot, Entry> spots = new LinkedHashMap<>();

    /** An NPC put this block where nothing was. */
    static void track(Block b, long ttlTicks) { add(b, null, ttlTicks); }

    /** The block was swapped, or dug away: the original comes back later instead of leaving air. */
    static void trackReplace(Block b, BlockData original, long ttlTicks) { add(b, original.getMaterial().isAir() || half(original) ? null : original, ttlTicks); }

    private static void add(Block b, BlockData before, long ttl) {
        long due = NPCLifePlugin.get().brains().now() + ttl;
        Spot s = Spot.of(b);
        Entry e = spots.remove(s);
        // what was there just now had only been put there (or left empty) by an NPC: what comes back is what was there before that
        if (e != null && (before == null || before.getMaterial() == e.is)) { before = e.before; due = Math.max(due, e.due); }
        if (before == null && b.getType().isAir()) return;                          // dug through something an NPC had put there: nothing to bring back
        spots.put(s, new Entry(b.getType(), before, due));
    }

    /** A player puts a block of his own where the NPC's one stood a moment ago: that one stays. */
    static void own(Block b, Material placed) {
        Entry e = spots.get(Spot.of(b));
        if (e != null && e.is == placed) spots.remove(Spot.of(b));
    }

    /** One half of something two blocks tall (its other half is gone by then). */
    private static boolean half(BlockData d) { return d instanceof Bisected && !(d instanceof Stairs) && !(d instanceof TrapDoor); }

    /** May an NPC take this block's place for a while? Never a chest, a sign, a bed, a door ... - what's in or on them would be lost. */
    static boolean spare(Block b) { return !(b.getState(false) instanceof TileState) && !(b.getBlockData() instanceof Door) && !(b.getBlockData() instanceof Bed); }

    /** Puts the spot back to what it was. False: somebody is standing in there, so a bit later. */
    private static boolean undo(World w, Spot s, Entry e) {
        Block b = w.getBlockAt(s.x, s.y, s.z);
        Material is = b.getType();
        boolean ours = is == e.is || e.is == Material.ICE && is == Material.WATER;     // ice melts
        if (e.before == null) { if (ours) b.setType(Material.AIR); return true; }
        if (!ours && !is.isAir() && !(b.getBlockData() instanceof Levelled l && b.isLiquid() && l.getLevel() != 0)) return true;   // somebody built something else there: that stays
        if (!b.canPlace(e.before)) { if (ours) b.setType(Material.AIR); return true; }  // that flower has nothing to stand on any more
        if (e.before.getMaterial().isSolid() && !is.isSolid() && !w.getNearbyEntities(BoundingBox.of(b), x -> x instanceof LivingEntity && !x.isDead()
                && !(x instanceof Player p && p.getGameMode() == GameMode.SPECTATOR)).isEmpty()) return false;
        b.setBlockData(e.before, false);
        return true;
    }

    private static boolean tryNow(Spot s, Entry e) {
        World w = Bukkit.getWorld(s.world);
        return w != null && w.isChunkLoaded(s.x >> 4, s.z >> 4) && undo(w, s, e);
    }

    /** Everything in that part of the world goes back right now (a scene is set up for another take). */
    static void now(World w, org.bukkit.util.BoundingBox box) {
        for (Map.Entry<Spot, Entry> x : new java.util.ArrayList<>(spots.entrySet())) {
            Spot s = x.getKey();
            if (s.world().equals(w.getUID()) && box.contains(s.x() + 0.5, s.y() + 0.5, s.z() + 0.5) && tryNow(s, x.getValue())) spots.remove(s);
        }
    }

    static void tick(long now) { spots.entrySet().removeIf(x -> x.getValue().due <= now && tryNow(x.getKey(), x.getValue())); }

    // ------------------------------------------------------------------ over a restart
    private static File file() { return new File(NPCLifePlugin.get().getDataFolder(), "leftover-blocks.yml"); }

    /** The server stops: everything goes back now. Where that can't be done (the land isn't loaded) it's written down for the next start. */
    static void stop() {
        spots.entrySet().removeIf(x -> tryNow(x.getKey(), x.getValue()));
        List<String> lines = new ArrayList<>();
        for (Map.Entry<Spot, Entry> x : spots.entrySet()) {
            Spot s = x.getKey();
            Entry e = x.getValue();
            lines.add(s.world + " " + s.x + " " + s.y + " " + s.z + " " + e.is + " " + (e.before == null ? "-" : e.before.getAsString()));
        }
        spots.clear();
        File f = file();
        if (lines.isEmpty()) { if (f.exists() && !f.delete()) f.deleteOnExit(); return; }
        YamlConfiguration y = new YamlConfiguration();
        y.options().setHeader(List.of("Blocks NPCs put down or dug away where nobody was near when the server stopped. They are put right as soon as someone gets there."));
        y.set("blocks", lines.subList(Math.max(0, lines.size() - MOST), lines.size()));
        try { y.save(f); } catch (IOException ex) { NPCLifePlugin.get().getLogger().log(Level.WARNING, "Could not save " + f.getName(), ex); }
    }

    static void load() {
        spots.clear();
        File f = file();
        if (!f.exists()) return;
        for (String line : YamlConfiguration.loadConfiguration(f).getStringList("blocks")) try {
            String[] p = line.split(" ", 6);
            Material is = Material.matchMaterial(p[4]);
            if (is != null) spots.put(new Spot(UUID.fromString(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3])), new Entry(is, p[5].equals("-") ? null : Bukkit.createBlockData(p[5]), 0));
        } catch (RuntimeException ex) { /* a line that isn't one of ours */ }
    }
}
