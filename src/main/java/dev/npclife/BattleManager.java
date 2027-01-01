package dev.npclife;

import net.citizensnpcs.api.npc.NPC;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

/**
 * A battle from beginning to end: both armies line up facing each other, a countdown, the horn, the charge; bars on top of the screen
 * show how many are left; the last ones standing win, celebrate, and the best fighters are named. "again" puts everybody back for
 * another take, rounds=3 plays best of three. Real players who are in one of the two teams fight along.
 */
final class BattleManager {
    private enum Stage { PLACE, COUNT, FIGHT, OVER, BACK }

    private static final class Side {
        final String name;
        final Paint paint;
        final List<LifeTrait> soldiers;
        final Set<UUID> players = new HashSet<>(), fallen = new HashSet<>();
        int began, wins;
        boolean lent, glowing;
        BossBar bar;
        LifeTrait king;                                                              // king=yes: who loses his king loses the battle
        Side(String name, Paint paint, List<LifeTrait> soldiers) { this.name = name; this.paint = paint; this.soldiers = soldiers; }
        Component title() { return Component.text(nice(name), paint.text); }
    }

    private static final class Score { final String name; final Side side; int kills; double damage; Score(String name, Side side) { this.name = name; this.side = side; } }

    private final class Battle {
        final Side[] side;
        final World world;
        final Location mid;
        final UUID starter;
        final int rounds, count;
        final long limit;
        final boolean lines;
        SceneManager.Scene scene;                                                    // where everybody stood when it began
        Stage stage = Stage.PLACE;
        int round = 1, left;
        long since, began, ended;
        double field;                                                                // whoever gets further away than that from the middle comes back
        double length, force = 1;                                                    // about how long it should take (seconds), and how much harder the hits are to get there
        boolean madeEnemies, last, decided, kings, close, quiet;                      // quiet: nothing on the screen
        final int[] alive = new int[2];                                              // how many are left on each side
        LineupManager.Line[] line = new LineupManager.Line[2];
        final Map<UUID, Score> scores = new LinkedHashMap<>();
        final Map<UUID, UUID> hitBy = new HashMap<>();
        final Map<Integer, Long> idle = new HashMap<>();
        final Set<UUID> viewers = new HashSet<>();
        Battle(Side a, Side b, World world, Location mid, UUID starter, int rounds, int count, long limit, boolean lines) { side = new Side[]{a, b}; this.world = world; this.mid = mid; this.starter = starter; this.rounds = rounds; this.count = count; this.limit = limit; this.lines = lines; }
    }

    private final NPCLifePlugin plugin;
    private final Random rng = new Random();
    private Battle now, was;
    private BukkitTask task;

    BattleManager(NPCLifePlugin plugin) { this.plugin = plugin; }

    private long tick() { return plugin.brains().now(); }
    private double cfg(String k, double d) { return plugin.getConfig().getDouble("battle." + k, d); }
    private static String nice(String s) { return s.isEmpty() ? s : s.substring(0, 1).toUpperCase(Locale.ROOT) + s.substring(1); }

    // ------------------------------------------------------------------ /npcx battle
    static final String USAGE = "/npcx battle start <team|army> <team|army> [countdown=5] [rounds=1] [lineup=yes|no] [width=20] [distance=50] [king=yes] [close=yes|no] [show=yes|no] [length=<about so many seconds>] [time=<at most so many seconds>]   |   battle again | reset | stop | report";

    void command(CommandSender s, String[] a, ArmyCommand army) {
        String sub = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "";
        switch (sub) {
            case "start", "new" -> start(s, a, army);
            case "again", "rematch", "take" -> {
                Battle b = now != null ? now : was;
                if (b == null) { LifeCommand.err(s, "There was no battle yet. " + USAGE); return; }
                if (b.stage == Stage.BACK) { LifeCommand.err(s, "They're on their way back already."); return; }
                if (now != null) finish(now, false);
                b.round = 1; b.side[0].wins = 0; b.side[1].wins = 0;
                now = b; was = null;
                run();
                LifeCommand.say(s, "Same again: everybody back to his place ...");
                back(b, true);
            }
            case "reset", "back" -> {
                Battle b = now != null ? now : was;
                if (b == null) { LifeCommand.err(s, "There was no battle yet. " + USAGE); return; }
                if (plugin.scenes().resetting(b.scene)) { LifeCommand.err(s, "They're on their way back already."); return; }
                if (now != null) finish(now, false);
                LifeCommand.say(s, "Everybody back to his place ... Then <white>/npcx battle again</white>, <white>/npcx army attack</white>, or <white>/npcx army lineup stop</white>.");
                plugin.scenes().reset(b.scene, b.starter, gone -> LifeCommand.say(s, "They stand where they stood before the battle" + (gone > 0 ? " <yellow>(" + gone + " don't exist any more)</yellow>" : "") + "."));
            }
            case "stop", "end", "cancel" -> { if (now == null) { LifeCommand.say(s, "There's no battle going on."); return; } LifeCommand.say(s, "The battle is called off."); finish(now, true); }
            case "report", "info", "stats" -> { Battle b = now != null ? now : was; if (b == null) LifeCommand.say(s, "There was no battle yet."); else report(b, List.of(s)); }
            default -> LifeCommand.err(s, USAGE);
        }
    }

