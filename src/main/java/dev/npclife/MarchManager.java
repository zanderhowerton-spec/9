package dev.npclife;

import net.citizensnpcs.api.ai.Navigator;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Marching: named routes (waypoints) and armies that walk them in formation. A virtual formation centre advances waypoint
 * to waypoint (and waits for stragglers); every NPC paths to its own slot around that centre, with its own pace and a slowly
 * wandering offset, so the column looks like people walking together rather than a rigid block.
 */
final class MarchManager {
    private static final class Slot {
        double fwd, right, pace = 1, jx, jz, loose = 1.2;
        boolean jumpy;
        long retargetAt, holdUntil, jitterAt, checkAt;
        int stuck;
        Vector last;
        Vector mark;                                                                       // where it was when it last got on, and when
        long bestAt, seenAt = -100;
        long downAt;                                                                       // since when it has been in a cave under the others
        long setOff;                                                                       // not everyone starts walking in the same moment
    }

    private static final class March {
        long legMax;                                                                       // elytra army: how long this leg may take
        boolean fly;                                                                       // everyone in it has an elytra
        boolean ride;                                                                      // everyone in it is on horseback
        boolean going;                                                                     // the column is moving right now
        boolean over;                                                                      // its middle is over a river or a pit right now
        List<Vector> way;                                                                  // the way over the land (see Route): the points it goes along; null = straight on
        int wayAt, planFor = -1;
        long planAt, caveAt;
        boolean cave;
        final java.util.ArrayDeque<Vector> trail = new java.util.ArrayDeque<>();           // where its middle has been: who fell behind follows that
        Location bound;                                                                    // the next dry spot further on: whoever has to swim, swims there
        final World world;
        final List<LifeTrait> members;
        List<LifeTrait> here = List.of();                                                  // the members that are in the world right now
        final List<Location> pts;
        final boolean loop, keepHome, sprint;
        final double speed;
        final UUID starter;
        final Map<Integer, Slot> slots = new HashMap<>();
        int idx;
        boolean sprintJump, arriving;
        String style = "normal";                                          // coordinated | normal | scattered
        Vector center;
        double heading;
        boolean paused;
        long waitUntil, arrivedAt;

        March(World world, List<LifeTrait> members, List<Location> pts, boolean loop, boolean keepHome, boolean sprint, double speed, UUID starter) {
            this.world = world; this.members = members; this.pts = pts; this.loop = loop; this.keepHome = keepHome; this.sprint = sprint;
            this.speed = speed; this.starter = starter;
        }
    }

    private final NPCLifePlugin plugin;
    private final Map<String, List<Location>> routes = new TreeMap<>();
    private final List<March> marches = new ArrayList<>();
    private final Random rng = new Random();
    private BukkitTask task;

    MarchManager(NPCLifePlugin plugin) { this.plugin = plugin; }

    // ------------------------------------------------------------------ routes (routes.yml)
    private File file() { return new File(plugin.getDataFolder(), "routes.yml"); }

    void load() {
        routes.clear();
        if (!file().exists()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file());
        for (String name : y.getKeys(false)) {
            List<Location> pts = new ArrayList<>();
            for (String s : y.getStringList(name)) {
                String[] p = s.split(";");
                World w = p.length == 4 ? Bukkit.getWorld(p[0]) : null;
                if (w == null) continue;
                try { pts.add(new Location(w, Double.parseDouble(p[1]), Double.parseDouble(p[2]), Double.parseDouble(p[3]))); }
                catch (NumberFormatException ex) { /* skip */ }
            }
            routes.put(name.toLowerCase(Locale.ROOT), pts);
        }
    }

    private void saveRoutes() {
        YamlConfiguration y = new YamlConfiguration();
        for (Map.Entry<String, List<Location>> en : routes.entrySet()) {
            List<String> out = new ArrayList<>();
            for (Location l : en.getValue()) out.add(l.getWorld().getName() + ";" + l.getX() + ";" + l.getY() + ";" + l.getZ());
            y.set(en.getKey(), out);
        }
        try { plugin.getDataFolder().mkdirs(); y.save(file()); } catch (IOException ex) { plugin.getLogger().warning("Could not save routes: " + ex); }
    }

    List<String> routeNames() { return new ArrayList<>(routes.keySet()); }

    void routeCommand(CommandSender s, String[] a) {
        if (a.length < 3) { LifeCommand.err(s, "/npcx army route create|add|undo|list|show|delete <name> [x y z]"); return; }
        String sub = a[2].toLowerCase(Locale.ROOT);
        String name = a.length > 3 ? a[3].toLowerCase(Locale.ROOT) : null;
        switch (sub) {
            case "list" -> LifeCommand.say(s, "Routes: <white>" + (routes.isEmpty() ? "none" : String.join(", ", routes.keySet())));
            case "create" -> {
                if (name == null) { LifeCommand.err(s, "Name?"); return; }
                routes.putIfAbsent(name, new ArrayList<>());
                saveRoutes();
                LifeCommand.say(s, "Route <white>" + name + "</white> ready. Stand somewhere and run <white>/npcx army route add " + name + "</white> for each waypoint.");
            }
            case "add" -> {
                if (name == null || !routes.containsKey(name)) { LifeCommand.err(s, "No such route. /npcx army route create <name>"); return; }
                Location l;
                if (a.length >= 7) {
                    World w = s instanceof Player p ? p.getWorld() : Bukkit.getWorlds().get(0);
                    try { l = new Location(w, Double.parseDouble(a[4]), Double.parseDouble(a[5]), Double.parseDouble(a[6])); }
                    catch (NumberFormatException ex) { LifeCommand.err(s, "Invalid coordinates."); return; }
                } else if (s instanceof Player p) l = p.getLocation().clone();
                else { LifeCommand.err(s, "Give x y z."); return; }
                routes.get(name).add(l);
                saveRoutes();
                LifeCommand.say(s, "Waypoint " + routes.get(name).size() + " added to <white>" + name + "</white>.");
            }
            case "undo" -> {
                List<Location> r = name == null ? null : routes.get(name);
                if (r == null || r.isEmpty()) { LifeCommand.err(s, "Nothing to undo."); return; }
                r.remove(r.size() - 1);
                saveRoutes();
                LifeCommand.say(s, "Removed the last waypoint.");
            }
            case "show" -> {
                List<Location> r = name == null ? null : routes.get(name);
                if (r == null) { LifeCommand.err(s, "No such route."); return; }
                for (int i = 0; i < r.size(); i++) LifeCommand.say(s, (i + 1) + ". " + r.get(i).getWorld().getName() + " " + r.get(i).getBlockX() + " " + r.get(i).getBlockY() + " " + r.get(i).getBlockZ());
            }
            case "delete" -> {
                if (name == null || routes.remove(name) == null) LifeCommand.err(s, "No such route.");
                else { saveRoutes(); LifeCommand.say(s, "Deleted."); }
            }
            default -> LifeCommand.err(s, "create | add | undo | list | show | delete");
        }
    }

