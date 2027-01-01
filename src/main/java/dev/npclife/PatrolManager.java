package dev.npclife;

import net.citizensnpcs.api.ai.Navigator;
import net.citizensnpcs.api.npc.NPC;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.SoundCategory;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

/**
 * Guard duty. Elytra soldiers fly their rounds over an area: along the edge of it, now and then right across, some of them in pairs,
 * each at his own height and with an eye on whatever moves down there. From time to time one comes down on a tower, a roof or a hilltop,
 * has a good look round and jumps off again. Soldiers without an elytra walk their round on the ground. Whoever sees an enemy inside
 * the area sounds the horn; the nearest ones go for him while the rest stay on watch, and afterwards they all go back on duty.
 */
final class PatrolManager {
    private enum Mode { AIR, LANDING, POST, WALK, FIGHT }
    private enum Leg { EDGE, ACROSS, LAPS }

    private static final class Guard {
        final LifeTrait t;
        final double bias;                                                          // its usual height, compared to the others
        Mode mode = Mode.AIR;
        Location to, post, brink;                                                   // flies to; lands on; and the edge it walks to from there
        double y, ang, dir, high;
        long since, until, tryAt, lookAt, postAfter, goAt = -1, calm, interest, pause;
        int tries, body;
        Leg leg = Leg.EDGE;
        double r;                                                                   // how far out its round goes right now
        long legUntil;
        Entity foe, subject;                                                        // the enemy it's after; someone it takes a closer look at
        Guard lead;                                                                 // flies with him, at his side
        ElytraFlight.Rail slot;
        boolean crouch;
        final double[] shape = {Math.random() * 6.3, Math.random() * 6.3, 0.05 + Math.random() * 0.1, 0.03 + Math.random() * 0.07};   // nobody flies a perfect circle, and everyone's is a bit different
        Guard(LifeTrait t, double bias) { this.t = t; this.bias = bias; }
    }

    private static final class Area {
        final String key;
        final Location c;
        final double r, h;
        final boolean attack, rest;
        final String pairs;
        final UUID starter;
        final Map<Integer, Guard> guards = new LinkedHashMap<>();
        List<Location> posts = List.of();
        long postsAt = -100000, hornAt = -100000;
        int dealt;
        Area(String key, Location c, double r, double h, boolean attack, boolean rest, String pairs, UUID starter) {
            this.key = key; this.c = c; this.r = r; this.h = h; this.attack = attack; this.rest = rest; this.pairs = pairs; this.starter = starter;
        }
    }

    private final NPCLifePlugin plugin;
    private final Map<String, Area> areas = new LinkedHashMap<>();
    private final Random rng = new Random();
    private BukkitTask task;

    PatrolManager(NPCLifePlugin plugin) { this.plugin = plugin; }

    void start() { task = Bukkit.getScheduler().runTaskTimer(plugin, this::step, 60L, 5L); }

    private double cfg(String k, double d) { return plugin.getConfig().getDouble("patrol." + k, d); }
    private long now() { return plugin.brains().now(); }

    // ------------------------------------------------------------------ /npcx army patrol
    private static final String USAGE = "/npcx army patrol [here|<x y z>|<player>] [radius=60] [height=25] [attack=yes|no] [rest=yes|no] [pairs=auto|yes|no] [team=..|army=..|all]   |   patrol stop | patrol info";

