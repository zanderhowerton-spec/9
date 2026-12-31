package dev.npclife;

import net.citizensnpcs.api.ai.Navigator;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * Speeches and crowd spreading. The army turns to face the speaker and cheers - jumping, swinging at the air, waving - but every NPC
 * starts at a different moment, has its own energy and rhythm, and takes the odd breather. With a spacing, the crowd first walks to
 * spread-out spots in front of the speaker (only valid spots: solid floor, free air all around, no water/lava), sparse or dense.
 */
final class SpeechManager {
    private static final class Fan {
        final LifeTrait t;
        Location slot;
        long startAt, nextJump, nextSwing, nextWave, pauseUntil, walkUntil, retargetAt;
        double energy;
        int body;
        boolean started, arrived, done;
        Fan(LifeTrait t) { this.t = t; }
    }

    private static final class Speech {
        final Player speaker;
        final long endAt;
        final boolean cheer;
        double spacing;
        final List<Fan> fans = new ArrayList<>();
        Speech(Player speaker, long endAt, boolean cheer, double spacing) { this.speaker = speaker; this.endAt = endAt; this.cheer = cheer; this.spacing = spacing; }
    }

    private final NPCLifePlugin plugin;
    private final List<Speech> speeches = new ArrayList<>();
    private final Random rng = new Random();
    private BukkitTask task;

    SpeechManager(NPCLifePlugin plugin) { this.plugin = plugin; }

    /** sparse / normal / dense, or a number of blocks between NPCs. -1 if invalid. */
    static double density(String s) {
        switch (s.toLowerCase(Locale.ROOT)) {
            case "sparse": return 4.5;
            case "normal": return 2.8;
            case "dense": return 1.6;
            default:
                try { return Math.max(1.0, Math.min(12.0, Double.parseDouble(s))); } catch (NumberFormatException ex) { return -1; }
        }
    }

    int start(Player speaker, List<LifeTrait> audience, int seconds, double intensity, double spacing, boolean cheer) {
        stop(speaker);
        long now = plugin.brains().now();
        Speech sp = new Speech(speaker, now + 20L * seconds, cheer, spacing);
        for (LifeTrait t : audience) {
            if (!t.getNPC().isSpawned() || t.getNPC().getEntity() == speaker || t.getNPC().getEntity().getWorld() != speaker.getWorld()) continue;
            Fan f = new Fan(t);
            f.startAt = now + rng.nextInt(80);                                   // reacts within 0-4 seconds, everyone differently
            f.energy = intensity * (0.6 + rng.nextDouble() * 0.8);
            sp.fans.add(f);
        }
        if (sp.fans.isEmpty()) return 0;
        if (spacing > 0) assignSlots(sp);
        speeches.add(sp);
        if (task == null) task = Bukkit.getScheduler().runTaskTimer(plugin, this::step, 2L, 2L);
        return sp.fans.size();
    }

    /** Change how dense the crowd is while it is running: everyone re-spreads. */
    boolean setDensity(Player speaker, double spacing) {
        for (Speech s : speeches) {
            if (s.speaker != speaker) continue;
            s.spacing = spacing;
            assignSlots(s);
            return true;
        }
        return false;
    }

    int stop(Player speaker) {
        int n = 0;
        for (Iterator<Speech> it = speeches.iterator(); it.hasNext();) {
            Speech s = it.next();
            if (speaker == null || s.speaker == speaker) { end(s); it.remove(); n++; }
        }
        if (speeches.isEmpty() && task != null) { task.cancel(); task = null; }
        return n;
    }

    // ------------------------------------------------------------------ slots
    private List<Location> crowdSlots(Player speaker, int n, double spacing) {
        World w = speaker.getWorld();
        Location sp = speaker.getLocation();
        Vector f = sp.getDirection().setY(0);
        if (f.lengthSquared() < 0.01) f = new Vector(0, 0, 1);
        f.normalize();
        double base = Math.atan2(f.getZ(), f.getX()), arc = Math.toRadians(230);
        List<Location> out = new ArrayList<>();
        for (int row = 0; row < 80 && out.size() < n; row++) {
            double r = 5.0 + row * spacing;
            int cnt = Math.max(4, (int) (r * arc / spacing));
            List<Location> rowSpots = new ArrayList<>();
            for (int j = 0; j < cnt; j++) {
                double ang = base - arc / 2 + arc * (j + 0.5) / cnt;
                double jx = (rng.nextDouble() - 0.5) * spacing * 0.5, jz = (rng.nextDouble() - 0.5) * spacing * 0.5;
                Location spot = Ground.crowdSpot(w, sp.getX() + Math.cos(ang) * r + jx, sp.getZ() + Math.sin(ang) * r + jz, sp.getBlockY());
                if (spot == null) continue;
                boolean crowded = false;
                for (Location o : out) if (o.distanceSquared(spot) < spacing * spacing * 0.36) { crowded = true; break; }
                for (Location o : rowSpots) if (o.distanceSquared(spot) < spacing * spacing * 0.36) { crowded = true; break; }
                if (!crowded) rowSpots.add(spot);
            }
            Collections.shuffle(rowSpots, rng);
            out.addAll(rowSpots);
        }
        return out;
    }