    /** The marches some of these soldiers are on (null = every march). */
    private List<March> of(List<LifeTrait> who) {
        List<March> out = new ArrayList<>(marches);
        if (who != null) out.removeIf(m -> who.stream().noneMatch(m.members::contains));
        return out;
    }

    // ------------------------------------------------------------------ /npcx army march
    void marchCommand(CommandSender s, String[] a, ArmyCommand army, LifeCommand lc) {
        if (a.length < 3) {
            LifeCommand.err(s, "/npcx army march <route | here | x y z> [loop] [style=coordinated|normal|scattered] [formation=" + String.join("|", FORMATIONS) + "|random] [spacing=2] [speed=walk|jog|sprint|sprintjump] [team=..] [all] [keephome]   |   march stop|pause|resume|status|formations");
            return;
        }
        String first = a[2].toLowerCase(Locale.ROOT);
        List<LifeTrait> who = army.picked(s, a, ArmyCommand.options(a, 3));
        switch (first) {
            case "stop" -> {
                if (who == null) { int n = stopAll(); LifeCommand.say(s, "Stopped " + n + " march(es). The army stands where it is."); return; }
                int n = 0;
                for (March m : marches) for (LifeTrait t : who) if (m.members.contains(t)) n++;
                release(who);
                LifeCommand.say(s, n > 0 ? "<white>" + n + "</white> soldier(s) stop marching and stand where they are." : "None of them is marching.");
                return;
            }
            case "pause" -> { of(who).forEach(m -> m.paused = true); LifeCommand.say(s, "Paused."); return; }
            case "formations", "styles" -> {
                LifeCommand.say(s, "Formations: <white>" + String.join(", ", FORMATIONS) + ", random</white>");
                LifeCommand.say(s, "Styles: <white>coordinated</white> (tight, in step, waits for everyone) | <white>normal</white> | <white>scattered</white> (everyone just gets there their own way, loosely)");
                return;
            }
            case "resume" -> { of(who).forEach(m -> m.paused = false); LifeCommand.say(s, "Marching on."); return; }
            case "status" -> {
                if (marches.isEmpty()) { LifeCommand.say(s, "No marches running."); return; }
                for (March m : marches) LifeCommand.say(s, m.members.size() + " NPC(s), waypoint " + (m.idx + 1) + "/" + m.pts.size() + (m.paused ? " (paused)" : "") + (m.loop ? " (loop)" : ""));
                return;
            }
            default -> { }
        }
        // destination
        List<Location> pts = new ArrayList<>();
        int optFrom;
        if (routes.containsKey(first)) { pts.addAll(routes.get(first)); optFrom = 3; }
        else if (first.equals("here")) {
            if (!(s instanceof Player p)) { LifeCommand.err(s, "Players only."); return; }
            pts.add(p.getLocation().clone()); optFrom = 3;
        } else if (a.length >= 5) {
            try {
                World w = s instanceof Player p ? p.getWorld() : Bukkit.getWorlds().get(0);
                pts.add(new Location(w, Double.parseDouble(a[2]), Double.parseDouble(a[3]), Double.parseDouble(a[4])));
                optFrom = 5;
            } catch (NumberFormatException ex) { LifeCommand.err(s, "Unknown route and not coordinates."); return; }
        } else { LifeCommand.err(s, "Unknown route. See /npcx army route list"); return; }
        if (pts.isEmpty()) { LifeCommand.err(s, "That route has no waypoints."); return; }

        Map<String, String> opt = new HashMap<>();
        boolean loop = false, all = false, keepHome = false;
        for (int i = optFrom; i < a.length; i++) {
            String t = a[i].toLowerCase(Locale.ROOT);
            int eq = t.indexOf('=');
            if (eq > 0) opt.put(t.substring(0, eq), t.substring(eq + 1));
            else if (t.equals("loop")) loop = true;
            else if (t.equals("all")) all = true;
            else if (t.equals("keephome")) keepHome = true;
        }
        if (Boolean.parseBoolean(opt.getOrDefault("loop", "false"))) loop = true;

        List<LifeTrait> members = new ArrayList<>(who != null ? who : all ? army.armyMembers(null) : lc.targets(s));
        members.removeIf(t -> !t.getNPC().isSpawned());
        if (members.isEmpty()) { LifeCommand.err(s, "Nobody to march (select NPCs, or use team=<name> / all)."); return; }

        String speedOpt = opt.getOrDefault("speed", "walk");
        double speed = speedOpt.equals("jog") ? 1.15 : 1.0;
        boolean sprintJump = speedOpt.equals("sprintjump") || speedOpt.equals("jump") || java.util.Arrays.asList(a).contains("sprintjump");
        boolean sprint = speedOpt.equals("sprint") || speedOpt.equals("run") || sprintJump;
        double spacing = 2;
        try { spacing = Math.max(1, Double.parseDouble(opt.getOrDefault("spacing", "2"))); } catch (NumberFormatException ex) { /* default */ }
        String style = opt.getOrDefault("style", plugin.getConfig().getString("march-default-style", "normal")).toLowerCase(Locale.ROOT);
        style = switch (style) {
            case "coordinated", "tight", "strict", "c" -> "coordinated";
            case "scattered", "scatter", "random", "loose", "s" -> "scattered";
            default -> "normal";
        };
        String formation = opt.getOrDefault("formation", opt.containsKey("style") && style.equals("scattered") ? "scatter"
                : plugin.getConfig().getString("march-default-formation", "column")).toLowerCase(Locale.ROOT);
        if (formation.equals("random")) formation = FORMATIONS.get(rng.nextInt(FORMATIONS.size()));
        if (!FORMATIONS.contains(formation)) { LifeCommand.err(s, "Unknown formation '" + formation + "'. Pick: " + String.join(", ", FORMATIONS) + ", random"); return; }
        start(s, members, pts, loop, keepHome, sprint, speed, formation, spacing, sprintJump, style);
    }

