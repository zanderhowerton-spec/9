package dev.npclife;

import net.citizensnpcs.api.CitizensAPI;
import net.citizensnpcs.api.npc.NPC;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * Two champions, one fight, and everybody else in a ring round them, watching and cheering. The two can be soldiers, whole teams or
 * armies (they send their leader, or their best man) or real players.
 */
final class DuelManager {
    private enum Stage { PLACE, COUNT, FIGHT, OVER }

    private final class Duel {
        final Entity[] man = new Entity[2];                                          // their bodies right now (a soldier gets a new one when his skin changes)
        final LifeTrait[] who = new LifeTrait[2];
        final String[] name = new String[2];
        final Paint[] paint = new Paint[2];
        final List<LifeTrait> ring = new ArrayList<>();
        final List<List<LifeTrait>> fans = List.of(new ArrayList<>(), new ArrayList<>());
        World world;
        Location c;
        UUID starter;
        int count, left;
        Stage stage = Stage.PLACE;
        long since;
        boolean then, quiet;                                                         // quiet: nothing on the screen
        double length;                                                               // about how long it may take (seconds)
        String[] group = new String[2];
        LineupManager.Line line;
        final Map<Integer, Boolean> was = new LinkedHashMap<>();
    }

    private final NPCLifePlugin plugin;
    private final Random rng = new Random();
    private final List<Duel> duels = new ArrayList<>();
    private BukkitTask task;

    DuelManager(NPCLifePlugin plugin) { this.plugin = plugin; }
    private long now() { return plugin.brains().now(); }
    private static LifeTrait trait(Entity e) { NPC n = CitizensAPI.getNPCRegistry().getNPC(e); return n != null && n.hasTrait(LifeTrait.class) ? n.getOrAddTrait(LifeTrait.class) : null; }
    private static String plain(Entity e) { return org.bukkit.ChatColor.stripColor(e.getName()); }

    static final String USAGE = "/npcx duel <team|army|player|npcId> <team|army|player|npcId> [ring=yes|no] [countdown=3] [length=60] [show=yes|no] [then=battle]   |   duel stop";