    private void start(CommandSender s, String[] a, ArmyCommand army) {
        if (a.length < 4 || a[2].contains("=") || a[3].contains("=")) { LifeCommand.err(s, USAGE); return; }
        if (now != null) { LifeCommand.err(s, "There's a battle going on already (" + nice(now.side[0].name) + " against " + nice(now.side[1].name) + "). /npcx battle stop"); return; }
        Map<String, String> opt = ArmyCommand.options(a, 4);
        for (String k : opt.keySet()) if (!List.of("countdown", "rounds", "best", "lineup", "width", "distance", "time", "length", "king", "close", "show").contains(k)) { LifeCommand.err(s, "Unknown setting '" + k + "'. " + USAGE); return; }
        int count, rounds, width;
        double distance, length;
        long limit;
        try {
            count = (int) Math.max(0, Math.min(60, Double.parseDouble(opt.getOrDefault("countdown", "5"))));
            rounds = (int) Math.max(1, Math.min(15, Double.parseDouble(opt.getOrDefault("rounds", opt.getOrDefault("best", "1")))));
            width = (int) Math.max(0, Math.min(100, Double.parseDouble(opt.getOrDefault("width", "0"))));
            distance = Math.max(16, Math.min(200, Double.parseDouble(opt.getOrDefault("distance", "0")) > 0 ? Double.parseDouble(opt.get("distance")) : 0));
            limit = (long) (Math.max(0, Double.parseDouble(opt.getOrDefault("time", "0"))) * 20);
            length = opt.containsKey("length") ? Math.max(0, Math.min(3600, Double.parseDouble(opt.get("length")))) : cfg("length", 180);
        } catch (NumberFormatException ex) { LifeCommand.err(s, "countdown=, rounds=, width=, distance=, length= and time= must be numbers."); return; }
        boolean own = opt.containsKey("distance"), lines = !List.of("no", "off", "false").contains(opt.getOrDefault("lineup", "yes").toLowerCase(Locale.ROOT));
        Side[] sd = new Side[2];
        for (int i = 0; i < 2; i++) {
            String n = a[2 + i].toLowerCase(Locale.ROOT).replace("team=", "").replace("army=", "");
            List<LifeTrait> ts = new ArrayList<>(army.armyMembers(n));
            ts.removeIf(t -> !t.getNPC().isSpawned() || !(t.getNPC().getEntity() instanceof Player));
            sd[i] = new Side(n, plugin.teams().paint(n), ts);
        }
        World w = null;
        for (Side x : sd) for (LifeTrait t : x.soldiers) if (w == null) w = t.getNPC().getEntity().getWorld();
        if (w == null) { LifeCommand.err(s, "No soldiers in '" + sd[0].name + "' or '" + sd[1].name + "' are alive right now."); return; }
        final World fw = w;
        for (Side x : sd) {
            x.soldiers.removeIf(t -> t.getNPC().getEntity().getWorld() != fw);
            for (UUID id : plugin.teams().playersOf(x.name)) { Player p = Bukkit.getPlayer(id); if (p != null && p.getWorld() == w && p.getGameMode() != GameMode.SPECTATOR && p.getGameMode() != GameMode.CREATIVE) x.players.add(id); }
            if (x.soldiers.isEmpty() && x.players.isEmpty()) { LifeCommand.err(s, "Nobody in '" + x.name + "' is alive" + (plugin.teams().exists(x.name) || army.armyNames().contains(x.name) ? "" : " (there's no team or army with that name)") + ". Bring them back with /npcx army respawn " + x.name); return; }
        }
        if (sd[0].soldiers.stream().anyMatch(sd[1].soldiers::contains)) { LifeCommand.err(s, "Some of them are in both groups."); return; }
        Set<String> ta = teams(sd[0]), tb = teams(sd[1]);
        if (ta.stream().anyMatch(tb::contains)) { LifeCommand.err(s, "Both sides have soldiers of the same team (" + String.join(", ", ta) + "), and a team never fights itself. Put them in two teams."); return; }

        List<Entity> ea = entities(sd[0]), eb = entities(sd[1]);
        Location ma = LineupManager.middle(ea, w), mb = LineupManager.middle(eb, w);
        Location mid = new Location(w, (ma.getX() + mb.getX()) / 2, (ma.getY() + mb.getY()) / 2, (ma.getZ() + mb.getZ()) / 2);
        Battle b = new Battle(sd[0], sd[1], w, mid, s instanceof Player p ? p.getUniqueId() : null, rounds, count, limit, lines);
        for (Side x : sd) { x.began = alive(x).size(); x.bar = BossBar.bossBar(Component.empty(), 1f, x.paint.bar, BossBar.Overlay.PROGRESS); }
        if (was != null) plugin.scenes().drop(was.scene);
        b.length = length;
        b.close = opt.containsKey("close") ? List.of("yes", "on", "true").contains(opt.get("close").toLowerCase(Locale.ROOT)) : plugin.getConfig().getBoolean("battle.close", true);
        b.quiet = List.of("no", "off", "false").contains(opt.getOrDefault("show", "yes").toLowerCase(Locale.ROOT));
        b.kings = List.of("yes", "on", "true").contains(opt.getOrDefault("king", "no").toLowerCase(Locale.ROOT));
        if (b.kings) for (Side x : sd) if (x.soldiers.isEmpty()) { now = null; LifeCommand.err(s, "'" + x.name + "' has no soldier who could be king."); return; }
        now = b; was = null;
        b.since = tick();
        b.field = Math.max(65, Mount.flat(ma, mb) / 2 + 40);
        if (lines) {
            double d = Mount.flat(ma, mb), want = own ? distance : Math.max(36, Math.min(90, d));       // face to face, at a good distance for a charge
            double dx = d < 1 ? 1 : (mb.getX() - ma.getX()) / d, dz = d < 1 ? 0 : (mb.getZ() - ma.getZ()) / d;
            for (int i = 0; i < 2; i++) {
                double k = (i == 0 ? -1 : 1) * want / 2;
                Location f = Ground.nearest(w, mid.getX() + dx * k, mid.getZ() + dz * k, mid.getBlockY());
                if (f == null) f = i == 0 ? ma : mb;
                float face = (float) ElytraFlight.yawOf(i == 0 ? dx : -dx, i == 0 ? dz : -dz);
                if (plugin.lineup().of(sd[i].soldiers).size() == 1 && !own) { b.line[i] = plugin.lineup().of(sd[i].soldiers).get(0); continue; }   // they stand in line already: as they are
                if (!sd[i].soldiers.isEmpty()) b.line[i] = plugin.lineup().form(b.starter, sd[i].soldiers, f, face, width, 0, sd[1 - i].name, () -> { });
            }
        } else {
            List<LifeTrait> off = new ArrayList<>(both(b));
            off.removeIf(t -> !plugin.busy(t) || plugin.lineup().has(t));             // (whoever stands in line stays there)
            plugin.release(off, null);
            for (LifeTrait t : both(b)) t.brain().combat().suppressed = true;          // nobody starts before the signal
        }
        run();
        LifeCommand.say(s, "<white>" + nice(sd[0].name) + "</white> (" + sd[0].began + ") against <white>" + nice(sd[1].name) + "</white> (" + sd[1].began + ")" + (rounds > 1 ? ", best of " + rounds : "") + (lines ? ". They line up, then it starts." : ".") + " <gray>/npcx battle stop</gray>");
    }