    /** These soldiers go there on foot. (Elytra soldiers take to the air on the way, once they're in the open and if it's still far.) */
    void walk(CommandSender s, List<LifeTrait> ts, Location to) {
        List<LifeTrait> go = new ArrayList<>(ts);
        go.removeIf(t -> !t.getNPC().isSpawned() || t.getNPC().getEntity().getWorld() != to.getWorld());
        if (!go.isEmpty()) start(s, go, List.of(to), false, false, false, 1.0, "scatter", 2, false, "scattered");   // everyone makes their own way
    }
    void walk(LifeTrait t, Location to) { walk(null, List.of(t), to); }

    private void start(CommandSender s, List<LifeTrait> members, List<Location> pts, boolean loop, boolean keepHome, boolean sprint,
                       double speed, String formation, double spacing, boolean sprintJump, String style) {
        World w = members.get(0).getNPC().getEntity().getWorld();
        if (pts.get(0).getWorld() != w) { if (s != null) LifeCommand.err(s, "The NPCs and the route are in different worlds."); return; }
        plugin.release(members, this);                                              // one job per NPC: leave any ring / retreat / line-up
        List<LifeTrait> fly = new ArrayList<>(members), walk = new ArrayList<>(members);
        fly.removeIf(t -> !t.flyer()); walk.removeIf(LifeTrait::flyer);
        if (!fly.isEmpty() && !walk.isEmpty()) {                                       // a mixed army: the ones on foot and the ones in the air each go at their own pace
            start(s, walk, pts, loop, keepHome, sprint, speed, formation, spacing, sprintJump, style);
            start(s, fly, pts, loop, keepHome, sprint, speed, formation, spacing, sprintJump, style);
            return;
        }
        for (March m : marches) m.members.removeIf(t -> members.contains(t));          // one march per NPC
        marches.removeIf(m -> m.members.isEmpty());
        March m = new March(w, members, pts, loop, keepHome, sprint, speed, s instanceof Player p ? p.getUniqueId() : null);
        m.sprintJump = sprintJump;
        m.fly = walk.isEmpty();
        m.ride = members.stream().allMatch(t -> t.brain().mount.has());
        if (members.stream().anyMatch(t -> t.brain().mount.has())) spacing = Math.max(spacing, 2.4);   // a horse needs more room than a man
        m.style = style;
        boolean coord = style.equals("coordinated"), scat = style.equals("scattered");
        double cx = 0, cz = 0, cy = 0;
        for (LifeTrait t : members) { Location l = t.getNPC().getEntity().getLocation(); cx += l.getX(); cz += l.getZ(); cy += l.getY(); }
        m.center = new Vector(cx / members.size(), cy / members.size(), cz / members.size());
        m.heading = Math.atan2(pts.get(0).getZ() - m.center.getZ(), pts.get(0).getX() - m.center.getX());
        m.arrivedAt = plugin.brains().now();
        List<LifeTrait> order = new ArrayList<>(members);
        Collections.shuffle(order, rng);
        double[][] off = offsets(order.size(), formation, spacing);
        for (int i = 0; i < order.size(); i++) {
            Slot sl = new Slot();
            sl.fwd = off[i][0]; sl.right = off[i][1];
            sl.pace = coord ? 0.985 + rng.nextDouble() * 0.03 : scat ? 0.84 + rng.nextDouble() * 0.32 : 0.94 + rng.nextDouble() * 0.12;
            sl.loose = coord ? 0.3 : scat ? 3.0 + rng.nextDouble() * 2.0 : 1.2;    // how far each one drifts from its spot
            if (scat) { sl.fwd += (rng.nextDouble() - 0.5) * spacing * 2; sl.right += (rng.nextDouble() - 0.5) * spacing * 2; }
            else if (!coord) { sl.fwd += rng.nextGaussian() * spacing * 0.35; sl.right += rng.nextGaussian() * spacing * 0.3; }   // people walk closer to some and further from others, not on a grid
            sl.setOff = plugin.brains().now() + rng.nextInt(coord ? 4 : scat ? 34 : 20);
            sl.jumpy = rng.nextDouble() < (scat ? 0.6 : 0.85);                    // most sprint-jump when they have to catch up / sprint
            m.slots.put(order.get(i).getNPC().getId(), sl);
            order.get(i).brain().scriptBegin();
        }
        marches.add(m);
        if (task == null) task = Bukkit.getScheduler().runTaskTimer(plugin, this::step, 5L, 5L);
        if (s != null) LifeCommand.say(s, "<white>" + members.size() + "</white> NPC(s) marching (<white>" + style + "</white>) in <white>" + formation + "</white> formation over " + pts.size() + " waypoint(s)"
                + (loop ? " (looping)" : "") + ". <gray>/npcx army march stop</gray> to halt.");
    }

    static final List<String> FORMATIONS = List.of("column", "file", "double", "line", "wide", "staggered", "wedge", "vee", "echelon", "box",
            "diamond", "square", "ring", "blob", "scatter");