    void command(CommandSender s, String[] a, ArmyCommand army) {
        if (a.length == 2 && List.of("stop", "off", "end").contains(a[1].toLowerCase(Locale.ROOT))) { int n = duels.size(); for (Duel d : new ArrayList<>(duels)) end(d); LifeCommand.say(s, n > 0 ? "The duel is called off." : "There's no duel going on."); return; }
        if (a.length < 3 || a[1].contains("=") || a[2].contains("=")) { LifeCommand.err(s, USAGE); return; }
        Map<String, String> opt = ArmyCommand.options(a, 3);
        for (String k : opt.keySet()) if (!List.of("ring", "countdown", "then", "length", "show").contains(k)) { LifeCommand.err(s, "Unknown setting '" + k + "'. " + USAGE); return; }
        Duel d = new Duel();
        d.starter = s instanceof Player p ? p.getUniqueId() : null;
        try { d.count = d.left = (int) Math.max(0, Math.min(30, Double.parseDouble(opt.getOrDefault("countdown", "3")))); d.length = opt.containsKey("length") ? Math.max(0, Math.min(3600, Double.parseDouble(opt.get("length")))) : plugin.getConfig().getDouble("duel.length", 60); } catch (NumberFormatException ex) { LifeCommand.err(s, "countdown= and length= must be numbers."); return; }
        d.then = opt.getOrDefault("then", "").equalsIgnoreCase("battle");
        d.quiet = List.of("no", "off", "false").contains(opt.getOrDefault("show", "yes").toLowerCase(Locale.ROOT));
        for (int i = 0; i < 2; i++) {
            String who = a[1 + i];
            Entity e = Bukkit.getPlayerExact(who);
            if (who.equalsIgnoreCase("me") && s instanceof Player p) e = p;
            if (e == null) try { NPC n = CitizensAPI.getNPCRegistry().getById(Integer.parseInt(who)); if (n != null && n.isSpawned()) e = n.getEntity(); } catch (NumberFormatException ex) { /* a name then */ }
            if (e == null) {
                List<LifeTrait> g = new ArrayList<>(army.armyMembers(who.toLowerCase(Locale.ROOT)));
                g.removeIf(t -> !t.getNPC().isSpawned() || !(t.getNPC().getEntity() instanceof Player));
                UUID lead = plugin.teams().leaderOf(who);
                g.sort(Comparator.comparingDouble(t -> (t.getNPC().getEntity().getUniqueId().equals(lead) || t.getNPC().getUniqueId().equals(lead) ? -10 : 0) - t.skill()));
                if (!g.isEmpty()) { e = g.get(0).getNPC().getEntity(); d.group[i] = who.toLowerCase(Locale.ROOT); d.fans.get(i).addAll(g.subList(1, g.size())); }
            }
            if (e == null) { LifeCommand.err(s, "Nobody called '" + who + "' is here. " + USAGE); return; }
            LifeTrait t = trait(e);
            if (d.group[i] == null && t != null) d.group[i] = t.team();
            d.man[i] = e; d.who[i] = t; d.name[i] = plain(e);
            d.paint[i] = d.group[i] != null ? plugin.teams().paint(d.group[i]) : i == 0 ? Paint.RED : Paint.BLUE;
        }
        if (d.man[0] == d.man[1]) { LifeCommand.err(s, "Nobody can fight a duel with himself."); return; }
        if (d.man[0].getWorld() != d.man[1].getWorld()) { LifeCommand.err(s, "They're in different worlds."); return; }
        String t0 = plugin.teams().teamOf(d.man[0]), t1 = plugin.teams().teamOf(d.man[1]);
        if (t0 != null && t0.equalsIgnoreCase(t1)) { LifeCommand.err(s, "They're on the same team (" + t0 + "), and nobody hits his own team. Put one of them in another team."); return; }
        for (Duel o : duels) for (Entity m : d.man) if (o.man[0] == m || o.man[1] == m) { LifeCommand.err(s, plain(m) + " is in a duel already."); return; }
        d.world = d.man[0].getWorld();
        boolean ring = !List.of("no", "off", "false").contains(opt.getOrDefault("ring", "yes").toLowerCase(Locale.ROOT));
        for (List<LifeTrait> f : d.fans) { f.removeIf(t -> t.getNPC().getEntity().getWorld() != d.world || t.getNPC().getEntity() == d.man[0] || t.getNPC().getEntity() == d.man[1]); if (!ring) f.clear(); }
        Location p0 = d.man[0].getLocation(), p1 = d.man[1].getLocation();
        Location m = s instanceof Player p && p.getWorld() == d.world && (d.man[0] != p && d.man[1] != p) && p.getLocation().distance(p0) < 120 ? ahead(p, 9) : new Location(d.world, (p0.getX() + p1.getX()) / 2, (p0.getY() + p1.getY()) / 2, (p0.getZ() + p1.getZ()) / 2);
        d.c = Ground.nearest(d.world, m.getX(), m.getZ(), m.getBlockY());
        if (d.c == null) { LifeCommand.err(s, "There's no ground to fight on there."); return; }
        place(d);
        d.since = now();
        duels.add(d);
        if (task == null) task = Bukkit.getScheduler().runTaskTimer(plugin, this::step, 1L, 2L);
        LifeCommand.say(s, "<white>" + d.name[0] + "</white> against <white>" + d.name[1] + "</white>" + (d.ring.isEmpty() ? "." : ", and <white>" + d.ring.size() + "</white> of them stand round and watch.") + " <gray>/npcx duel stop</gray>");
    }

    private static Location ahead(Player p, double d) { double r = Math.toRadians(p.getLocation().getYaw()); return p.getLocation().add(-Math.sin(r) * d, 0, Math.cos(r) * d); }

    /** The two face to face, their people behind them in half a ring each. */
    private void place(Duel d) {
        Location a = d.man[0].getLocation(), b = d.man[1].getLocation();
        double ax = Math.atan2(a.getZ() - b.getZ(), a.getX() - b.getX());
        Map<LifeTrait, Location> at = new LinkedHashMap<>();
        for (int i = 0; i < 2; i++) {
            double k = ax + i * Math.PI;
            Location l = Ground.nearest(d.world, d.c.getX() + Math.cos(k) * 4.5, d.c.getZ() + Math.sin(k) * 4.5, d.c.getBlockY());
            if (l == null) l = d.c.clone();
            l.setYaw((float) ElytraFlight.yawOf(-Math.cos(k), -Math.sin(k)));
            LifeTrait t = d.who[i];
            if (t != null) at.put(t, l);
            List<LifeTrait> f = d.fans.get(i);
            int n = f.size(), done = 0;
            for (int row = 0; done < n; row++) {
                double r = 11 + Math.max(0, Math.sqrt(d.fans.get(0).size() + d.fans.get(1).size()) - 6) * 0.7 + row * 1.7;
                int per = Math.min(n - done, (int) (Math.PI * r / 1.35));
                for (int j = 0; j < per; j++, done++) {
                    double q = k + Math.PI * ((j + 0.5) / per - 0.5) * 0.96 + (rng.nextDouble() - 0.5) * 0.04, rr = r + (rng.nextDouble() - 0.5) * 0.5;
                    Location g = Ground.nearest(d.world, d.c.getX() + Math.cos(q) * rr, d.c.getZ() + Math.sin(q) * rr, d.c.getBlockY());
                    if (g == null) continue;
                    g.setYaw((float) ElytraFlight.yawOf(d.c.getX() - g.getX(), d.c.getZ() - g.getZ()));
                    g.setPitch(4);
                    at.put(f.get(done), g);
                    d.ring.add(f.get(done));
                }
            }
        }
        d.line = at.isEmpty() ? null : plugin.lineup().hold(d.starter, at, true, () -> { });
    }