    void command(CommandSender s, String[] a, ArmyCommand army) {
        String sub = a.length > 2 ? a[2].toLowerCase(Locale.ROOT) : "here";
        Map<String, String> opt = ArmyCommand.options(a, 2);
        if (List.of("stop", "off", "end", "land").contains(sub)) {
            List<LifeTrait> who = army.picked(s, a, opt);
            List<LifeTrait> ts = new ArrayList<>();
            for (Area r : areas.values()) for (Guard g : r.guards.values()) if (who == null || who.contains(g.t)) ts.add(g.t);
            for (NPC n : net.citizensnpcs.api.CitizensAPI.getNPCRegistry()) {        // dead ones, and ones in land that isn't loaded, are off duty as well
                if (!n.hasTrait(LifeTrait.class)) continue;
                LifeTrait t = n.getOrAddTrait(LifeTrait.class);
                if (t.opt("duty") != null && !ts.contains(t) && (who == null || who.contains(t))) t.setOpt("duty", null);
            }
            for (LifeTrait t : ts) { t.setOpt("duty", null); t.brain().flight.settleWhenDown(); }
            release(ts);
            LifeCommand.say(s, ts.isEmpty() ? "Nobody is on guard." : "<white>" + ts.size() + "</white> soldier(s) go off duty.");
            return;
        }
        if (List.of("info", "status", "list").contains(sub)) { info(s); return; }
        if (sub.equals("help")) { LifeCommand.say(s, USAGE); return; }
        Location c;
        Player named = a.length > 2 && !sub.equals("here") ? Bukkit.getPlayerExact(a[2]) : null;
        List<LifeTrait> ts = army.orLed(s, a, opt);
        ts.removeIf(t -> !t.getNPC().isSpawned() || !(t.getNPC().getEntity() instanceof Player));
        if (ts.isEmpty()) { LifeCommand.err(s, "Nobody to put on guard (select soldiers, or add team=<name> / army=<name> / all)."); return; }
        if (a.length >= 5 && num(a[2]) && num(a[3]) && num(a[4]))
            c = new Location(s instanceof Player p ? p.getWorld() : ts.get(0).getNPC().getEntity().getWorld(), Double.parseDouble(a[2]), Double.parseDouble(a[3]), Double.parseDouble(a[4]));
        else if (named != null) c = named.getLocation();
        else if (sub.contains("=") || List.of("here", "all", "selected").contains(sub)) {
            if (!(s instanceof Player p)) { LifeCommand.err(s, "Players only - or give x y z."); return; }
            c = p.getLocation();
        } else { LifeCommand.err(s, USAGE); return; }
        double r, h;
        try {
            r = Math.max(15, Math.min(250, Double.parseDouble(opt.getOrDefault("radius", String.valueOf(cfg("radius", 60))))));
            h = Math.max(8, Math.min(150, Double.parseDouble(opt.getOrDefault("height", String.valueOf(cfg("height", 25))))));
        } catch (NumberFormatException ex) { LifeCommand.err(s, "radius= and height= must be numbers."); return; }
        for (String k : opt.keySet()) if (!List.of("radius", "height", "attack", "rest", "pairs", "team", "army").contains(k)) { LifeCommand.err(s, "Unknown setting '" + k + "'. " + USAGE); return; }
        int before = ts.size();
        ts.removeIf(t -> t.getNPC().getEntity().getWorld() != c.getWorld());
        if (ts.isEmpty()) { LifeCommand.err(s, "They're in another world. Bring them over first: /npcx army tp here"); return; }
        boolean attack = yes(opt.get("attack"), true), rest = yes(opt.get("rest"), true);
        String pairs = opt.getOrDefault("pairs", "auto").toLowerCase(Locale.ROOT);
        String key = String.format(Locale.ROOT, "%.1f|%.1f|%.1f|%.0f|%.0f|%s|%s|%s|%s|%s", c.getX(), c.getY(), c.getZ(), r, h, attack, rest, pairs, s instanceof Player p ? p.getUniqueId() : "-", c.getWorld().getName());
        plugin.release(ts, this);
        release(ts);
        for (LifeTrait t : ts) t.setOpt("duty", key);
        enlist();
        int fly = 0;
        for (LifeTrait t : ts) if (t.flyer() && !t.brain().mount.has()) fly++;
        int foot = ts.size() - fly;
        LifeCommand.say(s, "<white>" + ts.size() + "</white> soldier(s) are on guard here, up to <white>" + (int) r + "</white> blocks out"
                + (foot == 0 ? "" : fly == 0 ? " - on the ground (they have no elytra)" : " (" + fly + " in the air, " + foot + " on the ground)")
                + (attack ? ". They go for any enemy who comes in." : ". They only watch.") + " <gray>/npcx army patrol stop</gray>"
                + (before > ts.size() ? " <yellow>" + (before - ts.size()) + " in another world were left out.</yellow>" : ""));
    }

    private static boolean num(String x) { try { Double.parseDouble(x); return true; } catch (NumberFormatException ex) { return false; } }
    private static boolean yes(String v, boolean d) { return v == null ? d : !List.of("no", "off", "false", "0").contains(v.toLowerCase(Locale.ROOT)); }

    private void info(CommandSender s) {
        if (areas.isEmpty()) { LifeCommand.say(s, "Nobody is on guard. <gray>" + USAGE + "</gray>"); return; }
        for (Area r : areas.values()) {
            int air = 0, post = 0, foot = 0, fight = 0;
            for (Guard g : r.guards.values()) switch (g.mode) { case AIR, LANDING -> air++; case POST -> post++; case WALK -> foot++; case FIGHT -> fight++; }
            LifeCommand.say(s, "Guards at " + r.c.getBlockX() + " " + r.c.getBlockY() + " " + r.c.getBlockZ() + " (" + r.c.getWorld().getName() + "), radius " + (int) r.r + ", height " + (int) r.h + ": <white>" + r.guards.size()
                    + "</white> - " + air + " in the air, " + post + " at a lookout, " + foot + " on foot, " + fight + " fighting. Lookouts: " + r.posts.size() + (r.attack ? "" : ". They only watch."));
        }
    }