    private static Set<String> teams(Side x) {
        Set<String> o = new HashSet<>();
        for (LifeTrait t : x.soldiers) if (t.team() != null) o.add(t.team().toLowerCase(Locale.ROOT));
        if (!x.players.isEmpty()) o.add(x.name);
        return o;
    }

    private void run() { if (task == null) task = Bukkit.getScheduler().runTaskTimer(plugin, this::step, 1L, 2L); }

    // ------------------------------------------------------------------ who is left
    private List<Entity> entities(Side x) {
        List<Entity> o = new ArrayList<>();
        for (LifeTrait t : x.soldiers) if (t.getNPC().isSpawned()) o.add(t.getNPC().getEntity());
        for (UUID id : x.players) { Player p = Bukkit.getPlayer(id); if (p != null && !p.isDead() && !x.fallen.contains(id)) o.add(p); }
        return o;
    }

    private List<Entity> alive(Side x) {
        List<Entity> o = entities(x);
        o.removeIf(e -> e.isDead() || (e instanceof Player p && (p.getHealth() <= 0 || p.getGameMode() == GameMode.SPECTATOR)));
        return o;
    }

    private Side of(UUID id) {
        if (now == null) return null;
        for (Side x : now.side) { if (x.players.contains(id)) return x; for (LifeTrait t : x.soldiers) if (t.getNPC().isSpawned() && t.getNPC().getEntity().getUniqueId().equals(id)) return x; }
        return null;
    }

