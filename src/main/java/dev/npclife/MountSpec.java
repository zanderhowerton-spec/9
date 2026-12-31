package dev.npclife;

import org.bukkit.Material;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.AbstractHorse;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Horse;
import org.bukkit.entity.LivingEntity;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

/** What kind of horse a soldier rides: animal, armor, saddle, color, markings, speed, jump, health. */
final class MountSpec {
    /** The options of /npcx army horse (and of army spawn ... horse=yes). */
    static final List<String> KEYS = List.of("kind", "armor", "saddle", "color", "markings", "speed", "jump", "health");
    static final List<String> KINDS = List.of("horse", "skeleton", "zombie", "donkey", "mule", "camel");
    static final List<String> ARMORS = List.of("none", "leather", "copper", "iron", "gold", "diamond", "netherite");
    static final List<String> COLORS = List.of("random", "white", "creamy", "chestnut", "brown", "black", "gray", "dark_brown");
    static final List<String> MARKINGS = List.of("random", "none", "white", "whitefield", "white_dots", "black_dots");

    String kind = "horse", armor = "none", color = "random", markings = "random";
    boolean saddle = true;
    double speed = 10, jump = 2.2, health = 30;                                    // blocks per second at a gallop, blocks high, health points

    /** What config.yml says (horse: ...). */
    static MountSpec fromConfig() {
        FileConfiguration c = NPCLifePlugin.get().getConfig();
        MountSpec m = new MountSpec();
        Map<String, String> o = new LinkedHashMap<>();
        for (String k : KEYS) if (c.isSet("horse." + k)) o.put(k, String.valueOf(c.get("horse." + k)));
        for (Map.Entry<String, String> e : o.entrySet()) m.set(e.getKey(), e.getValue());   // a value that makes no sense keeps the default
        return m;
    }

    /** Sets one option. Returns what's wrong with it, or null. */
    String set(String key, String value) {
        String v = value.trim().toLowerCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        switch (name(key)) {
            case "kind" -> {
                v = v.replace("_horse", "");
                if (!KINDS.contains(v)) return "kind= must be one of " + String.join(", ", KINDS) + ".";
                kind = v;
            }
            case "armor" -> {
                v = v.equals("golden") ? "gold" : v.equals("no") || v.equals("off") || v.equals("false") ? "none" : v;
                if (!ARMORS.contains(v)) return "armor= must be one of " + String.join(", ", ARMORS) + ".";
                armor = v;
            }
            case "saddle" -> {
                if (List.of("yes", "true", "on").contains(v)) saddle = true;
                else if (List.of("no", "false", "off", "none").contains(v)) saddle = false;
                else return "saddle= must be yes or no.";
            }
            case "color" -> {
                v = v.equals("grey") ? "gray" : v.equals("cream") ? "creamy" : v.equals("darkbrown") ? "dark_brown" : v;
                if (!COLORS.contains(v)) return "color= must be one of " + String.join(", ", COLORS) + ".";
                color = v;
            }
            case "markings" -> {
                if (!MARKINGS.contains(v)) return "markings= must be one of " + String.join(", ", MARKINGS) + ".";
                markings = v;
            }
            case "speed", "jump", "health" -> {
                double d;
                try { d = Double.parseDouble(v); } catch (NumberFormatException ex) { return key + "= must be a number."; }
                switch (name(key)) {
                    case "speed" -> speed = Math.max(4, Math.min(20, d));
                    case "jump" -> jump = Math.max(1.1, Math.min(5, d));
                    default -> health = Math.max(1, Math.min(200, d));
                }
            }
            default -> { return "Unknown horse option '" + key + "'. Options: " + String.join("=, ", KEYS) + "="; }
        }
        return null;
    }

    static String name(String key) {
        String k = key.toLowerCase(Locale.ROOT);
        return switch (k) { case "armour" -> "armor"; case "colour" -> "color"; case "marking", "marks", "pattern" -> "markings"; case "hp" -> "health"; default -> k; };
    }
    static boolean isKey(String key) { return KEYS.contains(name(key)); }

    MountSpec copy() {
        MountSpec m = new MountSpec();
        m.kind = kind; m.armor = armor; m.color = color; m.markings = markings; m.saddle = saddle; m.speed = speed; m.jump = jump; m.health = health;
        return m;
    }

