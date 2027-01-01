package dev.npclife;

import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerAnimationEvent;
import org.bukkit.event.player.PlayerAnimationType;
import org.bukkit.event.player.PlayerToggleSneakEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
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

/** What an army does for the camera: volleys of arrows, a war cry, a bow, a salute, celebrating a win - or doing exactly what you do. */
final class ShowManager implements Listener {
    private final NPCLifePlugin plugin;
    private final Random rng = new Random();

    ShowManager(NPCLifePlugin plugin) { this.plugin = plugin; }
    void start() { Bukkit.getPluginManager().registerEvents(this, plugin); task = Bukkit.getScheduler().runTaskTimer(plugin, this::step, 1L, 1L); }
    private BukkitTask task;
    private long now() { return plugin.brains().now(); }

    /** The soldiers meant by that command who are alive, or null (and it said so). */
    private List<LifeTrait> who(CommandSender s, String[] a, Map<String, String> opt, ArmyCommand army) {
        List<LifeTrait> ts = army.orLed(s, a, opt);
        ts.removeIf(t -> !t.getNPC().isSpawned() || !(t.getNPC().getEntity() instanceof Player));
        if (!ts.isEmpty()) return ts;
        LifeCommand.err(s, "Nobody there (select soldiers, or add team=<name> / army=<name> / all).");
        return null;
    }

    private static boolean idle(LifeTrait t) { Brain b = t.brain(); return t.getNPC().isSpawned() && !b.combat().engaged() && !b.flight.active() && !b.escaping(); }

    // ------------------------------------------------------------------ celebrating
    private static final class Party { final LifeTrait t; final long until; final Color c; final boolean rockets; final boolean mine; long jump, swing, duck, shoot, turn; Party(LifeTrait t, long until, Color c, boolean rockets, boolean mine) { this.t = t; this.until = until; this.c = c; this.rockets = rockets; this.mine = mine; } }
    private final List<Party> parties = new ArrayList<>();

    /** They jump, swing their swords, crouch up and down, look at each other, and some let off a firework in their colour. */
    void celebrate(List<LifeTrait> ts, double seconds, Color c, boolean rockets) {
        long now = now();
        calm(ts);
        for (LifeTrait t : ts) {
            if (!t.getNPC().isSpawned()) continue;
            boolean mine = !t.brain().scripted;
            Party p = new Party(t, now + (long) (seconds * 20) - rng.nextInt(30), c, rockets, mine);
            if (mine && !t.brain().flight.active()) { t.brain().scriptBegin(); }
            long st = now + 4 + rng.nextInt(26);                                     // (it takes a moment until they see they've won)
            p.jump = st + rng.nextInt(14); p.swing = st + rng.nextInt(10); p.duck = st + 30 + rng.nextInt(120); p.shoot = st + 10 + rng.nextInt((int) Math.max(20, seconds * 20)); p.turn = st;
            parties.add(p);
        }
    }

    /** Enough of that. */
    void calm(List<LifeTrait> ts) { for (Iterator<Party> it = parties.iterator(); it.hasNext();) { Party p = it.next(); if (ts.contains(p.t)) { done(p); it.remove(); } } }

    private void done(Party p) { if (p.mine && p.t.brain().scripted && !plugin.busy(p.t)) { p.t.brain().stopLook(); p.t.brain().scriptEnd(); } }

    private void party(long now) {
        for (Iterator<Party> it = parties.iterator(); it.hasNext();) {
            Party p = it.next();
            Brain b = p.t.brain();
            if (now >= p.until || !p.t.getNPC().isSpawned() || b.combat().engaged()) { done(p); it.remove(); continue; }
            if (!(p.t.getNPC().getEntity() instanceof Player e)) continue;
            if (now >= p.shoot) { p.shoot = now + 90 + rng.nextInt(160); if (p.rockets && rng.nextDouble() < 0.3) { if (b.flight.active()) Fireworks.burst(e.getLocation(), p.c, 0); else Fireworks.from(e, p.c); } }
            if (b.flight.active()) continue;
            if (now >= p.jump) { if (b.grounded()) b.hop(); p.jump = now + 10 + rng.nextInt(rng.nextDouble() < 0.3 ? 50 : 14); }
            if (now >= p.swing) { b.swing(false); p.swing = now + 5 + rng.nextInt(16); }
            if (now >= p.duck) { b.duck(3); p.duck = rng.nextDouble() < 0.72 ? now + 6 : now + 60 + rng.nextInt(140); }
            if (now >= p.turn) {
                p.turn = now + 30 + rng.nextInt(50);
                LifeTrait o = parties.get(rng.nextInt(parties.size())).t;
                if (o != p.t && o.getNPC().isSpawned() && o.getNPC().getEntity().getLocation().distance(e.getLocation()) < 14) b.manualLookEntity(o.getNPC().getEntity());
                else b.manualLookAngles(e.getLocation().getYaw() + (rng.nextFloat() - 0.5f) * 140, -12 + rng.nextFloat() * 14);
            }
        }
    }