    private double[][] offsets(int n, String f, double sp) {
        double[][] o = new double[n][2];
        if (n < 2) return o;                                                         // one alone goes to the very spot
        for (int i = 0; i < n; i++) {
            switch (f) {
                case "line" -> {
                    int row = i / 25, inRow = Math.min(25, n - row * 25);
                    o[i][0] = -row * sp; o[i][1] = ((i % 25) - (inRow - 1) / 2.0) * sp;
                }
                case "wedge" -> {
                    int r = 0, k = i;
                    while (k > r) { k -= r + 1; r++; }
                    o[i][0] = -r * sp; o[i][1] = (k - r / 2.0) * sp;
                }
                case "blob" -> {
                    double R = Math.sqrt(n) * sp * 0.8;
                    o[i][0] = (rng.nextDouble() - 0.5) * 2 * R; o[i][1] = (rng.nextDouble() - 0.5) * 2 * R;
                }
                case "box" -> {
                    int side = (int) Math.ceil(Math.sqrt(n));
                    o[i][0] = -(i / side) * sp; o[i][1] = ((i % side) - (side - 1) / 2.0) * sp;
                }
                case "file" -> { o[i][0] = -i * sp; o[i][1] = 0; }                     // single file
                case "double" -> { o[i][0] = -(i / 2) * sp; o[i][1] = ((i % 2) - 0.5) * sp; }
                case "wide" -> {                                                     // a broad front, 8 wide
                    int cols = Math.min(8, n);
                    o[i][0] = -(i / cols) * sp; o[i][1] = ((i % cols) - (cols - 1) / 2.0) * sp;
                }
                case "staggered" -> {                                                // two lines, the back one offset half a step
                    int cols = Math.max(2, (int) Math.ceil(n / 4.0));
                    int row = i / cols;
                    o[i][0] = -row * sp * 0.9; o[i][1] = ((i % cols) - (cols - 1) / 2.0 + (row % 2 == 1 ? 0.5 : 0)) * sp;
                }
                case "vee" -> {                                                      // a V: the point at the back, arms forward
                    int arm = (i + 1) / 2;
                    o[i][0] = arm * sp * 0.8 - (n / 2.0) * sp * 0.8; o[i][1] = (i == 0 ? 0 : (i % 2 == 1 ? 1 : -1) * arm * sp * 0.8);
                }
                case "echelon" -> { o[i][0] = -i * sp * 0.75; o[i][1] = i * sp * 0.75; }   // a diagonal line
                case "diamond" -> {
                    int side = (int) Math.ceil(Math.sqrt(n));
                    double a = ((i / side) - (side - 1) / 2.0) * sp, b = ((i % side) - (side - 1) / 2.0) * sp;
                    o[i][0] = (a + b) * 0.7071; o[i][1] = (a - b) * 0.7071;
                }
                case "ring" -> {                                                     // a hollow circle
                    double R = Math.max(2.5, n * sp / (2 * Math.PI));
                    double ang = 2 * Math.PI * i / n;
                    o[i][0] = Math.cos(ang) * R; o[i][1] = Math.sin(ang) * R;
                }
                case "square" -> {                                                   // a hollow square
                    int per = Math.max(1, (int) Math.ceil(n / 4.0));
                    double half = per * sp / 2.0, t = ((i % per) + 0.5) / per * 2 * half - half;
                    switch ((i / per) % 4) {
                        case 0 -> { o[i][0] = half; o[i][1] = t; }
                        case 1 -> { o[i][0] = t; o[i][1] = half; }
                        case 2 -> { o[i][0] = -half; o[i][1] = -t; }
                        default -> { o[i][0] = -t; o[i][1] = -half; }
                    }
                }
                case "scatter" -> {                                                  // no real formation: a loose crowd
                    double R = Math.sqrt(n) * sp * 1.3;
                    double ang = rng.nextDouble() * 2 * Math.PI, rr = R * Math.sqrt(rng.nextDouble());
                    o[i][0] = Math.cos(ang) * rr; o[i][1] = Math.sin(ang) * rr;
                }
                default -> {
                    int cols = n >= 30 ? 4 : 3;
                    o[i][0] = -(i / cols) * sp; o[i][1] = ((i % cols) - (cols - 1) / 2.0) * sp;
                }
            }
        }
        return o;
    }

    /** Takes these soldiers out of any march (another job, e.g. a surround, takes over). */
    void release(List<LifeTrait> ts) {
        for (March m : marches) {
            for (LifeTrait t : ts) {
                if (!m.members.remove(t)) continue;
                Brain b = t.brain();
                b.flight.newOrder();
                if (t.getNPC().isSpawned() && b.navigator().isNavigating()) b.navigator().cancelNavigation();
                b.setManualSprint(false);
                b.scriptEnd();
            }
        }
        marches.removeIf(m -> m.members.isEmpty());
    }

    int stopAll() {
        int n = marches.size();
        for (March m : new ArrayList<>(marches)) finish(m, false);
        marches.clear();
        if (task != null) { task.cancel(); task = null; }
        return n;
    }

    // ------------------------------------------------------------------ the march itself
    private void step() {
        long now = plugin.brains().now();
        for (Iterator<March> it = marches.iterator(); it.hasNext();) {
            March m = it.next();
            if (!advance(m, now)) { finish(m, true); it.remove(); }
        }
        if (marches.isEmpty() && task != null) { task.cancel(); task = null; }
    }

    private Vector slotVec(March m, Slot s) {
        double fx = Math.cos(m.heading), fz = Math.sin(m.heading);
        return new Vector(m.center.getX() + fx * s.fwd + (-fz) * s.right + s.jx, m.center.getY(), m.center.getZ() + fz * s.fwd + fx * s.right + s.jz);
    }

