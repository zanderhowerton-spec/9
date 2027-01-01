package dev.npclife;

import net.citizensnpcs.api.npc.NPC;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

/**
 * Makes a boss of a soldier: a giant with a lot of health and a bar at the top of the screen, who hits harder, can hardly be pushed
 * around, and now and then jumps and comes down so hard that everybody round him is thrown into the air.
 */
final class BossManager {
    private static final class Boss { final LifeTrait t; BossBar bar; final Set<UUID> viewers = new HashSet<>(); long slam, downAt; boolean jumping; double top; Boss(LifeTrait t) { this.t = t; } }

    private final NPCLifePlugin plugin;
    private final Random rng = new Random();
    private final Map<Integer, Boss> bosses = new HashMap<>();
    private BukkitTask task;

    BossManager(NPCLifePlugin plugin) { this.plugin = plugin; }
    void start() { task = Bukkit.getScheduler().runTaskTimer(plugin, this::step, 20L, 1L); }

    static boolean is(LifeTrait t) { return t.opt("boss") != null; }
    private static double num(LifeTrait t, String k, double d) { String v = t.opt(k); if (v == null) return d; try { return Double.parseDouble(v); } catch (NumberFormatException ex) { return d; } }
    static boolean slamming;                                                     // that damage comes from the ground shaking, not from his sword
    /** How much harder he hits. */
    static double might(LifeTrait t) { return is(t) ? num(t, "might", 1) : 1; }

    private static final Set<Integer> changed = new HashSet<>();
    /** Health and weight, for the body he has right now. */
    static void dress(LifeTrait t, Player p) {
        boolean own = is(t) || t.opt("health") != null;
        if (!own && !changed.remove(t.getNPC().getId())) return;
        if (own) changed.add(t.getNPC().getId());
        AttributeInstance h = p.getAttribute(Attribute.MAX_HEALTH), k = p.getAttribute(Attribute.KNOCKBACK_RESISTANCE);
        double want = num(t, "health", 20);
        if (h != null && Math.abs(h.getBaseValue() - want) > 1e-6) { double part = p.getHealth() / h.getValue(); h.setBaseValue(want); if (p.getHealth() > 0) p.setHealth(Math.max(0.5, Math.min(h.getValue(), h.getValue() * part))); }
        double heavy = is(t) ? 0.75 : 0;
        if (k != null && Math.abs(k.getBaseValue() - heavy) > 1e-6) k.setBaseValue(heavy);
    }

    private Component name(LifeTrait t) { return Component.text(t.opt("boss").replace('_', ' '), color(t).text, TextDecoration.BOLD); }
    private static Paint color(LifeTrait t) { Paint p = Paint.of(t.opt("bosscolor") == null ? "purple" : t.opt("bosscolor")); return p == null ? Paint.PURPLE : p; }

    private void step() {
        long now = plugin.brains().now();
        if (now % 20 == 0) for (LifeTrait t : plugin.brains().all()) if (is(t) && t.getNPC().isSpawned()) bosses.computeIfAbsent(t.getNPC().getId(), k -> new Boss(t));
        for (Iterator<Boss> it = bosses.values().iterator(); it.hasNext();) {
            Boss b = it.next();
            if (!is(b.t) || (!b.t.getNPC().isSpawned() && !b.t.awayBriefly())) { hide(b); it.remove(); continue; }
            if (!(b.t.getNPC().isSpawned() && b.t.getNPC().getEntity() instanceof Player p)) continue;
            if (now % 4 == 0) bar(b, p);
            slam(b, p, now);
        }
    }

    private void bar(Boss b, Player p) {
        if (b.bar == null) b.bar = BossBar.bossBar(name(b.t), 1f, color(b.t).bar, BossBar.Overlay.NOTCHED_10);
        b.bar.name(name(b.t));
        b.bar.progress((float) Math.max(0, Math.min(1, p.getHealth() / p.getAttribute(Attribute.MAX_HEALTH).getValue())));
        Set<UUID> in = new HashSet<>();
        for (Player q : p.getWorld().getPlayers()) if (!Combat.isNpc(q) && q.getLocation().distanceSquared(p.getLocation()) < 70 * 70) { in.add(q.getUniqueId()); if (b.viewers.add(q.getUniqueId())) q.showBossBar(b.bar); }
        b.viewers.removeIf(id -> { if (in.contains(id)) return false; Player q = Bukkit.getPlayer(id); if (q != null) q.hideBossBar(b.bar); return true; });
    }

    private void hide(Boss b) { if (b.bar != null) for (UUID id : b.viewers) { Player q = Bukkit.getPlayer(id); if (q != null) q.hideBossBar(b.bar); } b.viewers.clear(); }

