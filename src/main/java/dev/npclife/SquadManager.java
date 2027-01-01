package dev.npclife;

import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * Elytra soldiers flying together: a squadron in formation round and round an area, a fly-by over your head, words in the sky, an
 * escort that flies at your wings (and keeps watch over you when you're on the ground), and a whole air show.
 */
final class SquadManager {
    private enum Kind { ROUND, FLYBY, ESCORT, SHOW, RAID }

    private static final class Squad {
        final Kind kind;
        final List<LifeTrait> members;
        final Map<Integer, ElytraFlight.Rail> rails = new HashMap<>();
        final Map<Integer, Location> from = new HashMap<>();                        // where they stood when it began
        final Map<Integer, Long> tryAt = new HashMap<>();
        final UUID starter;
        final World world;
        List<double[]> slots;
        boolean upright;                                                            // a standing picture (words): up instead of forward
        String shape, tint;
        Plane plane;
        Entity vip;                                                                 // an escort: whom they guard
        boolean aloft;
        final Wake wake = new Wake();                                               // ... and his track
        Location c;                                                                 // the middle of a round, or the spot they fly over
        double r, h, fast = 1.15, width, far;
        Vector way;                                                                 // the direction of a fly-by
        int passes = 1, stage;
        long began, since;
        int change;
        AirShow show;
        String prey, load;                                                          // an air raid: on whom, and what they drop
        boolean holes, after;                                                       // the TNT breaks blocks; they go down on them afterwards
        final Map<Integer, Long> dropAt = new HashMap<>();
        final Map<Integer, Integer> bombs = new HashMap<>();
        Squad(Kind kind, List<LifeTrait> members, UUID starter, World world) { this.kind = kind; this.members = members; this.starter = starter; this.world = world; }
    }

    /** The one they all follow: nobody sees him. Flies wide, even turns, and stays clear of the land for the whole width of the formation. */
    private static final class Plane {
        final Wake wake = new Wake();
        double x, y, z, yaw, vy, speed = 0.9;
        Plane(Vector at, double yaw) { x = at.getX(); y = at.getY(); z = at.getZ(); this.yaw = yaw; }

        void fly(World w, double tx, double tz, double low, double top, double width, double pace, long now) {
            speed += Math.max(-0.01, Math.min(0.012, pace - speed));
            double want = HeadUtil.wrap((float) (ElytraFlight.yawOf(tx - x, tz - z) - yaw)), max = Math.toDegrees(speed / Math.max(20, width * 0.42 + 9));
            yaw = HeadUtil.wrap((float) (yaw + ElytraFlight.clamp(want * 0.07, max)));
            double r = Math.toRadians(yaw), fx = -Math.sin(r), fz = Math.cos(r), need = low;
            for (double st = 0; st <= 64; st += 8) for (double s : new double[]{0, -width / 2, width / 2, -width / 4, width / 4}) {
                double h = SquadManager.top(w, x + fx * st - fz * s, z + fz * st + fx * s);
                if (!Double.isNaN(h)) need = Math.max(need, h + top);
            }
            vy += ElytraFlight.clamp(ElytraFlight.clamp((need - y) * 0.03, 0.38) - vy, 0.013);
            x += fx * speed; y += vy; z += fz * speed;
            wake.add(now, new Vector(x, y, z));
        }
    }

    static double top(World w, double x, double z) {
        int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
        return w.isChunkLoaded(bx >> 4, bz >> 4) ? w.getHighestBlockYAt(bx, bz, HeightMap.MOTION_BLOCKING) + 1 : Double.NaN;
    }

    private final NPCLifePlugin plugin;
    private final List<Squad> squads = new ArrayList<>();
    private final Random rng = new Random();
    private BukkitTask task;

    SquadManager(NPCLifePlugin plugin) { this.plugin = plugin; }

    private long now() { return plugin.brains().now(); }
    private double cfg(String k, double d) { return plugin.getConfig().getDouble("squadron." + k, d); }

    // ------------------------------------------------------------------ commands
    static final String FLYBY = "/npcx army flyby [v|arrow|line|diamond|heart|star|...] [text=GG] [from=front|behind|left|right] [height=18] [passes=1] [trail=team|red|rainbow|..] [spacing=3.2] [speed=1.15] [team=..|army=..|all]   |   flyby stop";
    static final String ESCORT = "/npcx army escort [me|<player>|<npcId>] [v|arrow|line|...] [trail=..] [team=..|army=..|all]   |   escort stop";

    /** The elytra soldiers meant by that command, or null (and it said why). */
    List<LifeTrait> flyers(CommandSender s, String[] a, Map<String, String> opt, ArmyCommand army) {
        List<LifeTrait> ts = army.orLed(s, a, opt);
        ts.removeIf(t -> !t.flyer() || !t.getNPC().isSpawned());
        if (ts.isEmpty()) { LifeCommand.err(s, "No elytra soldiers there. Make some: /npcx army type elytra team=<name>   or   /npcx army spawn 30 <team> type=elytra"); return null; }
        World w = s instanceof Player p ? p.getWorld() : ts.get(0).getNPC().getEntity().getWorld();
        ts.removeIf(t -> t.getNPC().getEntity().getWorld() != w);
        if (ts.isEmpty()) { LifeCommand.err(s, "They're in another world. Bring them over first: /npcx army tp here"); return null; }
        if (ElytraFlight.roofed(ts.get(0).getNPC().getEntity().getLocation())) { LifeCommand.err(s, "There's a roof over this whole world: too tight to fly in here."); return null; }
        return ts;
    }

    private static boolean stopWord(String s) { return List.of("stop", "off", "end", "land").contains(s.toLowerCase(Locale.ROOT)); }

    private boolean stopped(CommandSender s, String[] a, Map<String, String> opt, ArmyCommand army, Kind kind) {
        if (a.length < 3 || !stopWord(a[2])) return false;
        int n = stop(kind, army.picked(s, a, opt));
        LifeCommand.say(s, n > 0 ? "<white>" + n + "</white> soldier(s) break formation and land." : "Nobody is flying like that.");
        return true;
    }

    /** The shape among the words of a command, the usual one if there's none, or null if it's nonsense (and it said so). */
    private String shape(CommandSender s, String[] a, int from, String usual, String usage, List<String> also) {
        for (int i = from; i < a.length; i++) {
            if (a[i].contains("=") || a[i].equalsIgnoreCase("all") || a[i].equalsIgnoreCase("selected") || also.contains(a[i].toLowerCase(Locale.ROOT))) continue;
            String p = Shapes.parse(a[i]);
            if (p == null) { LifeCommand.err(s, "There's no formation '" + a[i] + "'. Use " + String.join(", ", Shapes.NAMES) + ". " + usage); return null; }
            return p;
        }
        return usual;
    }

    private static boolean badTrail(CommandSender s, String t) {
        if (t == null || List.of("team", "rainbow", "off", "none").contains(t.toLowerCase(Locale.ROOT)) || Paint.of(t) != null) return false;
        LifeCommand.err(s, "There's no colour '" + t + "'. Use team, rainbow, off or " + String.join(", ", Paint.names()) + ".");
        return true;
    }

    /** army flyby: in formation over your head (or past you), straight on, and back to where they were. */
    void flyby(CommandSender s, String[] a, ArmyCommand army) {
        Map<String, String> opt = ArmyCommand.options(a, 2);
        if (stopped(s, a, opt, army, Kind.FLYBY)) return;
        if (!(s instanceof Player p)) { LifeCommand.err(s, "Players only."); return; }
        for (String k : opt.keySet()) if (!List.of("text", "word", "from", "height", "passes", "times", "trail", "spacing", "speed", "distance", "team", "army").contains(k)) { LifeCommand.err(s, "Unknown setting '" + k + "'. " + FLYBY); return; }
        String text = opt.getOrDefault("text", opt.get("word")), shape = shape(s, a, 2, "v", FLYBY, List.of());
        if (shape == null || badTrail(s, opt.get("trail"))) return;
        if (text != null) { String bad = Shapes.cannot(text); if (bad != null || text.isBlank()) { LifeCommand.err(s, "They can only write letters, numbers and ! ? + - . # <" + (bad == null ? "" : " - not '" + bad + "'") + "  (_ for a space)."); return; } }
        List<LifeTrait> ts = flyers(s, a, opt, army);
        if (ts == null) return;
        double gap, h, speed, far;
        int passes;
        try {
            gap = Math.max(1.5, Math.min(12, Double.parseDouble(opt.getOrDefault("spacing", String.valueOf(text != null ? 2.6 : cfg("spacing", 3.2))))));
            h = Math.max(5, Math.min(150, Double.parseDouble(opt.getOrDefault("height", text != null ? "14" : "18"))));
            speed = Math.max(0.6, Math.min(1.7, Double.parseDouble(opt.getOrDefault("speed", "1.15"))));
            far = Math.max(40, Math.min(300, Double.parseDouble(opt.getOrDefault("distance", "130"))));
            passes = (int) Math.max(1, Math.min(20, Double.parseDouble(opt.getOrDefault("passes", opt.getOrDefault("times", "1")))));
        } catch (NumberFormatException ex) { LifeCommand.err(s, "height=, spacing=, speed=, distance= and passes= must be numbers."); return; }
        String from = opt.getOrDefault("from", text != null ? "left" : "front").toLowerCase(Locale.ROOT);
        float look = p.getLocation().getYaw();
        double yaw = switch (from) { case "behind", "back" -> look; case "left" -> look + 90; case "right" -> look - 90; case "front", "ahead" -> look + 180; default -> Double.NaN; };
        if (Double.isNaN(yaw)) { LifeCommand.err(s, "from= front, behind, left or right."); return; }
        if (text != null && !List.of("left", "right").contains(from)) { LifeCommand.err(s, "Words fly past you from the left or the right (from=left), or nobody could read them."); return; }
        Squad q = new Squad(Kind.FLYBY, ts, p.getUniqueId(), p.getWorld());
        q.shape = shape; q.tint = opt.get("trail"); q.h = h; q.passes = passes; q.fast = speed;
        q.slots = text != null ? Shapes.word(text, ts.size(), gap) : Shapes.of(shape, ts.size(), gap);
        q.upright = text != null;
        if (text != null && from.equals("right")) for (double[] m : q.slots) m[0] = -m[0];   // flying the other way the first letter goes ahead
        q.width = q.upright ? 4 : Shapes.width(q.slots);
        double r = Math.toRadians(yaw);
        q.way = new Vector(-Math.sin(r), 0, Math.cos(r));
        q.c = p.getLocation();
        if (text != null) {                                                         // not over your head but in front of you, where you can read it
            double l = Math.toRadians(look), size = Shapes.width(q.slots), d = Math.max(22, Math.min(70, size * 0.55 + 12));
            q.c.add(-Math.sin(l) * d, 0, Math.cos(l) * d);
            q.h += q.slots.stream().mapToDouble(m -> -m[1]).max().orElse(0);
        }
        q.far = reach(q.c, q.way, far);
        if (q.far < 40) { LifeCommand.err(s, "Not enough of the world is loaded round here for that (raise the server's simulation distance)."); return; }
        begin(q, army);
        LifeCommand.say(s, "<white>" + ts.size() + "</white> soldier(s) take off, form up out there and come " + (text != null ? "past you as <white>" + text.replace('_', ' ') + "</white> (from the " + from + ")" : "over from " + (from.equals("front") || from.equals("ahead") ? "the front" : from.equals("behind") ? "behind you" : "the " + from))
                + (passes > 1 ? ", " + passes + " times" : "") + "." + (text != null && ts.size() < Shapes.needs(text) ? " <yellow>It takes about " + Shapes.needs(text) + " soldiers to write that properly.</yellow>" : "") + " <gray>/npcx army flyby stop</gray>");
    }

    /** army fly &lt;shape&gt;: round and round an area in formation. */
    void round(CommandSender s, String[] a, String shape, ArmyCommand army) {
        Map<String, String> opt = ArmyCommand.options(a, 3);
        String usage = "/npcx army fly <" + String.join("|", Shapes.NAMES) + "> [radius=50] [height=28] [spacing=3.2] [trail=..] [team=..|army=..|all]   |   fly land";
        if (!(s instanceof Player p)) { LifeCommand.err(s, "Players only."); return; }
        for (String k : opt.keySet()) if (!List.of("radius", "height", "trail", "spacing", "speed", "team", "army").contains(k)) { LifeCommand.err(s, "Unknown setting '" + k + "'. " + usage); return; }
        if (badTrail(s, opt.get("trail"))) return;
        List<LifeTrait> ts = flyers(s, a, opt, army);
        if (ts == null) return;
        Squad q = new Squad(Kind.ROUND, ts, p.getUniqueId(), p.getWorld());
        try {
            double gap = Math.max(1.5, Math.min(12, Double.parseDouble(opt.getOrDefault("spacing", String.valueOf(cfg("spacing", 3.2))))));
            q.slots = Shapes.of(shape, ts.size(), gap);
            q.width = Shapes.width(q.slots);
            q.r = Math.max(Math.max(24, q.width * 0.75 + 14), Math.min(200, Double.parseDouble(opt.getOrDefault("radius", "50"))));
            q.h = Math.max(8, Math.min(150, Double.parseDouble(opt.getOrDefault("height", "28"))));
            q.fast = Math.max(0.6, Math.min(1.7, Double.parseDouble(opt.getOrDefault("speed", "1.0"))));
        } catch (NumberFormatException ex) { LifeCommand.err(s, "radius=, height=, spacing= and speed= must be numbers."); return; }
        q.shape = shape; q.tint = opt.get("trail"); q.c = p.getLocation();
        begin(q, army);
        LifeCommand.say(s, "<white>" + ts.size() + "</white> soldier(s) take off and fly round here in formation (<white>" + shape + "</white>, " + (int) q.r + " blocks out). <gray>/npcx army fly land</gray>");
    }

    /** army escort: bodyguards in the air. */
    void escort(CommandSender s, String[] a, ArmyCommand army) {
        Map<String, String> opt = ArmyCommand.options(a, 2);
        if (stopped(s, a, opt, army, Kind.ESCORT)) return;
        for (String k : opt.keySet()) if (!List.of("trail", "spacing", "height", "team", "army").contains(k)) { LifeCommand.err(s, "Unknown setting '" + k + "'. " + ESCORT); return; }
        if (badTrail(s, opt.get("trail"))) return;
        Entity vip = s instanceof Player p ? p : null;
        List<String> also = new ArrayList<>(List.of("me", "here"));
        if (a.length > 2 && !a[2].contains("=") && Shapes.parse(a[2]) == null && !List.of("me", "here", "all", "selected").contains(a[2].toLowerCase(Locale.ROOT))) {
            vip = Bukkit.getPlayerExact(a[2]);
            if (vip == null) try {
                net.citizensnpcs.api.npc.NPC n = net.citizensnpcs.api.CitizensAPI.getNPCRegistry().getById(Integer.parseInt(a[2]));
                if (n != null && n.isSpawned()) vip = n.getEntity();
            } catch (NumberFormatException ex) { /* said below */ }
            if (vip == null) { LifeCommand.err(s, "No player (or NPC number) '" + a[2] + "' is here. " + ESCORT); return; }
            also.add(a[2].toLowerCase(Locale.ROOT));
        }
        if (vip == null) { LifeCommand.err(s, "Whom? " + ESCORT); return; }
        String shape = shape(s, a, 2, "v", ESCORT, also);
        if (shape == null) return;
        List<LifeTrait> ts = flyers(s, a, opt, army);
        if (ts == null) return;
        final Entity who = vip;
        ts.removeIf(t -> t.getNPC().getEntity() == who || t.getNPC().getEntity().getWorld() != who.getWorld());
        if (ts.isEmpty()) { LifeCommand.err(s, "They're in another world. Bring them over first: /npcx army tp here"); return; }
        Squad q = new Squad(Kind.ESCORT, ts, s instanceof Player p ? p.getUniqueId() : null, vip.getWorld());
        try {
            q.h = Math.max(6, Math.min(80, Double.parseDouble(opt.getOrDefault("height", "11"))));
            q.slots = Shapes.of(shape, ts.size() + 1, Math.max(2, Math.min(12, Double.parseDouble(opt.getOrDefault("spacing", "3.6")))));
        } catch (NumberFormatException ex) { LifeCommand.err(s, "spacing= and height= must be numbers."); return; }
        double front = q.slots.get(0)[1];
        q.slots.remove(0);                                                          // that's his own place
        for (double[] m : q.slots) m[1] = Math.min(m[1] - front, 0) - 1.5;
        q.shape = shape; q.tint = opt.get("trail"); q.vip = vip;
        begin(q, army);
        LifeCommand.say(s, "<white>" + ts.size() + "</white> soldier(s) escort <white>" + org.bukkit.ChatColor.stripColor(vip.getName()) + "</white>: round and round overhead, and at " + (vip == s ? "your" : "his") + " wings (<white>" + shape + "</white>) when "
                + (vip == s ? "you fly" : "he flies") + ". Whoever attacks " + (vip == s ? "you" : "him") + " gets them down on his head. <gray>/npcx army escort stop</gray>");
    }

    /** army airshow. */
    void airshow(CommandSender s, String[] a, ArmyCommand army) {
        Map<String, String> opt = ArmyCommand.options(a, 2);
        if (stopped(s, a, opt, army, Kind.SHOW)) return;
        if (!(s instanceof Player p)) { LifeCommand.err(s, "Players only."); return; }
        for (String k : opt.keySet()) if (!List.of("trail", "height", "distance", "team", "army").contains(k)) { LifeCommand.err(s, "Unknown setting '" + k + "'. " + AirShow.USAGE); return; }
        if (!"show".equalsIgnoreCase(opt.get("trail")) && badTrail(s, opt.get("trail"))) return;   // (show = the colours that go with each figure)
        List<String> figures = new ArrayList<>();
        for (int i = 2; i < a.length; i++) {
            if (a[i].contains("=") || List.of("all", "selected", "start").contains(a[i].toLowerCase(Locale.ROOT))) continue;
            if (!AirShow.FIGURES.contains(a[i].toLowerCase(Locale.ROOT))) { LifeCommand.err(s, "There's no figure '" + a[i] + "'. Use " + String.join(", ", AirShow.FIGURES) + " - or none, for the whole show."); return; }
            figures.add(a[i].toLowerCase(Locale.ROOT));
        }
        List<LifeTrait> ts = flyers(s, a, opt, army);
        if (ts == null) return;
        Squad q = new Squad(Kind.SHOW, ts, p.getUniqueId(), p.getWorld());
        q.shape = "v"; q.tint = opt.getOrDefault("trail", "show");
        try {
            double d = Math.max(20, Math.min(120, Double.parseDouble(opt.getOrDefault("distance", "42")))), r = Math.toRadians(p.getLocation().getYaw());
            q.h = Math.max(14, Math.min(120, Double.parseDouble(opt.getOrDefault("height", "26"))));
            q.way = new Vector(-Math.sin(r), 0, Math.cos(r));
            q.c = p.getLocation().add(q.way.clone().multiply(d));
        } catch (NumberFormatException ex) { LifeCommand.err(s, "height= and distance= must be numbers."); return; }
        q.show = new AirShow(q.c, q.way, q.h, ts.size(), figures);
        begin(q, army);
        LifeCommand.say(s, "<white>" + ts.size() + "</white> soldier(s) give an air show right in front of you, about <white>" + q.show.seconds() + "</white> seconds" + (ts.size() < 8 ? " <gray>(it looks best with 12 to 40 of them)</gray>" : "") + ". <gray>/npcx army airshow stop</gray>");
    }

    static final List<String> LOADS = List.of("tnt", "wind", "potions", "arrows", "fireworks");
    private static final String RAID = "/npcx army airraid <enemyTeam|enemyArmy|player> [with=tnt|wind|potions|arrows|fireworks] [runs=2] [height=18] [blocks=no] [then=home|attack] [trail=..] [team=..|army=..|all]   |   airraid stop";

    /** army airraid: in formation over the enemy, dropping things on them. */
    void airraid(CommandSender s, String[] a, ArmyCommand army) {
        Map<String, String> opt = ArmyCommand.options(a, 2);
        if (stopped(s, a, opt, army, Kind.RAID)) return;
        for (String k : opt.keySet()) if (!List.of("with", "load", "runs", "height", "blocks", "then", "trail", "team", "army").contains(k)) { LifeCommand.err(s, "Unknown setting '" + k + "'. " + RAID); return; }
        if (a.length < 3 || a[2].contains("=")) { LifeCommand.err(s, RAID); return; }
        if (badTrail(s, opt.get("trail"))) return;
        String load = opt.getOrDefault("with", opt.getOrDefault("load", "tnt")).toLowerCase(Locale.ROOT);
        load = switch (load) { case "bombs", "bomb" -> "tnt"; case "potion", "harming", "splash" -> "potions"; case "arrow", "bow" -> "arrows"; case "windcharge", "windcharges", "wind_charge" -> "wind"; case "firework", "rockets" -> "fireworks"; default -> load; };
        if (!LOADS.contains(load)) { LifeCommand.err(s, "with= " + String.join(", ", LOADS) + "."); return; }
        List<LifeTrait> ts = flyers(s, a, opt, army);
        if (ts == null) return;
        List<Entity> prey = plugin.brains().group(a[2]);
        for (LifeTrait t : ts) prey.remove(t.getNPC().getEntity());
        World w = ts.get(0).getNPC().getEntity().getWorld();
        prey.removeIf(e -> e.getWorld() != w);
        if (prey.isEmpty()) { LifeCommand.err(s, "No team, army or player called '" + a[2] + "' is here right now."); return; }
        Squad q = new Squad(Kind.RAID, ts, s instanceof Player p ? p.getUniqueId() : null, w);
        try {
            q.passes = (int) Math.max(1, Math.min(20, Double.parseDouble(opt.getOrDefault("runs", "2"))));
            q.h = Math.max(9, Math.min(80, Double.parseDouble(opt.getOrDefault("height", "18"))));
        } catch (NumberFormatException ex) { LifeCommand.err(s, "runs= and height= must be numbers."); return; }
        q.prey = a[2].toLowerCase(Locale.ROOT); q.load = load; q.tint = opt.get("trail"); q.shape = "line";
        q.holes = List.of("yes", "true", "on").contains(opt.getOrDefault("blocks", "no").toLowerCase(Locale.ROOT));
        q.after = opt.getOrDefault("then", "home").equalsIgnoreCase("attack");
        q.slots = ts.size() <= 6 ? Shapes.of("line", ts.size(), 4.5) : Shapes.of("arrow", ts.size(), 4.5);
        q.width = Shapes.width(q.slots);
        q.fast = 1.1;
        q.c = prey.get(0).getLocation();
        centre(q);
        begin(q, army);
        LifeCommand.say(s, "<white>" + ts.size() + "</white> soldier(s) take off for an air raid on <white>" + a[2] + "</white> (" + load + ", " + q.passes + " run" + (q.passes == 1 ? "" : "s") + (load.equals("tnt") ? q.holes ? ", <red>breaks blocks</red>" : ", no block damage" : "") + "). <gray>/npcx army airraid stop</gray>");
    }

    /** Where they are right now. False = nobody is left. */
    private boolean centre(Squad q) {
        List<Entity> all = plugin.brains().group(q.prey);
        for (LifeTrait t : q.members) if (t.getNPC().isSpawned()) all.remove(t.getNPC().getEntity());
        all.removeIf(e -> e.getWorld() != q.world);
        if (all.isEmpty()) return false;
        all.sort(Comparator.comparingDouble(e -> Mount.flat(e.getLocation(), q.c)));
        Location first = all.get(0).getLocation();
        all.removeIf(e -> Mount.flat(e.getLocation(), first) > 45);
        q.c = LineupManager.middle(all, q.world);
        return true;
    }

    private boolean raid(Squad q, long now) {
        Plane p = q.plane;
        double in = ride(q, now);
        if (now % 10 == 0 && !centre(q)) { said(q, "Nobody is left down there - the air raid is over."); return true; }
        double dx = q.c.getX() - p.x, dz = q.c.getZ() - p.z;
        if (q.stage == 0) {                                                          // off the ground and into formation, on the way out to a good run-up
            if (q.way == null) { double d = Math.hypot(dx, dz), k = d < 8 ? rng.nextDouble() * 6.28 : Math.atan2(dz, dx); q.way = new Vector(Math.cos(k), 0, Math.sin(k)); }
            double want = Math.max(62, q.width * 0.5 + 50), have = -((p.x - q.c.getX()) * q.way.getX() + (p.z - q.c.getZ()) * q.way.getZ());
            if (have < want) p.fly(q.world, p.x - q.way.getX() * 40, p.z - q.way.getZ() * 40, q.c.getY() + q.h + 4, 7, q.width, 0.75, now);
            else circle(q, q.c.clone().subtract(q.way.clone().multiply(want + 30)), Math.max(20, q.width * 0.42 + 9), now, 0.8);
            if (have >= want && (in > 0.8 || now - q.since > 20 * 16)) { q.stage = 1; q.since = now; }
            return false;
        }
        double along = (p.x - q.c.getX()) * q.way.getX() + (p.z - q.c.getZ()) * q.way.getZ(), ahead = along + Math.max(30, q.width * 0.4);
        boolean turned = Math.abs(HeadUtil.wrap((float) (ElytraFlight.yawOf(q.way.getX(), q.way.getZ()) - p.yaw))) < 60;
        p.fly(q.world, q.c.getX() + q.way.getX() * ahead, q.c.getZ() + q.way.getZ() * ahead, q.c.getY() + q.h, 8, q.width, turned ? q.fast : 0.9, now);
        if (turned && along > -60 && along < 35) for (LifeTrait t : q.members) drop(q, t, now);
        if ((turned && along > 48) || now - q.since > 20 * 50) {
            if (--q.passes <= 0) {
                if (q.after) { List<LifeTrait> go = new ArrayList<>(q.members); q.members.clear(); for (LifeTrait t : go) { free(t, false); charge(t, q.prey); } }
                return true;
            }
            q.way = q.way.clone().multiply(-1);
            q.since = now;
            q.bombs.clear();
        }
        return false;
    }

    private void charge(LifeTrait t, String prey) {
        if (!t.getNPC().isSpawned()) return;
        List<Entity> es = plugin.brains().group(prey);
        Location at = t.getNPC().getEntity().getLocation();
        es.removeIf(e -> e.getWorld() != at.getWorld());
        es.sort(Comparator.comparingDouble(e -> e.getLocation().distanceSquared(at)));
        if (es.isEmpty()) { t.brain().flight.newOrder(); return; }
        if (!t.combatOn()) t.setCombatMode("on");
        t.brain().combat().chargeAt(es.get(rng.nextInt(Math.min(4, es.size()))));
    }

    private void said(Squad q, String line) { Player p = q.starter == null ? null : Bukkit.getPlayer(q.starter); if (p != null) LifeCommand.say(p, line); }

    /** Lets something go when it would come down right about where one of them is (or will be). */
    private void drop(Squad q, LifeTrait t, long now) {
        int id = t.getNPC().getId();
        if (!t.getNPC().isSpawned() || !(t.getNPC().getEntity() instanceof Player p) || !t.brain().flight.gliding() || now < q.dropAt.getOrDefault(id, 0L)) return;
        int left = q.bombs.getOrDefault(id, q.load.equals("arrows") ? 5 : q.load.equals("tnt") ? 2 : 3);
        if (left <= 0) return;
        q.dropAt.put(id, now + 2);
        Location at = p.getLocation();
        ElytraFlight f = t.brain().flight;
        Vector v = Combat.dirOf((float) f.yaw, 0).multiply(f.speed * 0.9);
        double g = q.load.equals("tnt") ? 0.04 : q.load.equals("potions") ? 0.05 : 0, h = Math.max(4, at.getY() - q.c.getY()), fall = 0, y = 0, vy = g > 0 ? 0 : -0.9, fx = 0, sp = 1;
        while (y > -h && fall < 120) { vy = (vy - g) * (g > 0 ? 0.98 : 1); y += vy; fx += sp; sp *= g > 0 ? 0.98 : 1; fall++; }
        Location hit = at.clone().add(v.getX() * fx, -h, v.getZ() * fx);
        Entity under = null;
        double bd = q.load.equals("arrows") ? 30 : 6.5;
        for (Entity e : plugin.brains().group(q.prey)) {
            if (e.getWorld() != q.world) continue;
            double d = Mount.flat(e.getLocation(), q.load.equals("arrows") ? at : hit);
            if (d < bd) { bd = d; under = e; }
        }
        if (under == null) return;
        q.bombs.put(id, left - 1);
        q.dropAt.put(id, now + (q.load.equals("arrows") ? 7 : 6) + rng.nextInt(7));
        Location from = at.clone().add(0, -0.4, 0);
        p.swingMainHand();
        switch (q.load) {
            case "tnt" -> {
                final int fuse = (int) fall + 2 + rng.nextInt(5);
                q.world.spawn(from, org.bukkit.entity.TNTPrimed.class, x -> { x.setVelocity(v.clone().add(new Vector(rng.nextGaussian() * 0.03, 0, rng.nextGaussian() * 0.03))); x.setFuseTicks(fuse); x.setSource(p); x.setYield(3.2f); x.setIsIncendiary(false); x.setPersistent(false); if (!q.holes) mark(x); });
                q.world.playSound(from, "entity.tnt.primed", SoundCategory.BLOCKS, 1.5f, 1f);
            }
            case "wind" -> { p.launchProjectile(org.bukkit.entity.WindCharge.class, v.clone().setY(-0.9)); q.world.playSound(from, "entity.wind_charge.throw", SoundCategory.PLAYERS, 1f, 1f); }
            case "potions" -> {
                org.bukkit.entity.ThrownPotion tp = p.launchProjectile(org.bukkit.entity.ThrownPotion.class, v.clone());
                org.bukkit.inventory.ItemStack it = new org.bukkit.inventory.ItemStack(org.bukkit.Material.SPLASH_POTION);
                org.bukkit.inventory.meta.PotionMeta m = (org.bukkit.inventory.meta.PotionMeta) it.getItemMeta();
                m.setBasePotionType(rng.nextDouble() < 0.7 ? org.bukkit.potion.PotionType.STRONG_HARMING : rng.nextBoolean() ? org.bukkit.potion.PotionType.POISON : org.bukkit.potion.PotionType.SLOWNESS);
                it.setItemMeta(m);
                tp.setItem(it);
                mark(tp);
                q.world.playSound(from, "entity.splash_potion.throw", SoundCategory.PLAYERS, 0.8f, 0.5f);
            }
            case "arrows" -> {
                Vector to = under.getLocation().toVector().add(new Vector(0, 1, 0)), dir = Ballistics.solve(p.getEyeLocation().toVector(), to, 2.6, 0.05, 0.99);
                if (dir == null) return;
                org.bukkit.entity.Arrow ar = p.launchProjectile(org.bukkit.entity.Arrow.class, dir.add(new Vector(rng.nextGaussian() * 0.02, rng.nextGaussian() * 0.02, rng.nextGaussian() * 0.02)).multiply(2.6));
                ar.setPickupStatus(org.bukkit.entity.AbstractArrow.PickupStatus.DISALLOWED);
                q.world.playSound(from, "entity.arrow.shoot", SoundCategory.PLAYERS, 1f, 1f);
            }
            default -> Fireworks.burst(hit.clone().add(0, Math.min(h * 0.45, 9), 0), q.members.isEmpty() ? null : plugin.teams().paint(t.team() != null ? t.team() : t.armyName()).color, 6 + rng.nextInt(8));
        }
    }

    private static void mark(Entity e) { e.getPersistentDataContainer().set(new org.bukkit.NamespacedKey(NPCLifePlugin.get(), "raid"), org.bukkit.persistence.PersistentDataType.BYTE, (byte) 1); }
    static boolean bomb(Entity e) { return e != null && e.getPersistentDataContainer().has(new org.bukkit.NamespacedKey(NPCLifePlugin.get(), "raid"), org.bukkit.persistence.PersistentDataType.BYTE); }

    /** How far the world is really running in that direction and the opposite one, up to max. */
    private static double reach(Location c, Vector way, double max) {
        double far = 0;
        for (double d = 16; d <= max + 15; d += 8) {
            for (int sgn : new int[]{1, -1}) {
                int cx = (int) Math.floor(c.getX() + way.getX() * d * sgn) >> 4, cz = (int) Math.floor(c.getZ() + way.getZ() * d * sgn) >> 4;
                if (!c.getWorld().isChunkLoaded(cx, cz) || c.getWorld().getChunkAt(cx, cz).getLoadLevel() != org.bukkit.Chunk.LoadLevel.ENTITY_TICKING) return far;
            }
            far = Math.min(max, d - 14);
        }
        return far;
    }

    // ------------------------------------------------------------------ beginning and end
    private void begin(Squad q, ArmyCommand army) {
        plugin.release(q.members, null);
        long now = now();
        q.began = q.since = now;
        // the leader of the army flies in front, the best ones right behind him
        q.members.sort(Comparator.comparingDouble(t -> (leads(t) ? -10 : 0) - t.skill()));
        for (LifeTrait t : q.members) {
            q.from.put(t.getNPC().getId(), t.getNPC().getEntity().getLocation());
            Brain b = t.brain();
            b.combat().suppressed = true;
            b.eatManaged = true;
            b.scriptBegin();
        }
        if (q.kind != Kind.ESCORT && q.kind != Kind.SHOW) {
            Location m = q.c;
            if (q.kind != Kind.ROUND) m = LineupManager.middle(new ArrayList<>(q.members.stream().map(t -> t.getNPC().getEntity()).toList()), q.world);   // it starts right above them
            q.r = q.kind == Kind.FLYBY ? (rng.nextBoolean() ? 1 : -1) : q.r;             // ... and goes out on that side
            double over = top(q.world, m.getX(), m.getZ()), base = Math.max(q.c.getY(), Double.isNaN(over) ? q.c.getY() : over);
            q.plane = new Plane(new Vector(m.getX(), base + q.h, m.getZ()), q.way != null ? ElytraFlight.yawOf(-q.way.getX(), -q.way.getZ()) : rng.nextDouble() * 360);
            rails(q);
        }
        squads.add(q);
        if (task == null) task = Bukkit.getScheduler().runTaskTimer(plugin, this::step, 1L, 1L);
    }

    /** Everyone's place behind the one they follow. */
    private void rails(Squad q) {
        q.rails.clear();
        double most = q.slots.stream().mapToDouble(m -> m[0]).max().orElse(0);
        for (int i = 0; i < q.members.size(); i++) {
            double[] m = q.slots.get(Math.min(i, q.slots.size() - 1));
            q.rails.put(q.members.get(i).getNPC().getId(), q.upright ? Wake.slot(q.plane.wake, 7 + most - m[0], 0, m[1]) : Wake.slot(q.plane.wake, 7 - m[1] + front(q.slots), m[0], 0));
        }
    }

    private static double front(List<double[]> slots) { double m = 0; for (double[] p : slots) m = Math.max(m, p[1]); return m; }
    private boolean leads(LifeTrait t) { return t.getNPC().isSpawned() && plugin.teams().leaders().containsValue(t.getNPC().getEntity().getUniqueId()); }

    private void free(LifeTrait t, boolean down) {
        Brain b = t.brain();
        b.combat().suppressed = false;
        b.eatManaged = false;
        b.flight.tint = null;
        b.flight.quiet = false;
        if (down) b.flight.newOrder();
        b.stopLook();
        b.scriptEnd();
    }

    boolean has(LifeTrait t) { for (Squad q : squads) if (q.members.contains(t)) return true; return false; }

    void release(List<LifeTrait> ts) {
        for (Squad q : squads) for (LifeTrait t : ts) if (q.members.remove(t)) free(t, true);
        squads.removeIf(q -> q.members.isEmpty());
        idle();
    }

    int stop(Kind kind, List<LifeTrait> who) {
        int n = 0;
        for (Squad q : squads) {
            if (kind != null && q.kind != kind) continue;
            for (LifeTrait t : new ArrayList<>(q.members)) if (who == null || who.contains(t)) { q.members.remove(t); home(q, t); n++; }
        }
        squads.removeIf(q -> q.members.isEmpty());
        idle();
        return n;
    }

    void stopAll() {
        for (Squad q : squads) for (LifeTrait t : q.members) free(t, true);
        squads.clear();
        idle();
    }

    private void idle() { if (squads.isEmpty() && task != null) { task.cancel(); task = null; } }

    /** Done: back to where it stood. */
    private void home(Squad q, LifeTrait t) {
        Location l = q.from.get(t.getNPC().getId());
        boolean up = t.getNPC().isSpawned() && t.brain().flight.active();
        free(t, !up);
        if (!up) return;
        if (l != null && l.getWorld() == t.getNPC().getEntity().getWorld() && Mount.flat(l, t.getNPC().getEntity().getLocation()) < 260) t.brain().flight.order(l); else t.brain().flight.newOrder();
    }

    /** The end of an air show: they land in a line in front of whoever asked for it, and bow. */
    private boolean bow(Squad q) {
        Player p = q.starter == null ? null : Bukkit.getPlayer(q.starter);
        if (p == null || p.getWorld() != q.world || q.members.isEmpty()) return false;
        List<LifeTrait> ts = new ArrayList<>(q.members);
        for (LifeTrait t : ts) { t.brain().flight.tint = null; t.brain().flight.quiet = false; }
        q.members.clear();
        Vector to = p.getLocation().getDirection().setY(0);
        if (to.lengthSquared() < 0.01) to = q.way.clone();
        Location front = Ground.nearest(q.world, p.getLocation().getX() + to.normalize().getX() * 9, p.getLocation().getZ() + to.getZ() * 9, p.getLocation().getBlockY());
        if (front == null) { for (LifeTrait t : ts) free(t, true); return true; }
        for (LifeTrait t : ts) free(t, false);
        plugin.lineup().form(q.starter, ts, front, (float) ElytraFlight.yawOf(-to.getX(), -to.getZ()), Math.min(20, Math.max(5, ts.size())), 1.6, null, () -> {
            for (LifeTrait t : ts) if (t.getNPC().isSpawned()) NPCLifePlugin.later(8 + rng.nextInt(5), () -> t.brain().duck(26));
            for (LifeTrait t : ts) if (t.getNPC().isSpawned() && rng.nextDouble() < 0.4) NPCLifePlugin.later(50 + rng.nextInt(40), () -> { if (t.getNPC().isSpawned() && t.getNPC().getEntity() instanceof Player f) Fireworks.from(f, null); });
        });
        return true;
    }

    // ------------------------------------------------------------------ every tick
    private void step() {
        long now = now();
        for (Squad q : new ArrayList<>(squads)) {
            boolean done;
            try { done = run(q, now); }
            catch (RuntimeException ex) { plugin.getLogger().log(java.util.logging.Level.WARNING, "Formation flight", ex); done = true; }
            if (done) { if (q.kind != Kind.SHOW || !bow(q)) for (LifeTrait t : q.members) home(q, t); q.members.clear(); }
            if (q.members.isEmpty()) squads.remove(q);
        }
        idle();
    }

    /** Everyone to his place in the air. Returns the share of them that is in it. */
    private double ride(Squad q, long now) {
        int in = 0, all = 0;
        for (Iterator<LifeTrait> it = q.members.iterator(); it.hasNext();) {
            LifeTrait t = it.next();
            int id = t.getNPC().getId();
            if (!t.getNPC().isSpawned()) { if (!t.away()) { free(t, false); it.remove(); } continue; }
            if (!t.flyer() || t.getNPC().getEntity().getWorld() != q.world) { free(t, true); it.remove(); continue; }
            ElytraFlight f = t.brain().flight;
            if (q.tint != null) f.tint = q.show != null && q.tint.equals("show") ? q.show.tint(q.members.indexOf(t), now) : color(q.tint, t, now);
            all++;
            ElytraFlight.Rail r = q.rails.get(id);
            if (r == null) continue;
            if (f.inPlace()) in++;
            if ((f.riding() || f.waiting()) && f.on(r)) continue;
            if (f.active() || now >= q.tryAt.getOrDefault(id, 0L)) { q.tryAt.put(id, now + 20 + rng.nextInt(20)); f.ride(r); }
        }
        return all == 0 ? 0 : (double) in / all;
    }

    private Color color(String tint, LifeTrait t, long now) {
        String k = tint.toLowerCase(Locale.ROOT);
        if (k.equals("team")) return plugin.teams().paint(t.team() != null ? t.team() : t.armyName()).color;
        if (k.equals("rainbow")) return Color.fromRGB(java.awt.Color.HSBtoRGB((float) ((now * 2 + t.getNPC().getId() * 17L) % 360) / 360f, 0.85f, 1f) & 0xFFFFFF);
        Paint p = Paint.of(k);
        return p == null ? null : p.color;
    }

    private boolean run(Squad q, long now) {
        return switch (q.kind) {
            case ROUND -> { circle(q, q.c, q.r, now, q.fast); ride(q, now); yield false; }
            case FLYBY -> over(q, now);
            case RAID -> raid(q, now);
            case ESCORT -> guard(q, now);
            case SHOW -> { q.rails.clear(); for (int i = 0; i < q.members.size(); i++) q.rails.put(q.members.get(i).getNPC().getId(), q.show.rail(q.members.get(i).getNPC().getId(), i)); double in = ride(q, now); yield q.show.tick(now, in, q.world); }
        };
    }

    private void circle(Squad q, Location c, double r, long now, double pace) {
        Plane p = q.plane;
        double a = Math.atan2(p.z - c.getZ(), p.x - c.getX()) + Math.min(1.0, 34 / r);
        p.fly(q.world, c.getX() + Math.cos(a) * r, c.getZ() + Math.sin(a) * r, q.c.getY() + q.h, 7, q.width, pace, now);
    }

    /** Out on one side, falling in on the way; round; and back in along the line that leads over your head. Another pass comes back the other way. */
    private boolean over(Squad q, long now) {
        Plane p = q.plane;
        double in = ride(q, now), wx = q.way.getX(), wz = q.way.getZ(), turn = Math.max(20, q.width * 0.42 + 9) * 2;
        double along = (p.x - q.c.getX()) * wx + (p.z - q.c.getZ()) * wz;             // how far past you (negative: still to come)
        if (q.stage == 0) {                                                          // on the way out
            double to = -q.far - 30;
            p.fly(q.world, q.c.getX() + wx * to - wz * turn * q.r, q.c.getZ() + wz * to + wx * turn * q.r, q.c.getY() + q.h, 7, q.width, in > 0.9 ? 1.0 : 0.72, now);
            if (along < -q.far + 12 || now - q.since > 20 * 40) { q.stage = 1; q.since = now; }
            return false;
        }
        double ahead = along + Math.max(30, q.width * 0.4);
        boolean turned = Math.abs(HeadUtil.wrap((float) (ElytraFlight.yawOf(wx, wz) - p.yaw))) < 60;
        p.fly(q.world, q.c.getX() + wx * ahead, q.c.getZ() + wz * ahead, q.c.getY() + q.h, q.upright ? q.h : 7, q.width, turned ? q.fast : Math.min(0.9, q.fast), now);
        if ((turned && along > Math.max(30, q.far - 24)) || now - q.since > 20 * 60) {
            if (--q.passes <= 0) return true;
            q.way = q.way.clone().multiply(-1);                                      // once more, the other way
            q.since = now;
            if (q.upright) { for (double[] m : q.slots) m[0] = -m[0]; rails(q); }    // (the first letter goes last now, or it reads backwards)
        }
        return false;
    }

    // ------------------------------------------------------------------ escort
    private boolean guard(Squad q, long now) {
        Entity v = q.vip;
        if (v instanceof Player p && !Combat.isNpc(p) ? !p.isOnline() : !v.isValid()) return true;
        if (v.getWorld() != q.world) {
            if (now - q.since > 100) { Player p = q.starter == null ? null : Bukkit.getPlayer(q.starter); if (p != null) LifeCommand.say(p, "The escort stays behind in the other world and lands."); return true; }
            return false;
        }
        q.since = now;
        Location at = v.getLocation();
        q.wake.add(now, at.toVector());
        // wings at his side when he glides, or really goes somewhere in creative flight; a ring over his head when he stands, walks or just hovers
        boolean fly = v instanceof LivingEntity le && le.isGliding();
        if (fly || !(v instanceof Player p) || !p.isFlying()) q.change = 0;
        else {
            boolean going = q.wake.pace() > (q.aloft ? 0.2 : 0.42);
            if (going == q.aloft) q.change = 0; else q.change++;                     // (for more than a second)
            fly = q.change > 25 ? going : q.aloft;
        }
        if (q.rails.isEmpty() || fly != q.aloft || q.stage != q.members.size()) {
            q.aloft = fly;
            q.stage = q.members.size();
            q.rails.clear();
            int n = q.members.size();
            for (int i = 0; i < n; i++) {
                double[] m = q.slots.get(Math.min(i, q.slots.size() - 1));
                q.rails.put(q.members.get(i).getNPC().getId(), fly ? Wake.slot(q.wake, 2 - m[1], m[0], 0.6) : halo(q, i, n));
            }
        }
        defend(q, v, now);
        for (LifeTrait t : q.members) t.brain().flight.quiet = !fly;
        ride(q, now);
        return false;
    }

    /** A ring of them going round over his head - several, one above the other, if there are many. */
    private ElytraFlight.Rail halo(Squad q, int i, int n) {
        int per = n <= 20 ? n : 20, ring = i / per, here = Math.min(per, n - ring * per);
        double r = Math.max(9, here * 3.4 / 6.283) + ring * 4, turn = (ring % 2 == 0 ? 1 : -1) * 0.8 / r, a0 = (i % per) * 6.283 / here, up = q.h + ring * 5;
        World w = q.world;
        double[] y = {Double.NaN};
        long[] yt = {0};
        return t -> {
            Vector c = q.wake.at(t - 5);
            if (c == null) return null;
            double a = a0 + t * turn, x = c.getX() + Math.cos(a) * r, z = c.getZ() + Math.sin(a) * r, want = c.getY() + up;
            double h = top(w, x + Math.cos(a + Math.signum(turn) * 1.57) * 7, z + Math.sin(a + Math.signum(turn) * 1.57) * 7), g = top(w, x, z);
            if (!Double.isNaN(h)) want = Math.max(want, h + 4);
            if (!Double.isNaN(g)) want = Math.max(want, g + 4);
            if (Double.isNaN(y[0])) y[0] = want;
            if ((long) t > yt[0]) { y[0] += ElytraFlight.clamp((want - y[0]) * 0.06, 0.3); yt[0] = (long) t; }
            return new Vector(x, y[0] + Math.sin(a * 2 + i) * 0.8, z);
        };
    }

    private final Map<UUID, Long> sent = new HashMap<>();

    /** Somebody is hitting him: the nearest few come down on that one. */
    private void defend(Squad q, Entity v, long now) {
        if (now % 10 != 0 || !plugin.getConfig().getBoolean("squadron.escort-defends", true) || !(v instanceof LivingEntity le)) return;
        Entity foe = null;
        if (le.getNoDamageTicks() > 0 && le.getLastDamageCause() instanceof org.bukkit.event.entity.EntityDamageByEntityEvent e) foe = e.getDamager() instanceof org.bukkit.entity.Projectile pr && pr.getShooter() instanceof Entity sh ? sh : e.getDamager();
        if (!(foe instanceof LivingEntity) || foe == v || !foe.isValid() || foe.getWorld() != q.world || foe.getLocation().distance(v.getLocation()) > 60) return;
        String mine = q.members.isEmpty() ? null : q.members.get(0).team();
        if (mine != null && mine.equalsIgnoreCase(plugin.teams().teamOf(foe))) return;
        if (now < sent.getOrDefault(foe.getUniqueId(), 0L)) return;
        sent.values().removeIf(x -> x < now);
        sent.put(foe.getUniqueId(), now + 20 * 15);
        final Location fl = foe.getLocation();
        List<LifeTrait> near = new ArrayList<>(q.members);
        near.removeIf(t -> !t.getNPC().isSpawned());
        near.sort(Comparator.comparingDouble(t -> t.getNPC().getEntity().getLocation().distanceSquared(fl)));
        for (LifeTrait t : near.subList(0, Math.min((int) cfg("escort-defenders", 4), near.size()))) {
            q.members.remove(t);
            free(t, false);
            if (!t.combatOn()) t.setCombatMode("on");
            t.brain().combat().chargeAt(foe);
            back(q, t, now);
        }
    }

    /** Once he's dealt with, they fall in again. */
    private void back(Squad q, LifeTrait t, long began) {
        NPCLifePlugin.later(40, () -> {
            if (!squads.contains(q) || !t.getNPC().isSpawned() || t.brain().scripted) return;   // (it has other orders by now)
            if ((t.brain().combat().engaged() || t.brain().flight.chase != null) && now() - began < 20 * 90) { back(q, t, began); return; }
            Brain b = t.brain();
            b.combat().dropTarget();
            b.combat().suppressed = true;
            b.eatManaged = true;
            b.scriptBegin();
            q.members.add(t);
        });
    }

    /** A cheer from up there. */
    static void horn(Location at, int which) { at.getWorld().playSound(at, "item.goat_horn.sound." + which, SoundCategory.PLAYERS, 5f, 1f); }
}
