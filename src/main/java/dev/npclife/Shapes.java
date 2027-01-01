package dev.npclife;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

/** Who stands or flies where in a figure: points round its middle, {to the right, forward}. For a standing picture (words in the sky) forward is up. */
final class Shapes {
    static final List<String> NAMES = List.of("v", "arrow", "line", "column", "double", "diamond", "box", "circle", "heart", "star", "x", "swarm");

    static String parse(String s) {
        if (s == null) return null;
        return switch (s.toLowerCase(Locale.ROOT)) {
            case "v", "vee", "wedge", "geese" -> "v";
            case "arrow", "triangle", "delta" -> "arrow";
            case "line", "abreast", "wide", "row" -> "line";
            case "column", "file", "trail", "snake" -> "column";
            case "double", "pairs" -> "double";
            case "diamond", "rhombus" -> "diamond";
            case "box", "square", "grid", "block" -> "box";
            case "circle", "ring", "round" -> "circle";
            case "heart", "love" -> "heart";
            case "star" -> "star";
            case "x", "cross" -> "x";
            case "swarm", "blob", "random", "loose" -> "swarm";
            default -> null;
        };
    }

    /** n places with about that much room between neighbours. The first one is the leader's. */
    static List<double[]> of(String shape, int n, double gap) {
        List<double[]> o = new ArrayList<>();
        switch (shape) {
            case "v" -> {                                                          // big groups: several of them, one behind the other
                int arm = n <= 25 ? 12 : 8, per = arm * 2 + 1;
                for (int i = 0; i < n; i++) {
                    int k = (i % per + 1) / 2, side = i % per % 2 == 1 ? -1 : 1;
                    o.add(new double[]{side * k * gap * 0.85, -k * gap * 0.75 - i / per * (arm * 0.3 + 3) * gap});
                }
            }
            case "arrow" -> {
                for (int row = 0; o.size() < n; row++) {
                    int m = Math.min(row + 1, n - o.size());
                    for (int i = 0; i < m; i++) o.add(new double[]{(i - (m - 1) / 2.0) * gap, -row * gap * 0.87});
                }
            }
            case "line" -> {
                int rows = Math.max(1, (n + 29) / 30), per = (n + rows - 1) / rows;
                for (int i = 0; i < n; i++) { int m = Math.min(per, n - i / per * per), k = i % per; o.add(new double[]{((k + 1) / 2 * (k % 2 == 1 ? -1 : 1) + (m % 2 == 0 ? 0.5 : 0)) * gap, -(i / per) * gap * 1.5}); }
            }
            case "column" -> { for (int i = 0; i < n; i++) o.add(new double[]{0, -i * gap}); }
            case "double" -> { for (int i = 0; i < n; i++) o.add(new double[]{(i % 2 == 0 ? -0.5 : 0.5) * gap, -(i / 2) * gap}); }
            case "box" -> {
                int w = (int) Math.ceil(Math.sqrt(n));
                for (int i = 0; i < n; i++) o.add(new double[]{(i % w - (Math.min(w, n - i / w * w) - 1) / 2.0) * gap, -(i / w) * gap});
            }
            case "diamond" -> {
                List<double[]> all = new ArrayList<>();
                int k = 0;
                while (2 * k * k + 2 * k + 1 < n) k++;
                for (int x = -k; x <= k; x++) for (int y = -k; y <= k; y++) if (Math.abs(x) + Math.abs(y) <= k) all.add(new double[]{x * gap * 0.85, y * gap * 0.85});
                all.sort(Comparator.comparingDouble(p -> -Math.abs(p[0]) - Math.abs(p[1])));   // the outline first, so it's a diamond with any number
                o.addAll(all.subList(0, Math.min(n, all.size())));
                o.sort(Comparator.comparingDouble(p -> -p[1]));
            }
            case "x" -> {
                int arm = (n + 2) / 4;
                o.add(new double[]{0, 0});
                for (int i = 1; i < n; i++) { int k = (i + 3) / 4, d = i % 4; o.add(new double[]{(d < 2 ? 1 : -1) * k * gap * 0.75, (d % 3 == 0 ? 1 : -1) * k * gap * 0.75}); }
                if (arm < 0) return o;
            }
            case "swarm" -> {
                Random r = new Random(7);
                double size = gap * 0.75 * Math.sqrt(n);
                for (int i = 0; i < n; i++) {
                    double[] best = null;
                    double bd = -1;
                    for (int t = 0; t < 20; t++) {                                   // the emptiest of a few random places
                        double a = r.nextDouble() * 6.283, q = size * Math.sqrt(r.nextDouble()), d = 1e9;
                        double[] p = {Math.cos(a) * q, Math.sin(a) * q};
                        for (double[] x : o) d = Math.min(d, Math.hypot(x[0] - p[0], x[1] - p[1]));
                        if (d > bd) { bd = d; best = p; }
                    }
                    o.add(best);
                }
            }
            default -> {
                List<double[]> line = new ArrayList<>();
                if (shape.equals("star")) for (int i = 0; i <= 10; i++) { double a = Math.PI / 2 + i * Math.PI / 5, r = i % 2 == 0 ? 1 : 0.42; line.add(new double[]{Math.cos(a) * r, Math.sin(a) * r}); }
                else for (int i = 0; i <= 120; i++) {
                    double t = i * Math.PI / 60;
                    line.add(shape.equals("heart") ? new double[]{16 * Math.pow(Math.sin(t), 3), 13 * Math.cos(t) - 5 * Math.cos(2 * t) - 2 * Math.cos(3 * t) - Math.cos(4 * t) + 2.5} : new double[]{Math.sin(t), Math.cos(t)});
                }
                double len = length(line), k = Math.max(gap * n, gap * 3) / len;
                for (int i = 0; i < n; i++) {
                    double t = (double) i / n, e = t * 10;
                    if (shape.equals("star") && Math.abs(e - Math.rint(e)) * n < 5.01) t = Math.rint(e) / 10;   // somebody on every tip
                    double[] p = along(line, len * t);
                    o.add(new double[]{p[0] * k, p[1] * k});
                }
            }
        }
        return o;
    }