    // ------------------------------------------------------------------ what the listener tells
    /** Somebody hit somebody (for the report, and to know whose kill it was). */
    void hit(Entity by, Entity to, double dmg) {
        if (now == null || now.stage != Stage.FIGHT || by == null || by == to) return;
        Side v = of(to.getUniqueId()), a = v == null ? null : of(by.getUniqueId());
        if (a == null || a == v) return;
        now.hitBy.put(to.getUniqueId(), by.getUniqueId());
        now.scores.computeIfAbsent(by.getUniqueId(), k -> new Score(org.bukkit.ChatColor.stripColor(by.getName()), a)).damage += Math.max(0, dmg);
    }

    /** How much harder that hit is than usual. Only between soldiers: a real player is always hit, and hits, like normal. */
    double force(Entity by, Entity to) {
        if (now == null || now.stage != Stage.FIGHT || (now.force <= 1 && !now.close) || by == null || to == null || !Combat.isNpc(by) || !Combat.isNpc(to)) return 1;
        Side a = of(by.getUniqueId());
        if (a == null || of(to.getUniqueId()) == null) return 1;
        int me = a == now.side[0] ? 0 : 1;
        double mine = now.alive[me] / (double) Math.max(1, now.side[me].began), theirs = now.alive[1 - me] / (double) Math.max(1, now.side[1 - me].began);
        return now.force * (now.close && mine > 0 && theirs > mine ? Math.min(3, Math.pow(theirs / mine, 0.8)) : 1);   // close=yes: whoever has lost the bigger part of his men hits harder (10 against 100 is still 10 against 100)
    }

    void died(Entity e, LifeTrait t) {
        if (now == null || now.stage != Stage.FIGHT) return;
        Side v = t == null ? of(e.getUniqueId()) : now.side[0].soldiers.contains(t) ? now.side[0] : now.side[1].soldiers.contains(t) ? now.side[1] : null;
        if (v == null) return;
        if (v.players.contains(e.getUniqueId())) v.fallen.add(e.getUniqueId());
        UUID by = now.hitBy.get(e.getUniqueId());
        Score k = by == null ? null : now.scores.get(by);
        String victim = org.bukkit.ChatColor.stripColor(e.getName());
        if (k != null) k.kills++;
        if (!now.quiet && plugin.getConfig().getBoolean("battle.kill-feed", true)) {
            Component line = k == null ? Component.text(victim, v.paint.text).append(Component.text(" is down", NamedTextColor.GRAY))
                    : Component.text(k.name, k.side.paint.text).append(Component.text("  ⚔  ", NamedTextColor.GRAY)).append(Component.text(victim, v.paint.text));
            for (Player p : watching()) p.sendActionBar(line);
        }
    }

    /** Is he needed for another take? (Then he doesn't leave the game for good when he dies.) */
    boolean fighting(LifeTrait t) { return now != null && (now.side[0].soldiers.contains(t) || now.side[1].soldiers.contains(t)); }

    private List<Player> watching() {
        List<Player> o = new ArrayList<>();
        if (now == null) return o;
        for (Player p : now.world.getPlayers()) if (!Combat.isNpc(p) && p.getLocation().distance(now.mid) < cfg("view-distance", 250)) o.add(p);
        return o;
    }

