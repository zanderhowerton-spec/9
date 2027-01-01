package dev.npclife;

import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * Out of the sky: elytra soldiers dive from high up, winding round each other with smoke behind them, pull up just above the ground and
 * land in a ring - round you, round a place, or round the enemy, and then they go for him.
 */
final class DropManager {
    private static final double V0 = 0.35, V = 1.9, A = 0.05, TURN = 0.05, LOW = 34, END = 0.28;

    private static final class Man {
        final LifeTrait t;
        final Location slot;
        ElytraFlight.Rail rail;
        int stage;                                                                  // 0 falling, 1 landing, 2 down
        long since;
        Man(LifeTrait t, Location slot) { this.t = t; this.slot = slot; }
    }

    private static final class Drop { final List<Man> men = new ArrayList<>(); Location c; String foe; UUID starter; long began; boolean told; }

    private final NPCLifePlugin plugin;
    private final Random rng = new Random();
    private final List<Drop> drops = new ArrayList<>();
    private BukkitTask task;

    DropManager(NPCLifePlugin plugin) { this.plugin = plugin; }

    boolean has(LifeTrait t) { for (Drop d : drops) for (Man m : d.men) if (m.t == t) return true; return false; }

    static final String USAGE = "/npcx army drop [here|<x y z>|<player>|<enemy team|army>] [height=140] [radius=7] [trail=<team|rainbow|colour|off>] [team=..|army=..|all]   (elytra soldiers)";

