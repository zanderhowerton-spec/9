package dev.npclife;

import net.citizensnpcs.api.ai.Navigator;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * Line-ups: soldiers stand in ranks, all facing the same way, and hold there until they're told to attack (or to do something else).
 * How many of them, how many side by side and how far apart can be changed while they stand. The attack rolls out rank by rank.
 */
final class LineupManager {
    /** One soldier's place. */
    private static final class Place {
        Location at;                                                               // where it stands, and which way it faces
        int row;
        float yaw, glance, glanceNow, pitch, body = Float.NaN;
        boolean turned, defending, jumpy;
        long retargetAt, glanceAt, launchAt = -1, since, bestAt;
        double best = Double.MAX_VALUE;
        Entity victim;
    }

    static final class Line {
        final List<LifeTrait> pool;                                                // everyone who can stand in it (size says how many do)
        final Map<Integer, Place> places = new LinkedHashMap<>();
        final UUID starter;
        final long seed = new Random().nextLong();
        World world;
        Location front;                                                            // the middle of the front row
        float face;
        int size, width, rows;                                                     // 0 = everyone / automatic
        double spacing, gap;
        String foe;                                                                // whom they face, and attack if nobody else is named
        boolean told;
        boolean fixed, calm;                                                        // everyone on a place of his own, not in ranks; nobody steps out, whatever happens
        double gone, going, pace;                                                   // the whole line walks forward: that far already, that far to go, that fast
        boolean shields;
        final Map<Integer, Location> base = new HashMap<>();
        Runnable ready;                                                            // once, when they all stand (or nearly all, and the rest can't get there)
        long readyAt = -1;
        Line(List<LifeTrait> pool, UUID starter) { this.pool = pool; this.starter = starter; }
        int standing() { return places.size(); }
    }

    private final NPCLifePlugin plugin;
    private final List<Line> lines = new ArrayList<>();
    private final Random rng = new Random();
    private BukkitTask task;

    LineupManager(NPCLifePlugin plugin) { this.plugin = plugin; }

    private double cfg(String k, double d) { return plugin.getConfig().getDouble("lineup." + k, d); }
    private long now() { return plugin.brains().now(); }

    // ------------------------------------------------------------------ /npcx army lineup
    private static final String USAGE = "/npcx army lineup [here|<x y z>] [size=<soldiers|all>] [width=<side by side>] [rows=<n>] [spacing=2] [gap=2.5] [face=front|me|<enemy>] [team=..|army=..|all]"
            + "   |   lineup width|size|rows|spacing|gap|face <value>   (changes it while they stand)   |   lineup info | stop";

