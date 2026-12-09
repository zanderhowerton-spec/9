package dev.npclife;

import org.bukkit.configuration.ConfigurationSection;

import java.util.EnumMap;
import java.util.Locale;
import java.util.Random;

final class Personality {
    String name;
    double thinkMin = 0.6, thinkMax = 1.8;   // seconds between decision rounds
    double awareness = 12;                   // blocks
    double walkMin = 4, walkMax = 16;        // wander hop length
    double lookSpeed = 14;                   // max head degrees/tick
    double speedMod = 1.0;                   // walking speed multiplier
    double workBias = 0;                    // 0..1: chance to prefer containers when interacting
    double radius = -1;                      // >0: sets the NPC's wander radius when applied
    double npcAffinity = 0.5;                // 0 = prefers players, 1 = prefers NPCs
    final EnumMap<ActionType, ActionConfig> actions = new EnumMap<>(ActionType.class);

    ActionConfig cfg(ActionType t) { return actions.get(t); }

    static Personality base(String name) {
        Personality p = new Personality();
        p.name = name;
        for (ActionType t : ActionType.values()) p.actions.put(t, t.defaults());
        return p;
    }

    Personality copy() {
        Personality p = base(name);
        p.thinkMin = thinkMin; p.thinkMax = thinkMax; p.awareness = awareness; p.walkMin = walkMin;
        p.walkMax = walkMax; p.lookSpeed = lookSpeed; p.speedMod = speedMod; p.npcAffinity = npcAffinity; p.radius = radius; p.workBias = workBias;
        for (ActionType t : ActionType.values()) p.actions.put(t, actions.get(t).copy());
        return p;
    }

    void write(ConfigurationSection s) {
        s.set("think-min", thinkMin); s.set("think-max", thinkMax); s.set("awareness", awareness);
        s.set("walk-min", walkMin); s.set("walk-max", walkMax); s.set("look-speed", lookSpeed);
        s.set("speed", speedMod); s.set("npc-affinity", npcAffinity); s.set("radius", radius); s.set("work-bias", workBias);
        ConfigurationSection a = s.createSection("actions");
        for (ActionType t : ActionType.values())
            actions.get(t).write(a.createSection(t.name().toLowerCase(Locale.ROOT)));
    }

    static Personality read(String name, ConfigurationSection s) {
        Personality p = base(name);
        p.thinkMin = s.getDouble("think-min", p.thinkMin); p.thinkMax = s.getDouble("think-max", p.thinkMax);
        p.awareness = s.getDouble("awareness", p.awareness);
        p.walkMin = s.getDouble("walk-min", p.walkMin); p.walkMax = s.getDouble("walk-max", p.walkMax);
        p.lookSpeed = s.getDouble("look-speed", p.lookSpeed); p.speedMod = s.getDouble("speed", p.speedMod);
        p.npcAffinity = s.getDouble("npc-affinity", p.npcAffinity); p.radius = s.getDouble("radius", p.radius); p.workBias = s.getDouble("work-bias", p.workBias);
        ConfigurationSection a = s.getConfigurationSection("actions");
        if (a != null) for (ActionType t : ActionType.values()) {
            ConfigurationSection x = a.getConfigurationSection(t.name().toLowerCase(Locale.ROOT));
            if (x != null) p.actions.get(t).read(x);
        }
        return p;
    }

