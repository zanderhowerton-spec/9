package dev.npclife;

import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * An air show: one figure after the other in front of whoever asked for it. Every soldier has one continuous track through the whole
 * show, so they slide from one figure into the next without ever stopping.
 */
final class AirShow {
    static final List<String> FIGURES = List.of("v", "wheel", "helix", "cross", "heart", "star", "tornado", "burst", "halo");
    static final String USAGE = "/npcx army airshow [v] [wheel] [helix] [cross] [heart] [star] [tornado] [burst] [halo] [trail=show|team|rainbow|red|..] [height=26] [distance=42] [team=..|army=..|all]   |   airshow stop   (no figures named = the whole show)";
    private static final double RISE = 22;
    private static final double SLIDE = 76;                                         // ticks from one figure to the next

    private record Part(String name, double ticks) { }

    private final Vector c, in, right;                                              // the middle; away from the audience; to their right
    private final int n;
    private final List<Part> parts = new ArrayList<>();
    private final double[] start;
    private final Map<Integer, ElytraFlight.Rail> rails = new HashMap<>();
    private final Map<Integer, Integer> number = new HashMap<>();
    private double h;
    private long began = -1;
    private int said = 0, burstAt = -1;
    private boolean raised;

    AirShow(Location c, Vector way, double h, int n, List<String> figures) {
        this.c = c.toVector(); this.in = way.clone(); this.right = new Vector(-way.getZ(), 0, way.getX()); this.h = h; this.n = Math.max(1, n);
        parts.add(new Part("halo", 0));                                             // gathering: as long as it takes
        for (String f : figures.isEmpty() ? List.of("v", "wheel", "helix", "cross", "heart", "tornado", "burst") : figures) parts.add(new Part(f, switch (f) {
            case "v" -> 190; case "cross" -> 175; case "helix" -> 210; case "burst" -> 175; case "heart", "star" -> 300; case "tornado" -> 250; default -> 260; }));
        start = new double[parts.size() + 1];
        java.util.Arrays.fill(start, 1e18);
        start[0] = -1e18;
    }

    int seconds() { double s = 0; for (Part p : parts) s += p.ticks; return (int) Math.round(s / 20) + 15; }

    ElytraFlight.Rail rail(int id, int index) {
        return rails.computeIfAbsent(id, k -> {
            final int i = number.computeIfAbsent(id, q -> Math.min(n - 1, number.size()));
            return t -> where(i, t);
        });
    }

    private int part(double t) { int k = 0; while (k + 1 < parts.size() && t >= start[k + 1]) k++; return k; }

    private Vector where(int i, double t) {
        int k = part(t);
        Vector p = figure(parts.get(k).name, i, k == 0 ? t : t - start[k]);
        double s = k == 0 ? 1 : (t - start[k]) / SLIDE;
        if (s < 1) {
            Vector was = figure(parts.get(k - 1).name, i, k == 1 ? t : t - start[k - 1]);
            s = s * s * (3 - 2 * s);
            p = was.multiply(1 - s).add(p.multiply(s));
        }
        return p;
    }

    private Vector at(double x, double y, double z) { return c.clone().add(right.clone().multiply(x)).add(in.clone().multiply(z)).add(new Vector(0, y, 0)); }