    // ------------------------------------------------------------------ how it goes
    private void step() {
        Battle b = now;
        if (b == null) { if (task != null) task.cancel(); task = null; return; }
        long t = tick();
        bars(b);
        switch (b.stage) {
            case PLACE -> {
                boolean ready = true;
                if (b.lines) for (LineupManager.Line l : b.line) if (l != null && plugin.lineup().stands(l) && !plugin.lineup().complete(l)) ready = false;
                if (ready || t - b.since > 20 * 35) {
                    b.scene = plugin.scenes().capture("battle", both(b), players(b));
                    plugin.scenes().keep(b.scene);
                    count(b);
                }
            }
            case COUNT -> {
                if (b.count - (t - b.since) / 20 > b.left) return;                       // the next number isn't due yet
                if (b.left <= 0) { go(b); return; }
                title(Component.text(b.left, b.left <= 3 ? NamedTextColor.RED : NamedTextColor.YELLOW, TextDecoration.BOLD), b.left == b.count ? versus(b) : Component.empty(), 0, 900, 200);
                sound(b, "block.note_block.pling", b.left <= 3 ? 1.0f : 0.7f);
                b.left--;
            }
            case FIGHT -> fight(b, t);
            case OVER -> over(b, t);
            case BACK -> { }
        }
    }

    private List<LifeTrait> both(Battle b) { List<LifeTrait> o = new ArrayList<>(b.side[0].soldiers); o.addAll(b.side[1].soldiers); return o; }
    private List<Player> players(Battle b) { List<Player> o = new ArrayList<>(); for (Side x : b.side) for (UUID id : x.players) { Player p = Bukkit.getPlayer(id); if (p != null) o.add(p); } return o; }
    private Component versus(Battle b) {
        Component v = b.side[0].title().append(Component.text("  vs  ", NamedTextColor.GRAY)).append(b.side[1].title());
        return b.rounds > 1 ? Component.text("Round " + b.round + "   ", NamedTextColor.WHITE).append(v) : v;
    }

    private void count(Battle b) {
        b.stage = Stage.COUNT;
        b.since = tick();
        b.left = b.count;
        crown(b);
        if (b.count <= 0) go(b);
    }

    /** The horn, and off they go. */
    private void go(Battle b) {
        long t = tick();
        b.stage = Stage.FIGHT;
        b.since = b.began = t;
        b.last = false; b.force = 1;
        b.scores.clear(); b.hitBy.clear(); b.idle.clear();
        for (Side x : b.side) { x.fallen.clear(); x.began = alive(x).size(); }
        for (String p : teams(b.side[0])) for (String q : teams(b.side[1])) if (!plugin.teams().areHostile(p, q)) { plugin.teams().atWar(p, q, true); b.madeEnemies = true; }
        title(Component.text("FIGHT!", NamedTextColor.GOLD, TextDecoration.BOLD), Component.empty(), 0, 900, 500);
        for (int i = 0; i < 2; i++) {
            List<Entity> foes = alive(b.side[1 - i]);
            List<LifeTrait> ts = new ArrayList<>(b.side[i].soldiers);
            ts.removeIf(x -> !x.getNPC().isSpawned());
            if (!ts.isEmpty()) SquadManager.horn(ts.get(0).getNPC().getEntity().getLocation(), i == 0 ? 2 : 5);
            for (LifeTrait x : ts) { if (!x.combatOn()) x.setCombatMode("on"); b.idle.put(x.getNPC().getId(), t + 60); }
            plugin.lineup().attack(null, ts, foes);
            for (LifeTrait x : ts) if (!plugin.lineup().has(x)) { x.brain().combat().suppressed = false; NPCLifePlugin.later(1 + rng.nextInt(16), () -> send(b, x)); }
        }
    }

    /** At the nearest few enemies. */
    private void send(Battle b, LifeTrait t) {
        if (now != b || b.stage != Stage.FIGHT || !t.getNPC().isSpawned()) return;
        List<Entity> foes = alive(b.side[0].soldiers.contains(t) ? b.side[1] : b.side[0]);
        if (foes.isEmpty()) return;
        Location at = t.getNPC().getEntity().getLocation();
        foes.sort(Comparator.comparingDouble(e -> e.getLocation().distanceSquared(at)));
        if (b.kings && rng.nextDouble() < 0.3) {                                     // some are after the king
            LifeTrait k = (b.side[0].soldiers.contains(t) ? b.side[1] : b.side[0]).king;
            if (k != null && k.getNPC().isSpawned()) { t.brain().combat().chargeAt(k.getNPC().getEntity()); return; }
        }
        t.brain().combat().chargeAt(foes.get(rng.nextInt(Math.min(4, foes.size()))));
    }

