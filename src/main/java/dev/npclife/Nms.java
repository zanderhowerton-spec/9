package dev.npclife;

import org.bukkit.entity.Player;
import org.bukkit.util.Vector;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

/** The one thing about an NPC the server can only know from a real player's game: how fast he's moving. If that can't be set here, nothing breaks. */
final class Nms {
    private static Method handle, set;
    private static Constructor<?> vec;
    private static boolean tried;

    private static void init(Player p) {
        if (tried) return;
        tried = true;
        try {
            handle = p.getClass().getMethod("getHandle");
            Class<?> v = Class.forName("net.minecraft.world.phys.Vec3");
            vec = v.getConstructor(double.class, double.class, double.class);
            set = handle.invoke(p).getClass().getMethod("setKnownMovement", v);
        } catch (Throwable ex) { set = null; }
    }

    /** A lowered spear hits as hard as its owner is fast. False = the server has no such thing. */
    static boolean moving(Player p, Vector v) {
        init(p);
        if (set == null) return false;
        try { set.invoke(handle.invoke(p), vec.newInstance(v.getX(), v.getY(), v.getZ())); return true; }
        catch (Throwable ex) { set = null; return false; }
    }
}
