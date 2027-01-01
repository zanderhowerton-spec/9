package dev.npclife;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * An ambush: they lie or crouch where they are, without a name over their heads and without a sound, until an enemy comes close enough
 * (or hits one of them, or you give the signal). Then a horn, and they're all up and at him.
 */
final class AmbushManager {
    private final class Trap {
        final List<LifeTrait> ts;
        final Map<LifeTrait, Double> hp = new HashMap<>();
        final String foe;
        final double near;
        final UUID starter;
        final boolean lie;
        Trap(List<LifeTrait> ts, String foe, double near, UUID starter, boolean lie) { this.ts = ts; this.foe = foe; this.near = near; this.starter = starter; this.lie = lie; }
    }

    private final NPCLifePlugin plugin;
    private final Random rng = new Random();
    private final List<Trap> traps = new ArrayList<>();
    private BukkitTask task;

    AmbushManager(NPCLifePlugin plugin) { this.plugin = plugin; }

    boolean has(LifeTrait t) { for (Trap x : traps) if (x.ts.contains(t)) return true; return false; }

    static final String USAGE = "/npcx army ambush [<enemy team|army|player>] [distance=10] [pose=lie|crouch] [team=..|army=..|all]   |   army ambush now | stop";

    void command(CommandSender s, String[] a, ArmyCommand army) {
        Map<String, String> opt = ArmyCommand.options(a, 2);
        String arg = a.length > 2 && !a[2].contains("=") && !List.of("all", "selected").contains(a[2].toLowerCase(Locale.ROOT)) ? a[2] : null;
        if (arg != null && List.of("stop", "off", "end").contains(arg.toLowerCase(Locale.ROOT))) {
            List<LifeTrait> who = army.picked(s, a, opt);
            int n = 0;
            for (Trap x : new ArrayList<>(traps)) { List<LifeTrait> up = new ArrayList<>(x.ts); if (who != null) up.retainAll(who); n += up.size(); release(up); }
            LifeCommand.say(s, n > 0 ? "<white>" + n + "</white> of them get up again." : "Nobody lies in ambush.");
            return;
        }
        if (arg != null && List.of("now", "go", "spring", "attack").contains(arg.toLowerCase(Locale.ROOT))) {
            if (traps.isEmpty()) { LifeCommand.say(s, "Nobody lies in ambush."); return; }
            for (Trap x : new ArrayList<>(traps)) spring(x, null);
            LifeCommand.say(s, "Now!");
            return;
        }
        for (String k : opt.keySet()) if (!List.of("distance", "pose", "team", "army").contains(k)) { LifeCommand.err(s, "Unknown setting '" + k + "'. " + USAGE); return; }
        List<LifeTrait> ts = army.orLed(s, a, opt);
        ts.removeIf(t -> !t.getNPC().isSpawned() || !(t.getNPC().getEntity() instanceof Player) || t.brain().combat().engaged() || t.brain().mount.riding());
        if (ts.isEmpty()) { LifeCommand.err(s, "Nobody there who could (select soldiers, or add team=<name> / army=<name> / all; not in a fight, not on horseback)."); return; }
        if (arg != null && !army.armyNames().contains(arg.toLowerCase(Locale.ROOT)) && !plugin.teams().exists(arg.toLowerCase(Locale.ROOT)) && Bukkit.getPlayerExact(arg) == null) { LifeCommand.err(s, "There's no team, army or player called '" + arg + "'."); return; }
        double near;
        try { near = Math.max(2, Math.min(60, Double.parseDouble(opt.getOrDefault("distance", "10")))); } catch (NumberFormatException ex) { LifeCommand.err(s, "distance= must be a number."); return; }
        boolean lie = !List.of("crouch", "sneak", "kneel").contains(opt.getOrDefault("pose", "lie").toLowerCase(Locale.ROOT));
        plugin.release(ts, null);
        Trap x = new Trap(ts, arg == null ? null : arg.toLowerCase(Locale.ROOT), near, s instanceof Player p ? p.getUniqueId() : null, lie);
        traps.add(x);
        for (LifeTrait t : ts) {
            Player p = (Player) t.getNPC().getEntity();
            t.brain().scriptBegin();
            t.brain().combat().suppressed = true;
            x.hp.put(t, p.getHealth());
            NPCLifePlugin.later(2 + rng.nextInt(16), () -> { if (x.ts.contains(t) && traps.contains(x)) hide(x, t); });
        }
        if (task == null) task = Bukkit.getScheduler().runTaskTimer(plugin, this::step, 20L, 4L);
        LifeCommand.say(s, "<white>" + ts.size() + "</white> of them " + (lie ? "lie down" : "crouch") + " and wait until " + (arg == null ? "an enemy" : "<white>" + arg + "</white>") + " is " + (int) near + " blocks away. <gray>/npcx army ambush now | stop</gray>");
    }