    void command(CommandSender s, String[] a, ArmyCommand army) {
        String sub = a.length > 2 ? a[2].toLowerCase(Locale.ROOT) : "here";
        Map<String, String> opt = ArmyCommand.options(a, 2);
        switch (sub) {
            case "stop", "off", "end" -> {
                int n = stop(s, army.picked(s, a, opt));
                LifeCommand.say(s, n > 0 ? "<white>" + n + "</white> soldier(s) break ranks." : "Nobody is lined up.");
                return;
            }
            case "info", "status" -> { info(s); return; }
            case "help" -> { LifeCommand.say(s, USAGE); return; }
            case "set" -> { if (a.length < 5) LifeCommand.err(s, USAGE); else change(s, a[3], a[4]); return; }
            case "width", "size", "rows", "spacing", "gap", "face", "distance", "space", "deep", "depth", "soldiers", "count" -> { if (a.length < 4) LifeCommand.err(s, USAGE); else change(s, sub, a[3]); return; }
            default -> { }
        }
        Location at = s instanceof Player p ? p.getLocation() : null, front = null;
        if (a.length >= 5 && num(a[2]) && num(a[3]) && num(a[4])) {
            front = new Location(at != null ? at.getWorld() : Bukkit.getWorlds().get(0), Double.parseDouble(a[2]), Double.parseDouble(a[3]), Double.parseDouble(a[4]));
            front.setYaw(at == null ? 0 : at.getYaw());
        } else if (!sub.contains("=") && !sub.equals("here") && !sub.equals("all")) { LifeCommand.err(s, USAGE); return; }
        else if (at == null) { LifeCommand.err(s, "Players only - or give x y z."); return; }

        List<LifeTrait> ts = army.orLed(s, a, opt);
        ts.removeIf(t -> !t.getNPC().isSpawned());
        if (ts.isEmpty()) { LifeCommand.err(s, "Nobody to line up (select soldiers, or add team=<name> / army=<name> / all)."); return; }

        Line l = null;                                                              // the same soldiers again: keeps the size, width ... it has
        for (Line x : lines) if (x.pool.containsAll(ts) && ts.containsAll(x.pool)) l = x;
        boolean same = l != null;
        if (l == null) {
            l = new Line(new ArrayList<>(ts), s instanceof Player p ? p.getUniqueId() : null);
            l.spacing = cfg("spacing", 2); l.gap = cfg("gap", 2.5); l.width = (int) cfg("width", 0);
        }
        for (Map.Entry<String, String> e : opt.entrySet()) {
            String bad = List.of("team", "army").contains(e.getKey()) || e.getKey().equals("face") ? null : set(l, e.getKey(), e.getValue());
            if (bad != null) { LifeCommand.err(s, bad); return; }
        }
        String face = opt.getOrDefault("face", "front").toLowerCase(Locale.ROOT);
        double off = cfg("distance", 4);
        Location base = front != null ? front : at;
        if (base.getWorld() != ts.get(0).getNPC().getEntity().getWorld()) { LifeCommand.err(s, "Those soldiers are in another world. Bring them over first: /npcx army tp here"); return; }
        double r = Math.toRadians(base.getYaw());
        Vector on = new Vector(-Math.sin(r), 0, Math.cos(r));                        // the way you look
        l.world = base.getWorld();
        l.foe = null;
        if (face.equals("me") || face.equals("you")) {
            if (at == null) { LifeCommand.err(s, "face=me is for players."); return; }
            l.front = front != null ? front : at.clone().add(on.clone().multiply(off + 1));
            l.face = front != null ? toward(front, at) : HeadUtil.wrap(base.getYaw() + 180);
        } else {
            if (!List.of("front", "forward", "away", "none").contains(face)) {
                Location foe = middle(plugin.brains().group(face), l.world);
                if (foe == null) { LifeCommand.err(s, "No team, army or player called '" + opt.get("face") + "' is in this world right now."); return; }
                l.foe = face;
                l.face = toward(base, foe);
            } else l.face = HeadUtil.wrap(base.getYaw());
            double q = Math.toRadians(l.face);
            l.front = front != null ? front : at.clone().subtract(new Vector(-Math.sin(q), 0, Math.cos(q)).multiply(off));   // behind you: you lead them
        }
        if (Ground.nearest(l.world, l.front.getX(), l.front.getZ(), l.front.getBlockY()) == null) { LifeCommand.err(s, "There's no ground there to stand on."); return; }
        List<LifeTrait> pool = l.pool;
        plugin.release(pool, this);
        for (Iterator<Line> it = lines.iterator(); it.hasNext();) {                   // one line-up per soldier
            Line x = it.next();
            if (x == l) continue;
            for (LifeTrait t : pool) if (x.pool.remove(t)) { if (x.places.remove(t.getNPC().getId()) != null) free(t); }
            if (x.pool.isEmpty()) it.remove();
        }
        if (!same) lines.add(l);
        l.told = false;
        layout(l);
        if (task == null) task = Bukkit.getScheduler().runTaskTimer(plugin, this::step, 1L, 2L);
        LifeCommand.say(s, "<white>" + l.standing() + "</white> soldier(s) line up, <white>" + wide(l) + "</white> side by side in <white>" + rows(l) + "</white> row(s). They hold there until <white>/npcx army attack"
                + (l.foe != null ? "" : " <enemy>") + "</white>. <gray>Change it: /npcx army lineup width 20, size 60, spacing 3 ...</gray>");
    }