    // ------------------------------------------------------------------ commands
    void command(CommandSender s, String[] a, ArmyCommand army) {
        String what = a[1].toLowerCase(Locale.ROOT);
        Map<String, String> opt = ArmyCommand.options(a, 2);
        String arg = a.length > 2 && !a[2].contains("=") && !List.of("all", "selected").contains(a[2].toLowerCase(Locale.ROOT)) ? a[2] : null;
        switch (what) {
            case "volley" -> volley(s, a, opt, army);
            case "mimic", "copy" -> mimic(s, a, opt, army);
            case "celebrate", "party" -> {
                List<LifeTrait> ts = who(s, a, opt, army);
                if (ts == null) return;
                double sec = num(arg, 10);
                ts.removeIf(t -> t.brain().combat().engaged());
                celebrate(ts, Math.max(2, Math.min(600, sec)), ts.isEmpty() ? null : plugin.teams().paint(ts.get(0).team() != null ? ts.get(0).team() : ts.get(0).armyName()).color, !"no".equalsIgnoreCase(opt.get("fireworks")));
                LifeCommand.say(s, "<white>" + ts.size() + "</white> of them celebrate.");
            }
            case "bow" -> {
                List<LifeTrait> ts = who(s, a, opt, army);
                if (ts == null) return;
                int ticks = (int) (Math.max(0.5, Math.min(60, num(arg, 1.6))) * 20);
                face(s, ts);
                for (LifeTrait t : ts) if (idle(t)) NPCLifePlugin.later(18 + rng.nextInt(5), () -> t.brain().duck(ticks));
                LifeCommand.say(s, "<white>" + ts.size() + "</white> of them bow.");
            }
            case "salute" -> {
                List<LifeTrait> ts = who(s, a, opt, army);
                if (ts == null) return;
                long ticks = (long) (Math.max(1, Math.min(600, num(arg, 4))) * 20);
                face(s, ts);
                for (LifeTrait t : ts) NPCLifePlugin.later(16 + rng.nextInt(4), () -> { if (idle(t) && Poses.set(t, "salute")) NPCLifePlugin.later(ticks + rng.nextInt(5), () -> { if ("salute".equals(Poses.of(t))) Poses.end(t); }); });
                LifeCommand.say(s, "<white>" + ts.size() + "</white> of them salute" + (s instanceof Player ? " you" : "") + ".");
            }
            case "warcry", "battlecry", "roar" -> {
                List<LifeTrait> ts = who(s, a, opt, army);
                if (ts == null) return;
                cry(ts, a.length > 2 && !a[2].contains("=") && !a[2].equalsIgnoreCase("all") ? words(a, 2) : null);
                LifeCommand.say(s, "<white>" + ts.size() + "</white> of them beat their shields and roar.");
            }
            case "chant", "shout" -> {
                String text = words(a, 2);
                if (text.isBlank()) { LifeCommand.err(s, "/npcx army chant <text> [team=..|army=..|all]"); return; }
                List<LifeTrait> ts = who(s, a, opt, army);
                if (ts == null) return;
                chant(ts, text, 3);
                LifeCommand.say(s, "<white>" + ts.size() + "</white> of them shout: " + text);
            }
            case "wall", "shieldwall", "advance" -> wall(s, a, opt, army);
            case "write", "spell" -> write(s, a, opt, army);
            default -> { }
        }
    }

    private static double num(String v, double d) { if (v == null) return d; return Double.parseDouble(v); }

    /** The words of a command from there on, without team=, army=, all. */
    static String words(String[] a, int from) {
        StringBuilder b = new StringBuilder();
        for (int i = from; i < a.length; i++) if (!a[i].startsWith("team=") && !a[i].startsWith("army=") && !a[i].equalsIgnoreCase("all") && !a[i].equalsIgnoreCase("selected")) b.append(b.length() > 0 ? " " : "").append(a[i]);
        return b.toString();
    }