    private void step() {
        for (Duel d : new ArrayList<>(duels)) {
            try { step(d, now()); } catch (RuntimeException ex) { plugin.getLogger().log(java.util.logging.Level.WARNING, "Duel", ex); end(d); }
        }
        if (duels.isEmpty() && task != null) { task.cancel(); task = null; }
    }

    /** False = one of them is out of the world for a moment: nothing is decided now. */
    private static boolean bodies(Duel d) {
        for (int i = 0; i < 2; i++) {
            LifeTrait t = d.who[i];
            if (t == null) continue;
            if (t.awayBriefly()) return false;
            if (t.getNPC().isSpawned() && t.getNPC().getEntity() != d.man[i]) {
                d.man[i] = t.getNPC().getEntity();
                if (d.stage == Stage.FIGHT) { t.brain().combat().duel = d.man[1 - i]; if (d.who[1 - i] != null) d.who[1 - i].brain().combat().duel = d.man[i]; }
            }
        }
        return true;
    }

    private static boolean down(Entity e) { return !e.isValid() || e.isDead() || (e instanceof LivingEntity l && l.getHealth() <= 0) || (e instanceof Player p && !Combat.isNpc(p) && !p.isOnline()); }

    private void step(Duel d, long now) {
        if (!bodies(d)) return;
        switch (d.stage) {
            case PLACE -> {
                if (down(d.man[0]) || down(d.man[1])) { end(d); return; }
                if (d.line == null || !plugin.lineup().stands(d.line) || plugin.lineup().complete(d.line) || now - d.since > 20 * 30) { d.stage = Stage.COUNT; d.since = now; d.left = d.count; }
            }
            case COUNT -> {
                if (d.count - (now - d.since) / 20 > d.left) return;                     // the next number isn't due yet
                if (d.left <= 0) { go(d, now); return; }
                title(d, Component.text(d.left, NamedTextColor.RED, TextDecoration.BOLD), d.left == d.count ? Component.text(d.name[0], d.paint[0].text).append(Component.text("  vs  ", NamedTextColor.GRAY)).append(Component.text(d.name[1], d.paint[1].text)) : Component.empty(), 900);
                if (!d.quiet) for (Player p : near(d)) p.playSound(p.getLocation(), "block.note_block.pling", SoundCategory.MASTER, 1f, 1f);
                d.left--;
            }
            case FIGHT -> {
                boolean a = down(d.man[0]), b = down(d.man[1]);
                if (a || b) { won(d, a && b ? -1 : a ? 1 : 0, now); return; }
                for (int i = 0; i < 2; i++) { LifeTrait t = d.who[i]; if (t != null && !t.brain().combat().engaged() && !t.brain().flight.active() && (now - d.since) % 40 < 2) t.brain().combat().chargeAt(d.man[1 - i]); }
                if (!d.ring.isEmpty()) for (int k = 0; k < Math.max(1, d.ring.size() / 22); k++) {   // the crowd: here one hops, there one waves his sword
                    LifeTrait t = d.ring.get(rng.nextInt(d.ring.size()));
                    if (t.getNPC().isSpawned() && rng.nextDouble() < 0.5) { if (rng.nextDouble() < 0.6) t.brain().swing(false); else if (t.brain().grounded()) t.brain().hop(); }
                }
            }
            case OVER -> { if (now - d.since > 20 * 8) { boolean then = d.then; String[] g = d.group; end(d); if (then && g[0] != null && g[1] != null) { Player p = d.starter == null ? null : Bukkit.getPlayer(d.starter); if (p != null) Bukkit.dispatchCommand(p, "npcx battle start " + g[0] + " " + g[1] + " lineup=no countdown=0"); } } }
        }
    }