    // ------------------------------------------------------------------ who is on duty
    /** Everyone whose orders say guard duty, and who isn't at it yet: also after a restart, or when he's back from the dead. */
    private void enlist() {
        for (LifeTrait t : plugin.brains().all()) {
            String key = t.opt("duty");
            if (key == null || !t.getNPC().isSpawned() || !(t.getNPC().getEntity() instanceof Player)) continue;
            Area a = areas.get(key);
            if (a == null) {
                a = parse(key);
                if (a == null) { if (key.split("\\|").length != 10) t.setOpt("duty", null); continue; }   // (its world isn't loaded right now)
                areas.put(key, a);
            }
            if (a.guards.containsKey(t.getNPC().getId()) || t.getNPC().getEntity().getWorld() != a.c.getWorld()) continue;
            Guard g = new Guard(t, 0.72 + rng.nextDouble() * 0.6);
            long now = now();
            // spread out from the start: each begins on another side of the area, most go round one way, some the other
            g.ang = a.dealt++ * 2.39996 + rng.nextDouble() * 0.4;
            g.dir = a.dealt % 4 == 0 ? -1 : 1;
            g.postAfter = now + 20 * (20 + rng.nextInt(50));
            g.interest = now + 20 * (8 + rng.nextInt(20));
            g.tryAt = now + rng.nextInt(50);
            g.body = t.bodies();
            a.guards.put(t.getNPC().getId(), g);
            begin(a, g);
            if (!airborne(g)) { g.mode = Mode.WALK; g.until = 0; }
            pair(a, g);
        }
    }

    /** Some fly in pairs: this one goes with someone who has nobody yet. */
    private void pair(Area a, Guard g) {
        if (g.mode != Mode.AIR || a.pairs.equals("no") || a.pairs.equals("off")) return;
        if (!a.pairs.equals("yes") && rng.nextDouble() > 0.45) return;
        for (Guard o : a.guards.values()) {
            if (o == g || o.lead != null || o.mode != Mode.AIR || wingman(a, o) != null) continue;
            g.lead = o;
            g.slot = Wake.slot(o.t.brain().flight.wake, 3 + rng.nextDouble() * 2, (rng.nextBoolean() ? 1 : -1) * (2.8 + rng.nextDouble()), 0.4 + rng.nextDouble() * 0.8);
            return;
        }
    }
    private static Guard wingman(Area a, Guard o) { for (Guard x : a.guards.values()) if (x.lead == o) return x; return null; }

    private Area parse(String key) {
        String[] p = key.split("\\|", 10);
        if (p.length != 10) return null;
        World w = Bukkit.getWorld(p[9]);
        if (w == null) return null;
        try {
            return new Area(key, new Location(w, Double.parseDouble(p[0]), Double.parseDouble(p[1]), Double.parseDouble(p[2])), Double.parseDouble(p[3]), Double.parseDouble(p[4]),
                    Boolean.parseBoolean(p[5]), Boolean.parseBoolean(p[6]), p[7], p[8].equals("-") ? null : UUID.fromString(p[8]));
        } catch (IllegalArgumentException ex) { return null; }
    }

    private static boolean airborne(Guard g) { return g.t.flyer() && !g.t.brain().mount.has(); }

    private void begin(Area a, Guard g) {
        Brain b = g.t.brain();
        if (!b.flight.onBeat()) b.scriptBegin();
        b.combat().suppressed = !a.attack;
        b.combat().onWatch = true;
        Location home = Ground.nearest(a.c.getWorld(), a.c.getX() + (rng.nextDouble() - 0.5) * 12, a.c.getZ() + (rng.nextDouble() - 0.5) * 12, a.c.getBlockY());
        if (home != null) g.t.setCenter(home);                                       // that's where he belongs now (and where he's brought back to life)
    }

    private void free(Guard g) {
        Brain b = g.t.brain();
        b.combat().suppressed = false;
        b.combat().onWatch = false;
        if (g.crouch) b.setManualSneak(false);
        b.flight.newOrder();
        if (g.t.getNPC().isSpawned() && b.navigator().isNavigating()) b.navigator().cancelNavigation();
        b.setManualSprint(false);
        b.setTravelJump(false);
        b.stopLook();
        b.scriptEnd();
    }

    boolean has(LifeTrait t) { for (Area a : areas.values()) if (a.guards.containsKey(t.getNPC().getId())) return true; return false; }

    /** Another order: off duty. */
    void release(List<LifeTrait> ts) {
        for (Area a : areas.values()) for (LifeTrait t : ts) { Guard g = a.guards.remove(t.getNPC().getId()); if (g != null) { free(g); leave(a, g); } }
        for (LifeTrait t : ts) t.setOpt("duty", null);
        areas.values().removeIf(a -> a.guards.isEmpty());
    }

    private static void leave(Area a, Guard g) { for (Guard o : a.guards.values()) if (o.lead == g) { o.lead = null; o.slot = null; } }

    /** The server is stopping. Their orders stay with them, so they go back on duty after the restart. */
    void stop() {
        if (task != null) task.cancel();
        for (Area a : areas.values()) for (Guard g : a.guards.values()) free(g);
        areas.clear();
    }