    private boolean advance(March m, long now) {
        m.going = false;
        List<LifeTrait> here0 = new ArrayList<>();
        for (Iterator<LifeTrait> it = m.members.iterator(); it.hasNext();) {
            LifeTrait t = it.next();
            if (t.getNPC().isSpawned()) here0.add(t);
            else if (!t.away()) { t.brain().scriptEnd(); it.remove(); }                    // fell in battle: leaves the column
        }
        m.here = here0;
        if (m.members.isEmpty()) return false;
        if (here0.isEmpty()) { m.arrivedAt = now; return true; }                           // nobody near them, the land isn't loaded: they march on when you're back
        if (m.arriving) {                                                                  // last point reached: keep going until EVERY soldier is there
            for (LifeTrait t : m.here) drive(m, t, now);
            boolean all = m.here.size() == m.members.size();
            for (LifeTrait t : m.here) {
                if (t.brain().combat().engaged()) continue;
                Vector sp = slotVec(m, m.slots.get(t.getNPC().getId()));
                Location here = t.getNPC().getEntity().getLocation();
                double ok = m.style.equals("scattered") ? 4.0 : m.style.equals("coordinated") ? 1.6 : 2.0;
                if (Math.hypot(here.getX() - sp.getX(), here.getZ() - sp.getZ()) > ok || (m.fly && t.brain().flight.worth(sp.toLocation(m.world)))) { all = false; break; }   // (right below the tower isn't there yet)
            }
            return !all && now - m.arrivedAt <= Math.max(20 * 120, m.fly ? m.legMax : 0);                                   // (gives up after 2 minutes; stuck ones get teleported before that)
        }
        Location wp = m.pts.get(m.idx);
        Vector toWp = new Vector(wp.getX() - m.center.getX(), 0, wp.getZ() - m.center.getZ());
        double dist = toWp.length();
        if (m.fly && !m.paused && now >= m.waitUntil) {                                     // elytra army
            if (dist < 2.5 && hasNext(m) && overhead(m, wp)) {                              // over a waypoint, more to come: on to the next one without landing
                m.idx = (m.idx + 1) % m.pts.size();
                wp = m.pts.get(m.idx);
                toWp = new Vector(wp.getX() - m.center.getX(), 0, wp.getZ() - m.center.getZ());
                dist = toWp.length();
            }
            double up = ElytraFlight.cfg("min-height-difference", 8);                       // close by, but up on a tower (or down from one)
            boolean level = up <= 0 || Math.abs(wp.getY() - m.center.getY()) < up || !ElytraFlight.footing(wp);
            if (!level || dist >= 2.5 && (dist >= ElytraFlight.cfg("min-distance", 40) || overhead(m, null))) {   // everyone flies to their own spot at that waypoint
                m.heading = Math.atan2(toWp.getZ(), toWp.getX());
                m.center = wp.toVector();
                m.arrivedAt = now;
                m.legMax = 20 * 60 + (long) (dist * 2);
                toWp = new Vector(0, 0, 0);
                dist = 0;
            }
        }
        double leg = dist;                                                                  // how far to the next point it goes to
        if (!m.fly && !m.paused && dist > 6) {
            if ((m.planFor != m.idx || now >= m.planAt || (m.way != null && m.wayAt >= m.way.size())) && Route.ready(now)) {
                m.way = Route.plan(m.world, m.center.getX(), m.center.getY(), m.center.getZ(), wp, Route.COLUMN);
                m.wayAt = 0; m.planFor = m.idx;
                m.planAt = now + (m.way == null ? 20 * 10 : 20 * 20);
            }
            while (m.way != null && m.wayAt < m.way.size() && flat(m.way.get(m.wayAt), m.center) < 0.8) m.wayAt++;
            if (m.way != null && m.wayAt < m.way.size()) {
                Vector next = m.way.get(m.wayAt);
                toWp = new Vector(next.getX() - m.center.getX(), 0, next.getZ() - m.center.getZ());
                leg = toWp.length();
            }
        } else if (!m.fly) m.way = null;
        if (now >= m.caveAt) {                                                              // under the ground, in a cave or the Nether? then there's no land to look at
            m.caveAt = now + 60;
            int deep = 0;
            for (LifeTrait t : m.here) if (Ground.underground(t.getNPC().getEntity().getLocation())) deep++;
            boolean cave = m.world.hasCeiling() || deep * 2 > m.here.size();
            if (m.cave && !cave) { double h = Ground.land(m.world, m.center.getX(), m.center.getZ()); if (!Double.isNaN(h)) m.center.setY(h); m.planAt = now; }
            m.cave = cave;
        }
        m.bound = wp;
        if (m.way != null) for (int i = m.wayAt; i < m.way.size(); i++) {
            Vector v = m.way.get(i);
            if (i + 1 < m.way.size() && Ground.wet(m.world, v.getX(), v.getZ(), (int) Math.floor(v.getY()))) continue;
            m.bound = new Location(m.world, v.getX(), v.getY(), v.getZ());
            break;
        }
        double lag = 0;
        for (LifeTrait t : m.here) {
            Slot s = m.slots.get(t.getNPC().getId());
            Vector sp = slotVec(m, s);
            Location here = t.getNPC().getEntity().getLocation();
            lag += Math.hypot(here.getX() - sp.getX(), here.getZ() - sp.getZ());
        }
        lag /= m.here.size();
        if (!m.paused && now >= m.waitUntil) {
            if (dist < 2.5) {
                double waitLag = m.style.equals("coordinated") ? 3.5 : m.style.equals("scattered") ? 12 : 6;
                long waitMax = m.style.equals("coordinated") ? 20 * 30 : m.style.equals("scattered") ? 20 * 6 : 20 * 20;
                if (m.fly) waitMax = m.legMax;
                if (lag < waitLag || now - m.arrivedAt > waitMax) {                       // waits for stragglers
                    m.idx++;
                    m.arrivedAt = now;
                    if (m.idx >= m.pts.size()) {
                        if (m.loop) m.idx = 0;
                        else { m.idx = m.pts.size() - 1; m.arriving = true; m.center = new Vector(wp.getX(), m.center.getY(), wp.getZ()); }
                    }
                    m.waitUntil = now + (m.style.equals("coordinated") ? 30 : m.style.equals("scattered") ? 0 : 20 + rng.nextInt(40));
                }
            } else {
                double step = m.speed * (m.sprintJump ? 1.62 : m.sprint ? 1.3 : 1.0) * 4.317 * 0.25;   // blocks per 5-tick update
                if (m.ride) step = m.sprint ? gallop(m) * 5 * 0.9 : (m.speed > 1 ? 1.9 : 1.1) * 4.317 * 0.25;   // horses: walk, trot or gallop
                double factor = switch (m.style) {                                         // the column slows for stragglers
                    case "coordinated" -> lag > 4.5 ? 0.0 : lag > 2.5 ? 0.5 : 1.0;           // tight: nobody gets ahead
                    case "scattered" -> lag > 16 ? 0.4 : 1.0;                                // everyone just gets there
                    default -> lag > 7 ? 0.0 : lag > 4 ? 0.5 : 1.0;
                };
                if (factor < 0.8 && m.over) factor = 0.8;                                   // never waits in the middle of a river or over a pit: on the other side
                double adv = Math.min(leg, step * factor);
                toWp.normalize();
                m.center.add(toWp.clone().multiply(adv));
                m.going = adv > step * 0.4;
                follow(m, wp);
                if (m.trail.isEmpty() || flat(m.trail.getLast(), m.center) >= 2) { m.trail.addLast(m.center.clone()); if (m.trail.size() > 150) m.trail.removeFirst(); }
            }
        }
        if (dist > 0.5) {
            double target = Math.atan2(toWp.getZ(), toWp.getX()), d = target - m.heading;
            while (d > Math.PI) d -= 2 * Math.PI;
            while (d < -Math.PI) d += 2 * Math.PI;
            m.heading += d * 0.2;                                                          // gentle turns, not instant ones
        }
        for (LifeTrait t : m.here) drive(m, t, now);
        return true;
    }