    /** Soldier i of n in that figure, t ticks after it began. x to the right, y up, z away from the audience. */
    private Vector figure(String f, int i, double t) {
        switch (f) {
            case "v" -> {                                                          // across in front of them, low, in a big V
                List<double[]> v = slots("v", 3.2);
                double x = -62 + 1.15 * (t - SLIDE * 0.75);
                return at(x + v.get(i)[1] + 8, h - 9, v.get(i)[0]);
            }
            case "cross" -> {                                                      // two lines right through each other
                int side = i % 2 == 0 ? 1 : -1, k = i / 2, half = (n + 1) / 2;
                return at(side * (-60 + 1.15 * (t - SLIDE * 0.75)), h - 6 + side * 1.1, (k - (half - 1) / 2.0) * 3.0);
            }
            case "helix" -> {                                                      // two strands winding round each other
                double x = -58 + 0.85 * (t - SLIDE * 0.75) - (i / 2) * Math.min(3.2, 46.0 / Math.max(1, n / 2)) + 22, a = x * 0.16 + (i % 2) * Math.PI;
                return at(x, h - 3 + 7 * Math.sin(a), 7 * Math.cos(a));
            }
            case "wheel" -> {                                                      // a big wheel standing in the sky, and a smaller one turning the other way inside it
                int out = n <= 14 ? n : (int) Math.ceil(n * 0.62);
                boolean inner = i >= out;
                int k = inner ? i - out : i, m = inner ? n - out : out;
                double r = inner ? Math.max(7, m * 2.9 / 6.283) : Math.max(13, out * 3.0 / 6.283);
                r = Math.min(r, inner ? 14 : 21);
                double a = k * 6.283 / m + (inner ? -1 : 1) * t * 0.95 / r;
                return at(Math.cos(a) * r, h + 1 + Math.sin(a) * r, inner ? 3 : 0);
            }
            case "heart", "star" -> {                                              // one behind the other along the outline
                double[] p = outline(f, (double) i / n + t * 0.9 / outlineLength(f));
                double k = f.equals("heart") ? 1.15 : 20;
                return at(p[0] * k, h + 2 + p[1] * k, 0);
            }
            case "tornado" -> {
                double u = (i + 0.5) / n, y = u * 30, r = 4 + y * 0.52;
                double a = i * 2.39996 + t * 0.95 / r;
                return at(Math.cos(a) * r, h - 16 + y + Math.sin(t * 0.05 + u * 6) * 1.2, Math.sin(a) * r);
            }
            case "burst" -> {                                                      // straight up together, and apart like a firework
                double a = i * 6.283 / n, up = SLIDE + RISE;
                if (t < up) { double y = h - 14 + Math.max(0, t - SLIDE * 0.7) * 0.72; return at(Math.cos(a + t * 0.05) * (2.5 + n * 0.06), y, Math.sin(a + t * 0.05) * (2.5 + n * 0.06)); }
                double q = t - up, y0 = h - 14 + (up - SLIDE * 0.7) * 0.72, r = 2.5 + n * 0.06 + q * 0.78;
                a += up * 0.05;
                return at(Math.cos(a) * r, y0 + q * 0.72 - q * q * 0.0085, Math.sin(a) * r);
            }
            default -> {                                                           // halo: a ring going round, rising and falling like a crown
                int per = n <= 26 ? n : (n + 1) / 2, ring = i / per, m = Math.min(per, n - ring * per);
                double r = Math.max(14, m * 3.0 / 6.283) + ring * 5, a = (i % per) * 6.283 / m + (ring == 0 ? 1 : -1) * t * 0.95 / r;
                return at(Math.cos(a) * r, h + 4 + ring * 4 + Math.sin(a * 3) * 2.2, Math.sin(a) * r);
            }
        }
    }

    private final Map<String, List<double[]>> made = new HashMap<>();
    private List<double[]> slots(String shape, double gap) { return made.computeIfAbsent(shape, s -> Shapes.of(s, n, gap)); }

    // ------------------------------------------------------------------ outlines, followed at an even pace
    private static final Map<String, double[][]> LINES = new HashMap<>();
    private static double[][] line(String f) {
        return LINES.computeIfAbsent(f, k -> {
            List<double[]> raw = new ArrayList<>();
            if (k.equals("star")) for (int i = 0; i < 10; i++) { double a = Math.PI / 2 - i * Math.PI / 5, r = i % 2 == 0 ? 1 : 0.42; raw.add(new double[]{Math.cos(a) * r, Math.sin(a) * r}); }
            else for (int i = 0; i < 240; i++) { double t = i * Math.PI / 120; raw.add(new double[]{16 * Math.pow(Math.sin(t), 3), 13 * Math.cos(t) - 5 * Math.cos(2 * t) - 2 * Math.cos(3 * t) - Math.cos(4 * t) + 1.5}); }
            double sum = 0;
            for (int i = 0; i < raw.size(); i++) sum += gap(raw, i);
            double[][] out = new double[360][];
            int seg = 0;
            double done = 0;
            for (int i = 0; i < 360; i++) {
                double want = sum * i / 360;
                while (done + gap(raw, seg) < want) { done += gap(raw, seg); seg++; }
                double[] a = raw.get(seg), b = raw.get((seg + 1) % raw.size());
                double q = (want - done) / Math.max(1e-9, gap(raw, seg));
                out[i] = new double[]{a[0] + (b[0] - a[0]) * q, a[1] + (b[1] - a[1]) * q};
            }
            return out;
        });
    }
    private static double gap(List<double[]> l, int i) { double[] a = l.get(i), b = l.get((i + 1) % l.size()); return Math.hypot(a[0] - b[0], a[1] - b[1]); }
    private static double outlineLength(String f) { double[][] l = line(f); double s = 0; for (int i = 0; i < l.length; i++) s += Math.hypot(l[i][0] - l[(i + 1) % l.length][0], l[i][1] - l[(i + 1) % l.length][1]); return s * (f.equals("heart") ? 1.15 : 20); }
    private static double[] outline(String f, double u) {
        double[][] l = line(f);
        double x = (u - Math.floor(u)) * l.length;
        int i = (int) Math.floor(x) % l.length;
        double q = x - Math.floor(x);
        double[] a = l[i], b = l[(i + 1) % l.length];
        return new double[]{a[0] + (b[0] - a[0]) * q, a[1] + (b[1] - a[1]) * q};
    }