    // ------------------------------------------------------------------ on duty
    private void step() {
        long now = now();
        if (now % 40 < 5) enlist();
        for (Iterator<Area> ai = areas.values().iterator(); ai.hasNext();) {
            Area a = ai.next();
            if (now - a.postsAt > 20 * 240) { a.postsAt = now; a.posts = a.rest ? lookouts(a) : List.of(); }
            for (Guard g : new ArrayList<>(a.guards.values())) {
                LifeTrait t = g.t;
                int id = t.getNPC().getId();
                if (!t.getNPC().isSpawned()) { if (!t.away()) { a.guards.remove(id); leave(a, g); } continue; }   // (dead: if he's brought back he's on duty again)
                if (t.getNPC().getEntity().getWorld() != a.c.getWorld()) { a.guards.remove(id); leave(a, g); free(g); t.setOpt("duty", null); continue; }
                try { duty(a, g, now); } catch (RuntimeException ex) { plugin.getLogger().log(java.util.logging.Level.WARNING, "Guard duty of " + t.getNPC().getName(), ex); a.guards.remove(id); leave(a, g); free(g); t.setOpt("duty", null); }
            }
            if (a.guards.isEmpty()) ai.remove();
        }
    }

    private void duty(Area a, Guard g, long now) {
        LifeTrait t = g.t;
        Brain b = t.brain();
        Combat c = b.combat();
        ElytraFlight f = b.flight;
        Player p = (Player) t.getNPC().getEntity();
        Location at = p.getLocation();
        if (g.body != t.bodies()) { g.body = t.bodies(); if (!f.active()) { b.scriptBegin(); c.suppressed = !a.attack; c.onWatch = g.mode != Mode.FIGHT; } }   // a new body (its skin has just loaded)
        if (!a.attack && c.suppressed && now - c.lastHurtTick <= 8 && c.revenge != null && t.combatOn()) { c.suppressed = false; g.mode = Mode.FIGHT; g.since = now; }   // only watching - but it defends itself
        if (g.mode != Mode.FIGHT && (c.engaged() || f.chase != null)) {               // at it already: somebody came too close to it, or hit it
            Entity foe = c.target != null ? c.target : f.chase;
            if (foe != null && foe.getWorld() == at.getWorld() && Mount.flat(foe.getLocation(), a.c) < a.r + 70) alarm(a, g, p, at, foe, now);
            fight(g, foe, now);
        }
        if (g.goAt >= 0 && now >= g.goAt) { g.goAt = -1; go(g, now); }
        if (g.mode != Mode.FIGHT && g.goAt < 0) lookOut(a, g, p, at, now);

        switch (g.mode) {
            case AIR -> {
                if (!airborne(g)) { g.mode = Mode.WALK; g.until = 0; return; }
                if (f.active()) {
                    g.tries = 0;
                    if (g.lead != null && fliesWith(g, f, now)) return;
                    if (now >= g.legUntil || (g.leg == Leg.ACROSS && g.to != null && Mount.flat(at, g.to) < 24)) { leg(a, g, at, now); if (g.mode != Mode.AIR) return; }
                    ahead(a, g, at);
                    f.beat(g.to, g.y);
                    interest(a, g, p, at, now);
                } else if (now >= g.tryAt && !f.waiting()) {
                    g.tryAt = now + 20 + rng.nextInt(30);
                    if (now >= g.legUntil) leg(a, g, at, now);
                    ahead(a, g, at);
                    if (!f.beat(g.to, g.y) && ++g.tries > 7) { g.tries = 0; g.mode = Mode.WALK; g.until = now + 20 * 12; g.to = null; }   // a roof, a forest: walks a bit first
                }
            }
            case LANDING -> {
                if (!f.active()) {                                                  // there
                    if (g.post == null || at.distance(g.post) > 5) { up(g); g.postAfter = now + 20 * 30; g.tryAt = now + 20; return; }   // missed it
                    g.mode = Mode.POST;
                    g.brink = brink(g.post, a.c);
                    g.since = now;
                    g.until = now + 20 * (9 + rng.nextInt(26));
                    g.lookAt = now + 10;
                    if (rng.nextDouble() < 0.45) { g.crouch = true; b.setManualSneak(true); }
                } else if (now - g.since > 20 * 30) { g.mode = Mode.AIR; g.post = null; g.postAfter = now + 20 * 40; g.legUntil = 0; }
            }
            case POST -> {
                if (f.active()) { up(g); return; }                                  // pushed off, say: it's in the air again
                if (now >= g.until) {
                    up(g);
                    g.postAfter = now + 20 * (35 + rng.nextInt(80));
                    g.tryAt = now;
                    return;
                }
                if (g.brink != null) {                                              // over to the edge first
                    double d = Mount.flat(at, g.brink);
                    if (d < 0.5 || now - g.since > 100) { g.brink = null; b.navigator().cancelNavigation(); g.lookAt = now; }
                    else if (!b.navigator().isNavigating()) { b.navigator().getLocalParameters().speedModifier(0.9f); b.navigator().getLocalParameters().distanceMargin(0.3); b.navigator().setTarget(g.brink); }
                    return;
                }
                if (now >= g.lookAt) {                                              // a slow look round, mostly outwards and down
                    g.lookAt = now + 45 + rng.nextInt(80);
                    double out = Math.atan2(at.getZ() - a.c.getZ(), at.getX() - a.c.getX()) + (rng.nextDouble() - 0.5) * (rng.nextDouble() < 0.75 ? 2.8 : 6.2), d = 18 + rng.nextDouble() * 30;
                    b.manualLookAt(at.clone().add(Math.cos(out) * d, -Math.min(14, d * 0.3) * rng.nextDouble() + 1, Math.sin(out) * d));
                }
            }
            case WALK -> walk(a, g, b, at, now);
            case FIGHT -> {
                boolean busy = c.engaged() || f.chase != null;
                if (busy) g.since = now;
                if (c.target != null && f.active() && f.chase == null && !f.landing()) f.callDown(c.target, true);
                Entity foe = c.target != null ? c.target : f.chase;
                double lead = cfg("leash", 50);
                if (foe != null && lead > 0 && !t.noDeaggro() && foe.getWorld() == a.c.getWorld() && Mount.flat(foe.getLocation(), a.c) > a.r + lead && Mount.flat(at, a.c) > a.r + lead * 0.6) {   // he's gone: back to the post
                    c.dropTarget();
                    c.calmUntil = now + 20 * 6;
                    busy = false;
                    g.since = now - 100;
                }
                if (!busy && now - g.since > 30) {
                    g.mode = Mode.AIR; g.foe = null; g.to = null; g.tryAt = now + rng.nextInt(40); g.lead = null; g.slot = null;
                    c.suppressed = !a.attack;
                    c.onWatch = true;
                    if (b.navigator().isNavigating()) b.navigator().cancelNavigation();
                    pair(a, g);
                }
            }
        }
    }