    /** Lines them up there without a command: the end of an air show, two armies before a battle ... They stand until they're told something else. */
    Line form(UUID starter, List<LifeTrait> who, Location front, float face, int width, double spacing, String foe, Runnable ready) {
        List<LifeTrait> ts = new ArrayList<>(who);
        ts.removeIf(t -> !t.getNPC().isSpawned() || t.getNPC().getEntity().getWorld() != front.getWorld());
        if (ts.isEmpty()) return null;
        plugin.release(ts, null);
        Line l = new Line(ts, starter);
        l.spacing = spacing > 0 ? spacing : cfg("spacing", 2); l.gap = cfg("gap", 2.5); l.width = width;
        l.world = front.getWorld(); l.front = front.clone(); l.face = HeadUtil.wrap(face); l.foe = foe; l.ready = ready;
        lines.add(l);
        layout(l);
        if (task == null) task = Bukkit.getScheduler().runTaskTimer(plugin, this::step, 1L, 2L);
        return l;
    }
    /** Everyone to a place of his own, looking the way it says, and there they stay: a scene that is set up again, a ring of spectators. */
    Line hold(UUID starter, Map<LifeTrait, Location> at, boolean calm, Runnable ready) {
        Map<LifeTrait, Location> ok = new LinkedHashMap<>(at);
        ok.keySet().removeIf(t -> !t.getNPC().isSpawned());
        if (ok.isEmpty()) return null;
        plugin.release(new ArrayList<>(ok.keySet()), null);
        Line l = new Line(new ArrayList<>(ok.keySet()), starter);
        l.fixed = true; l.calm = calm; l.ready = ready;
        l.spacing = 2; l.gap = 2.5;
        for (Map.Entry<LifeTrait, Location> e : ok.entrySet()) {
            if (l.world == null) { l.world = e.getValue().getWorld(); l.front = e.getValue().clone(); l.face = e.getValue().getYaw(); }
            Place p = new Place();
            p.at = e.getValue().clone();
            p.yaw = e.getValue().getYaw();
            p.pitch = (float) Math.max(-20, Math.min(20, e.getValue().getPitch()));
            p.jumpy = rng.nextDouble() < 0.7;
            p.bestAt = now();
            begin(e.getKey());
            l.places.put(e.getKey().getNPC().getId(), p);
        }
        lines.add(l);
        if (task == null) task = Bukkit.getScheduler().runTaskTimer(plugin, this::step, 1L, 2L);
        return l;
    }

    /** The line-ups these soldiers stand in. */
    List<Line> of(List<LifeTrait> ts) { List<Line> o = new ArrayList<>(); for (Line l : lines) for (LifeTrait t : ts) if (l.places.containsKey(t.getNPC().getId())) { o.add(l); break; } return o; }

    /** The whole line walks forward, in step, shields up if they have one. */
    void advance(Line l, double blocks, double pace, boolean shields) {
        halt(l);
        for (Map.Entry<Integer, Place> e : l.places.entrySet()) l.base.put(e.getKey(), e.getValue().at.clone());
        l.gone = 0; l.going = blocks; l.pace = pace; l.shields = shields;
        for (LifeTrait t : l.pool) if (l.places.containsKey(t.getNPC().getId())) shield(t, shields);
    }

    /** ... and stands still again. */
    void halt(Line l) {
        if (l.going > 0) { double r = Math.toRadians(l.face); l.front.add(-Math.sin(r) * l.gone, 0, Math.cos(r) * l.gone); }
        l.going = 0; l.gone = 0; l.base.clear();
    }

    private static void shield(LifeTrait t, boolean up) {
        if (!t.getNPC().isSpawned() || !(t.getNPC().getEntity() instanceof Player p)) return;
        if (up && p.getInventory().getItemInOffHand().getType() != org.bukkit.Material.SHIELD) return;
        t.brain().combat().shieldUp = up;
        MetaUtil.set(t.getNPC(), "USING_OFFHAND_ITEM", up);
    }

    private void walkOn(Line l) {
        double was = l.gone, r = Math.toRadians(l.face);
        l.gone = Math.min(l.going, l.gone + l.pace * 2);
        int late = 0;
        for (LifeTrait t : l.pool) { Place p = l.places.get(t.getNPC().getId()); if (p != null && t.getNPC().isSpawned() && Mount.flat(t.getNPC().getEntity().getLocation(), p.at) > 1.6) late++; }
        if (late * 3 > l.places.size()) { l.gone = was; return; }                       // waits for the ones who fell back
        for (Map.Entry<Integer, Place> e : l.places.entrySet()) {
            Location b = l.base.get(e.getKey());
            if (b == null) continue;
            Place p = e.getValue();
            double x = b.getX() - Math.sin(r) * l.gone, z = b.getZ() + Math.cos(r) * l.gone;
            if ((int) Math.floor(x) != p.at.getBlockX() || (int) Math.floor(z) != p.at.getBlockZ()) { Location g = Ground.standable(l.world, x, z, p.at.getBlockY()); if (g != null && Math.abs(g.getY() - p.at.getY()) <= 1.3) p.at.setY(g.getY()); }
            p.at.setX(x); p.at.setZ(z);
        }
        if (l.gone >= l.going) halt(l);
    }

    /** Is that line-up still standing (or on its way there)? */
    boolean stands(Line l) { return lines.contains(l); }
    boolean complete(Line l) { return lines.contains(l) && l.told; }

    private static boolean num(String x) { try { Double.parseDouble(x); return true; } catch (NumberFormatException ex) { return false; } }
    private static float toward(Location a, Location b) { return (float) Mount.yawOf(b.getX() - a.getX(), b.getZ() - a.getZ()); }