    private static double length(List<double[]> l) { double s = 0; for (int i = 1; i < l.size(); i++) s += Math.hypot(l.get(i)[0] - l.get(i - 1)[0], l.get(i)[1] - l.get(i - 1)[1]); return s; }

    private static double[] along(List<double[]> l, double d) {
        for (int i = 1; i < l.size(); i++) {
            double[] a = l.get(i - 1), b = l.get(i);
            double s = Math.hypot(b[0] - a[0], b[1] - a[1]);
            if (d <= s || i == l.size() - 1) { double f = s < 1e-9 ? 0 : Math.min(1, d / s); return new double[]{a[0] + (b[0] - a[0]) * f, a[1] + (b[1] - a[1]) * f}; }
            d -= s;
        }
        return l.get(0).clone();
    }

    // ------------------------------------------------------------------ words
    /** The strokes of each letter on a grid 4 wide and 6 high; two digits are one point. */
    private static final Map<Character, String> FONT = Map.ofEntries(Map.entry('A', "00 26 40|12 32"), Map.entry('B', "00 06 36 45 44 33 03|33 42 41 30 00"), Map.entry('C', "45 36 16 05 01 10 30 41"),
            Map.entry('D', "00 06 26 44 42 20 00"), Map.entry('E', "40 00 06 46|03 33"), Map.entry('F', "00 06 46|03 33"), Map.entry('G', "45 36 16 05 01 10 30 41 43 23"), Map.entry('H', "00 06|40 46|03 43"),
            Map.entry('I', "20 26"), Map.entry('J', "46 41 30 10 01"), Map.entry('K', "00 06|46 03 40"), Map.entry('L', "06 00 40"), Map.entry('M', "00 06 23 46 40"), Map.entry('N', "00 06 40 46"),
            Map.entry('O', "10 01 05 16 36 45 41 30 10"), Map.entry('P', "00 06 36 45 44 33 03"), Map.entry('Q', "10 01 05 16 36 45 41 30 10|22 40"), Map.entry('R', "00 06 36 45 44 33 03|23 40"),
            Map.entry('S', "45 36 16 05 04 13 33 42 41 30 10 01"), Map.entry('T', "06 46|26 20"), Map.entry('U', "06 01 10 30 41 46"), Map.entry('V', "06 20 46"), Map.entry('W', "06 10 24 30 46"),
            Map.entry('X', "00 46|06 40"), Map.entry('Y', "06 23 46|23 20"), Map.entry('Z', "06 46 00 40"), Map.entry('0', "10 01 05 16 36 45 41 30 10"), Map.entry('1', "15 26 20|10 30"),
            Map.entry('2', "05 16 36 45 44 00 40"), Map.entry('3', "05 16 36 45 44 33 42 41 30 10 01|13 33"), Map.entry('4', "30 36 02 42"), Map.entry('5', "46 06 03 33 42 41 30 10 01"),
            Map.entry('6', "45 36 16 05 01 10 30 41 42 33 03"), Map.entry('7', "06 46 10"), Map.entry('8', "13 04 05 16 36 45 44 33 13 02 01 10 30 41 42 33"), Map.entry('9', "01 10 30 41 45 36 16 05 04 13 43"),
            Map.entry('!', "26 22|20"), Map.entry('?', "05 16 36 45 44 23 22|20"), Map.entry('+', "03 43|25 21"), Map.entry('-', "03 43"), Map.entry('.', "20"), Map.entry('#', "10 16|30 36|02 42|04 44"), Map.entry('<', "46 03 40"));