    /** Away from its lookout. */
    private void up(Guard g) {
        g.mode = Mode.AIR;
        g.post = null; g.brink = null;
        g.to = null;
        g.legUntil = 0;
        if (g.crouch) { g.crouch = false; g.t.brain().setManualSneak(false); }
        g.t.brain().stopLook();
    }

    /** At the side of the one it flies with, as long as he's on his round. */
    private boolean fliesWith(Guard g, ElytraFlight f, long now) {
        ElytraFlight l = g.lead.t.brain().flight;
        if (g.lead.mode != Mode.AIR || !l.onBeat() || !l.wake.fresh(now)) return false;
        return f.ride(g.slot);
    }

    // ------------------------------------------------------------------ the round
    private static double top(World w, double x, double z) {
        int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
        if (!w.isChunkLoaded(bx >> 4, bz >> 4)) return Double.NaN;
        return w.getHighestBlockYAt(bx, bz, HeightMap.MOTION_BLOCKING) + 1;
    }

    /** The same without trees. */
    private static double land(World w, double x, double z) {
        int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
        return w.isChunkLoaded(bx >> 4, bz >> 4) ? w.getHighestBlockYAt(bx, bz, HeightMap.MOTION_BLOCKING_NO_LEAVES) + 1 : Double.NaN;
    }

    /** What it does next: on along the edge, right across to the other side, or down to a lookout. */
    private void leg(Area a, Guard g, Location at, long now) {
        boolean flying = g.t.brain().flight.active();
        if (a.rest && flying && g.lead == null && now >= g.postAfter) {
            Location post = post(a, at);
            if (post != null && g.t.brain().flight.perch(post)) { g.mode = Mode.LANDING; g.post = post; g.since = now; g.to = null; return; }
            g.postAfter = now + 20 * 15;
        }
        g.subject = null;
        if (flying && g.leg != Leg.ACROSS && rng.nextDouble() < 0.5) {
            g.leg = Leg.ACROSS;
            double k = Math.atan2(at.getZ() - a.c.getZ(), at.getX() - a.c.getX()) + Math.PI + (rng.nextDouble() - 0.5) * 1.9;
            g.to = new Location(a.c.getWorld(), a.c.getX() + Math.cos(k) * a.r * 0.85, a.c.getY(), a.c.getZ() + Math.sin(k) * a.r * 0.85);
            g.legUntil = now + 20 * 4 + (long) (a.r * 2.4);
        } else {
            g.leg = Leg.EDGE;
            g.r = a.r * (rng.nextDouble() < 0.75 ? 0.74 + rng.nextDouble() * 0.14 : 0.42 + rng.nextDouble() * 0.32);
            if (rng.nextDouble() < 0.12) g.dir = -g.dir;
            g.legUntil = now + 20 * (8 + rng.nextInt(20));
        }
        g.high = a.h * g.bias * (0.85 + rng.nextDouble() * 0.35);
    }