    void command(CommandSender s, String[] a, ArmyCommand army) {
        Map<String, String> opt = ArmyCommand.options(a, 2);
        for (String k : opt.keySet()) if (!List.of("height", "radius", "trail", "team", "army").contains(k)) { LifeCommand.err(s, "Unknown setting '" + k + "'. " + USAGE); return; }
        List<LifeTrait> ts = army.orLed(s, a, opt);
        ts.removeIf(t -> !t.getNPC().isSpawned() || !(t.getNPC().getEntity() instanceof Player));
        if (ts.isEmpty()) { LifeCommand.err(s, "Nobody there (select soldiers, or add team=<name> / army=<name> / all)."); return; }
        int all = ts.size();
        ts.removeIf(t -> !t.flyer());
        if (ts.isEmpty()) { LifeCommand.err(s, "None of them has an elytra. Spawn them with type=elytra, or /npcx army type elytra"); return; }
        World w = ts.get(0).getNPC().getEntity().getWorld();
        String arg = a.length > 2 && !a[2].contains("=") && !List.of("here", "me", "all", "selected").contains(a[2].toLowerCase(Locale.ROOT)) ? a[2] : null, foe = null;
        Location c;
        if (arg == null) {
            if (!(s instanceof Player p)) { LifeCommand.err(s, "Players only - or give x y z."); return; }
            c = p.getLocation();
        } else if (a.length >= 5 && num(a[2]) && num(a[3]) && num(a[4])) c = new Location(s instanceof Player p ? p.getWorld() : w, Double.parseDouble(a[2]), Double.parseDouble(a[3]), Double.parseDouble(a[4]));
        else {
            List<Entity> es = plugin.brains().group(arg);
            es.removeIf(e -> e.isDead() || ts.stream().anyMatch(t -> t.getNPC().getEntity() == e));
            if (es.isEmpty()) { LifeCommand.err(s, "No team, army or player called '" + arg + "' is here right now. " + USAGE); return; }
            w = es.get(0).getWorld();
            c = LineupManager.middle(es, w);
            if (es.size() > 1 || Combat.isNpc(es.get(0)) || hostile(ts.get(0), es.get(0))) foe = arg.toLowerCase(Locale.ROOT);   // (a player who isn't an enemy: round him)
        }
        double h, r;
        try {
            h = Math.max(60, Math.min(220, Double.parseDouble(opt.getOrDefault("height", "140"))));
            r = Math.max(5, Math.min(60, Double.parseDouble(opt.getOrDefault("radius", "0")) > 0 ? Double.parseDouble(opt.get("radius")) : Math.max(7, ts.size() * 1.75 / 6.283 / (ts.size() > 26 ? 2 : 1))));
        } catch (NumberFormatException ex) { LifeCommand.err(s, "height= and radius= must be numbers."); return; }
        Color tint = null;
        String trail = opt.getOrDefault("trail", "team").toLowerCase(Locale.ROOT);
        World cw = c.getWorld();
        Location g = Ground.nearest(cw, c.getX(), c.getZ(), c.getBlockY());
        if (g == null) { LifeCommand.err(s, "There's no ground to land on there."); return; }
        h = Math.min(h, cw.getMaxHeight() - 12 - g.getY() - ts.size());
        if (h < 50) { LifeCommand.err(s, "There isn't enough sky above that place."); return; }
        plugin.release(ts, null);
        Drop d = new Drop();
        d.c = g; d.foe = foe; d.began = plugin.brains().now(); d.starter = s instanceof Player p ? p.getUniqueId() : null;
        int n = ts.size(), strands = n < 5 ? 1 : n < 16 ? 2 : 3, per = (n + strands - 1) / strands;
        double spin = rng.nextDouble() * 6.283, twist = 6.283 / strands / per - 2.4 / V * TURN;     // so that they come down evenly all round
        java.util.Collections.shuffle(ts, rng);
        for (int i = 0; i < n; i++) {
            LifeTrait t = ts.get(i);
            int k = i / strands, str = i % strands;
            final double rr = r + (n > 26 && k % 2 == 1 ? 3.2 : 0), a0 = spin + str * 6.283 / strands + k * twist, top = h + k * 2.4, r0 = Math.min(rr, 3.0 + n * 0.03);
            double end = a0 + TURN * (fallTime(top - LOW) + landTime(LOW));
            double sx = g.getX() + Math.cos(end) * rr, sz = g.getZ() + Math.sin(end) * rr;
            Location at = Ground.nearest(cw, sx, sz, g.getBlockY());
            if (at == null) at = g.clone(); else if (Mount.flat(at, new Location(cw, sx, 0, sz)) < 1) { at.setX(sx); at.setZ(sz); }
            at.setYaw((float) ElytraFlight.yawOf(Math.cos(end) * (foe == null ? 1 : -1), Math.sin(end) * (foe == null ? 1 : -1)));   // looking outwards - or at the enemy in the middle
            Man m = new Man(t, at);
            final double gy = g.getY(), sy = at.getY(), cx = g.getX(), cz = g.getZ();
            final long t0 = d.began + 3;
            m.rail = new ElytraFlight.Rail() {
                @Override public Vector at(double tick) { return path(tick - t0, cx, gy, cz, sy, a0, top, r0, rr); }
                @Override public boolean down() { return true; }
            };
            m.since = d.began;
            d.men.add(m);
            Color col = trail.equals("off") || trail.equals("none") ? null : trail.equals("rainbow") ? Color.fromRGB(java.awt.Color.HSBtoRGB((float) i / n, 0.85f, 1f) & 0xFFFFFF) : trail.equals("team") || Paint.of(trail) == null ? plugin.teams().paint(t.team() != null ? t.team() : t.armyName()).color : Paint.of(trail).color;
            Vector v = path(0, cx, gy, cz, sy, a0, top, r0, rr);
            Location up = v.toLocation(cw); up.setYaw((float) Math.toDegrees(a0)); up.setPitch(70);
            t.brain().flight.abort();
            t.brain().scriptBegin();
            t.brain().combat().suppressed = true;
            t.brain().mount.teleport(up);
            NPCLifePlugin.later(1, () -> { if (!t.getNPC().isSpawned() || !drops.contains(d)) return; t.brain().flight.tint = col; t.brain().flight.quiet = true; if (!t.brain().flight.plunge(m.rail)) m.stage = 1; });
        }
        drops.add(d);
        if (task == null) task = Bukkit.getScheduler().runTaskTimer(plugin, this::step, 2L, 1L);
        LifeCommand.say(s, "<white>" + n + "</white> soldier(s) drop out of the sky" + (foe != null ? " on <white>" + foe + "</white>" : "") + "." + (all > n ? " <yellow>" + (all - n) + " have no elytra and stay here.</yellow>" : ""));
    }

    private static boolean num(String x) { try { Double.parseDouble(x); return true; } catch (NumberFormatException ex) { return false; } }
    private boolean hostile(LifeTrait t, Entity e) { String a = t.team(), b = plugin.teams().teamOf(e); return a != null && b != null && !a.equalsIgnoreCase(b) && plugin.teams().areHostile(a, b); }

    // ------------------------------------------------------------------ the way down
    private static double fallTime(double far) { double t1 = (V - V0) / A, f1 = V0 * t1 + A * t1 * t1 / 2; return far <= f1 ? (-V0 + Math.sqrt(V0 * V0 + 2 * A * far)) / A : t1 + (far - f1) / V; }
    private static double landTime(double low) { return 2 * (low - 0.7) / (V + END); }

    /** u ticks after the jump: straight down and faster and faster, winding round the middle; then wider and flatter, into his place in the ring. */
    private static Vector path(double u, double cx, double gy, double cz, double sy, double a0, double top, double r0, double rr) {
        if (u < 0) u = 0;
        double t1 = (V - V0) / A, f = u < t1 ? V0 * u + A * u * u / 2 : V0 * t1 + A * t1 * t1 / 2 + V * (u - t1), low = fallTime(top - LOW), a = a0 + TURN * u;
        if (u < low) return new Vector(cx + Math.cos(a) * r0, gy + top - f, cz + Math.sin(a) * r0);
        double q = u - low, over = gy + LOW - sy, tt = 2 * (over - 0.7) / (V + END);
        if (q >= tt - 1) return null;                                                // nearly on the ground: the rest he does himself
        double k = q / tt, y = sy + over - V * q + (V - END) / (2 * tt) * q * q, r = r0 + (rr - r0) * k * k * (3 - 2 * k) ;
        return new Vector(cx + Math.cos(a) * r, y, cz + Math.sin(a) * r);
    }