    /** The middle of a group (the ones in that world), or null. */
    static Location middle(List<Entity> es, World w) {
        double x = 0, y = 0, z = 0;
        int n = 0;
        for (Entity e : es) { if (e.getWorld() != w) continue; Location l = e.getLocation(); x += l.getX(); y += l.getY(); z += l.getZ(); n++; }
        return n == 0 ? null : new Location(w, x / n, y / n, z / n);
    }

    /** Sets one of size, width, rows, spacing, gap. Returns what's wrong, or null. */
    private String set(Line l, String key, String value) {
        String v = value.trim().toLowerCase(Locale.ROOT);
        boolean auto = v.equals("auto") || v.equals("all") || v.equals("everyone");
        double d = 0;
        if (!auto) try { d = Double.parseDouble(v); } catch (NumberFormatException ex) { return key + "= must be a number" + (key.equals("size") ? " (or all)." : key.equals("width") ? " (or auto)." : "."); }
        switch (key.toLowerCase(Locale.ROOT)) {
            case "size", "soldiers", "count" -> l.size = (int) Math.max(0, d);
            case "width", "wide" -> { l.width = (int) Math.max(0, Math.min(200, d)); l.rows = 0; }
            case "rows", "deep", "depth" -> { l.rows = (int) Math.max(0, Math.min(100, d)); l.width = 0; }
            case "spacing", "space" -> l.spacing = auto ? cfg("spacing", 2) : Math.max(0.8, Math.min(12, d));
            case "gap", "distance" -> l.gap = auto ? cfg("gap", 2.5) : Math.max(0.8, Math.min(16, d));
            default -> { return "Unknown setting '" + key + "'. Use size, width, rows, spacing, gap or face."; }
        }
        return null;
    }

    /** Changes the line-ups that are standing right now (yours; from the console: all of them). */
    private void change(CommandSender s, String key, String value) {
        List<Line> mine = mine(s);
        if (mine.isEmpty()) { LifeCommand.err(s, "Nobody is lined up. Do that first: /npcx army lineup team=<name>"); return; }
        for (Line l : mine) {
            if (key.equalsIgnoreCase("face")) {
                String f = value.toLowerCase(Locale.ROOT);
                if (f.equals("me") || f.equals("front")) {
                    if (!(s instanceof Player p)) { LifeCommand.err(s, "Players only."); return; }
                    l.face = f.equals("me") ? toward(l.front, p.getLocation()) : p.getLocation().getYaw();
                    l.foe = null;
                } else {
                    Location foe = middle(plugin.brains().group(f), l.world);
                    if (foe == null) { LifeCommand.err(s, "No team, army or player called '" + value + "' is in this world right now."); return; }
                    l.foe = f;
                    l.face = toward(l.front, foe);
                }
            } else { String bad = set(l, key, value); if (bad != null) { LifeCommand.err(s, bad); return; } }
            layout(l);
        }
        Line l = mine.get(0);
        LifeCommand.say(s, "<white>" + l.standing() + "</white> soldier(s), <white>" + wide(l) + "</white> side by side in <white>" + rows(l) + "</white> row(s), <white>" + round(l.spacing) + "</white> blocks apart, <white>"
                + round(l.gap) + "</white> between rows" + (l.standing() < l.pool.size() ? " (" + (l.pool.size() - l.standing()) + " left out)" : "") + ".");
    }

    private static double round(double v) { return Math.round(v * 100) / 100.0; }

    private List<Line> mine(CommandSender s) {
        List<Line> out = new ArrayList<>();
        if (s instanceof Player p) for (Line l : lines) if (p.getUniqueId().equals(l.starter)) out.add(l);
        return out.isEmpty() ? new ArrayList<>(lines) : out;
    }

    private void info(CommandSender s) {
        if (lines.isEmpty()) { LifeCommand.say(s, "Nobody is lined up. <gray>" + USAGE + "</gray>"); return; }
        for (Line l : lines) LifeCommand.say(s, "Line-up at " + l.front.getBlockX() + " " + l.front.getBlockY() + " " + l.front.getBlockZ() + ": <white>" + l.standing() + "</white> soldier(s)"
                + (l.standing() < l.pool.size() ? " of " + l.pool.size() : "") + ", " + wide(l) + " side by side in " + rows(l) + " row(s), spacing " + round(l.spacing) + ", gap " + round(l.gap) + (l.foe != null ? ", facing " + l.foe : ""));
    }

    private static int wide(Line l) { int n = Math.max(1, l.standing()); return Math.min(n, width(l, n)); }
    private static int rows(Line l) { int n = Math.max(1, l.standing()), w = width(l, n); return (n + w - 1) / w; }
    private static int width(Line l, int n) {
        if (l.width > 0) return l.width;
        if (l.rows > 0) return Math.max(1, (n + l.rows - 1) / l.rows);
        return Math.max(1, (int) Math.ceil(Math.sqrt(n * 2.5)));                     // wider than deep
    }

