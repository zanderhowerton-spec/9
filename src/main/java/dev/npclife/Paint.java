package dev.npclife;

import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Color;
import org.bukkit.DyeColor;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Colours by name, and the colour of a team: for smoke trails, glow, name tags, boss bars, leather and banners. */
enum Paint {
    RED(0xFF2B1F, NamedTextColor.RED, DyeColor.RED, BossBar.Color.RED),
    BLUE(0x2E5CFF, NamedTextColor.BLUE, DyeColor.BLUE, BossBar.Color.BLUE),
    LIME(0x6BFF2E, NamedTextColor.GREEN, DyeColor.LIME, BossBar.Color.GREEN),
    YELLOW(0xFFE22E, NamedTextColor.YELLOW, DyeColor.YELLOW, BossBar.Color.YELLOW),
    PURPLE(0x9B30FF, NamedTextColor.DARK_PURPLE, DyeColor.PURPLE, BossBar.Color.PURPLE),
    ORANGE(0xFF8A1F, NamedTextColor.GOLD, DyeColor.ORANGE, BossBar.Color.YELLOW),
    CYAN(0x16C7C7, NamedTextColor.DARK_AQUA, DyeColor.CYAN, BossBar.Color.BLUE),
    PINK(0xFF7EB6, NamedTextColor.LIGHT_PURPLE, DyeColor.PINK, BossBar.Color.PINK),
    WHITE(0xFFFFFF, NamedTextColor.WHITE, DyeColor.WHITE, BossBar.Color.WHITE),
    GREEN(0x1FA82E, NamedTextColor.DARK_GREEN, DyeColor.GREEN, BossBar.Color.GREEN),
    AQUA(0x4FD8FF, NamedTextColor.AQUA, DyeColor.LIGHT_BLUE, BossBar.Color.BLUE),
    MAGENTA(0xF03CE0, NamedTextColor.LIGHT_PURPLE, DyeColor.MAGENTA, BossBar.Color.PINK),
    GRAY(0x8A9296, NamedTextColor.GRAY, DyeColor.GRAY, BossBar.Color.WHITE),
    BLACK(0x18181C, NamedTextColor.DARK_GRAY, DyeColor.BLACK, BossBar.Color.WHITE),
    BROWN(0x8A5A32, NamedTextColor.GOLD, DyeColor.BROWN, BossBar.Color.YELLOW);

    final Color color;
    final NamedTextColor text;
    final DyeColor dye;
    final BossBar.Color bar;
    Paint(int rgb, NamedTextColor text, DyeColor dye, BossBar.Color bar) { color = Color.fromRGB(rgb); this.text = text; this.dye = dye; this.bar = bar; }

    /** Null = there's no such colour. */
    static Paint of(String s) {
        if (s == null) return null;
        return switch (s.trim().toLowerCase(Locale.ROOT).replace("_", "").replace("-", "").replace(" ", "")) {
            case "red", "crimson", "darkred" -> RED;
            case "blue", "darkblue", "navy" -> BLUE;
            case "lime", "lightgreen" -> LIME;
            case "yellow" -> YELLOW;
            case "purple", "violet", "darkpurple" -> PURPLE;
            case "orange", "gold" -> ORANGE;
            case "cyan", "teal", "darkaqua" -> CYAN;
            case "pink", "lightpurple" -> PINK;
            case "white" -> WHITE;
            case "green", "darkgreen" -> GREEN;
            case "aqua", "lightblue", "sky" -> AQUA;
            case "magenta" -> MAGENTA;
            case "gray", "grey", "silver", "lightgray", "lightgrey", "darkgray", "darkgrey" -> GRAY;
            case "black" -> BLACK;
            case "brown" -> BROWN;
            default -> null;
        };
    }

    static List<String> names() { List<String> o = new ArrayList<>(); for (Paint p : values()) o.add(p.name().toLowerCase(Locale.ROOT)); return o; }

    /** A colour word somewhere in the name ("red", "team_blue", "redarmy"). Null = none. */
    static Paint in(String name) {
        Paint p = of(name);
        if (p != null || name == null) return p;
        String s = name.toLowerCase(Locale.ROOT);
        for (Paint x : values()) if (s.contains(x.name().toLowerCase(Locale.ROOT))) return x;
        return null;
    }

    /** The smoke behind an elytra soldier right now. Null = none. */
    static Color trail(LifeTrait t, long now) {
        String s = t.opt("trail");
        if (s == null) s = NPCLifePlugin.get().getConfig().getString("elytra.trail", "off");
        switch (s) {
            case "off", "none", "no", "false" -> { return null; }
            case "rainbow" -> { int c = java.awt.Color.HSBtoRGB((float) ((now * 2 + t.getNPC().getId() * 23L) % 360) / 360f, 0.85f, 1f); return Color.fromRGB(c & 0xFFFFFF); }
            case "team" -> { return NPCLifePlugin.get().teams().paint(t.team() != null ? t.team() : t.armyName()).color; }
            default -> { Paint p = of(s); return p == null ? null : p.color; }
        }
    }
}