    private void fight(Battle b, long t) {
        if (t % 10 > 1) return;
        for (Side x : b.side) for (LifeTrait s : x.soldiers) if (s.awayBriefly()) return;  // his skin is changing: he's back in a moment
        List<Entity> l0 = alive(b.side[0]), l1 = alive(b.side[1]);
        for (Side x : b.side) { x.soldiers.removeIf(BattleManager::gone); if (x.soldiers.isEmpty() && x.players.isEmpty()) { finish(b, true); return; } }   // somebody has removed them
        if (b.kings) {                                                                 // his king has fallen: that's it
            boolean k0 = !b.side[0].king.getNPC().isSpawned(), k1 = !b.side[1].king.getNPC().isSpawned();
            if (k0 || k1) { end(b, k0 == k1 ? null : b.side[k0 ? 1 : 0], k0 == k1 ? Math.max(l0.size(), l1.size()) : (k0 ? l1 : l0).size()); return; }
        }
        if (l0.isEmpty() || l1.isEmpty() || (b.limit > 0 && t - b.began > b.limit)) { end(b, l0.size() == l1.size() ? null : b.side[l0.size() > l1.size() ? 0 : 1], Math.max(l0.size(), l1.size())); return; }
        b.alive[0] = l0.size(); b.alive[1] = l1.size();
        if (b.length > 0) {                                                              // it drags on: the soldiers' hits slowly get harder, until somebody falls
            double want = Math.pow((t - b.began) / (b.length * 20), 1.5), is = Math.max(1 - l0.size() / (double) Math.max(1, b.side[0].began), 1 - l1.size() / (double) Math.max(1, b.side[1].began));
            boolean few = is > 0.85;                                                     // the last ones don't run about for ever
            b.force = Math.max(1, Math.min(8, b.force * (few ? 1.02 : is < want - 0.04 ? 1.012 : is > want + 0.04 ? 0.985 : 1)));
        }
        if (!b.last && Math.min(l0.size(), l1.size()) == 1 && b.side[l0.size() == 1 ? 0 : 1].began > 3) {   // the last one of a whole army
            b.last = true;
            Side x = b.side[l0.size() == 1 ? 0 : 1];
            title(Component.empty(), Component.text("The last of ", NamedTextColor.GRAY).append(x.title()), 300, 1200, 500);
        }
        for (Side x : b.side) for (LifeTrait s : x.soldiers) {                            // nobody stands about while there's still somebody to fight
            int id = s.getNPC().getId();
            if (!s.getNPC().isSpawned()) continue;
            Brain br = s.brain();
            if (t >= b.idle.getOrDefault(-1 - id, 0L) && !br.scripted && Mount.flat(s.getNPC().getEntity().getLocation(), b.mid) > b.field) { b.idle.put(-1 - id, t + 120); send(b, s); continue; }   // ran off the battlefield: back into it
            if (br.combat().engaged() || br.flight.active() || br.escaping() || plugin.lineup().has(s)) { b.idle.put(id, t + 50 + rng.nextInt(30)); continue; }
            if (t >= b.idle.getOrDefault(id, 0L)) { b.idle.put(id, t + 80 + rng.nextInt(40)); if (!br.scripted) send(b, s); }
        }
    }

    private static boolean gone(LifeTrait t) { return !t.getNPC().isSpawned() && net.citizensnpcs.api.CitizensAPI.getNPCRegistry().getById(t.getNPC().getId()) != t.getNPC(); }

    private Side won;

    /** king=yes: the leader, or else the best man of each side. A crown over his head, a glow, and twice the health. */
    private void crown(Battle b) {
        if (!b.kings) return;
        for (Side x : b.side) {
            if (x.king == null || !x.soldiers.contains(x.king)) {
                UUID lead = plugin.teams().leaderOf(x.name);
                x.king = x.soldiers.stream().filter(t -> t.getNPC().isSpawned()).max(Comparator.comparingDouble(t -> (t.getNPC().getUniqueId().equals(lead) || t.getNPC().getEntity().getUniqueId().equals(lead) ? 10 : 0) + t.skill())).orElse(x.soldiers.get(0));
                if (x.king.opt("health") == null) { x.king.setOpt("health", "40"); x.lent = true; }
                if (x.king.opt("glow") == null) { Looks.glow(x.king, x.paint.name().toLowerCase(Locale.ROOT)); x.glowing = true; }
                x.king.setOpt("lent", (x.lent ? "health " : "") + (x.glowing ? "glow" : ""));   // (if the server crashes now, he isn't a king for ever)
            }
            if (!x.king.getNPC().isSpawned()) continue;
            Looks.dress(x.king);
            if (x.king.getNPC().getEntity() instanceof Player p) p.setHealth(p.getMaxHealth());
            plugin.talk().sign(x.king, "\u265A", NamedTextColor.GOLD);
        }
    }

