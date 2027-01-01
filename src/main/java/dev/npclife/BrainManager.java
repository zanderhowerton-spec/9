package dev.npclife;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * ONE repeating task drives every NPC. Per tick each brain does only cheap work (head easing, expiry checks);
 * decisions happen every ~0.6-3 s per NPC. Brains with no real player nearby are skipped entirely.
 */
final class BrainManager {
    private final NPCLifePlugin plugin;
    private final Set<LifeTrait> traits = new LinkedHashSet<>();
    private BukkitTask task;
    private long tick;

    BrainManager(NPCLifePlugin plugin) { this.plugin = plugin; }

    void start() { Cleanup.load(); task = Bukkit.getScheduler().runTaskTimer(plugin, this::run, 1L, 1L); }

    void setFlyersDown() { for (LifeTrait t : new ArrayList<>(traits)) try { t.brain().flight.setDown(); } catch (Throwable ex) { /* then it drops down after the restart */ } }

    void stop() {
        if (task != null) task.cancel();
        try { Cleanup.stop(); } catch (Throwable ex) { plugin.getLogger().log(java.util.logging.Level.WARNING, "Putting blocks back", ex); }
        for (LifeTrait t : new ArrayList<>(traits)) try { t.brain().shutdown(); } catch (Throwable ex) { plugin.getLogger().log(java.util.logging.Level.WARNING, "Shutting down " + t.getNPC().getName(), ex); }
        traits.clear();
    }

    List<Entity> members(String group, LifeTrait self) {
        List<Entity> out = new ArrayList<>();
        Entity me = self.getNPC().isSpawned() ? self.getNPC().getEntity() : null;
        if (me == null) return out;
        for (LifeTrait o : traits) {
            if (o == self || !group.equalsIgnoreCase(o.group()) || !o.getNPC().isSpawned()) continue;
            Entity oe = o.getNPC().getEntity();
            if (oe.getWorld() == me.getWorld() && oe.getLocation().distanceSquared(me.getLocation()) <= 40 * 40) out.add(oe);
        }
        return out;
    }

    List<Entity> shopkeepers(LifeTrait self, double range) {
        List<Entity> out = new ArrayList<>();
        Entity me = self.getNPC().isSpawned() ? self.getNPC().getEntity() : null;
        if (me == null) return out;
        for (LifeTrait o : traits) {
            if (o == self || !"shopkeeper".equalsIgnoreCase(o.personalityName()) || !o.getNPC().isSpawned()) continue;
            Entity oe = o.getNPC().getEntity();
            if (oe.getWorld() == me.getWorld() && oe.getLocation().distanceSquared(me.getLocation()) <= range * range) out.add(oe);
        }
        return out;
    }

    // ---- combat support
    private final List<Entity> pool = new ArrayList<>();

    List<Entity> pool() { return pool; }
    long now() { return tick; }

    private void rebuildPool() {
        pool.clear();
        for (Player p : Bukkit.getOnlinePlayers()) if (p.getGameMode() != GameMode.SPECTATOR) pool.add(p);
        for (LifeTrait t : traits) if (t.team() != null && t.getNPC().isSpawned()) pool.add(t.getNPC().getEntity());
    }

    private static boolean sameTeam(LifeTrait a, LifeTrait b) { return a.team() != null && a.team().equalsIgnoreCase(b.team()); }

    private final java.util.Map<String, Long> cueUntil = new java.util.HashMap<>();

    /**
     * An enemy came near the team: everyone with potions gets a cue to pot up - all within about a second of each other,
     * but each at its own moment (4-30 ticks plus a per-NPC offset), so it never happens on the same tick. False if the
     * team was cued recently (the caller then just pots on its own).
     */
    boolean potCue(Combat self, Entity hostile) {
        String team = self.t.team();
        if (team == null || tick < cueUntil.getOrDefault(team, 0L)) return false;
        cueUntil.put(team, tick + 20 * 25);
        for (LifeTrait o : traits) {
            if (!o.getNPC().isSpawned() || (o != self.t && !sameTeam(self.t, o))) continue;
            Combat oc = o.brain().combat();
            oc.util.cuePotions(tick + 4 + oc.rng.nextInt(27) + o.getNPC().getId() % 5);
        }
        return true;
    }

    /** One NPC met the enemy: EVERY teammate in range heads for it. */
    void alertAllies(Combat self, Entity victim) {
        double r = Combat.cfg("alert-radius", 120);
        for (LifeTrait o : traits) {
            if (o == self.t || !sameTeam(self.t, o) || !o.getNPC().isSpawned() || !o.combatOn()) continue;
            Entity e = o.getNPC().getEntity();
            if (e.getWorld() != victim.getWorld() || e.getLocation().distance(victim.getLocation()) > r) continue;
            o.brain().combat().alertTarget(victim);
        }
    }