    /** They turn to whoever gives the order (not the ones who stand in line: they look where the line looks). */
    private void face(CommandSender s, List<LifeTrait> ts) {
        if (!(s instanceof Player p)) return;
        for (LifeTrait t : ts) if (idle(t) && !plugin.lineup().has(t) && t.getNPC().getEntity().getWorld() == p.getWorld()) t.brain().manualLookEntity(p);
    }

    private static Color color(LifeTrait t) { return NPCLifePlugin.get().teams().paint(t.team() != null ? t.team() : t.armyName()).color; }

    /** Three beats on the shield, all together, then a roar and the weapons in the air. */
    void cry(List<LifeTrait> ts, String text) {
        for (int beat : new int[]{0, 12, 24, 30, 36}) NPCLifePlugin.later(6 + beat, () -> {
            int n = 0;
            for (LifeTrait t : ts) {
                if (!idle(t)) continue;
                t.brain().swing(false);
                if (n++ % Math.max(1, ts.size() / 10) == 0) { Location l = t.getNPC().getEntity().getLocation(); l.getWorld().playSound(l, "item.shield.block", SoundCategory.PLAYERS, 1.1f, 0.75f + rng.nextFloat() * 0.15f); }
            }
        });
        NPCLifePlugin.later(52, () -> {
            int n = 0;
            for (LifeTrait t : ts) {
                if (!idle(t)) continue;
                if (n % Math.max(1, ts.size() / 6) == 0) { Location l = t.getNPC().getEntity().getLocation(); l.getWorld().playSound(l, "entity.ravager.roar", SoundCategory.PLAYERS, 0.9f, 1.15f + rng.nextFloat() * 0.25f); }
                n++;
                if (Poses.set(t, rng.nextDouble() < 0.5 ? "raise" : "present")) NPCLifePlugin.later(26 + rng.nextInt(12), () -> { String p = Poses.of(t); if ("raise".equals(p) || "present".equals(p)) Poses.end(t); });
                if (rng.nextDouble() < 0.5) NPCLifePlugin.later(rng.nextInt(12), () -> { if (idle(t)) t.brain().hop(); });
            }
            if (text != null && !text.isBlank()) chant(ts, text, 1);
        });
    }

    /** Everybody the same words at the same moment, over their heads. In a big crowd only some of the bubbles, or nobody could read them. */
    void chant(List<LifeTrait> ts, String text, int times) {
        List<LifeTrait> loud = new ArrayList<>(ts);
        java.util.Collections.shuffle(loud, rng);
        List<LifeTrait> some = loud.subList(0, Math.min(loud.size(), Math.max(6, loud.size() / 4)));
        for (int i = 0; i < times; i++) NPCLifePlugin.later(1 + i * 34L, () -> {
            for (LifeTrait t : some) if (t.getNPC().isSpawned()) plugin.talk().say(t, text.toUpperCase(Locale.ROOT), 1.25, true);
            for (LifeTrait t : ts) if (idle(t)) { t.brain().swing(false); if (rng.nextDouble() < 0.6) t.brain().hop(); }
            if (!ts.isEmpty() && ts.get(0).getNPC().isSpawned()) { Location l = ts.get(0).getNPC().getEntity().getLocation(); l.getWorld().playSound(l, "entity.evoker.celebrate", SoundCategory.PLAYERS, 1.6f, 0.7f); }
        });
    }

    // ------------------------------------------------------------------ volleys
    private final class Volley {
        final List<LifeTrait> ts;
        final String foe;
        final Location at;
        final int waves;
        final double pause, spread;
        final boolean fire;
        final Map<LifeTrait, Vector> aim = new HashMap<>();
        final Map<LifeTrait, Double> power = new HashMap<>();
        int wave;
        long next;
        int phase;                                                                  // 0 aim, 1 draw, 2 loose
        Volley(List<LifeTrait> ts, String foe, Location at, int waves, double pause, double spread, boolean fire) { this.ts = ts; this.foe = foe; this.at = at; this.waves = waves; this.pause = pause; this.spread = spread; this.fire = fire; }
    }
    private final List<Volley> volleys = new ArrayList<>();
    private static final String VOLLEY = "/npcx army volley <enemyTeam|enemyArmy|player|here|x y z> [waves=3] [pause=2] [fire=yes|no] [spread=2.5] [team=..|army=..|all]   |   army volley stop";

