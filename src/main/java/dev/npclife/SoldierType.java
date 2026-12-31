package dev.npclife;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;

/** What kind of soldier an army NPC is: "normal" (on foot) or "elytra" (flies to anything far away). */
final class SoldierType {
    static final String NORMAL = "normal", ELYTRA = "elytra";
    static final List<String> ALL = List.of(NORMAL, ELYTRA);

    /** The type a word means, or null if there's no such type. */
    static String parse(String s) {
        if (s == null) return null;
        return switch (s.trim().toLowerCase(Locale.ROOT)) {
            case "normal", "ground", "default", "foot", "infantry", "walker" -> NORMAL;
            case "elytra", "fly", "flyer", "flier", "flying", "air", "wings" -> ELYTRA;
            default -> null;
        };
    }

    /** "elytra" or a mix like "elytra:40,normal:60". Returns an error message, or null if it's fine. */
    static String check(String spec) {
        double sum = 0;
        for (String part : spec.split(",")) {
            String[] kv = part.split(":");
            if (parse(kv[0]) == null) return "There's no type '" + kv[0].trim() + "'. Types: " + String.join(", ", ALL) + " (or a mix: elytra:40,normal:60)";
            try { double w = kv.length > 1 ? Double.parseDouble(kv[1].replace("%", "").trim()) : 1; if (!(w >= 0) || w > 1e6) throw new NumberFormatException(); sum += w; }
            catch (NumberFormatException ex) { return "'" + part.trim() + "' - use <type>:<number>, like elytra:40"; }
        }
        return sum <= 0 ? "At least one type needs a number above 0." : null;
    }

    /** One value per soldier, in exactly the asked proportions (40% of 100 is 40, not "about 40"), shuffled. */
    static List<String> deal(String spec, int n) {
        String[] parts = spec.split(",");
        double[] w = new double[parts.length];
        String[] ty = new String[parts.length];
        double sum = 0;
        for (int i = 0; i < parts.length; i++) {
            String[] kv = parts[i].split(":");
            ty[i] = parse(kv[0]);
            w[i] = kv.length > 1 ? Double.parseDouble(kv[1].replace("%", "").trim()) : 1;
            sum += w[i];
        }
        List<String> out = new java.util.ArrayList<>(n);
        double acc = 0;
        for (int i = 0; i < parts.length; i++) {
            acc += w[i];
            long upTo = Math.round(acc / sum * n);
            while (out.size() < upTo) out.add(ty[i]);
        }
        java.util.Collections.shuffle(out, ThreadLocalRandom.current());
        return out;
    }
}