    boolean king(LifeTrait t) { return now != null && (now.side[0].king == t || now.side[1].king == t); }

    private void uncrown(Battle b) {
        for (Side x : b.side) {
            if (x.king == null) continue;
            plugin.talk().sign(x.king, null, null);
            if (x.lent) x.king.setOpt("health", null);
            if (x.glowing) Looks.glow(x.king, null);
            x.lent = x.glowing = false;
            x.king.setOpt("lent", null);
            Looks.dress(x.king);
            x.king = null;
        }
    }

    private void end(Battle b, Side winner, int left) {
        b.stage = Stage.OVER;
        b.since = b.ended = tick();
        won = winner;
        if (won != null) won.wins++;
        boolean decided = b.decided = b.rounds == 1 || (won != null && won.wins * 2 > b.rounds) || b.round >= b.rounds;
        Component main = won == null ? Component.text("DRAW", NamedTextColor.GRAY, TextDecoration.BOLD) : Component.text(nice(won.name).toUpperCase(Locale.ROOT) + (b.rounds > 1 && !decided ? " TAKES ROUND " + b.round : " WINS"), won.paint.text, TextDecoration.BOLD);
        Component sub = won == null ? Component.empty() : Component.text(left + " of " + won.began + " left   ", NamedTextColor.WHITE).append(Component.text(clock(tick() - b.began), NamedTextColor.GRAY));
        if (b.kings && won != null) sub = Component.text("The king of ", NamedTextColor.GRAY).append(b.side[won == b.side[0] ? 1 : 0].title()).append(Component.text(" has fallen", NamedTextColor.GRAY));
        if (b.rounds > 1) sub = Component.text(b.side[0].wins, b.side[0].paint.text).append(Component.text(" : ", NamedTextColor.GRAY)).append(Component.text(b.side[1].wins, b.side[1].paint.text));
        title(main, sub, 150, 4000, 900);
        if (won != null) {
            List<LifeTrait> ts = new ArrayList<>(won.soldiers);
            ts.removeIf(x -> !x.getNPC().isSpawned());
            if (!ts.isEmpty()) SquadManager.horn(ts.get(0).getNPC().getEntity().getLocation(), 0);
            for (LifeTrait x : ts) x.brain().combat().dropTarget();
            plugin.show().celebrate(ts, decided ? cfg("celebrate-seconds", 9) : 4, won.paint.color, true);
        }
        Player who = b.starter == null ? null : Bukkit.getPlayer(b.starter);
        report(b, b.quiet ? (who == null ? List.of() : List.of(who)) : new ArrayList<>(watching()));
        if (decided && b.rounds > 1) won = b.side[0].wins == b.side[1].wins ? null : b.side[b.side[0].wins > b.side[1].wins ? 0 : 1];
    }

    private void over(Battle b, long t) {
        if (!b.decided) { if (t - b.since > 20 * 6) { b.round++; back(b, false); } return; }
        if (b.rounds > 1 && t - b.since == 90 - (t - b.since) % 2 && won != null)
            title(Component.text(nice(won.name).toUpperCase(Locale.ROOT) + " WINS", won.paint.text, TextDecoration.BOLD), Component.text(b.side[0].wins + " : " + b.side[1].wins, NamedTextColor.WHITE), 150, 3500, 900);
        if (t - b.since > 20 * 10) finish(b, false);
    }

    /** Everybody back to his place, and then the next countdown. */
    private void back(Battle b, boolean fresh) {
        b.stage = Stage.BACK;
        plugin.show().calm(both(b));
        plugin.scenes().keep(b.scene);
        plugin.scenes().reset(b.scene, b.starter, gone -> {
            if (now != b) return;
            for (Side x : b.side) { x.soldiers.removeIf(t -> !t.getNPC().isSpawned()); x.fallen.clear(); x.began = alive(x).size(); }
            NPCLifePlugin.later(20, () -> { if (now == b && b.stage == Stage.BACK) count(b); });
        });
    }