    /** army volley: everyone draws, holds, and lets go together - a cloud of arrows in a high arc. */
    private void volley(CommandSender s, String[] a, Map<String, String> opt, ArmyCommand army) {
        if (a.length < 3 || a[2].contains("=")) { LifeCommand.err(s, VOLLEY); return; }
        if (List.of("stop", "off", "end").contains(a[2].toLowerCase(Locale.ROOT))) { int n = volleys.size(); for (Volley v : new ArrayList<>(volleys)) end(v); LifeCommand.say(s, n > 0 ? "They put their bows away." : "Nobody is shooting volleys."); return; }
        for (String k : opt.keySet()) if (!List.of("waves", "pause", "fire", "spread", "team", "army").contains(k)) { LifeCommand.err(s, "Unknown setting '" + k + "'. " + VOLLEY); return; }
        List<LifeTrait> ts = who(s, a, opt, army);
        if (ts == null) return;
        ts.removeIf(t -> !idle(t) || t.brain().mount.riding());
        if (ts.isEmpty()) { LifeCommand.err(s, "None of them can shoot right now (they're fighting, flying or on horseback)."); return; }
        World w = ts.get(0).getNPC().getEntity().getWorld();
        Location to = null;
        String foe = null;
        if (a.length >= 5 && isNum(a[2]) && isNum(a[3]) && isNum(a[4])) to = new Location(w, Double.parseDouble(a[2]), Double.parseDouble(a[3]), Double.parseDouble(a[4]));
        else if (List.of("here", "look", "there").contains(a[2].toLowerCase(Locale.ROOT))) {
            if (!(s instanceof Player p)) { LifeCommand.err(s, "Players only - or give x y z."); return; }
            var r = p.getWorld().rayTraceBlocks(p.getEyeLocation(), p.getEyeLocation().getDirection(), 160, org.bukkit.FluidCollisionMode.ALWAYS, true);   // where you look
            to = r == null ? p.getLocation() : r.getHitPosition().toLocation(p.getWorld());
        } else {
            foe = a[2].toLowerCase(Locale.ROOT);
            List<Entity> es = plugin.brains().group(a[2]);
            es.removeIf(e -> e.getWorld() != w);
            for (LifeTrait t : ts) es.remove(t.getNPC().getEntity());
            if (es.isEmpty()) { LifeCommand.err(s, "No team, army or player called '" + a[2] + "' is here right now."); return; }
        }
        try {
            Volley v = new Volley(ts, foe, to, (int) Math.max(1, Math.min(50, num(opt.get("waves"), 3))), Math.max(0.3, Math.min(30, num(opt.get("pause"), 2))), Math.max(0, Math.min(20, num(opt.get("spread"), 2.5))), List.of("yes", "true", "on").contains(opt.getOrDefault("fire", "no").toLowerCase(Locale.ROOT)));
            for (Volley x : new ArrayList<>(volleys)) if (x.ts.stream().anyMatch(ts::contains)) end(x);
            v.next = now() + 2;
            volleys.add(v);
            LifeCommand.say(s, "<white>" + ts.size() + "</white> archers, <white>" + v.waves + "</white> volley" + (v.waves == 1 ? "" : "s") + (v.fire ? " of burning arrows" : "") + ". <gray>/npcx army volley stop</gray>");
        } catch (NumberFormatException ex) { LifeCommand.err(s, "waves=, pause= and spread= must be numbers."); }
    }

    private static boolean isNum(String x) { try { Double.parseDouble(x); return true; } catch (NumberFormatException ex) { return false; } }

