package dev.npclife;

import org.bukkit.util.Vector;

/** Where someone has been flying these last few seconds. Whoever flies in formation with him keeps to this track. */
final class Wake {
    private static final int N = 256;
    private final Vector[] pos = new Vector[N];
    private long last = -1, first;

    void clear() { last = -1; }
    boolean fresh(long now) { return last >= 0 && now - last < 20; }

    void add(long tick, Vector v) {
        if (last >= 0 && tick > last) {
            Vector p = pos[(int) (last % N)];
            if (tick - last > 20 || p.distance(v) > 6 * (tick - last)) last = -1;   // teleported, or not seen for a while: a new track
            else for (long t = last + 1; t < tick; t++) pos[(int) (t % N)] = p.clone().add(v.clone().subtract(p).multiply((t - last) / (double) (tick - last)));
        }
        if (last < 0) first = tick;
        last = tick;
        pos[(int) (tick % N)] = v.clone();
        if (last - first >= N) first = last - N + 1;
    }

    /** Where he was at that moment (a little way into the future: where he'll be if he goes straight on). Null = not known. */
    Vector at(double tick) {
        if (last < 0) return null;
        if (tick <= first) return pos[(int) (first % N)].clone();
        if (tick >= last) {
            Vector v = pos[(int) (last % N)].clone();
            return last == first ? v : v.add(v.clone().subtract(back(3)).multiply(Math.min(20, tick - last) / Math.min(3, last - first)));
        }
        long t = (long) Math.floor(tick);
        Vector a = pos[(int) (t % N)], b = pos[(int) ((t + 1) % N)];
        return a.clone().add(b.clone().subtract(a).multiply(tick - t));
    }

    private Vector back(int n) { return pos[(int) (Math.max(first, last - n) % N)]; }

    /** How fast he has been going lately, in blocks per tick. */
    double pace() { return last <= first ? 0 : pos[(int) (last % N)].distance(back(8)) / Math.min(8, last - first); }

    /** A place relative to him: that far behind (along the way he came), to his right, and above. */
    static ElytraFlight.Rail slot(Wake w, double behind, double side, double up) {
        return t -> {
            double lag = behind / Math.max(0.55, w.pace());
            Vector q = w.at(t - lag), a = w.at(t - lag - 3), c = w.at(t - lag + 3);
            if (q == null) return null;
            double dx = c.getX() - a.getX(), dz = c.getZ() - a.getZ(), d = Math.hypot(dx, dz);
            return d < 0.05 ? q.add(new Vector(side, up, 0)) : q.add(new Vector(-dz / d * side, up, dx / d * side));
        };
    }
}