    private void assignSlots(Speech sp) {
        long now = plugin.brains().now();
        List<Location> slots = crowdSlots(sp.speaker, sp.fans.size(), sp.spacing);
        List<Fan> free = new ArrayList<>(sp.fans);
        for (Fan f : sp.fans) f.slot = null;
        for (Location slot : slots) {                                              // each spot goes to the nearest NPC that still needs one
            Fan best = null;
            double bd = Double.MAX_VALUE;
            for (Fan f : free) {
                if (!f.t.getNPC().isSpawned() || f.t.getNPC().getEntity().getWorld() != slot.getWorld()) continue;
                double d = f.t.getNPC().getEntity().getLocation().distanceSquared(slot);
                if (d < bd) { bd = d; best = f; }
            }
            if (best == null) break;
            best.slot = slot;
            free.remove(best);
        }
        for (Fan f : sp.fans) { f.arrived = f.slot == null; f.done = false; f.walkUntil = now + 20 * 25; }
    }

    // ------------------------------------------------------------------ running it
    private void end(Speech s) {
        for (Fan f : s.fans) {
            if (!f.started || f.done) continue;
            Brain b = f.t.brain();
            if (f.t.getNPC().isSpawned() && b.navigator().isNavigating()) b.navigator().cancelNavigation();
            b.setManualSprint(false);
            b.stopLook();
            b.scriptEnd();
        }
    }

    private void step() {
        long now = plugin.brains().now();
        for (Iterator<Speech> it = speeches.iterator(); it.hasNext();) {
            Speech s = it.next();
            if (!s.speaker.isOnline() || now >= s.endAt) { end(s); it.remove(); continue; }
            boolean allDone = !s.cheer;
            for (Fan f : s.fans) { tick(s, f, now); if (!f.done) allDone = false; }
            if (!s.cheer && allDone) it.remove();                                 // spread-only: finished when everyone is in place
        }
        if (speeches.isEmpty() && task != null) { task.cancel(); task = null; }
    }

    private void beginCheer(Speech s, Fan f, long now) {
        Brain b = f.t.brain();
        f.body = f.t.bodies();
        b.manualLookEntity(s.speaker);                                            // follows the speaker with a natural turn
        f.nextJump = now + 10 + rng.nextInt(50);
        f.nextSwing = now + 6 + rng.nextInt(30);
        f.nextWave = now + 30 + rng.nextInt(100);
    }

    private void tick(Speech s, Fan f, long now) {
        if (f.done || !f.t.getNPC().isSpawned()) return;
        Brain b = f.t.brain();
        if (b.combat().engaged()) return;                                          // a fight beats a speech
        if (!f.started) {
            if (now < f.startAt) return;
            f.started = true;
            b.scriptBegin();
            f.walkUntil = now + 20 * 25;
            if (s.spacing <= 0) f.arrived = true;
            if (f.arrived && s.cheer) beginCheer(s, f, now);
            return;
        }
        if (b.flight.active()) { f.walkUntil = now + 20 * 25; return; }             // still flying in
        if (!f.arrived) { walk(s, f, b, now); return; }
        if (!s.cheer) {                                                            // spread only: stands there, released
            f.done = true;
            b.setManualSprint(false);
            b.scriptEnd();
            return;
        }
        if (f.body != f.t.bodies()) { f.body = f.t.bodies(); b.manualLookEntity(s.speaker); }   // its skin just loaded: looks back at the speaker
        if (now < f.pauseUntil) return;
        double e = Math.max(0.3, f.energy);
        if (now >= f.nextJump) {
            if (b.grounded()) b.hop();
            f.nextJump = now + (long) ((12 + rng.nextInt(34)) / e);
        }
        if (now >= f.nextSwing) {
            b.swing(false);
            if (rng.nextDouble() < 0.25) {                                          // sometimes a quick flurry
                Bukkit.getScheduler().runTaskLater(plugin, () -> b.swing(false), 4L);
                Bukkit.getScheduler().runTaskLater(plugin, () -> b.swing(false), 8L);
            }
            f.nextSwing = now + (long) ((6 + rng.nextInt(20)) / e);
        }
        if (now >= f.nextWave) {
            b.wave();
            f.nextWave = now + (long) ((60 + rng.nextInt(100)) / e);
        }
        if (rng.nextDouble() < 0.006) f.pauseUntil = now + 20 + rng.nextInt(50);    // a breather, out of sync with everyone else
    }

    private void walk(Speech s, Fan f, Brain b, long now) {
        Entity e = f.t.getNPC().getEntity();
        Location here = e.getLocation();
        double d = f.slot == null || f.slot.getWorld() != here.getWorld() ? 0 : Math.hypot(here.getX() - f.slot.getX(), here.getZ() - f.slot.getZ());
        if (b.flight.worth(f.slot) && b.flight.flyTo(f.slot, null)) return;         // elytra soldier, far away: flies to its place
        Navigator nav = b.navigator();
        if (d < 1.5 || now > f.walkUntil) {
            f.arrived = true;
            if (nav.isNavigating()) nav.cancelNavigation();
            b.setManualSprint(false);
            b.setTravelJump(false);
            if (s.cheer) beginCheer(s, f, now);
            return;
        }
        if (now >= f.retargetAt || !nav.isNavigating()) {
            f.retargetAt = now + 15 + rng.nextInt(10);
            nav.getLocalParameters().speedModifier(d > 10 ? 1.25f : 1.0f);
            nav.getLocalParameters().distanceMargin(0.6);
            nav.getLocalParameters().range((float) Math.max(30.0, d * 1.5));
            nav.setTarget(f.slot);
            b.setManualSprint(d > 12);
            b.setTravelJump(d > 12);
        }
    }
}