    private void volley(Volley v, long now) {
        v.ts.removeIf(t -> { if (idle(t)) return false; Props.take(t); return true; });
        if (v.ts.isEmpty()) { end(v); return; }
        if (now < v.next) return;
        switch (v.phase) {
            case 0 -> {                                                              // turn that way, bows up
                List<Entity> foes = v.foe == null ? List.of() : plugin.brains().group(v.foe);
                World w = v.ts.get(0).getNPC().getEntity().getWorld();
                List<Entity> here = new ArrayList<>(foes);
                here.removeIf(e -> e.getWorld() != w);
                if (v.foe != null && here.isEmpty()) { end(v); return; }
                v.aim.clear(); v.power.clear();
                for (LifeTrait t : v.ts) {
                    Player p = (Player) t.getNPC().getEntity();
                    Location to = v.at != null ? v.at.clone() : here.get(rng.nextInt(here.size())).getLocation();
                    to.add(rng.nextGaussian() * v.spread * (v.at != null ? 1.4 : 0.6), 0, rng.nextGaussian() * v.spread * (v.at != null ? 1.4 : 0.6));
                    double[] l = lob(p.getEyeLocation().toVector(), to.toVector(), 44 + rng.nextDouble() * 9);
                    if (l == null) continue;
                    v.aim.put(t, new Vector(l[0], l[1], l[2])); v.power.put(t, l[3]);
                    if (!Props.has(t)) Props.give(t, new ItemStack(Material.BOW));
                    Location look = p.getEyeLocation().add(new Vector(l[0], l[1], l[2]).multiply(20));
                    if (!t.brain().scripted) t.brain().scriptBegin();
                    t.brain().manualLookAt(look);
                }
                if (v.aim.isEmpty()) { end(v); return; }
                v.phase = 1; v.next = now + 22;
            }
            case 1 -> {                                                              // draw - nearly all at once - and hold
                for (LifeTrait t : v.aim.keySet()) NPCLifePlugin.later(1 + rng.nextInt(5), () -> {
                    if (!idle(t) || !(t.getNPC().getEntity() instanceof Player p) || !Props.has(t)) return;
                    AnimUtil.setUsingHeldItem(t.getNPC(), true);
                    if (rng.nextInt(3) == 0) p.getWorld().playSound(p.getLocation(), "item.crossbow.loading_middle", SoundCategory.PLAYERS, 0.5f, 0.7f);
                });
                v.phase = 2; v.next = now + 34;
            }
            default -> {                                                             // loose!
                for (LifeTrait t : v.aim.keySet()) NPCLifePlugin.later(rng.nextInt(4) + 1, () -> loose(v, t));
                v.wave++;
                if (v.wave >= v.waves) { v.phase = 0; v.next = Long.MAX_VALUE; NPCLifePlugin.later(24, () -> end(v)); }
                else { v.phase = 0; v.next = now + (long) (v.pause * 20); }
            }
        }
    }

    private void loose(Volley v, LifeTrait t) {
        if (!t.getNPC().isSpawned() || !(t.getNPC().getEntity() instanceof Player p)) return;
        AnimUtil.setUsingHeldItem(t.getNPC(), false);
        AnimUtil.play(p, "STOP_USE_ITEM");
        Vector d = v.aim.get(t);
        if (d == null || !Props.has(t)) return;
        Arrow a = p.launchProjectile(Arrow.class, d.clone().multiply(v.power.getOrDefault(t, 2.0)));
        a.setPickupStatus(AbstractArrow.PickupStatus.DISALLOWED);
        a.setCritical(!v.fire);
        if (v.fire) { a.setFireTicks(20 * 30); a.setVisualFire(true); }
        p.getWorld().playSound(p.getLocation(), "entity.arrow.shoot", SoundCategory.PLAYERS, 1f, 1.1f + rng.nextFloat() * 0.25f);
    }

    private void end(Volley v) {
        volleys.remove(v);
        for (LifeTrait t : v.ts) {
            AnimUtil.setUsingHeldItem(t.getNPC(), false);
            Props.take(t);
            if (t.getNPC().isSpawned() && t.brain().scripted && !plugin.busy(t)) { t.brain().stopLook(); t.brain().scriptEnd(); }
        }
    }

    /** At that angle: how hard it has to be shot to come down there. {direction x, y, z, speed}, or null if it's too far. */
    static double[] lob(Vector from, Vector to, double deg) {
        double dx = to.getX() - from.getX(), dz = to.getZ() - from.getZ(), dy = to.getY() - from.getY(), h = Math.max(1, Math.hypot(dx, dz)), th = Math.toRadians(deg);
        for (int k = 0; k < 4; k++, th += Math.toRadians(4)) {
            double lo = 0.3, hi = 3.3;
            if (land(hi, th, h) < dy) continue;
            for (int i = 0; i < 22; i++) { double m = (lo + hi) / 2; if (land(m, th, h) < dy) lo = m; else hi = m; }
            return new double[]{dx / h * Math.cos(th), Math.sin(th), dz / h * Math.cos(th), hi};
        }
        return null;
    }