    // ------------------------------------------------------------------ who stands where
    /** Gives everyone a place - whoever is closest to it, so nobody has to cross the whole formation. */
    private void layout(Line l) {
        if (l.fixed) { l.pool.removeIf(t -> !t.getNPC().isSpawned() && !t.away()); return; }
        halt(l);
        l.pool.removeIf(t -> !t.getNPC().isSpawned() && !t.away());
        List<LifeTrait> in = new ArrayList<>();
        for (LifeTrait t : l.pool) if (t.getNPC().isSpawned() && t.getNPC().getEntity().getWorld() == l.world) in.add(t);
        int want = l.size <= 0 ? in.size() : Math.min(l.size, in.size());
        if (want < in.size()) {                                                     // fewer than there are: the ones already in it stay, then the nearest
            in.sort(Comparator.comparingDouble(t -> (l.places.containsKey(t.getNPC().getId()) ? 0 : 1e9) + t.getNPC().getEntity().getLocation().distanceSquared(l.front)));
            in = new ArrayList<>(in.subList(0, want));
        }
        Map<Integer, Place> was = new HashMap<>(l.places);
        l.places.clear();
        double r = Math.toRadians(l.face), fx = -Math.sin(r), fz = Math.cos(r), rx = -fz, rz = fx;   // forward, and to its right
        Map<LifeTrait, double[]> pos = new HashMap<>();
        for (LifeTrait t : in) {
            Location q = t.getNPC().getEntity().getLocation();
            double dx = q.getX() - l.front.getX(), dz = q.getZ() - l.front.getZ();
            pos.put(t, new double[]{dx * fx + dz * fz, dx * rx + dz * rz});
        }
        // front rows for whoever is furthest forward; riders in front of the ones on foot
        in.sort(Comparator.comparingDouble(t -> (t.brain().mount.has() ? 0 : 1e6) - pos.get(t)[0]));
        int n = in.size(), w = width(l, n), row = 0;
        double back = 0;
        Random fix = new Random(l.seed);                                             // everyone keeps his own small imperfection
        for (int i = 0; i < n; i += w, row++) {
            List<LifeTrait> rank = new ArrayList<>(in.subList(i, Math.min(n, i + w)));
            rank.sort(Comparator.comparingDouble(t -> pos.get(t)[1]));
            boolean horses = rank.stream().anyMatch(t -> t.brain().mount.has());
            double sp = horses ? Math.max(l.spacing, 2.2) : l.spacing, y = l.front.getY();
            if (row > 0 && horses) back += Math.max(0, 3.4 - l.gap);
            Location[] at = new Location[rank.size()];
            int mid = rank.size() / 2;
            for (int side = 0; side < 2; side++) {                                    // from the middle outwards, so each looks for ground at its neighbour's height
                double h = y;
                for (int k = side == 0 ? mid : mid - 1; side == 0 ? k < at.length : k >= 0; k += side == 0 ? 1 : -1) {
                    double right = (k - (at.length - 1) / 2.0) * sp + (fix.nextDouble() - 0.5) * 0.24, b = back + (fix.nextDouble() - 0.5) * 0.24;
                    at[k] = post(l.world, l.front.getX() - fx * b + rx * right, l.front.getZ() - fz * b + rz * right, h, horses);
                    if (at[k] != null) h = at[k].getY();
                }
            }
            for (int k = 0; k < rank.size(); k++) {
                LifeTrait t = rank.get(k);
                Place p = was.getOrDefault(t.getNPC().getId(), null);
                if (p == null) { p = new Place(); p.jumpy = rng.nextDouble() < 0.7; begin(t); }
                p.at = at[k] != null ? at[k] : l.front.clone();
                p.row = row;
                p.yaw = l.face + (fix.nextFloat() - 0.5f) * 6;
                p.pitch = -2 + fix.nextFloat() * 6;
                p.turned = false; p.body = Float.NaN; p.best = Double.MAX_VALUE; p.bestAt = now(); p.retargetAt = 0;
                l.places.put(t.getNPC().getId(), p);
            }
            back += horses ? Math.max(l.gap, 3.4) : l.gap;
        }
        for (LifeTrait t : l.pool) if (was.containsKey(t.getNPC().getId()) && !l.places.containsKey(t.getNPC().getId())) free(t);   // no room for it any more
    }