    private void finish(Battle b, boolean stopped) {
        for (UUID id : b.viewers) { Player p = Bukkit.getPlayer(id); if (p != null) for (Side x : b.side) p.hideBossBar(x.bar); }
        b.viewers.clear();
        uncrown(b);
        plugin.show().calm(both(b));
        if (b.madeEnemies) { b.madeEnemies = false; for (String p : teams(b.side[0])) for (String q : teams(b.side[1])) plugin.teams().atWar(p, q, false); }   // (they were at peace before)
        for (LifeTrait t : both(b)) {
            Combat c = t.brain().combat();
            if (plugin.lineup().has(t)) continue;
            c.suppressed = false;
            if (stopped || b.stage != Stage.FIGHT) { c.revengeUntil = 0; c.alertUntil = 0; c.chargeUntil = 0; c.dropTarget(); }
        }
        if (stopped) for (LineupManager.Line l : b.line) if (l != null) plugin.lineup().release(new ArrayList<>(l.pool));
        if (now == b) { now = null; if (b.scene != null) was = b; }
    }

    void stopAll() { if (now != null) finish(now, true); if (task != null) { task.cancel(); task = null; } }

    // ------------------------------------------------------------------ what you see and hear
    private void bars(Battle b) {
        if (tick() % 4 > 1 || b.quiet) return;
        Set<UUID> in = new HashSet<>();
        for (Side x : b.side) {
            int n = alive(x).size(), of = Math.max(x.began, n);
            x.bar.progress(of == 0 ? 0 : Math.max(0f, Math.min(1f, (float) n / of)));
            x.bar.name(x.title().append(Component.text("   " + n + " / " + of, NamedTextColor.WHITE)).append(b.rounds > 1 ? Component.text("   " + "★".repeat(x.wins), NamedTextColor.GOLD) : Component.empty()));
        }
        for (Player p : watching()) { in.add(p.getUniqueId()); if (b.viewers.add(p.getUniqueId())) for (Side x : b.side) p.showBossBar(x.bar); }
        b.viewers.removeIf(id -> { if (in.contains(id)) return false; Player p = Bukkit.getPlayer(id); if (p != null) for (Side x : b.side) p.hideBossBar(x.bar); return true; });
    }

    private void title(Component main, Component sub, int in, int stay, int out) {
        if (now == null || now.quiet) return;
        Title t = Title.title(main, sub, Title.Times.times(Duration.ofMillis(in), Duration.ofMillis(stay), Duration.ofMillis(out)));
        for (Player p : watching()) p.showTitle(t);
    }

    private void sound(Battle b, String key, float pitch) { if (b.quiet) return; for (Player p : watching()) p.playSound(p.getLocation(), key, SoundCategory.MASTER, 1f, pitch); }

    private static String clock(long ticks) { long s = ticks / 20; return s / 60 + ":" + (s % 60 < 10 ? "0" : "") + s % 60; }

    private void report(Battle b, List<? extends CommandSender> to) {
        List<Score> best = new ArrayList<>(b.scores.values());
        best.sort(Comparator.comparingDouble((Score x) -> -x.kills * 1000 - x.damage));
        List<String> out = new ArrayList<>();
        out.add("<gold>" + nice(b.side[0].name) + " against " + nice(b.side[1].name) + "</gold>" + (b.stage == Stage.FIGHT ? " - still going, " : " - ") + (b.stage == Stage.PLACE || b.stage == Stage.COUNT ? "about to begin" : clock((b.stage == Stage.FIGHT ? tick() : b.ended) - b.began)) + (b.rounds > 1 ? ", round " + b.round + " of " + b.rounds + " (" + b.side[0].wins + " : " + b.side[1].wins + ")" : ""));
        for (Side x : b.side) out.add("  <white>" + nice(x.name) + "</white>: " + alive(x).size() + " of " + x.began + " left");
        for (int i = 0; i < Math.min(3, best.size()); i++) { Score x = best.get(i); out.add("  " + (i == 0 ? "<gold>★ MVP</gold>" : (i + 1) + ".") + " <white>" + x.name + "</white> (" + nice(x.side.name) + "): " + x.kills + (x.kills == 1 ? " kill, " : " kills, ") + Math.round(x.damage / 2) + (Math.round(x.damage / 2) == 1 ? " heart" : " hearts") + " of damage"); }
        if (b.stage == Stage.OVER && b.decided) out.add("  <gray>Another take: /npcx battle again</gray>");
        for (CommandSender s : to) for (String l : out) LifeCommand.say(s, l);
    }
}