    /** The height of an arrow shot like that when it has come so far. */
    private static double land(double v, double th, double far) {
        double x = 0, y = 0, vx = Math.cos(th) * v, vy = Math.sin(th) * v;
        for (int t = 0; t < 400; t++) {
            double px = x, py = y;
            x += vx; y += vy; vx *= 0.99; vy = vy * 0.99 - 0.05;
            if (x >= far) return py + (y - py) * (far - px) / Math.max(1e-6, x - px);
            if (y < -200) break;
        }
        return -1000;
    }

    // ------------------------------------------------------------------ shield wall
    private static final String WALL = "/npcx army wall [blocks=20] [speed=slow|normal|<blocks a second>] [shields=yes|no] [team=..|army=..|all]   |   army wall stop   (they have to stand in line first: /npcx army lineup)";

    private void wall(CommandSender s, String[] a, Map<String, String> opt, ArmyCommand army) {
        for (String k : opt.keySet()) if (!List.of("blocks", "speed", "shields", "team", "army").contains(k)) { LifeCommand.err(s, "Unknown setting '" + k + "'. " + WALL); return; }
        boolean stop = a.length > 2 && List.of("stop", "halt", "hold").contains(a[2].toLowerCase(Locale.ROOT));
        List<LifeTrait> ts = who(s, a, opt, army);
        if (ts == null) return;
        List<LineupManager.Line> lines = plugin.lineup().of(ts);
        if (lines.isEmpty()) { LifeCommand.err(s, "They don't stand in line. First: /npcx army lineup team=<name>, then /npcx army wall"); return; }
        if (stop) { for (LineupManager.Line l : lines) { plugin.lineup().halt(l); plugin.lineup().advance(l, 0, 0.1, false); plugin.lineup().halt(l); } LifeCommand.say(s, "They stop, and lower their shields."); return; }
        double blocks, v;
        String sp = opt.getOrDefault("speed", "slow").toLowerCase(Locale.ROOT);
        try {
            blocks = Math.max(0, Math.min(300, num(a.length > 2 && isNum(a[2]) ? a[2] : opt.get("blocks"), 20)));
            v = sp.equals("slow") ? 1.7 : sp.equals("normal") || sp.equals("walk") ? 2.9 : Math.max(0.4, Math.min(3.6, Double.parseDouble(sp)));
        } catch (NumberFormatException ex) { LifeCommand.err(s, WALL); return; }
        boolean shields = !List.of("no", "off", "false").contains(opt.getOrDefault("shields", "yes").toLowerCase(Locale.ROOT));
        int n = 0, with = 0;
        for (LineupManager.Line l : lines) { plugin.lineup().advance(l, blocks, v / 20, shields); n += l.standing(); }
        for (LifeTrait t : ts) if (t.getNPC().getEntity() instanceof Player p && p.getInventory().getItemInOffHand().getType() == Material.SHIELD) with++;
        LifeCommand.say(s, "<white>" + n + "</white> soldier(s) " + (shields ? "raise their shields and " : "") + "walk forward in step, " + (int) blocks + " blocks." + (shields && with == 0 ? " <yellow>None of them has a shield in the off hand.</yellow>" : "") + " <gray>/npcx army wall stop | /npcx army attack</gray>");
    }