    /** A teammate that is still really on an enemy: first choice one on the same target, else the nearest enemy within range. Null if none. */
    Combat teammateOnTarget(Combat self, double range) {
        if (self.me == null || self.t.team() == null) return null;
        Combat best = null;
        double bestD = range;
        for (LifeTrait o : traits) {
            if (o == self.t || !sameTeam(self.t, o) || !o.getNPC().isSpawned() || !o.combatOn()) continue;
            Combat c = o.brain().combat();
            if (!c.holdsAggro(tick) || c.target == self.me || c.target.getWorld() != self.me.getWorld()) continue;
            if (c.target == self.target) return c;                                // same enemy: no distance limit
            double d = c.target.getLocation().distance(self.me.getLocation());
            if (d < bestD && !self.sameTeamAs(c.target)) { bestD = d; best = c; }
        }
        return best;
    }

    /** Everyone that name stands for and who is in the world right now: a player, a team (its players and soldiers) or an army. */
    List<Entity> group(String name) {
        List<Entity> out = new ArrayList<>();
        Player named = Bukkit.getPlayerExact(name);
        if (named != null) { out.add(named); return out; }
        for (Entity e : pool) {
            if (!e.isValid() || e.isDead()) continue;
            String ct = plugin.teams().teamOf(e);
            if (ct != null && ct.equalsIgnoreCase(name)) out.add(e);
        }
        for (LifeTrait t : traits) if (name.equalsIgnoreCase(t.armyName()) && t.getNPC().isSpawned() && !out.contains(t.getNPC().getEntity())) out.add(t.getNPC().getEntity());
        return out;
    }

    /** Everyone hostile to these soldiers within that distance of any of them. */
    List<Entity> hostilesNear(List<LifeTrait> ts, double range) {
        List<Entity> out = new ArrayList<>();
        for (Entity e : pool) {
            if (!e.isValid() || e.isDead() || (e instanceof Player p && !Combat.isNpc(p) && p.getGameMode() == GameMode.CREATIVE && !Combat.cfgB("attack-creative", false))) continue;
            String ct = plugin.teams().teamOf(e);
            if (ct == null) continue;
            for (LifeTrait t : ts) {
                if (t.team() == null || !t.getNPC().isSpawned() || !plugin.teams().areHostile(t.team(), ct)) continue;
                Location l = t.getNPC().getEntity().getLocation();
                if (l.getWorld() == e.getWorld() && l.distanceSquared(e.getLocation()) <= range * range) { out.add(e); break; }
            }
        }
        return out;
    }

    int attackersOf(Entity target, Combat self) {
        int n = 0;
        for (LifeTrait o : traits) { Combat c = o.brain().combat(); if (c != self && c.target == target && c.state == Combat.State.ENGAGE) n++; }
        return n;
    }

    int tokensOn(Entity target, Combat self) {
        int n = 0;
        for (LifeTrait o : traits) { Combat c = o.brain().combat(); if (c != self && c.target == target && c.tokenHeld) n++; }
        return n;
    }

    List<Entity> alliesNear(Combat self, double r) {
        List<Entity> out = new ArrayList<>();
        Entity me = self.t.getNPC().isSpawned() ? self.t.getNPC().getEntity() : null;
        if (me == null || self.t.team() == null) return out;
        for (LifeTrait o : traits) {
            if (o == self.t || !sameTeam(self.t, o) || !o.getNPC().isSpawned()) continue;
            Entity e = o.getNPC().getEntity();
            if (e.getWorld() == me.getWorld() && e.getLocation().distanceSquared(me.getLocation()) <= r * r) out.add(e);
        }
        return out;
    }

    List<LifeTrait> all() { return new ArrayList<>(traits); }
    void register(LifeTrait t) { traits.add(t); }
    void unregister(LifeTrait t) { traits.remove(t); }

    private void run() {
        tick++;
        if (tick % 20 == 5) try { Cleanup.tick(tick); } catch (Throwable ex) { plugin.getLogger().log(java.util.logging.Level.WARNING, "Putting blocks back", ex); }   // also when the last NPC is gone
        if (traits.isEmpty()) return;
        if (tick % 20 == 1) { refreshNear(); rebuildPool(); }
        for (LifeTrait t : new ArrayList<>(traits)) {
            try { t.brain().tick(tick); }
            catch (Throwable ex) {
                plugin.getLogger().warning("Brain error for NPC " + t.getNPC().getId() + ": " + ex);
                t.setEnabled(false);
            }
        }
    }

    private void refreshNear() {
        double range = plugin.getConfig().getDouble("active-range", 128);
        double r2 = range * range, far2 = (range + 64) * (range + 64);
        List<Location> locs = new ArrayList<>();
        for (Player p : Bukkit.getOnlinePlayers()) locs.add(p.getLocation());
        for (LifeTrait t : traits) {
            Entity e = t.getNPC().isSpawned() ? t.getNPC().getEntity() : null;
            boolean near = false;
            if (e != null) {
                Location l = e.getLocation();
                double rr = t.brain().combat().engaged() ? far2 : r2;                 // nobody falls asleep in the middle of a fight
                boolean show = plugin.battle().fighting(t) || plugin.duels().has(t);   // ... or of a battle, wherever it takes him
                for (Location p : locs)
                    if (p.getWorld() == l.getWorld() && (show || p.distanceSquared(l) <= rr)) { near = true; break; }
            }
            t.brain().near = near;
        }
    }
}