    private void go(Duel d, long now) {
        d.stage = Stage.FIGHT;
        d.since = now;
        title(d, Component.text("FIGHT!", NamedTextColor.GOLD, TextDecoration.BOLD), Component.empty(), 900);
        SquadManager.horn(d.c, 2);
        for (int i = 0; i < 2; i++) {
            LifeTrait t = d.who[i];
            if (t == null) continue;
            plugin.lineup().release(List.of(t));
            if (!t.combatOn()) t.setCombatMode("on");
            t.brain().combat().suppressed = false;
            t.brain().combat().duel = d.man[1 - i];
            final int o = 1 - i;
            NPCLifePlugin.later(2 + rng.nextInt(6), () -> { if (duels.contains(d) && !down(d.man[o]) && t.getNPC().isSpawned()) t.brain().combat().chargeAt(d.man[o]); });
        }
    }

    private void won(Duel d, int w, long now) {
        d.stage = Stage.OVER;
        d.since = now;
        for (LifeTrait t : d.who) if (t != null) t.brain().combat().duel = null;
        if (w < 0) { title(d, Component.text("DRAW", NamedTextColor.GRAY, TextDecoration.BOLD), Component.empty(), 2500); return; }
        title(d, Component.text(d.name[w], d.paint[w].text, TextDecoration.BOLD), Component.text("wins the duel", NamedTextColor.WHITE), 3500);
        SquadManager.horn(d.c, 0);
        LifeTrait t = d.who[w];
        if (t != null && t.getNPC().isSpawned()) { t.brain().combat().dropTarget(); t.brain().combat().suppressed = true; List<LifeTrait> one = new ArrayList<>(List.of(t)); plugin.show().celebrate(one, 7, d.paint[w].color, true); }
        for (LifeTrait f : d.fans.get(w)) if (f.getNPC().isSpawned()) for (int k = 0; k < 9; k++) NPCLifePlugin.later(6 + k * 14L + rng.nextInt(12), () -> { if (!f.getNPC().isSpawned() || !duels.contains(d)) return; if (f.brain().grounded() && rng.nextDouble() < 0.6) f.brain().hop(); else f.brain().swing(false); });
        for (LifeTrait f : d.fans.get(1 - w)) if (f.getNPC().isSpawned() && rng.nextDouble() < 0.5) NPCLifePlugin.later(10 + rng.nextInt(20), () -> f.brain().duck(50));   // heads down on the other side
    }

    private void end(Duel d) {
        duels.remove(d);
        for (LifeTrait t : d.who) { if (t != null) { t.brain().combat().duel = null; t.brain().combat().suppressed = false; if (d.stage != Stage.PLACE) { t.brain().combat().revengeUntil = 0; t.brain().combat().dropTarget(); } } }
        if (d.line != null) plugin.lineup().release(new ArrayList<>(d.line.pool));
    }

    /** How much harder that hit is than usual: a duel between two soldiers that drags on comes to its end. */
    double force(Entity by, Entity to) {
        for (Duel d : duels) {
            if (d.stage != Stage.FIGHT || d.length <= 0 || d.who[0] == null || d.who[1] == null || !(d.man[0] == by && d.man[1] == to || d.man[1] == by && d.man[0] == to)) continue;
            double late = (now() - d.since) / 20.0 - d.length * 0.4;
            return late <= 0 ? 1 : Math.min(8, 1 + late * 3 / d.length);
        }
        return 1;
    }

    void stopAll() { for (Duel d : new ArrayList<>(duels)) end(d); if (task != null) { task.cancel(); task = null; } }
    boolean has(LifeTrait t) { for (Duel d : duels) if (d.who[0] == t || d.who[1] == t) return true; return false; }

    private List<Player> near(Duel d) { List<Player> o = new ArrayList<>(); for (Player p : d.world.getPlayers()) if (!Combat.isNpc(p) && p.getLocation().distance(d.c) < 120) o.add(p); return o; }
    private void title(Duel d, Component main, Component sub, int stay) { if (d.quiet) return; Title t = Title.title(main, sub, Title.Times.times(Duration.ofMillis(50), Duration.ofMillis(stay), Duration.ofMillis(400))); for (Player p : near(d)) p.showTitle(t); }
}