    // ------------------------------------------------------------------ writing on the ground
    private void write(CommandSender s, String[] a, Map<String, String> opt, ArmyCommand army) {
        String text = words(a, 2).replaceAll("\\S+=\\S+", "").trim();
        if (text.isBlank() || !(s instanceof Player p)) { LifeCommand.err(s, "/npcx army write <text> [spacing=2] [team=..|army=..|all]   (they stand so that it can be read from above and behind you)"); return; }
        String bad = Shapes.cannot(text);
        if (bad != null) { LifeCommand.err(s, "They can only write letters, numbers and ! ? + - . # < - not '" + bad + "'."); return; }
        List<LifeTrait> ts = who(s, a, opt, army);
        if (ts == null) return;
        ts.removeIf(t -> t.getNPC().getEntity().getWorld() != p.getWorld());
        double gap;
        try { gap = Math.max(1, Math.min(8, num(opt.get("spacing"), 2))); } catch (NumberFormatException ex) { LifeCommand.err(s, "spacing= must be a number."); return; }
        List<double[]> at = Shapes.word(text, ts.size(), gap);
        double low = at.stream().mapToDouble(m -> m[1]).min().orElse(0), r = Math.toRadians(p.getLocation().getYaw()), fx = -Math.sin(r), fz = Math.cos(r), ahead = 7 - low;
        Map<LifeTrait, Location> places = new java.util.LinkedHashMap<>();
        List<LifeTrait> free = new ArrayList<>(ts);
        for (double[] m : at) {
            double x = p.getLocation().getX() + fx * (ahead + m[1]) - fz * m[0], z = p.getLocation().getZ() + fz * (ahead + m[1]) + fx * m[0];
            Location g = Ground.nearest(p.getWorld(), x, z, p.getLocation().getBlockY());
            if (g == null) continue;
            if (Mount.flat(g, new Location(p.getWorld(), x, 0, z)) < 1) { g.setX(x); g.setZ(z); }
            g.setYaw(HeadUtil.wrap(p.getLocation().getYaw() + 180));
            LifeTrait best = free.stream().min(Comparator.comparingDouble(t -> t.getNPC().getEntity().getLocation().distanceSquared(g))).orElse(null);
            if (best == null) break;
            free.remove(best);
            places.put(best, g);
        }
        plugin.lineup().hold(p.getUniqueId(), places, false, () -> LifeCommand.say(s, "<white>" + text + "</white> - they stand. <gray>/npcx army lineup stop lets them go</gray>"));
        LifeCommand.say(s, "<white>" + places.size() + "</white> soldier(s) write <white>" + text + "</white> on the ground in front of you." + (ts.size() < Shapes.needs(text) ? " <yellow>It takes about " + Shapes.needs(text) + " of them to write that properly.</yellow>" : ""));
    }

    // ------------------------------------------------------------------ copying you
    private static final class Copy { final Player p; final List<LifeTrait> ts; final Map<LifeTrait, Location> from = new HashMap<>(); final Map<LifeTrait, Integer> late = new HashMap<>(); final Location start; final boolean move; final java.util.ArrayDeque<Location> track = new java.util.ArrayDeque<>(); boolean wasUp; Copy(Player p, List<LifeTrait> ts, boolean move) { this.p = p; this.ts = ts; this.move = move; start = p.getLocation(); } }
    private final List<Copy> copies = new ArrayList<>();

    /** army mimic on|off [move=no]: they do everything you do - walk, jump, crouch, hit, look. */
    private void mimic(CommandSender s, String[] a, Map<String, String> opt, ArmyCommand army) {
        if (!(s instanceof Player p)) { LifeCommand.err(s, "Players only."); return; }
        if (a.length > 2 && List.of("off", "stop", "no").contains(a[2].toLowerCase(Locale.ROOT))) { int n = 0; for (Copy c : new ArrayList<>(copies)) if (c.p == p) { n += c.ts.size(); end(c); } LifeCommand.say(s, n > 0 ? "They go back to being themselves." : "Nobody is copying you."); return; }
        List<LifeTrait> ts = who(s, a, opt, army);
        if (ts == null) return;
        ts.removeIf(t -> t.getNPC().getEntity().getWorld() != p.getWorld() || t.brain().flight.active() || t.brain().mount.riding());
        if (ts.isEmpty()) { LifeCommand.err(s, "None of them can right now (flying, on horseback or in another world)."); return; }
        for (Copy c : new ArrayList<>(copies)) if (c.p == p) end(c);
        plugin.release(ts, null);
        Copy c = new Copy(p, ts, !List.of("no", "off", "false").contains(opt.getOrDefault("move", "yes").toLowerCase(Locale.ROOT)));
        for (LifeTrait t : ts) { t.brain().scriptBegin(); t.brain().combat().suppressed = true; c.from.put(t, t.getNPC().getEntity().getLocation()); c.late.put(t, 1 + rng.nextInt(3)); }
        copies.add(c);
        LifeCommand.say(s, "<white>" + ts.size() + "</white> of them do what you do now: walk, jump, crouch, hit, look about. <gray>/npcx army mimic off</gray>");
    }

    private void end(Copy c) { copies.remove(c); for (LifeTrait t : c.ts) { t.brain().combat().suppressed = false; t.brain().setManualSneak(false); t.brain().setManualSprint(false); t.brain().scriptEnd(); } }