    /** Can it be written? Null = yes, else the sign that can't. */
    static String cannot(String text) {
        for (char c : text.toUpperCase(Locale.ROOT).toCharArray()) if (c != ' ' && c != '_' && !FONT.containsKey(c)) return String.valueOf(c);
        return null;
    }

    /** How many it takes to write that so anyone can read it. */
    static int needs(String text) { return (int) Math.ceil(strokes(text).stream().mapToDouble(l -> l.size() == 1 ? 1 : length(l) / 2.4 + 1).sum()); }

    private static List<List<double[]>> strokes(String text) {
        List<List<double[]>> out = new ArrayList<>();
        double x = 0;
        for (char c : text.toUpperCase(Locale.ROOT).toCharArray()) {
            String f = FONT.get(c);
            if (f == null) { x += 3.5; continue; }
            boolean thin = c == 'I' || c == '!' || c == '.';
            for (String st : f.split("\\|")) {
                List<double[]> l = new ArrayList<>();
                for (String p : st.split(" ")) l.add(new double[]{x + p.charAt(0) - '0' - (thin ? 2 : 0), p.charAt(1) - '0'});
                out.add(l);
            }
            x += thin ? 2 : 6;
        }
        return out;
    }

    /** n people write a word: spread evenly along the strokes of its letters. */
    static List<double[]> word(String text, int n, double gap) {
        List<List<double[]>> st = strokes(text);
        int k = st.size();
        double[] len = new double[k];
        int[] m = new int[k];
        double sum = 0;
        for (int i = 0; i < k; i++) { len[i] = length(st.get(i)); sum += len[i]; }
        int left = n;
        for (int i = 0; i < k && left > 0; i++) { m[i] = 1; left--; }
        for (int i = 0; i < k && left > 0; i++) if (len[i] > 0) { m[i] = 2; left--; }     // both ends of every stroke first
        while (left > 0) {                                                            // then wherever the gaps are widest
            int best = -1;
            double w = 0;
            for (int i = 0; i < k; i++) { if (len[i] <= 0) continue; double g = len[i] / Math.max(1, m[i] - 1); if (g > w) { w = g; best = i; } }
            if (best < 0) break;
            m[best]++; left--;
        }
        double widest = 0.5;
        for (int i = 0; i < k; i++) if (len[i] > 0 && m[i] > 1) widest = Math.max(widest, len[i] / (m[i] - 1));
        double unit = Math.max(0.55 * gap, Math.min(gap / Math.min(widest, 2.2), 2.2 * gap));   // one grid step, in blocks
        List<double[]> o = new ArrayList<>();
        double x0 = 1e9, x1 = -1e9;
        for (int i = 0; i < k; i++) {
            List<double[]> l = st.get(i);
            double[] a = l.get(0), b = l.get(l.size() - 1);
            boolean loop = l.size() > 1 && a[0] == b[0] && a[1] == b[1], from = !loop && taken(o, a), to = !loop && l.size() > 1 && taken(o, b);   // (somebody of another stroke stands there already)
            int parts = loop ? m[i] : m[i] - 1 + (from ? 1 : 0) + (to ? 1 : 0);
            for (int j = 0; j < m[i]; j++) {
                double[] p = along(l, parts <= 0 ? len[i] / 2 : len[i] * (j + (from ? 1 : 0)) / parts);
                x0 = Math.min(x0, p[0]); x1 = Math.max(x1, p[0]);
                o.add(p);
            }
        }
        for (double[] p : o) { p[0] = (p[0] - (x0 + x1) / 2) * unit; p[1] = (p[1] - 3) * unit; }
        for (int i = 0; o.size() < n; i++) { double[] p = o.get(i % o.size()); o.add(new double[]{p[0] + 0.5, p[1] + 0.3}); }
        return o;
    }

    private static boolean taken(List<double[]> o, double[] p) { for (double[] q : o) if (Math.hypot(q[0] - p[0], q[1] - p[1]) < 0.5) return true; return false; }

    static double width(List<double[]> l) { double a = 0; for (double[] p : l) a = Math.max(a, Math.abs(p[0])); return a * 2; }
}