    /** Exactly there if it fits there, else the nearest block it can stand on. */
    private static Location post(World w, double x, double z, double y, boolean horse) {
        int y0 = (int) Math.floor(y + 0.01);
        Location g = Ground.standable(w, x, z, y0);
        for (int i = 0; g == null && i < 12; i++) {
            double a = i * Math.PI / 4, r = i < 4 ? 1 : 2;
            g = Ground.standable(w, x + Math.cos(a) * r, z + Math.sin(a) * r, y0);
        }
        if (g == null) return Ground.nearest(w, x, z, y0);
        if (g.getBlockX() != (int) Math.floor(x) || g.getBlockZ() != (int) Math.floor(z)) return g;
        double half = horse ? 0.7 : 0.31;
        for (double dx : new double[]{-half, half}) for (double dz : new double[]{-half, half}) for (int k = 0; k < (horse ? 3 : 2); k++) {
            Block b = w.getBlockAt((int) Math.floor(x + dx), g.getBlockY() + k, (int) Math.floor(z + dz));
            if (!b.isPassable()) return g;                                          // a wall right beside it: the middle of the block
        }
        g.setX(x); g.setZ(z);
        return g;
    }

    private void begin(LifeTrait t) {
        Brain b = t.brain();
        b.combat().suppressed = true;                                                // stands there; no fighting until the order comes
        b.eatManaged = true;
        b.scriptBegin();
    }

    private void free(LifeTrait t) {
        Brain b = t.brain();
        if (b.combat().shieldUp && !b.combat().engaged()) shield(t, false);
        b.combat().suppressed = false;
        b.combat().calmUntil = 0;
        b.eatManaged = false;
        b.flight.newOrder();
        if (t.getNPC().isSpawned() && b.navigator().isNavigating()) b.navigator().cancelNavigation();
        b.setManualSprint(false);
        b.setTravelJump(false);
        b.stopLook();
        b.scriptEnd();
    }

    /** Another job takes over. */
    void release(List<LifeTrait> ts) {
        for (Line l : lines) for (LifeTrait t : ts) if (l.pool.remove(t) && l.places.remove(t.getNPC().getId()) != null) free(t);
        lines.removeIf(l -> l.pool.isEmpty());
        idle();
    }

    /** who = null: your line-ups. */
    private int stop(CommandSender s, List<LifeTrait> who) {
        int n = 0;
        for (Line l : who == null ? mine(s) : new ArrayList<>(lines))
            for (LifeTrait t : new ArrayList<>(l.pool)) {
                if (who != null && !who.contains(t)) continue;
                l.pool.remove(t);
                if (l.places.remove(t.getNPC().getId()) != null) { free(t); n++; }
            }
        lines.removeIf(l -> l.pool.isEmpty());
        idle();
        return n;
    }

    void stopAll() {
        for (Line l : lines) for (LifeTrait t : l.pool) if (l.places.containsKey(t.getNPC().getId())) free(t);
        lines.clear();
        idle();
    }

    private void idle() { if (lines.isEmpty() && task != null) { task.cancel(); task = null; } }

    // ------------------------------------------------------------------ the attack
    /**
     * The line-ups attack: rank by rank, everyone goes for the enemy opposite him. who = null: all of them (yours first); victims = null:
     * whoever they face, else the enemies around. Returns how many attack; -1 = there are line-ups, but nobody to attack.
     */
    int attack(CommandSender s, List<LifeTrait> who, List<Entity> victims) {
        int n = 0;
        boolean nobody = false;
        long now = now(), wave = Math.round(cfg("wave-seconds", 0.6) * 20);
        for (Line l : who == null ? mine(s) : new ArrayList<>(lines)) {
            List<LifeTrait> go = new ArrayList<>();
            for (LifeTrait t : l.pool) { Place p = l.places.get(t.getNPC().getId()); if (p != null && p.launchAt < 0 && t.getNPC().isSpawned() && (who == null || who.contains(t))) go.add(t); }
            if (go.isEmpty()) continue;
            List<Entity> foes = new ArrayList<>(victims != null ? victims : l.foe != null ? plugin.brains().group(l.foe) : plugin.brains().hostilesNear(go, 200));
            foes.removeIf(v -> v.getWorld() != l.world);
            for (LifeTrait t : go) foes.remove(t.getNPC().getEntity());
            if (foes.isEmpty()) { nobody = true; continue; }
            Location m = middle(foes, l.world);
            float f = toward(l.front, m);
            double r = Math.toRadians(f), rx = -Math.cos(r), rz = -Math.sin(r);          // to the right of the line, looking at them
            foes.sort(Comparator.comparingDouble(v -> v.getLocation().getX() * rx + v.getLocation().getZ() * rz));
            Map<Integer, List<LifeTrait>> ranks = new HashMap<>();
            for (LifeTrait t : go) ranks.computeIfAbsent(l.places.get(t.getNPC().getId()).row, k -> new ArrayList<>()).add(t);
            for (Map.Entry<Integer, List<LifeTrait>> en : ranks.entrySet()) {
                List<LifeTrait> rank = en.getValue();
                rank.sort(Comparator.comparingDouble(t -> t.getNPC().getEntity().getLocation().getX() * rx + t.getNPC().getEntity().getLocation().getZ() * rz));
                for (int k = 0; k < rank.size(); k++) {
                    Place p = l.places.get(rank.get(k).getNPC().getId());
                    int i = (int) Math.floor((k + 0.5) / rank.size() * foes.size()) + rng.nextInt(3) - 1;
                    p.victim = foes.get(Math.max(0, Math.min(foes.size() - 1, i)));
                    p.launchAt = now + 2 + en.getKey() * wave + rng.nextInt(8);
                    n++;
                    l.told = true;                                                  // (they're off: no more "stands ready")
                }
            }
        }
        return n == 0 && nobody ? -1 : n;
    }