    /**
     * The middle of the column goes over the land: up and down hills, up a mountainside, down from a plateau. Over a river, or a pit or a
     * gorge with the land going on behind it, it stays up at its height - everyone gets across or goes round, nobody has to stand down there.
     */
    private static void follow(March m, Location wp) {
        double x = m.center.getX(), z = m.center.getZ(), y = m.center.getY();
        World w = m.world;
        m.over = false;
        Location g = Ground.standable(w, x, z, (int) Math.floor(y));
        if (m.cave) { if (g != null) m.center.setY(g.getY()); return; }
        double h = Ground.land(w, x, z);
        if (Double.isNaN(h)) { m.over = true; return; }                                     // water
        if (m.way != null && Math.abs(h - y) > 3.5) {                                       // (it goes a bit beside its way: right past the edge of something)
            Vector next = m.wayAt < m.way.size() ? m.way.get(m.wayAt) : null;
            if (next == null || Math.abs(h - next.getY()) > Math.abs(y - next.getY())) return;
        }
        if (h < y - 0.5 && m.way == null) {                                                 // it goes down: into a pit, with the land going on at this height behind it?
            double dx = wp.getX() - x, dz = wp.getZ() - z, d = Math.hypot(dx, dz);
            boolean deep = h < y - 5;
            for (double s = 2; s <= Math.min(34, d); s += 2) {
                double k = Ground.land(w, x + dx / d * s, z + dz / d * s);
                if (Double.isNaN(k)) continue;
                if (k < y - 5) deep = true;
                else if (deep && k >= y - 3) { m.over = true; return; }
            }
        }
        m.center.setY(h);
    }

    private static double flat(Vector a, Vector c) { return Math.hypot(a.getX() - c.getX(), a.getZ() - c.getZ()); }

    /** The way the column took, from where this one is: some twelve blocks further along it. Null = it isn't anywhere near it. */
    private static Location along(March m, Location here, double on) {
        Vector at = null;
        double bd = 16 * 16, gone = 0;
        boolean from = false;
        List<Vector> way = new ArrayList<>(m.trail);
        int k = -1;
        for (int i = 0; i < way.size(); i++) {
            Vector v = way.get(i);
            double dx = v.getX() - here.getX(), dz = v.getZ() - here.getZ(), dy = (v.getY() - here.getY()) * 2, d = dx * dx + dz * dz + dy * dy;
            if (d <= bd) { bd = d; k = i; }
        }
        if (k < 0) return null;
        for (int i = k; i < way.size(); i++) {
            if (i > k) gone += flat(way.get(i - 1), way.get(i));
            Vector v = way.get(i);
            if (Ground.wet(m.world, v.getX(), v.getZ(), (int) Math.floor(v.getY()))) continue;
            at = v;
            if (gone >= on) break;
        }
        if (at == null || flat(at, here.toVector()) < 2) return null;
        Location l = Ground.around(m.world, at.getX(), at.getZ(), at.getY(), 3);
        return l;
    }

    /** The next place in that direction with ground at about that height again - the other side of a river or a pit. Null = none that near. */
    private static Location across(World w, double x, double z, double y, Location wp, double max) {
        double dx = wp.getX() - x, dz = wp.getZ() - z, d = Math.hypot(dx, dz);
        for (double s = 2; s <= Math.min(max, d); s += 1.5) {
            Location l = Ground.standable(w, x + dx / d * s, z + dz / d * s, (int) Math.floor(y));
            if (l != null && Math.abs(l.getY() - y) <= 3 && !Ground.underground(l)) return l;
        }
        return null;
    }

    /** As fast as the slowest horse, in blocks per tick. */
    private static double gallop(March m) {
        double v = 1;
        for (LifeTrait t : m.here) if (t.brain().mount.riding()) v = Math.min(v, t.brain().mount.gallop());
        return v;
    }

    private static boolean hasNext(March m) { return !m.arriving && m.pts.size() > 1 && (m.loop || m.idx < m.pts.size() - 1); }