    // ------------------------------------------------------------------ every tick
    private void step() {
        long now = plugin.brains().now();
        for (Drop d : new ArrayList<>(drops)) {
            int down = 0, alive = 0;
            for (Man m : d.men) {
                if (!m.t.getNPC().isSpawned()) { if (!m.t.awayBriefly()) m.stage = 3; continue; }
                ElytraFlight f = m.t.brain().flight;
                alive++;
                if (m.stage == 0 && now - d.began > 4 && !f.riding()) {                // right above his place: down; somewhere else (a tree was in the way): flies there
                    m.stage = 1; m.since = now;
                    Location at = m.t.getNPC().getEntity().getLocation();
                    if (f.active() && !(Mount.flat(at, m.slot) < 3.5 && at.getY() - m.slot.getY() < 3 && f.alight())) f.perch(m.slot);
                }
                else if (m.stage == 1 && (!f.active() || now - m.since > 20 * 12)) { m.stage = 2; m.since = now; landed(d, m); }
                if (m.stage >= 2) down++;
            }
            if (down >= alive || now - d.began > 20 * 45) { end(d, true); }
        }
        if (drops.isEmpty() && task != null) { task.cancel(); task = null; }
    }

    private void landed(Drop d, Man m) {
        Entity e = m.t.getNPC().getEntity();
        ElytraFlight f = m.t.brain().flight;
        f.tint = null; f.quiet = false;
        Location at = e.getLocation();
        Block g = at.getBlock().getRelative(BlockFace.DOWN);
        if (!g.getType().isAir()) for (int i = 0; i < 12; i++) { double a = i * 0.5236; at.getWorld().spawnParticle(Particle.DUST_PILLAR, at.getX() + Math.cos(a) * 1.1, at.getY() + 0.1, at.getZ() + Math.sin(a) * 1.1, 2, 0.1, 0, 0.1, 0, g.getBlockData()); }
        at.getWorld().playSound(at, "item.mace.smash_ground", SoundCategory.PLAYERS, 0.7f, 0.9f + rng.nextFloat() * 0.3f);
        if (d.foe == null) { m.t.brain().duck(14 + rng.nextInt(8)); return; }
        m.t.brain().combat().suppressed = false;
        m.t.brain().scriptEnd();
        if (!m.t.combatOn()) m.t.setCombatMode("on");
        List<Entity> foes = plugin.brains().group(d.foe);
        foes.removeIf(x -> x.isDead() || x.getWorld() != at.getWorld() || x == e);
        foes.stream().min(Comparator.comparingDouble(x -> x.getLocation().distanceSquared(at) * (0.7 + rng.nextDouble() * 0.6))).ifPresent(x -> m.t.brain().combat().chargeAt(x));
    }

    /** Everybody's down. Without an enemy they stay in their ring, until they get an order. */
    private void end(Drop d, boolean hold) {
        drops.remove(d);
        Map<LifeTrait, Location> ring = new LinkedHashMap<>();
        for (Man m : d.men) {
            m.t.brain().flight.tint = null; m.t.brain().flight.quiet = false;
            if (!m.t.getNPC().isSpawned() || (d.foe != null && m.stage == 2)) continue;
            m.t.brain().combat().suppressed = false;
            m.t.brain().scriptEnd();
            if (d.foe == null && m.stage >= 1) ring.put(m.t, m.slot);
        }
        Player p = d.starter == null ? null : Bukkit.getPlayer(d.starter);
        if (hold && !ring.isEmpty()) {
            plugin.lineup().hold(d.starter, ring, false, () -> { });
            if (p != null) LifeCommand.say(p, "They're down, and wait for your orders. <gray>/npcx army lineup stop lets them go</gray>");
        }
    }

    void release(List<LifeTrait> ts) {
        for (Drop d : new ArrayList<>(drops)) {
            for (Man m : new ArrayList<>(d.men)) if (ts.contains(m.t)) { d.men.remove(m); ElytraFlight f = m.t.brain().flight; f.tint = null; f.quiet = false; m.t.brain().combat().suppressed = false; m.t.brain().scriptEnd(); }
            if (d.men.isEmpty()) drops.remove(d);
        }
    }

    void stopAll() { for (Drop d : new ArrayList<>(drops)) end(d, false); if (task != null) { task.cancel(); task = null; } }
}
