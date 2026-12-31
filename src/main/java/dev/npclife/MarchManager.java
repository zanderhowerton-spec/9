package dev.npclife;

import net.citizensnpcs.api.ai.Navigator;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerTeleportEvent;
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
        double best;                                                                       // the closest it got to its place so far, and when
        long bestAt, seenAt = -100;
    }

    private static final class March {
        long legMax;                                                                       // elytra army: how long this leg may take
        boolean fly;                                                                       // everyone in it has an elytra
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

    // ------------------------------------------------------------------ /npcx army march
    void marchCommand(CommandSender s, String[] a, ArmyCommand army, LifeCommand lc) {
        if (a.length < 3) {
            LifeCommand.err(s, "/npcx army march <route | here | x y z> [loop] [style=coordinated|normal|scattered] [formation=" + String.join("|", FORMATIONS) + "|random] [spacing=2] [speed=walk|jog|sprint|sprintjump] [team=..] [all] [keephome]   |   march stop|pause|resume|status|formations");
            return;
        }
        String first = a[2].toLowerCase(Locale.ROOT);
        switch (first) {
            case "stop" -> { int n = stopAll(); LifeCommand.say(s, "Stopped " + n + " march(es). The army stands where it is."); return; }
            case "pause" -> { marches.forEach(m -> m.paused = true); LifeCommand.say(s, "Paused."); return; }
            case "formations", "styles" -> {
                LifeCommand.say(s, "Formations: <white>" + String.join(", ", FORMATIONS) + ", random</white>");
                LifeCommand.say(s, "Styles: <white>coordinated</white> (tight, in step, waits for everyone) | <white>normal</white> | <white>scattered</white> (everyone just gets there their own way, loosely)");
                return;
            }
            case "resume" -> { marches.forEach(m -> m.paused = false); LifeCommand.say(s, "Marching on."); return; }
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

        List<LifeTrait> members;
        if (opt.containsKey("team")) members = army.armyMembers(opt.get("team"));
        else if (all) members = army.armyMembers(null);
        else members = lc.targets(s);
        members = new ArrayList<>(members);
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
        plugin.surround().release(members);                                         // one job per NPC: leave any ring / retreat
        plugin.retreat().release(members);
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
                if (Math.hypot(here.getX() - sp.getX(), here.getZ() - sp.getZ()) > ok) { all = false; break; }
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
            if (dist >= 2.5 && (dist >= ElytraFlight.cfg("min-distance", 40) || overhead(m, null))) {   // everyone flies to their own spot at that waypoint
                m.heading = Math.atan2(toWp.getZ(), toWp.getX());
                m.center = wp.toVector();
                m.arrivedAt = now;
                m.legMax = 20 * 60 + (long) (dist * 2);
                toWp = new Vector(0, 0, 0);
                dist = 0;
            }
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
                double step = m.speed * (m.sprint ? 1.3 : 1.0) * 4.317 * 0.25;             // blocks per 5-tick update
                double factor = switch (m.style) {                                         // the column slows for stragglers
                    case "coordinated" -> lag > 4.5 ? 0.0 : lag > 2.5 ? 0.5 : 1.0;           // tight: nobody gets ahead
                    case "scattered" -> lag > 16 ? 0.4 : 1.0;                                // everyone just gets there
                    default -> lag > 7 ? 0.0 : lag > 4 ? 0.5 : 1.0;
                };
                double adv = Math.min(dist, step * factor);
                toWp.normalize();
                m.center.add(toWp.clone().multiply(adv));
                Location g = Ground.standable(m.world, m.center.getX(), m.center.getZ(), (int) Math.floor(m.center.getY()));
                if (g != null) m.center.setY(g.getY());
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
        if (now < s.holdUntil) return;
        if (m.fly) {
            Location to = new Location(m.world, sp.getX(), sp.getY(), sp.getZ());
            if (b.flight.waitsFor(to)) { if (nav.isNavigating()) nav.cancelNavigation(); b.setManualSprint(false); b.setTravelJump(false); s.stuck = 0; s.last = null; m.arrivedAt = now; return; }   // the world isn't loaded further on: waits for you
            if (b.flight.worth(to) && (hasNext(m) ? b.flight.flyOver(to) : b.flight.flyTo(to, null))) { s.stuck = 0; s.last = null; return; }
        }
        boolean sprint = m.sprint || d > 9;
        b.setTravelJump((m.sprintJump && d > 1.5) || (sprint && d > 6 && s.jumpy));   // speed=sprintjump: everyone sprint-jumps the whole way
        if (d < (m.style.equals("scattered") ? 2.2 : m.style.equals("coordinated") ? 0.9 : 1.2)) {
            if (nav.isNavigating()) nav.cancelNavigation();
            b.setManualSprint(false);
            b.setTravelJump(false);
            s.stuck = 0;
            if (now >= s.retargetAt) {                                                      // ease the body round to the marching direction
                s.retargetAt = now + 20;
                float want = (float) Math.toDegrees(Math.atan2(-Math.cos(m.heading), Math.sin(m.heading)));
                e.setRotation(here.getYaw() + HeadUtil.wrap(want - here.getYaw()) * 0.25f, here.getPitch());
            }
            return;
        }
        if (now - s.seenAt > 15 || d < s.best - 2) { s.best = d; s.bestAt = now; }          // (starts afresh after a fight or a flight)
        s.seenAt = now;
        if (d > 10 && now - s.bestAt > 20 * 15) {                                           // on the move, but gets no closer: a cliff, lava, a river ...
            s.bestAt = now;
            if (catchUp(m, t, sp)) return;
        }
        if (now >= s.retargetAt || !nav.isNavigating()) {
            s.retargetAt = now + 8 + rng.nextInt(8);
            double hes = m.style.equals("coordinated") ? 0 : m.style.equals("scattered") ? 0.06 : 0.03;
            if (rng.nextDouble() < hes) { s.holdUntil = now + 10 + rng.nextInt(20); return; }   // a moment of hesitation
            Location goal = Ground.standable(m.world, sp.getX(), sp.getZ(), here.getBlockY());
            if (d > 60) {                                                                   // a long way on foot: in stretches
                double f = 40 / d;
                Location leg = Ground.standable(m.world, here.getX() + (sp.getX() - here.getX()) * f, here.getZ() + (sp.getZ() - here.getZ()) * f, here.getBlockY());
                if (leg != null) goal = leg;
            }
            if (goal == null) goal = new Location(m.world, sp.getX(), here.getY(), sp.getZ());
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

    /** Someone who can't get through is put back with the others (march-teleport-stragglers), never into the air or into a block. */
    private boolean catchUp(March m, LifeTrait t, Vector sp) {
        if (!plugin.getConfig().getBoolean("march-teleport-stragglers", true)) return false;
        Location safe = Ground.nearest(m.world, sp.getX(), sp.getZ(), (int) Math.floor(m.center.getY()));
        if (safe == null) return false;
        t.getNPC().teleport(safe, PlayerTeleportEvent.TeleportCause.PLUGIN);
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