    // ------------------------------------------------------------------ the ground shakes
    private static double reach(LifeTrait t) { return 3.5 + 1.6 * Looks.scale(t); }

    private void slam(Boss b, Player p, long now) {
        Brain br = b.t.brain();
        Combat c = br.combat();
        if (b.jumping) {
            b.top = Math.max(b.top, p.getLocation().getY());
            if (now - b.downAt > 4 && Brain.feetOnBlock(p)) { b.jumping = false; if (b.top - p.getLocation().getY() > 0.8) crash(b, p); }
            else if (now - b.downAt > 60) b.jumping = false;
            return;
        }
        if (!c.engaged() || c.target == null || br.flight.active() || br.mount.riding() || now < b.slam || p.isInWater() || p.isHandRaised()) { if (b.slam == 0) b.slam = now + 60; return; }
        int close = 0;
        for (Entity e : p.getNearbyEntities(reach(b.t), 3, reach(b.t))) if (foe(b.t, e)) close++;
        if (close == 0 || !Brain.feetOnBlock(p) || Los.inWeb(p)) return;
        b.slam = now + (long) ((close > 2 ? 6 : 9) * 20 + rng.nextInt(80));
        b.jumping = true; b.downAt = now; b.top = p.getLocation().getY();
        Vector v = c.target.getLocation().toVector().subtract(p.getLocation().toVector()).setY(0);
        if (v.lengthSquared() > 0.01) v.normalize().multiply(0.18);
        br.launched(16);
        p.setVelocity(v.setY(0.62 + 0.06 * Math.min(4, Looks.scale(b.t))));
        p.getWorld().playSound(p.getLocation(), "entity.ravager.roar", SoundCategory.PLAYERS, 1.6f, 0.7f);
    }

    private static boolean foe(LifeTrait t, Entity e) {
        if (!(e instanceof LivingEntity) || e.isDead() || (e instanceof Player p && !Combat.isNpc(p) && (p.getGameMode() == org.bukkit.GameMode.CREATIVE || p.getGameMode() == org.bukkit.GameMode.SPECTATOR))) return false;
        if (!(e instanceof Player)) return false;
        String a = t.team(), b = NPCLifePlugin.get().teams().teamOf(e);
        return e == t.brain().combat().target || (a != null && b != null && !a.equalsIgnoreCase(b) && NPCLifePlugin.get().teams().areHostile(a, b));
    }

    private void crash(Boss b, Player p) {
        World w = p.getWorld();
        Location at = p.getLocation();
        double r = reach(b.t);
        Block g = at.getBlock().getRelative(BlockFace.DOWN);
        if (g.getType().isAir()) g = at.clone().add(0, -0.3, 0).getBlock();
        final var look = g.getType().isAir() ? Material.STONE.createBlockData() : g.getBlockData();
        w.playSound(at, "item.mace.smash_ground_heavy", SoundCategory.PLAYERS, 2f, 0.8f);
        for (int ring = 0; ring < 3; ring++) {                                      // a wave of dust running outwards
            final double q = r * (ring + 1) / 3;
            NPCLifePlugin.later(1 + ring * 2L, () -> { int n = (int) (q * 7); for (int i = 0; i < n; i++) { double a = i * 6.283 / n; w.spawnParticle(Particle.DUST_PILLAR, at.getX() + Math.cos(a) * q, at.getY() + 0.1, at.getZ() + Math.sin(a) * q, 2, 0.1, 0, 0.1, 0, look); } });
        }
        for (Entity e : p.getNearbyEntities(r, 3, r)) {
            if (!foe(b.t, e)) continue;
            LivingEntity v = (LivingEntity) e;
            Vector d = v.getLocation().toVector().subtract(at.toVector()).setY(0);
            double far = d.length();
            if (far > r) continue;
            slamming = true;
            try { v.damage(5 * (1 - 0.5 * far / r), p); } finally { slamming = false; }
            Vector push = (far < 0.1 ? new Vector(rng.nextDouble() - 0.5, 0, rng.nextDouble() - 0.5) : d).normalize().multiply(0.55 * (1.2 - far / r)).setY(0.55 + 0.25 * (1 - far / r));
            LifeTrait t = Combat.isNpc(v) ? trait(v) : null;
            if (t != null) t.brain().launched(14);
            v.setVelocity(push);
        }
    }

    private static LifeTrait trait(Entity e) { NPC n = net.citizensnpcs.api.CitizensAPI.getNPCRegistry().getNPC(e); return n != null && n.hasTrait(LifeTrait.class) ? n.getOrAddTrait(LifeTrait.class) : null; }