    boolean copying(LifeTrait t) { for (Copy c : copies) if (c.ts.contains(t)) return true; return false; }

    private void copy(Copy c, long now) {
        if (!c.p.isOnline() || c.ts.isEmpty()) { end(c); return; }
        Location l = c.p.getLocation();
        if (l.getWorld() != c.start.getWorld()) { end(c); return; }
        c.track.addFirst(l.clone());
        while (c.track.size() > 8) c.track.removeLast();
        boolean up = l.getY() - (c.track.size() > 1 ? new ArrayList<>(c.track).get(1).getY() : l.getY()) > 0.3;
        boolean jump = up && !c.wasUp;
        c.wasUp = up;
        List<Location> tr = new ArrayList<>(c.track);
        for (Iterator<LifeTrait> it = c.ts.iterator(); it.hasNext();) {
            LifeTrait t = it.next();
            if (!t.getNPC().isSpawned()) { if (!t.away()) it.remove(); continue; }
            if (!(t.getNPC().getEntity() instanceof Player e) || e.getWorld() != l.getWorld()) continue;
            int late = c.late.get(t);
            Location m = tr.get(Math.min(late, tr.size() - 1)), me = e.getLocation(), f = c.from.get(t);
            HeadUtil.apply(e, m.getYaw(), m.getPitch(), false);
            if (jump) NPCLifePlugin.later(late, () -> { if (t.getNPC().isSpawned() && t.brain().grounded()) t.brain().hop(); });
            if (!c.move) continue;
            double dx = f.getX() + m.getX() - c.start.getX() - me.getX(), dz = f.getZ() + m.getZ() - c.start.getZ() - me.getZ(), d = Math.hypot(dx, dz);
            if (d > 12) { f.setX(me.getX() - m.getX() + c.start.getX()); f.setZ(me.getZ() - m.getZ() + c.start.getZ()); continue; }   // a wall held him up: goes on from where he is
            if (d < 0.02) continue;
            double v = Math.min(d * 0.55, 0.42);
            t.brain().launched(4);
            e.setVelocity(new Vector(dx / d * v, e.getVelocity().getY(), dz / d * v));
            boolean sprint = c.p.isSprinting();
            if (t.brain().manualSprint() != sprint) t.brain().setManualSprint(sprint);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSneak(PlayerToggleSneakEvent e) { for (Copy c : copies) if (c.p == e.getPlayer()) for (LifeTrait t : c.ts) NPCLifePlugin.later(c.late.get(t), () -> { if (copies.contains(c)) t.brain().setManualSneak(e.isSneaking()); }); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSwing(PlayerAnimationEvent e) {
        boolean off = e.getAnimationType() == PlayerAnimationType.OFF_ARM_SWING;
        for (Copy c : copies) if (c.p == e.getPlayer()) for (LifeTrait t : c.ts) NPCLifePlugin.later(c.late.get(t), () -> { if (t.getNPC().isSpawned()) t.brain().swing(off); });
    }

    // ------------------------------------------------------------------ every tick
    private void step() {
        long now = now();
        party(now);
        for (Volley v : new ArrayList<>(volleys)) try { volley(v, now); } catch (RuntimeException ex) { plugin.getLogger().log(java.util.logging.Level.WARNING, "Volley", ex); end(v); }
        for (Copy c : new ArrayList<>(copies)) try { copy(c, now); } catch (RuntimeException ex) { plugin.getLogger().log(java.util.logging.Level.WARNING, "Mimic", ex); end(c); }
        if (now % 20 == 0) Bodies.tick(now);
    }

    void release(List<LifeTrait> ts) {
        calm(ts);
        for (Volley v : new ArrayList<>(volleys)) for (LifeTrait t : ts) if (v.ts.remove(t)) { AnimUtil.setUsingHeldItem(t.getNPC(), false); Props.take(t); }
        for (Copy c : copies) for (LifeTrait t : ts) if (c.ts.remove(t)) { t.brain().combat().suppressed = false; t.brain().setManualSneak(false); t.brain().scriptEnd(); }
    }

    void stopAll() {
        if (task != null) task.cancel();
        for (Volley v : new ArrayList<>(volleys)) end(v);
        for (Copy c : new ArrayList<>(copies)) end(c);
        for (Party p : parties) done(p);
        parties.clear();
        Poses.endAll();
        Bodies.clear(null, null);
        Looks.hearts(false);
    }
}