    // ------------------------------------------------------------------ standing in line
    private void step() {
        long now = now();
        for (Line l : new ArrayList<>(lines)) {
            boolean fell = false, all = !l.places.isEmpty();
            if (l.going > 0) walkOn(l);
            int late = 0;
            for (Iterator<LifeTrait> mi = l.pool.iterator(); mi.hasNext();) {
                LifeTrait t = mi.next();
                Place p = l.places.get(t.getNPC().getId());
                if (!t.getNPC().isSpawned()) {
                    all = false;
                    if (t.away()) continue;                                         // back in a moment
                    if (p != null) { l.places.remove(t.getNPC().getId()); free(t); fell = true; }
                    mi.remove();
                    continue;
                }
                if (p == null) continue;                                            // not needed in it right now
                if (t.getNPC().getEntity().getWorld() != l.world) { l.places.remove(t.getNPC().getId()); free(t); mi.remove(); continue; }
                if (p.launchAt >= 0 && now >= p.launchAt) {                          // off they go
                    l.places.remove(t.getNPC().getId());
                    mi.remove();
                    if (l.shields) shield(t, false);
                    free(t);
                    if (!t.combatOn()) t.setCombatMode("on");
                    if (p.victim != null && p.victim.isValid() && !p.victim.isDead()) t.brain().combat().chargeAt(p.victim);
                    else { Entity v = l.foe == null ? null : nearest(t, plugin.brains().group(l.foe)); if (v != null) t.brain().combat().chargeAt(v); }
                    continue;
                }
                if (!stand(l, t, p, now)) { all = false; late++; }
            }
            if (l.pool.isEmpty()) { lines.remove(l); continue; }
            if (fell && l.pool.size() > l.places.size() && l.size > 0) layout(l);     // someone from behind fills the place
            if (l.ready != null && !all && !l.places.isEmpty() && late * 4 <= l.places.size()) { if (l.readyAt < 0) l.readyAt = now + 70; all = now >= l.readyAt; }
            if (all && !l.told) {
                l.told = true;
                if (l.ready != null) { Runnable r = l.ready; l.ready = null; r.run(); return; }   // (that may have changed the line-ups)
                Player p = l.starter == null ? null : Bukkit.getPlayer(l.starter);
                if (p != null) LifeCommand.say(p, "The army stands ready: <white>" + l.standing() + "</white> soldier(s), " + wide(l) + " side by side.");
            }
        }
        idle();
    }

    private static Entity nearest(LifeTrait t, List<Entity> es) {
        Location at = t.getNPC().getEntity().getLocation();
        Entity best = null;
        double bd = Double.MAX_VALUE;
        for (Entity e : es) if (e.getWorld() == at.getWorld() && e.getLocation().distanceSquared(at) < bd) { bd = e.getLocation().distanceSquared(at); best = e; }
        return best;
    }