    // ------------------------------------------------------------------ colours
    Color tint(int i, long now) {
        int k = part(now);
        if (k > 0 && now - start[k] < SLIDE * 0.45) k--;                             // changes colour on the way into the next figure
        if (k == 0 && began < 0) return null;                                        // no smoke until it begins
        return switch (parts.get(k).name) {
            case "v" -> { double x = i == 0 ? 0 : slots("v", 3.2).get(Math.min(i, n - 1))[0]; yield x < -4 ? Paint.RED.color : x > 4 ? Paint.BLUE.color : Color.WHITE; }
            case "cross" -> i % 2 == 0 ? Paint.RED.color : Paint.BLUE.color;
            case "helix" -> i % 2 == 0 ? Paint.AQUA.color : Paint.MAGENTA.color;
            case "heart" -> i % 3 == 0 ? Paint.PINK.color : Paint.RED.color;
            case "star" -> Paint.YELLOW.color;
            case "tornado" -> i % 2 == 0 ? Color.WHITE : Paint.AQUA.color;
            case "burst" -> i % 2 == 0 ? Paint.ORANGE.color : Paint.YELLOW.color;
            default -> Color.fromRGB(java.awt.Color.HSBtoRGB((float) i / n, 0.85f, 1f) & 0xFFFFFF);
        };
    }

    // ------------------------------------------------------------------ the clock
    /** ready = the share of them that is in its place. True = the show is over. */
    boolean tick(long now, double ready, World w) {
        if (!raised) {                                                              // clear of whatever stands there
            raised = true;
            double top = c.getY();
            for (double x = -60; x <= 60; x += 6) for (double z = -24; z <= 24; z += 6) { Vector v = at(x, 0, z); double s = SquadManager.top(w, v.getX(), v.getZ()); if (!Double.isNaN(s)) top = Math.max(top, s); }
            if (top + 24 > c.getY() + h) h = top + 24 - c.getY();
            h = Math.min(h, w.getMaxHeight() - 40 - c.getY());
        }
        if (began < 0) {
            if (said == 0) said = (int) Math.max(1, now & 0x7fffffff);
            long waited = (now & 0x7fffffff) - said;
            if ((ready > 0.9 && waited > 100) || waited > 20 * 30) {
                began = now;
                double t = now + 5;
                for (int k = 1; k < parts.size(); k++) { start[k] = t; if (parts.get(k).name.equals("burst")) burstAt = (int) (t + SLIDE + RISE - began); t += parts.get(k).ticks; }
                start[parts.size()] = t;
                SquadManager.horn(at(0, h, 0).toLocation(w), 0);
            }
            return false;
        }
        if (burstAt >= 0 && now - began >= burstAt) {                                // the big moment: fireworks
            burstAt = -1;
            Vector v = at(0, h + 21, 0);
            for (int i = 0; i < 9; i++) Fireworks.burst(v.clone().add(new Vector(Math.random() * 16 - 8, Math.random() * 10 - 5, Math.random() * 16 - 8)).toLocation(w), null, i * 3);
        }
        return now >= start[parts.size()];
    }
}