    /** "random" becomes one color and one set of markings for this soldier, so its horse looks the same after a restart. */
    MountSpec settle(Random rng) {
        if (color.equals("random")) color = COLORS.get(1 + rng.nextInt(COLORS.size() - 1));
        if (markings.equals("random")) markings = MARKINGS.get(1 + rng.nextInt(MARKINGS.size() - 1));
        return this;
    }

    String save() {
        return "kind=" + kind + ";armor=" + armor + ";saddle=" + (saddle ? "yes" : "no") + ";color=" + color + ";markings=" + markings + ";speed=" + speed + ";jump=" + jump + ";health=" + health;
    }

    static MountSpec load(String s) {
        if (s == null || s.isBlank()) return null;
        MountSpec m = new MountSpec();
        for (String p : s.split(";")) { int eq = p.indexOf('='); if (eq > 0) m.set(p.substring(0, eq), p.substring(eq + 1)); }
        return m;
    }

    String look() {
        return (kind.equals("horse") ? color.replace('_', ' ') + " horse" : kind.equals("skeleton") || kind.equals("zombie") ? kind + " horse" : kind)
                + (wearsArmor() ? ", " + (armor.equals("none") ? "no armor" : armor + " armor") : "") + ", " + (saddle ? "saddle" : "no saddle");
    }

    EntityType entity() {
        return switch (kind) {
            case "skeleton" -> EntityType.SKELETON_HORSE;
            case "zombie" -> EntityType.ZOMBIE_HORSE;
            case "donkey" -> EntityType.DONKEY;
            case "mule" -> EntityType.MULE;
            case "camel" -> EntityType.CAMEL;
            default -> EntityType.HORSE;
        };
    }

    ItemStack armorItem() {
        Material m = armor.equals("none") ? null : Material.matchMaterial((armor.equals("gold") ? "golden" : armor) + "_horse_armor");
        return m == null ? null : new ItemStack(m);
    }

    /** Horse armor only fits horses and zombie horses, like in the game itself. */
    boolean wearsArmor() { return kind.equals("horse") || kind.equals("zombie"); }

    /** Gives an animal its looks and its gear. (The saddle is only shown to players, see MountManager.) fresh = in full health. */
    void dress(AbstractHorse h, boolean fresh) {
        if (h instanceof Horse x) {
            for (Horse.Color c : Horse.Color.values()) if (c.name().equalsIgnoreCase(color)) x.setColor(c);
            for (Horse.Style st : Horse.Style.values()) if (st.name().equalsIgnoreCase(markings)) x.setStyle(st);
        }
        if (wearsArmor() && h.getEquipment() != null) h.getEquipment().setItem(EquipmentSlot.BODY, armorItem());
        double max = value(h, Attribute.MAX_HEALTH), frac = max <= 0 || fresh ? 1 : h.getHealth() / max;
        base(h, Attribute.MAX_HEALTH, health);
        h.setHealth(Math.max(1, Math.min(health, health * frac)));
        base(h, Attribute.MOVEMENT_SPEED, speed / 43.0);                          // what it would run at with a player in the saddle
        base(h, Attribute.JUMP_STRENGTH, Math.sqrt(jump * 0.17));
        base(h, Attribute.FOLLOW_RANGE, 48);
        base(h, Attribute.STEP_HEIGHT, 1.1);
        base(h, Attribute.SAFE_FALL_DISTANCE, 7);
    }

    private static void base(LivingEntity e, Attribute a, double v) { AttributeInstance i = e.getAttribute(a); if (i != null) i.setBaseValue(v); }
    private static double value(LivingEntity e, Attribute a) { AttributeInstance i = e.getAttribute(a); return i == null ? 0 : i.getValue(); }

    /** Reads horse options out of a command's options into this one. Returns an error, or null. Used keys are added to "used". */
    String read(Map<String, String> opt, List<String> used) {
        for (Map.Entry<String, String> e : opt.entrySet()) {
            if (!isKey(e.getKey())) continue;
            String bad = set(e.getKey(), e.getValue());
            if (bad != null) return bad;
            if (used != null) used.add(name(e.getKey()));
        }
        return null;
    }

    static List<String> tab() {
        List<String> out = new ArrayList<>();
        for (String a : ARMORS) out.add("armor=" + a);
        out.addAll(List.of("saddle=yes", "saddle=no"));
        for (String c : COLORS) out.add("color=" + c);
        for (String m : MARKINGS) out.add("markings=" + m);
        for (String k : KINDS) out.add("kind=" + k);
        out.addAll(List.of("speed=10", "jump=2.2", "health=30"));
        return out;
    }
}