    private void hide(Trap x, LifeTrait t) { if (!t.getNPC().isSpawned()) return; Looks.hideTag(t, true); Poses.set(t, x.lie ? "crawl" : "kneel"); }

    private void step() {
        for (Trap x : new ArrayList<>(traps)) {
            x.ts.removeIf(t -> !t.getNPC().isSpawned() && !t.awayBriefly());
            if (x.ts.isEmpty()) { traps.remove(x); continue; }
            Entity by = null;
            List<Entity> named = x.foe == null ? null : plugin.brains().group(x.foe);
            look:
            for (LifeTrait t : x.ts) {
                if (!(t.getNPC().isSpawned() && t.getNPC().getEntity() instanceof Player p)) continue;
                if (p.getHealth() < x.hp.getOrDefault(t, 0.0) - 0.4) { by = p; break; }    // somebody has found him
                x.hp.put(t, p.getHealth());
                if (named != null) { for (Entity e : named) if (e.getWorld() == p.getWorld() && e.getLocation().distanceSquared(p.getLocation()) <= x.near * x.near && game(e)) { by = e; break look; } }
                else for (Entity e : p.getNearbyEntities(x.near, x.near, x.near)) if (e instanceof Player && hostile(t, e) && game(e) && e.getLocation().distanceSquared(p.getLocation()) <= x.near * x.near) { by = e; break look; }
            }
            if (by != null) spring(x, by);
        }
        if (traps.isEmpty() && task != null) { task.cancel(); task = null; }
    }

    private static boolean game(Entity e) { return !(e instanceof Player p) || Combat.isNpc(p) || (p.getGameMode() != GameMode.CREATIVE && p.getGameMode() != GameMode.SPECTATOR); }
    private boolean hostile(LifeTrait t, Entity e) { String a = t.team(), b = plugin.teams().teamOf(e); return a != null && b != null && !a.equalsIgnoreCase(b) && plugin.teams().areHostile(a, b); }

    /** Up, and at them. */
    private void spring(Trap x, Entity by) {
        List<LifeTrait> ts = new ArrayList<>(x.ts);
        List<Entity> foes = new ArrayList<>();
        if (x.foe != null) foes.addAll(plugin.brains().group(x.foe));
        for (LifeTrait t : ts) if (t.getNPC().isSpawned()) for (Entity e : t.getNPC().getEntity().getNearbyEntities(40, 20, 40)) if (e instanceof Player && hostile(t, e) && !foes.contains(e)) foes.add(e);
        foes.removeIf(e -> !(e instanceof LivingEntity l) || l.isDead() || !game(e) || ts.stream().anyMatch(t -> t.getNPC().isSpawned() && t.getNPC().getEntity() == e));
        release(ts);
        if (ts.isEmpty()) return;
        for (LifeTrait t : ts) if (t.getNPC().isSpawned()) { SquadManager.horn(t.getNPC().getEntity().getLocation(), 1); break; }
        Player p = x.starter == null ? null : Bukkit.getPlayer(x.starter);
        if (p != null && by != null) { boolean own = ts.stream().anyMatch(t -> t.getNPC().isSpawned() && t.getNPC().getEntity() == by); String who = "<white>" + org.bukkit.ChatColor.stripColor(by.getName()) + "</white>"; LifeCommand.say(p, own ? "The ambush is over: " + who + " was found." : "Ambush! " + who + " walked into it."); }
        if (foes.isEmpty()) return;
        for (LifeTrait t : ts) {
            if (!t.getNPC().isSpawned()) continue;
            if (!t.combatOn()) t.setCombatMode("on");
            NPCLifePlugin.later(1 + rng.nextInt(9), () -> {
                if (!t.getNPC().isSpawned()) return;
                Location at = t.getNPC().getEntity().getLocation();
                foes.stream().filter(e -> e.isValid() && !e.isDead() && e.getWorld() == at.getWorld()).min(Comparator.comparingDouble(e -> e.getLocation().distanceSquared(at) * (0.8 + rng.nextDouble() * 0.4))).ifPresent(e -> t.brain().combat().chargeAt(e));
            });
        }
    }

    void release(List<LifeTrait> ts) {
        for (Trap x : new ArrayList<>(traps)) {
            for (LifeTrait t : ts) if (x.ts.remove(t)) { Poses.end(t); Looks.hideTag(t, false); t.brain().combat().suppressed = false; t.brain().scriptEnd(); }
            if (x.ts.isEmpty()) traps.remove(x);
        }
    }

    void stopAll() { for (Trap x : new ArrayList<>(traps)) release(new ArrayList<>(x.ts)); if (task != null) { task.cancel(); task = null; } }
}