    /** Goes to its place and stands there. True once it does. */
    private boolean stand(Line l, LifeTrait t, Place p, long now) {
        Brain b = t.brain();
        Combat c = b.combat();
        Entity e = t.getNPC().getEntity();
        Location at = e.getLocation();
        double dx = p.at.getX() - at.getX(), dz = p.at.getZ() - at.getZ(), d = Math.hypot(dx, dz);
        if (!p.defending && !l.calm && now - c.lastHurtTick <= 6 && c.revenge != null && t.combatOn() && plugin.getConfig().getBoolean("lineup.defend", true)) {   // attacked: defends itself, then falls in again
            p.defending = true; p.since = now;
            c.suppressed = false;
            c.calmUntil = now + 20 * 120;                                            // only against whoever is right there
        }
        if (p.defending) {
            boolean chasing = d > 18 && (c.target == null || Combat.dist(e, c.target) > 5);
            if (!chasing && now - p.since < 20 * 60 && (c.engaged() || now - c.lastHurtTick < 40)) return false;
            p.defending = false; p.turned = false; p.body = Float.NaN;
            c.dropTarget();
            c.suppressed = true;
            c.calmUntil = 0;
        }
        if (b.flight.active()) { if (d > 6 || !b.flight.landing()) b.flight.flyTo(p.at, null); return false; }
        if (b.escaping()) return false;
        Navigator nav = b.navigator();
        boolean ride = b.mount.riding();
        if (d > (ride ? 2.0 : 0.9) || Math.abs(p.at.getY() - at.getY()) > (ride ? 2.6 : 1.4)) {   // not there yet
            p.turned = false; p.body = Float.NaN;
            if (!ride && b.flight.worth(p.at) && b.flight.flyTo(p.at, null)) return false;
            if (d < p.best - 1) { p.best = d; p.bestAt = now; }
            if (now - p.bestAt > 20 * 14 && plugin.getConfig().getBoolean("march-teleport-stragglers", true)) {   // no way through for it
                p.best = Double.MAX_VALUE; p.bestAt = now;
                Location to = p.at.clone(); to.setYaw(p.yaw);
                b.mount.teleport(to);
                return false;
            }
            if (now < p.retargetAt && nav.isNavigating()) return false;
            p.retargetAt = now + 12 + rng.nextInt(10);
            boolean far = d > 8;
            nav.getLocalParameters().speedModifier(far ? 1.3f : 1.0f);
            nav.getLocalParameters().distanceMargin(ride ? 1.0 : 0.4);
            nav.getLocalParameters().range((float) Math.max(30.0, d * 1.5));
            Location goal = p.at.clone();
            if (d > 60) { Location leg = Ground.standable(l.world, at.getX() + dx * 40 / d, at.getZ() + dz * 40 / d, at.getBlockY()); if (leg != null) goal = leg; }
            nav.setTarget(b.way(goal));
            b.setManualSprint(far);
            b.setTravelJump(d > 14 && p.jumpy);
            return false;
        }
        if (nav.isNavigating()) nav.cancelNavigation();
        b.setManualSprint(false);
        b.setTravelJump(false);
        if (now >= p.glanceAt) {                                                    // a look to the side now and then, like someone standing in line
            p.glance = p.glance == 0 && rng.nextDouble() < 0.6 ? (rng.nextBoolean() ? 1 : -1) * (14 + rng.nextInt(24)) : 0;
            p.glanceAt = now + (p.glance == 0 ? 80 + rng.nextInt(260) : 14 + rng.nextInt(26));
        }
        boolean moving = Math.abs(p.glance - p.glanceNow) > 0.5;
        p.glanceNow = moving ? p.glanceNow + (p.glance - p.glanceNow) * 0.22f : p.glance;
        if (ride) {
            boolean there = b.mount.park(p.at, p.yaw);
            HeadUtil.apply(e, HeadUtil.wrap((float) b.mount.yaw() + p.glanceNow), p.pitch, false);
            return there;
        }
        if (d > 0.1 && Brain.feetOnBlock(e)) {                                       // the last step onto its exact place
            double v = Math.min(l.going > 0 ? 0.2 : 0.14, d * 0.4);
            if (l.going > 0 && p.at.getY() - at.getY() > 0.5) { b.hop(); return false; }   // up a step
            e.setVelocity(new Vector(dx / d * v, e.getVelocity().getY(), dz / d * v));
        }
        if (Float.isNaN(p.body)) p.body = at.getYaw();                               // (its own: turning the head turns the yaw the server knows as well)
        float turn = HeadUtil.wrap(p.yaw - p.body);
        if (!p.turned || moving || Math.abs(turn) > 1) {
            p.body = HeadUtil.wrap(p.body + (Math.abs(turn) < 1 ? turn : Math.max(-11, Math.min(11, turn * 0.3f))));
            HeadUtil.fly(e, p.body, p.pitch, HeadUtil.wrap(p.body + p.glanceNow));
            p.turned = Math.abs(HeadUtil.wrap(p.yaw - p.body)) < 1;
        }
        return p.turned || Math.abs(turn) < 6;
    }

    boolean has(LifeTrait t) { for (Line l : lines) if (l.places.containsKey(t.getNPC().getId())) return true; return false; }
}