    /** Is (most of) an elytra army in the air - and, with a waypoint, over it? */
    private static boolean overhead(March m, Location wp) {
        int up = 0, there = 0;
        for (LifeTrait t : m.here) {
            if (!t.brain().flight.gliding()) continue;
            up++;
            Location l = t.getNPC().getEntity().getLocation();
            if (wp == null || Math.hypot(l.getX() - wp.getX(), l.getZ() - wp.getZ()) < 35) there++;
        }
        return up > 0 && there * 5 >= up * 3;                                               // 60% of the ones in the air
    }

    private void drive(March m, LifeTrait t, long now) {
        Slot s = m.slots.get(t.getNPC().getId());
        Entity e = t.getNPC().getEntity();
        Brain b = t.brain();
        if (b.combat().engaged()) return;                                                   // fighting comes first
        if (m.fly && b.flight.active()) {                                                   // in the air: just tell it where to go
            if (m.paused) { if (!b.flight.landing()) b.flight.land(); return; }
            Vector v = slotVec(m, s);
            Location to = new Location(m.world, v.getX(), v.getY(), v.getZ());
            if (hasNext(m)) b.flight.flyOver(to); else b.flight.flyTo(to, null);
            return;
        }
        b.bound(m.arriving ? null : m.bound);                                                // (if it has to swim, that's the way)
        if (b.escaping()) return;                                                           // climbing out of a hole comes first
        if (now >= s.jitterAt) {                                                           // nobody keeps a perfect formation
            s.jitterAt = now + (m.style.equals("coordinated") ? 200 + rng.nextInt(100) : m.style.equals("scattered") ? 60 + rng.nextInt(80) : 100 + rng.nextInt(100));
            s.jx = (rng.nextDouble() - 0.5) * s.loose;
            s.jz = (rng.nextDouble() - 0.5) * s.loose;
        }
        Vector sp = slotVec(m, s);
        Location here = e.getLocation();
        double d = Math.hypot(here.getX() - sp.getX(), here.getZ() - sp.getZ());
        Navigator nav = b.navigator();
        if (m.paused) { if (nav.isNavigating()) nav.cancelNavigation(); return; }
        if (now < s.holdUntil || now < s.setOff) return;
        if (m.fly) {
            Location to = new Location(m.world, sp.getX(), sp.getY(), sp.getZ());
            if (b.flight.waitsFor(to)) { if (nav.isNavigating()) nav.cancelNavigation(); b.setManualSprint(false); b.setTravelJump(false); s.stuck = 0; s.last = null; m.arrivedAt = now; return; }   // the world isn't loaded further on: waits for you
            if (b.flight.worth(to) && (hasNext(m) ? b.flight.flyOver(to) : b.flight.flyTo(to, null))) { s.stuck = 0; s.last = null; return; }
        }
        boolean ride = b.mount.riding(), sprint = m.sprint || d > (ride ? 11 : 9);
        b.setTravelJump((m.sprintJump && d > 1.5) || (sprint && d > 6 && s.jumpy));   // speed=sprintjump: everyone sprint-jumps the whole way
        if (!m.going && d < (ride ? 2.2 : m.style.equals("scattered") ? 2.2 : m.style.equals("coordinated") ? 0.9 : 1.2)) {   // (while the column moves it goes along at its pace, it doesn't stop and start)
            if (nav.isNavigating()) nav.cancelNavigation();
            b.setManualSprint(false);
            b.setTravelJump(false);
            s.stuck = 0;
            if (ride) {
                Location at = Ground.standable(m.world, sp.getX(), sp.getZ(), here.getBlockY());
                b.mount.park(at == null ? b.mount.horse().getLocation() : new Location(m.world, sp.getX(), at.getY(), sp.getZ()), (float) Math.toDegrees(Math.atan2(-Math.cos(m.heading), Math.sin(m.heading))));
                return;
            }
            if (now >= s.retargetAt) {                                                      // ease the body round to the marching direction
                s.retargetAt = now + 20;
                float want = (float) Math.toDegrees(Math.atan2(-Math.cos(m.heading), Math.sin(m.heading)));
                e.setRotation(here.getYaw() + HeadUtil.wrap(want - here.getYaw()) * 0.25f, here.getPitch());
            }
            return;
        }
        if (now - s.seenAt > 15 || s.mark == null || Math.hypot(s.mark.getX() - sp.getX(), s.mark.getZ() - sp.getZ()) - d > 2) { s.mark = here.toVector(); s.bestAt = now; }   // (starts afresh after a fight or a flight)
        s.seenAt = now;
        if (d > 10 && now - s.bestAt > 20 * 15) {                                           // on the move, but gets no closer: a cliff, lava, a river ...
            s.bestAt = now;
            if (catchUp(m, t, sp)) return;
        }
        if (d > 10 && !m.cave && under(here)) {                                            // got into a cave while the others are up on the land
            if (s.downAt == 0) s.downAt = now;
            else if (now - s.downAt > 20 * 8) { s.downAt = 0; if (catchUp(m, t, sp)) return; }
        } else s.downAt = 0;
        boolean along = m.going && d < 14;                                                  // in its place (or nearly): keeps up with it all the time
        if (along || now >= s.retargetAt || !nav.isNavigating()) {
            s.retargetAt = now + 8 + rng.nextInt(8);
            double hes = (m.style.equals("coordinated") || ride ? 0 : m.style.equals("scattered") ? 0.06 : 0.03) * (along ? 0.2 : 1);
            if (rng.nextDouble() < hes) { s.holdUntil = now + 10 + rng.nextInt(20); if (nav.isNavigating()) nav.cancelNavigation(); return; }   // a moment of hesitation
            Location goal = Ground.standable(m.world, sp.getX(), sp.getZ(), (int) Math.floor(m.center.getY()));   // at the height the column walks at: it may have dropped into a hole itself
            if (goal == null) goal = Ground.around(m.world, sp.getX(), sp.getZ(), m.center.getY(), 4);
            boolean pit = goal != null && goal.getY() < m.center.getY() - 4, wet = goal == null && Ground.wet(m.world, sp.getX(), sp.getZ(), (int) Math.floor(m.center.getY()));
            if (!m.arriving && (goal == null || pit) && (wet || !m.world.hasCeiling())) {   // its place is out on a river, down in a pit or inside a rock right now
                Location wp = m.pts.get(m.idx), far = wet ? across(m.world, sp.getX(), sp.getZ(), m.center.getY(), m.bound == null ? wp : m.bound, 40) : null;
                if (far != null) {
                    Location next = m.bound == null ? wp : m.bound;
                    if (Math.hypot(next.getX() - here.getX(), next.getZ() - here.getZ()) < Math.hypot(next.getX() - far.getX(), next.getZ() - far.getZ()) + 2 && !e.isInWater()) {   // it's past that already: waits there for the others
                        if (nav.isNavigating()) nav.cancelNavigation();
                        b.setTravelJump(false);
                        return;
                    }
                    goal = far;
                } else if (!wet) {                                                          // files in behind the middle of the column
                    double fx = Math.cos(m.heading), fz = Math.sin(m.heading), in = Math.min(0, s.fwd);
                    goal = Ground.around(m.world, m.center.getX() + fx * in, m.center.getZ() + fz * in, m.center.getY(), 3);
                    if (goal == null) goal = Ground.around(m.world, m.center.getX(), m.center.getZ(), m.center.getY(), 3);
                }
            }
            if (!m.arriving && d > (ride ? 20 : 16)) { Location on = along(m, here, 14); if (on != null) goal = on; }   // fell behind: the way the others went
            if (goal == null) goal = Ground.standable(m.world, sp.getX(), sp.getZ(), here.getBlockY());
            if (d > 60 && here.distance(goal == null ? here : goal) > 45) {                  // a long way on foot: in stretches
                Location leg = null;
                for (double on = 42 - s.stuck * 6; on >= 10 && leg == null; on -= 7) {       // (getting nowhere: a shorter one)
                    double x = here.getX() + (sp.getX() - here.getX()) * on / d, z = here.getZ() + (sp.getZ() - here.getZ()) * on / d;
                    leg = Ground.standable(m.world, x, z, here.getBlockY());
                    if (leg == null && !Ground.underground(here)) leg = Ground.surface(m.world, x, z);
                }
                if (leg != null) goal = leg;
            }
            if (goal == null) goal = new Location(m.world, sp.getX(), here.getY(), sp.getZ());
            else if (along && Math.hypot(goal.getX() - sp.getX(), goal.getZ() - sp.getZ()) < 1) { goal.setX(sp.getX()); goal.setZ(sp.getZ()); }                 // exactly there: it moves on smoothly, not from block to block
            nav.getLocalParameters().speedModifier((float) (m.speed * s.pace * (sprint ? 1.3 : 1.0)));
            nav.getLocalParameters().distanceMargin(0.8);
            nav.getLocalParameters().range((float) Math.max(30.0, d * 1.5));
            nav.setTarget(b.way(goal));
            b.setManualSprint(sprint);
            if (now >= s.checkAt) {                                                         // stuck handling
                s.checkAt = now + 40;
                Vector cur = here.toVector();
                if (s.last != null && s.last.distance(cur) < 0.3 && d > 3) {
                    s.stuck++;
                    if (s.stuck >= 2) b.hop();
                    if (s.stuck >= 6 && d > 6) { catchUp(m, t, sp); s.stuck = 0; }
                } else s.stuck = 0;
                s.last = cur;
            }
        }
    }