    /** A fresh, different-every-time personality. */
    static Personality random(Random r, String name) {
        Personality p = base(name);
        double activity = 0.4 + r.nextDouble() * 1.6;
        for (ActionType t : ActionType.values()) {
            ActionConfig c = p.cfg(t);
            switch (t) {
                case FLEE, APPROACH, INTERACT -> c.probability = r.nextDouble() * 40;
                default -> c.probability = clamp(c.probability * activity * (0.25 + r.nextDouble() * 2.5), 0, 95);
            }
            double cd = 0.4 + r.nextDouble() * 2.2, du = 0.6 + r.nextDouble() * 1.6;
            c.cdMin *= cd; c.cdMax *= cd; c.durMin *= du; c.durMax *= du;
            c.enabled = t == ActionType.SNEAK_SPAM ? r.nextDouble() > 0.5 : r.nextDouble() > 0.1;
        }
        p.thinkMin = 0.4 + r.nextDouble();
        p.thinkMax = p.thinkMin + 0.5 + r.nextDouble() * 1.5;
        p.walkMin = 2 + r.nextDouble() * 10;
        p.walkMax = p.walkMin + 4 + r.nextDouble() * 35;
        p.lookSpeed = 6 + r.nextDouble() * 20;
        p.awareness = 8 + r.nextDouble() * 12;
        p.speedMod = 0.85 + r.nextDouble() * 0.3;
        p.npcAffinity = r.nextDouble();
        return p;
    }

    /** "Getting on with their day": strolling about, going over to each other, looking around, a short jog now and then. level 0.5-2. */
    static Personality bustle(Random r, double level) {
        Personality p = base("bustle");
        set(p, ActionType.WALK, 55 * level, 3, 12, 8, 25, r);
        set(p, ActionType.APPROACH, 22 * level, 15, 45, 6, 14, r);
        set(p, ActionType.LOOK_AROUND, 50, 3, 9, 1, 3, r);
        set(p, ActionType.WATCH, 35, 4, 12, 2, 6, r);
        set(p, ActionType.TURN_AROUND, 6, 15, 40, 1, 2, r);
        set(p, ActionType.IDLE, 30 / Math.max(0.5, level), 4, 12, 3, 10, r);
        set(p, ActionType.JUMP, 5, 10, 30, 0.5, 1.5, r);
        set(p, ActionType.SPRINT, 7 * level, 15, 45, 2, 5, r);
        set(p, ActionType.SNEAK, 3, 30, 90, 1, 3, r);
        set(p, ActionType.SNEAK_SPAM, 0, 60, 120, 1, 2, r);
        p.cfg(ActionType.SNEAK_SPAM).enabled = false;
        set(p, ActionType.INTERACT, 4, 40, 120, 3, 6, r);
        set(p, ActionType.SWAP_ITEM, 10, 15, 40, 0, 0, r);
        set(p, ActionType.SWING, 5, 20, 60, 0, 0, r);
        set(p, ActionType.GREET, 8, 20, 60, 1.5, 3.5, r);
        set(p, ActionType.BROWSE, 15, 20, 60, 8, 22, r);
        set(p, ActionType.FLEE, 0, 6, 20, 5, 12, r);
        p.cfg(ActionType.FLEE).enabled = false;                               // soldiers don't run from people
        p.thinkMin = 0.6 + r.nextDouble() * 0.6;
        p.thinkMax = p.thinkMin + 1 + r.nextDouble();
        p.walkMin = 3 + r.nextDouble() * 3;
        p.walkMax = p.walkMin + 7 + r.nextDouble() * 12;
        p.npcAffinity = 0.6 + r.nextDouble() * 0.35;                          // mostly hangs around its own group
        p.speedMod = 0.9 + r.nextDouble() * 0.2;
        p.lookSpeed = 8 + r.nextDouble() * 6;
        p.awareness = 10 + r.nextDouble() * 6;
        return p;
    }

    private static void set(Personality p, ActionType t, double prob, double cdMin, double cdMax, double durMin, double durMax, Random r) {
        ActionConfig c = p.cfg(t);
        double k = 0.8 + r.nextDouble() * 0.45;                                // nobody is exactly the same
        c.enabled = prob > 0;
        c.probability = clamp(prob * (0.7 + r.nextDouble() * 0.6), 0, 95);
        c.cdMin = cdMin * k; c.cdMax = cdMax * k; c.durMin = durMin * k; c.durMax = durMax * k;
    }

    static double clamp(double v, double lo, double hi) { return Math.max(lo, Math.min(hi, v)); }
}
