package dev.npclife;

import org.bukkit.Color;
import org.bukkit.FireworkEffect;
import org.bukkit.Location;
import org.bukkit.entity.Firework;
import org.bukkit.entity.Player;
import org.bukkit.inventory.meta.FireworkMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.Vector;

import java.util.Random;

/** Firework rockets just for show: they never hurt anybody. */
final class Fireworks {
    private static final Random rng = new Random();
    private static org.bukkit.NamespacedKey key() { return new org.bukkit.NamespacedKey(NPCLifePlugin.get(), "show"); }

    static boolean harmless(org.bukkit.entity.Entity e) { return e instanceof Firework f && f.getPersistentDataContainer().has(key(), PersistentDataType.BYTE); }

    private static Color any() { Paint[] p = Paint.values(); return p[rng.nextInt(13)].color; }

    private static void load(Firework f, Color c, int power) {
        FireworkMeta m = f.getFireworkMeta();
        FireworkEffect.Type[] ty = {FireworkEffect.Type.BALL, FireworkEffect.Type.BALL_LARGE, FireworkEffect.Type.BURST, FireworkEffect.Type.STAR};
        m.clearEffects();
        m.addEffect(FireworkEffect.builder().with(ty[rng.nextInt(ty.length)]).withColor(c == null ? any() : c).withColor(rng.nextInt(3) == 0 ? Color.WHITE : c == null ? any() : c).withFade(c == null ? any() : Color.WHITE).trail(rng.nextBoolean()).flicker(rng.nextBoolean()).build());
        m.setPower(power);
        f.setFireworkMeta(m);
        f.getPersistentDataContainer().set(key(), PersistentDataType.BYTE, (byte) 1);
        f.setPersistent(false);
    }

    /** One goes off right there. c = null: some colour. */
    static void burst(Location at, Color c, long delay) {
        Runnable r = () -> {
            if (!at.getWorld().isChunkLoaded(at.getBlockX() >> 4, at.getBlockZ() >> 4)) return;
            at.getWorld().spawn(at, Firework.class, f -> { load(f, c, 0); f.setSilent(true); }).detonate();
        };
        if (delay <= 0) r.run(); else NPCLifePlugin.later(delay, r);
    }

    /** One goes up from there, and off a second or so later. */
    static void launch(Location at, Color c) {
        at.getWorld().spawn(at, Firework.class, f -> { load(f, c, 0); f.setVelocity(new Vector(rng.nextGaussian() * 0.03, 0.06, rng.nextGaussian() * 0.03)); });
    }

    /** Somebody lets one off from his hand. */
    static void from(Player p, Color c) { p.swingMainHand(); launch(p.getEyeLocation().add(p.getLocation().getDirection().setY(0).multiply(0.5)), c); }
}