    /** He's down: everybody who had his bar hears and sees it. */
    void died(LifeTrait t, Entity killer) {
        Boss b = bosses.remove(t.getNPC().getId());
        if (b == null) return;
        Component by = killer == null ? Component.text("is down", NamedTextColor.GRAY) : Component.text("brought down by " + org.bukkit.ChatColor.stripColor(killer.getName()), NamedTextColor.GRAY);
        Title title = Title.title(name(t), by, Title.Times.times(Duration.ofMillis(200), Duration.ofMillis(3200), Duration.ofMillis(800)));
        for (UUID id : b.viewers) { Player q = Bukkit.getPlayer(id); if (q == null) continue; q.showTitle(title); q.playSound(q.getLocation(), "entity.ender_dragon.death", SoundCategory.MASTER, 0.5f, 1.2f); }
        hide(b);
    }

    void stopAll() { if (task != null) task.cancel(); for (Boss b : bosses.values()) hide(b); bosses.clear(); }

    // ------------------------------------------------------------------ /npcx boss
    static final String USAGE = "/npcx boss [name] [health=300] [size=2.5] [damage=1.5] [color=purple] [team=..|army=..]   |   /npcx boss off   (for the NPC you've selected)";

    void command(CommandSender s, String[] a, ArmyCommand army) {
        Map<String, String> opt = ArmyCommand.options(a, 1);
        for (String k : opt.keySet()) if (!List.of("health", "hp", "size", "damage", "color", "colour", "team", "army").contains(k)) { LifeCommand.err(s, "Unknown setting '" + k + "'. " + USAGE); return; }
        List<LifeTrait> ts = new ArrayList<>(army.orLed(s, a, opt));
        ts.removeIf(t -> !t.getNPC().isSpawned() || !(t.getNPC().getEntity() instanceof Player));
        String name = ShowManager.words(a, 1).replaceAll("\\S+=\\S+", "").trim().replaceAll("\\s+", "_");
        if (List.of("off", "none", "stop").contains(name.toLowerCase(Locale.ROOT))) {
            int n = 0;
            for (LifeTrait t : ts) { if (!is(t)) continue; n++; for (String k : new String[]{"boss", "bosscolor", "health", "might", "size"}) t.setOpt(k, null); Boss b = bosses.remove(t.getNPC().getId()); if (b != null) hide(b); Looks.dress(t); }
            LifeCommand.say(s, n > 0 ? "<white>" + n + "</white> of them " + (n == 1 ? "is" : "are") + " normal again." : "None of them is a boss.");
            return;
        }
        if (ts.isEmpty()) { LifeCommand.err(s, "Select an NPC first (look at it: /npc select). " + USAGE); return; }
        if (ts.size() > 8) { LifeCommand.err(s, "That would be " + ts.size() + " bosses. Select one (look at it: /npc select), or at most 8."); return; }
        double hp, size, dmg;
        try {
            hp = Math.max(1, Math.min(1024, Double.parseDouble(opt.getOrDefault("health", opt.getOrDefault("hp", "300")))));
            size = Math.max(0.5, Math.min(8, Double.parseDouble(opt.getOrDefault("size", "2.5"))));
            dmg = Math.max(0.1, Math.min(10, Double.parseDouble(opt.getOrDefault("damage", "1.5"))));
        } catch (NumberFormatException ex) { LifeCommand.err(s, "health=, size= and damage= must be numbers."); return; }
        String c = opt.getOrDefault("color", opt.getOrDefault("colour", "purple")).toLowerCase(Locale.ROOT);
        if (Paint.of(c) == null) { LifeCommand.err(s, "There's no colour '" + c + "'. Use " + String.join(", ", Paint.names()) + "."); return; }
        for (LifeTrait t : ts) {
            t.setOpt("boss", name.isEmpty() ? org.bukkit.ChatColor.stripColor(t.getNPC().getEntity().getName()) : name);
            t.setOpt("bosscolor", c); t.setOpt("health", String.valueOf(hp)); t.setOpt("might", String.valueOf(dmg)); t.setOpt("size", String.valueOf(size));
            Looks.dress(t);
            if (t.getNPC().getEntity() instanceof Player p) p.setHealth(p.getAttribute(Attribute.MAX_HEALTH).getValue());
        }
        Location at = ts.get(0).getNPC().getEntity().getLocation();
        at.getWorld().playSound(at, "entity.wither.spawn", SoundCategory.PLAYERS, 1f, 1.1f);
        LifeCommand.say(s, "<white>" + ts.get(0).opt("boss").replace('_', ' ') + "</white> is a boss now: " + (int) (hp / 2) + " hearts, " + size + " times as big, hits " + dmg + " times as hard. <gray>/npcx boss off</gray>");
    }
}
