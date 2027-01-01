package dev.npclife;

import io.papermc.paper.datacomponent.item.ResolvableProfile;
import net.kyori.adventure.text.Component;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Mannequin;
import org.bukkit.entity.Player;
import org.bukkit.entity.Pose;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;

/** The fallen stay lying on the battlefield for a while, in their own skin and armour. */
final class Bodies {
    private record Body(Mannequin e, long until) { }
    private static final Deque<Body> lying = new ArrayDeque<>();

    /** How long they stay, in seconds. 0 = off. */
    static double seconds() { return NPCLifePlugin.get().getConfig().getDouble("bodies.seconds", 0); }

    static void fell(Player p) {
        double s = seconds();
        if (s <= 0) return;
        final Location at = p.getLocation();
        final var profile = p.getPlayerProfile();
        final ItemStack[] armour = KitManager.copy(p.getInventory().getArmorContents());
        final float yaw = at.getYaw();
        final int id = p.getEntityId();
        NPCLifePlugin.later(18, () -> {
            World w = at.getWorld();
            if (!w.isChunkLoaded(at.getBlockX() >> 4, at.getBlockZ() >> 4)) return;
            Location l = at;
            for (var e : w.getNearbyEntities(at, 24, 64, 24)) if (e.getEntityId() == id) l = e.getLocation();   // he may have been thrown some way
            RayTraceResult r = w.rayTraceBlocks(l.clone().add(0, 0.4, 0), new Vector(0, -1, 0), 120, FluidCollisionMode.NEVER, true);
            if (r == null) return;                                                   // fell into the void
            Location on = r.getHitPosition().toLocation(w);
            on.setYaw(yaw);
            on.add(0, 0.13, 0);                                                      // lying on the ground, not half in it
            Mannequin m = w.spawn(on, Mannequin.class, x -> {
                x.setPersistent(false);
                x.setProfile(ResolvableProfile.resolvableProfile(profile));
                x.setDescription(Component.empty());
                x.setCustomNameVisible(false);
                x.setImmovable(true);
                x.setGravity(false);
                x.setInvulnerable(true);
                x.setCollidable(false);
                x.setSilent(true);
                x.setPose(Pose.SLEEPING, true);
                var q = x.getEquipment();
                q.setArmorContents(armour);
            });
            lying.addLast(new Body(m, NPCLifePlugin.get().brains().now() + (long) (s * 20)));
            while (lying.size() > NPCLifePlugin.get().getConfig().getInt("bodies.max", 120)) gone(lying.pollFirst());
        });
    }

    private static void gone(Body b) { if (b != null && b.e.isValid()) b.e.remove(); }

    static void tick(long now) { for (Iterator<Body> it = lying.iterator(); it.hasNext();) { Body b = it.next(); if (now >= b.until || !b.e.isValid()) { gone(b); it.remove(); } } }

    static int clear(World w, BoundingBox box) {
        int n = 0;
        for (Iterator<Body> it = lying.iterator(); it.hasNext();) { Body b = it.next(); if (w == null || (b.e.getWorld() == w && box.contains(b.e.getLocation().toVector()))) { gone(b); it.remove(); n++; } }
        return n;
    }
}
