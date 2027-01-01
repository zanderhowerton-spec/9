package dev.npclife;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.SoundCategory;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.TextDisplay;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;

/** Speech bubbles: what somebody says appears over his head, letter by letter, and goes with him. */
final class TalkManager {
    private static final class Bubble { net.kyori.adventure.text.format.TextColor sign; final LifeTrait who; final String text; final boolean loud; Entity on; TextDisplay box; int shown, body; long until; Bubble(LifeTrait who, String text, boolean loud) { this.who = who; this.text = text; this.loud = loud; } }

    private final NPCLifePlugin plugin;
    private final List<Bubble> bubbles = new ArrayList<>();
    private BukkitTask task;

    TalkManager(NPCLifePlugin plugin) { this.plugin = plugin; }

    /** seconds <= 0: as long as it takes to read it. loud: big letters, all at once. */
    boolean say(LifeTrait t, String text, double seconds, boolean loud) {
        if (!t.getNPC().isSpawned()) return false;
        hush(t);
        Bubble b = new Bubble(t, text, loud);
        b.shown = loud ? text.length() : 0;
        b.until = plugin.brains().now() + (long) ((seconds > 0 ? seconds : loud ? 2.5 : 2.2 + text.length() * 0.09) * 20) + (loud ? 0 : text.length() * 3L / 2);
        if (!open(b)) return false;
        bubbles.add(b);
        if (task == null) task = Bukkit.getScheduler().runTaskTimer(plugin, this::step, 1L, 1L);
        return true;
    }

    /** A sign over his head that stays there, in that colour: a king's crown. Null = away with it. */
    void sign(LifeTrait t, String text, net.kyori.adventure.text.format.TextColor c) {
        for (Bubble b : new ArrayList<>(bubbles)) if (b.who == t && b.sign != null) close(b);
        if (text == null || !t.getNPC().isSpawned()) return;
        Bubble b = new Bubble(t, text, true);
        b.sign = c; b.shown = text.length(); b.until = Long.MAX_VALUE;
        if (!open(b)) return;
        bubbles.add(b);
        if (task == null) task = Bukkit.getScheduler().runTaskTimer(plugin, this::step, 1L, 1L);
    }

    private boolean open(Bubble b) {
        b.on = b.who.getNPC().getEntity();
        b.body = b.who.bodies();
        b.box = b.on.getWorld().spawn(b.on.getLocation().add(0, 1.8, 0), TextDisplay.class, d -> {
            d.setPersistent(false);
            d.setBillboard(Display.Billboard.CENTER);
            d.setLineWidth(150);
            d.setBackgroundColor(Color.fromARGB(b.loud ? 0 : 225, 250, 250, 250));
            d.setShadowed(b.loud);
            d.setSeeThrough(false);
            d.setBrightness(new Display.Brightness(15, 15));
            float k = b.sign != null ? 2.4f : b.loud ? 1.35f : 0.95f;
            d.setTransformation(new Transformation(new Vector3f(0, 0.62f, 0), new AxisAngle4f(), new Vector3f(k, k, k), new AxisAngle4f()));
            write(b, d);
        });
        return b.on.addPassenger(b.box);
    }

    private static void write(Bubble b, TextDisplay d) { d.text(Component.text(" " + b.text.substring(0, Math.min(b.text.length(), b.shown)) + " ", b.sign != null ? b.sign : b.loud ? NamedTextColor.WHITE : NamedTextColor.BLACK)); }

    private void step() {
        long now = plugin.brains().now();
        for (Bubble b : new ArrayList<>(bubbles)) {
            boolean alive = b.who.getNPC().isSpawned();
            if (now >= b.until || (!alive && !b.who.awayBriefly())) { close(b); continue; }
            if (!alive) continue;
            if (b.body != b.who.bodies() || !b.box.isValid()) { if (b.box.isValid()) b.box.remove(); if (!open(b)) { close(b); continue; } }   // a new body: the bubble moves over to it
            if (b.shown < b.text.length() && now % 3 != 0) {
                b.shown++;
                write(b, b.box);
                if (b.shown % 2 == 0 && b.text.charAt(b.shown - 1) != ' ') b.on.getWorld().playSound(b.on.getLocation(), "block.wooden_button.click_on", SoundCategory.PLAYERS, 0.18f, 1.75f + (float) Math.random() * 0.25f);
            }
        }
        if (bubbles.isEmpty() && task != null) { task.cancel(); task = null; }
    }

    private void close(Bubble b) { if (b.box != null && b.box.isValid()) b.box.remove(); bubbles.remove(b); }
    void hush(LifeTrait t) { for (Bubble b : new ArrayList<>(bubbles)) if (b.who == t && b.sign == null) close(b); }
    void stopAll() { for (Bubble b : new ArrayList<>(bubbles)) close(b); if (task != null) { task.cancel(); task = null; } }
}