    /** Under the ground (a tree or a roof overhead doesn't count)? */
    private static boolean under(Location l) {
        if (l.getWorld().hasCeiling()) return false;
        double land = Ground.land(l.getWorld(), l.getX(), l.getZ());
        return !Double.isNaN(land) && l.getY() < land - 4;
    }

    /** Someone who can't get through is put back with the others (march-teleport-stragglers), never into the air or into a block. */
    private boolean catchUp(March m, LifeTrait t, Vector sp) {
        if (!plugin.getConfig().getBoolean("march-teleport-stragglers", true)) return false;
        Location safe = Ground.around(m.world, sp.getX(), sp.getZ(), m.center.getY(), 4);
        if (safe == null || (!m.cave && Ground.underground(safe))) safe = Ground.around(m.world, m.center.getX(), m.center.getZ(), m.center.getY(), 3);
        if (safe == null) safe = Ground.nearest(m.world, sp.getX(), sp.getZ(), (int) Math.floor(m.center.getY()));
        if (safe == null) return false;
        Location l = t.getNPC().getEntity().getLocation();
        t.brain().combat().log("MARCH: no way through at " + l.getBlockX() + "," + l.getBlockY() + "," + l.getBlockZ() + " - put back with the others at " + safe.getBlockX() + "," + safe.getBlockY() + "," + safe.getBlockZ());
        t.brain().mount.teleport(safe);
        return true;
    }

    private void finish(March m, boolean arrived) {
        for (LifeTrait t : m.members) {
            Brain b = t.brain();
            if (t.getNPC().isSpawned()) {
                Navigator nav = b.navigator();
                if (nav.isNavigating()) nav.cancelNavigation();
                b.setManualSprint(false);
                if (b.flight.active()) { if (!arrived) b.flight.land(); if (!m.keepHome) b.flight.settleWhenDown(); }   // stopped in mid-air: comes down, and that's home
                else if (!m.keepHome) t.setCenter(t.getNPC().getEntity().getLocation());      // the army settles here: this is home now
            }
            b.scriptEnd();
        }
        if (arrived && m.starter != null && !m.members.isEmpty()) {
            Player p = Bukkit.getPlayer(m.starter);
            int left = m.members.size() - m.here.size();
            if (p != null) LifeCommand.say(p, "The army has arrived (" + m.here.size() + " NPCs" + (left > 0 ? "; " + left + " stayed behind where the world isn't loaded" : "") + ").");
        }
    }
}