    /** The point it flies towards right now: always a bit ahead of it on its round. */
    private void ahead(Area a, Guard g, Location at) {
        World w = a.c.getWorld();
        Location c = a.c;
        double r = g.r, high = a.c.getY() + g.high;
        if (g.leg == Leg.LAPS) {
            if (g.subject == null || !g.subject.isValid() || g.subject.getWorld() != w) { g.leg = Leg.EDGE; g.legUntil = 0; }
            else { c = g.subject.getLocation(); r = 20; high = c.getY() + Math.max(11, g.high * 0.6); }
        }
        if (g.leg != Leg.ACROSS) {
            if (!g.t.brain().flight.active()) { c = a.c; r = a.r * 0.8; }              // takes off towards its own side of the area
            double k = g.t.brain().flight.active() ? Math.atan2(at.getZ() - c.getZ(), at.getX() - c.getX()) : g.ang;
            k += g.dir * Math.min(1.1, 27 / Math.max(12, r));
            if (g.leg == Leg.EDGE) r *= 1 + g.shape[2] * Math.sin(2 * k + g.shape[0]) + g.shape[3] * Math.sin(3 * k + g.shape[1]);
            for (int i = 0; ; i++) {
                double x = c.getX() + Math.cos(k) * r, z = c.getZ() + Math.sin(k) * r;
                if (i == 6 || (!Double.isNaN(top(w, x, z)) && w.getWorldBorder().isInside(new Location(w, x, 64, z)))) { g.to = new Location(w, x, high, z); break; }
                if (i == 0) g.dir = -g.dir;                                         // not loaded over there: turns round, and stays further in
                k += g.dir * 0.5; r *= 0.8;
            }
        }
        double ground = top(w, g.to.getX(), g.to.getZ());
        g.y = Double.isNaN(ground) ? high : Math.max(high, ground + a.h * 0.5);
        g.to.setY(g.y);
    }

    /** Someone down there it doesn't know: an eye on him, sometimes a lap round him. */
    private void interest(Area a, Guard g, Player p, Location at, long now) {
        if (now < g.interest) return;
        g.interest = now + 20 * (9 + rng.nextInt(22));
        Entity best = null;
        double bd = 48;
        for (Entity e : plugin.brains().pool()) {
            if (e == p || !e.isValid() || e.getWorld() != at.getWorld() || Combat.airborne(e)) continue;
            if (e instanceof Player q && !Combat.isNpc(q) && q.getGameMode() == GameMode.SPECTATOR) continue;
            String tm = plugin.teams().teamOf(e);
            if (tm != null && tm.equalsIgnoreCase(g.t.team()) && rng.nextDouble() < 0.8) continue;   // one of their own: only now and then
            double d = e.getLocation().distance(at) * (0.7 + rng.nextDouble() * 0.6);
            if (d < bd) { bd = d; best = e; }
        }
        g.t.brain().flight.watch(best);
        if (best == null) return;
        String tm = plugin.teams().teamOf(best);
        if (g.leg != Leg.LAPS && g.lead == null && (tm == null || !tm.equalsIgnoreCase(g.t.team())) && rng.nextDouble() < 0.4) laps(g, best, now);
        NPCLifePlugin.later(50 + rng.nextInt(70), () -> { if (g.leg != Leg.LAPS) g.t.brain().flight.watch(null); });
    }

    private void laps(Guard g, Entity e, long now) {
        g.leg = Leg.LAPS;
        g.subject = e;
        g.legUntil = now + 20 * (7 + rng.nextInt(8));
        g.t.brain().flight.watch(e);
    }

    // ------------------------------------------------------------------ on foot
    private void walk(Area a, Guard g, Brain b, Location at, long now) {
        boolean flyer = airborne(g);
        if (flyer && now >= g.until && now >= g.tryAt) { g.mode = Mode.AIR; g.to = null; return; }
        if (b.escaping() || b.eatingNow()) return;
        Navigator nav = b.navigator();
        if (now < g.pause) {
            if (now >= g.lookAt) { g.lookAt = now + 40 + rng.nextInt(60); double k = rng.nextDouble() * 6.28; b.manualLookAt(at.clone().add(Math.cos(k) * 20, 1 - rng.nextDouble() * 3, Math.sin(k) * 20)); }
            return;
        }
        boolean there = g.to != null && Mount.flat(at, g.to) < (b.mount.riding() ? 4 : 2);
        if (g.to == null || there || now - g.since > 20 * 45) {
            if (there && !flyer && rng.nextDouble() < 0.35) { g.pause = now + 60 + rng.nextInt(160); if (nav.isNavigating()) nav.cancelNavigation(); g.to = null; return; }
            b.stopLook();
            double r = Math.min(a.r, flyer ? 25 : 1000);
            g.to = null;
            if (Mount.flat(at, a.c) > a.r * 0.35) g.ang = Math.atan2(at.getZ() - a.c.getZ(), at.getX() - a.c.getX());
            for (int i = 0; i < 6 && g.to == null; i++) {
                g.ang += g.dir * Math.min(0.9, 24 / a.r) * (0.8 + rng.nextDouble() * 0.5);
                double q = r * (rng.nextDouble() < 0.75 ? 0.75 + rng.nextDouble() * 0.25 : 0.2 + rng.nextDouble() * 0.5);
                Location l = Ground.nearest(a.c.getWorld(), a.c.getX() + Math.cos(g.ang) * q, a.c.getZ() + Math.sin(g.ang) * q, at.getBlockY());
                if (l != null && !Ground.underground(l)) g.to = l;
            }
            g.since = now;
            g.tries = 0;
            if (g.to == null) { g.pause = now + 60; return; }
        }
        if (nav.isNavigating() && now < g.lookAt) return;
        g.lookAt = now + 30 + rng.nextInt(20);
        double d = Mount.flat(at, g.to);
        Location goal = g.to;
        if (d > 45) { Location leg = Ground.nearest(at.getWorld(), at.getX() + (g.to.getX() - at.getX()) * 30 / d, at.getZ() + (g.to.getZ() - at.getZ()) * 30 / d, at.getBlockY()); if (leg != null) goal = leg; }
        nav.getLocalParameters().speedModifier(d > 60 ? 1.3f : 1.0f);
        nav.getLocalParameters().distanceMargin(1.0);
        nav.getLocalParameters().range((float) Math.max(30, d * 1.5));
        nav.setTarget(b.way(goal));
        b.setManualSprint(d > 60);
    }

