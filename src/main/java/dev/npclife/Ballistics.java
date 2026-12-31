package dev.npclife;

import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

/** Solves the launch direction for gravity projectiles (ender pearls g=0.03, arrows g=0.05, drag 0.99). */
final class Ballistics {
    /** Unit launch direction so a projectile fired at {@code speed} passes (nearly) through {@code to}; null if out of range. */
    static Vector solve(Vector from, Vector to, double speed, double gravity, double drag) {
        double dx = to.getX() - from.getX(), dz = to.getZ() - from.getZ(), dy = to.getY() - from.getY();
        double horiz = Math.max(0.01, Math.hypot(dx, dz));
        double heading = Math.atan2(dz, dx);
        double best = Double.MAX_VALUE, bestPitch = Double.NaN;
        for (double deg = -60; deg <= 70; deg += 1.0) {
            double th = Math.toRadians(deg);
            double vx = Math.cos(th) * speed, vy = Math.sin(th) * speed, x = 0, y = 0, miss = Double.MAX_VALUE;
            for (int t = 0; t < 140; t++) {
                double px = x, py = y;
                x += vx; y += vy; vx *= drag; vy = vy * drag - gravity;
                if (x >= horiz) {
                    double f = (horiz - px) / Math.max(1e-6, x - px);
                    miss = Math.abs(py + (y - py) * f - dy);
                    break;
                }
                if (y < dy - 90) break;
            }
            if (miss < best) { best = miss; bestPitch = deg; }
        }
        if (Double.isNaN(bestPitch) || best > 2.0) return null;
        double th = Math.toRadians(bestPitch);
        return new Vector(Math.cos(heading) * Math.cos(th), Math.sin(th), Math.sin(heading) * Math.cos(th)).normalize();
    }

    /** The same for an ender pearl, but it checks the flight: nothing in the way, and it comes down at that spot. A high lob if a flat throw won't do. Null = no way. */
    static Vector pearl(World w, Vector from, Location to) {
        double dx = to.getX() - from.getX(), dz = to.getZ() - from.getZ(), horiz = Math.max(0.01, Math.hypot(dx, dz)), dy = to.getY() + 0.1 - from.getY(), heading = Math.atan2(dz, dx);
        int tried = 0;
        for (double deg = -50; deg <= 82 && tried < 14; deg += 2) {
            double th = Math.toRadians(deg), vx = Math.cos(th) * 1.5, vy = Math.sin(th) * 1.5, x = 0, y = 0, miss = 99;
            for (int t = 0; t < 140; t++) {
                double px = x, py = y;
                x += vx; y += vy; vx *= 0.99; vy = vy * 0.99 - 0.03;
                if (x >= horiz) { miss = Math.abs(py + (y - py) * (horiz - px) / Math.max(1e-6, x - px) - dy); break; }
                if (y < dy - 90) break;
            }
            if (miss > 1.6) { continue; }
            tried++;
            Vector dir = new Vector(Math.cos(heading) * Math.cos(th), Math.sin(th), Math.sin(heading) * Math.cos(th));
            Vector at = lands(w, from, dir.clone().multiply(1.5));
            if (at != null && Math.hypot(at.getX() - to.getX(), at.getZ() - to.getZ()) < 1.4 && Math.abs(at.getY() - to.getY()) < 1.2) return dir.normalize();
        }
        return null;
    }

    /** Where a pearl thrown like that comes down. Null = nowhere (the void, or far away). */
    private static Vector lands(World w, Vector from, Vector v) {
        Vector p = from.clone();
        for (int t = 0; t < 90; t++) {
            double len = v.length();
            if (!w.isChunkLoaded(p.getBlockX() >> 4, p.getBlockZ() >> 4)) return null;
            RayTraceResult hit = w.rayTraceBlocks(p.toLocation(w), v.clone().multiply(1 / len), len, FluidCollisionMode.NEVER, true);
            if (hit != null) return hit.getHitPosition();
            p.add(v);
            v.multiply(0.99); v.setY(v.getY() - 0.03);
        }
        return null;
    }
}