    // ------------------------------------------------------------------ lookouts
    /** Good places to look round from: towers, walls, roofs, hilltops - whatever stands out from the land around it. */
    private List<Location> lookouts(Area a) {
        World w = a.c.getWorld();
        double st = Math.max(3, a.r / 16);
        record Spot(Location l, double score) { }
        List<Spot> all = new ArrayList<>();
        for (double dx = -a.r; dx <= a.r; dx += st)
            for (double dz = -a.r; dz <= a.r; dz += st) {
                if (dx * dx + dz * dz > a.r * a.r) continue;
                double x = a.c.getX() + dx + (rng.nextDouble() - 0.5) * st, z = a.c.getZ() + dz + (rng.nextDouble() - 0.5) * st, y = top(w, x, z);
                if (Double.isNaN(y)) continue;
                double sum = 0;
                int n = 0;
                for (int i = 0; i < 8; i++) { double s = land(w, x + Math.cos(i * Math.PI / 4) * 9, z + Math.sin(i * Math.PI / 4) * 9); if (!Double.isNaN(s)) { sum += s; n++; } }
                if (n < 5) continue;
                double out = y - sum / n;
                if (out < 2.5) continue;
                Location l = standing(w, x, z, y);
                if (l != null) all.add(new Spot(l, out + (y - a.c.getY()) * 0.25 + rng.nextDouble() * 2));
            }
        all.sort(Comparator.comparingDouble(s -> -s.score()));
        List<Location> out = new ArrayList<>();
        for (Spot s : all) {
            if (out.size() >= 24) break;
            boolean near = false;
            for (Location o : out) if (o.distanceSquared(s.l()) < 64) { near = true; break; }
            if (!near) out.add(s.l());
        }
        return out;
    }

    /** It can stand there: solid (no treetop, no fence post), room for it, no lava, and the open sky above. */
    private static Location standing(World w, double x, double z, double y) {
        int bx = (int) Math.floor(x), bz = (int) Math.floor(z), by = (int) Math.floor(y);
        Block ground = w.getBlockAt(bx, by - 1, bz);
        if (ground.isLiquid() || Tag.LEAVES.isTagged(ground.getType()) || !ground.getType().isOccluding()) return null;
        Location l = Ground.safe(w, bx + 0.5, bz + 0.5, by, true);
        return l == null || Math.abs(l.getY() - y) > 1 ? null : l;
    }

    /** The edge of that tower or roof, a few steps from where it lands - on the side away from the middle of the area if possible. Null = there's none. */
    private Location brink(Location l, Location c) {
        World w = l.getWorld();
        Location best = null;
        double bs = -99, ox = l.getX() - c.getX(), oz = l.getZ() - c.getZ(), o = Math.max(0.1, Math.hypot(ox, oz));
        for (int dx = -4; dx <= 4; dx++) for (int dz = -4; dz <= 4; dz++) {
            double x = l.getX() + dx, z = l.getZ() + dz;
            if (Math.abs(top(w, x, z) - l.getY()) > 0.1) continue;
            for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                double below = top(w, x + d[0], z + d[1]), further = top(w, x + d[0] * 3, z + d[1] * 3);
                if (Double.isNaN(below) || l.getY() - below < 4 || Double.isNaN(further) || l.getY() - further < 4) continue;
                double sc = (d[0] * ox + d[1] * oz) / o * 2 - Math.hypot(dx, dz) * 0.35 + rng.nextDouble();
                if (sc > bs && standing(w, x, z, l.getY()) != null && Los.clearLine(w, l.toVector().setY(l.getY() + 0.6), new org.bukkit.util.Vector(x, l.getY() + 0.6, z))) { bs = sc; best = new Location(w, x, l.getY(), z); }
            }
        }
        return best;
    }

    private Location post(Area a, Location at) {
        Set<String> taken = new HashSet<>();
        for (Guard g : a.guards.values()) if (g.post != null) taken.add(g.post.getBlockX() + "," + g.post.getBlockZ());
        List<Location> free = new ArrayList<>();
        for (Location l : a.posts) if (!taken.contains(l.getBlockX() + "," + l.getBlockZ()) && Mount.flat(at, l) > 20) free.add(l);
        if (taken.size() > Math.max(2, a.guards.size() / 3)) return null;            // enough of them are down already
        if (!free.isEmpty()) {
            Collections.shuffle(free, rng);
            free.sort(Comparator.comparingDouble(l -> Mount.flat(at, l) * (0.6 + l.hashCode() % 7 * 0.08)));
            for (Location l : free.subList(0, Math.min(6, free.size()))) { Location s = standing(l.getWorld(), l.getX(), l.getZ(), top(l.getWorld(), l.getX(), l.getZ())); if (s != null && Math.abs(s.getY() - l.getY()) < 2) return s; }   // (still there?)
        }
        if (a.posts.size() > 3 || rng.nextDouble() < 0.5) return null;
        for (int i = 0; i < 6; i++) {                                                // flat land: just somewhere near the middle
            double k = rng.nextDouble() * 6.28, r = a.r * 0.35 * Math.sqrt(rng.nextDouble()), x = a.c.getX() + Math.cos(k) * r, z = a.c.getZ() + Math.sin(k) * r, y = top(a.c.getWorld(), x, z);
            Location l = Double.isNaN(y) ? null : standing(a.c.getWorld(), x, z, y);
            if (l != null) return l;
        }
        return null;
    }

    // ------------------------------------------------------------------ enemies
    private void lookOut(Area a, Guard g, Player p, Location at, long now) {
        if (now < g.calm || (now + g.t.getNPC().getId() * 5L) % 20 >= 5 || !g.t.combatOn()) return;
        Entity foe = g.t.brain().combat().foeFor(p, cfg("sight", 55));
        if (foe == null || Mount.flat(foe.getLocation(), a.c) > a.r + (now - g.t.brain().combat().lastHurtTick < 120 ? 70 : 12)) return;   // (or someone shoots at it from outside)
        if (foe instanceof Player q && q.isInvisible()) return;
        if (!Los.sees(p, foe) && foe.getLocation().distance(at) > 14) return;
        alarm(a, g, p, at, foe, now);
    }

    /** The horn, a word to whoever put them on guard - and the nearest ones go for him. */
    private void alarm(Area a, Guard g, Player p, Location at, Entity foe, long now) {
        if (now - a.hornAt > 20 * cfg("horn-seconds", 25)) {
            a.hornAt = now;
            if (plugin.getConfig().getBoolean("patrol.horn", true)) p.getWorld().playSound(at, "item.goat_horn.sound.2", SoundCategory.PLAYERS, 5f, 1f);
            Player boss = a.starter == null ? null : Bukkit.getPlayer(a.starter);
            if (boss != null && plugin.getConfig().getBoolean("patrol.message", true) && !plugin.getConfig().getBoolean("clean-screen", false))
                LifeCommand.say(boss, "<yellow>" + org.bukkit.ChatColor.stripColor(g.t.getNPC().getName()) + "</yellow> has spotted <red>" + org.bukkit.ChatColor.stripColor(foe.getName()) + "</red> at " + foe.getLocation().getBlockX() + " " + foe.getLocation().getBlockY() + " " + foe.getLocation().getBlockZ() + (a.attack ? "" : " (they only watch)"));
        }
        if (!a.attack) { if (g.mode == Mode.AIR && g.leg != Leg.LAPS) laps(g, foe, now); return; }
        // the nearest ones go; the more of them have come in, the more go
        List<Entity> in = new ArrayList<>();
        for (Entity e : plugin.brains().hostilesNear(List.of(g.t), cfg("sight", 55) * 1.5)) if (Mount.flat(e.getLocation(), a.c) < a.r + 25) in.add(e);
        if (!in.contains(foe)) in.add(foe);
        int want = (int) Math.ceil(in.size() * cfg("per-enemy", 3)), busy = 0;
        List<Guard> free = new ArrayList<>();
        for (Guard o : a.guards.values()) {
            if (!o.t.getNPC().isSpawned() || !o.t.combatOn()) continue;
            if (o.mode == Mode.FIGHT || o.goAt >= 0) busy++;
            else if (now >= o.calm) free.add(o);
        }
        free.sort(Comparator.comparingDouble(o -> o.t.getNPC().getEntity().getLocation().distanceSquared(foe.getLocation())));
        for (Guard o : free) {
            if (busy >= want) break;
            busy++;
            o.foe = in.get(o == g ? in.indexOf(foe) : rng.nextInt(in.size()));
            o.goAt = now + (o == g ? 4 : 8 + rng.nextInt(36));                       // (not all in the same moment)
        }
    }

    private void go(Guard g, long now) {
        Entity v = g.foe;
        if (v == null || !v.isValid() || v.isDead() || !g.t.getNPC().isSpawned() || v.getWorld() != g.t.getNPC().getEntity().getWorld()) { g.foe = null; return; }
        fight(g, v, now);
        g.t.brain().combat().chargeAt(v);
    }

    private void fight(Guard g, Entity v, long now) {
        if (g.crouch) { g.crouch = false; g.t.brain().setManualSneak(false); }
        g.t.brain().stopLook();
        g.mode = Mode.FIGHT; g.foe = v; g.since = now; g.post = null; g.leg = Leg.EDGE; g.legUntil = 0; g.subject = null; g.goAt = -1; g.pause = 0;
        g.t.brain().combat().suppressed = false;
        g.t.brain().combat().onWatch = false;
    }
}
