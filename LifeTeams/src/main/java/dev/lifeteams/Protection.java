package dev.lifeteams;

import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EvokerFangs;
import org.bukkit.entity.LightningStrike;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.entity.Tameable;
import org.bukkit.entity.ThrownPotion;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.AreaEffectCloudApplyEvent;
import org.bukkit.event.entity.EntityCombustByEntityEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityTargetLivingEntityEvent;
import org.bukkit.event.entity.PotionSplashEvent;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectTypeCategory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Stops teammates from hurting each other: melee, sweeps, projectiles, harmful potions, fire, TNT, pets and fishing rods,
 * between players and NPCs in any combination (each one can be switched off in config.yml).
 * Runs before NPCLife's own combat listener, so an NPC that a teammate tried to hit doesn't even notice it.
 */
final class Protection implements Listener {
    private static final MiniMessage MM = MiniMessage.miniMessage();

    private final LifeTeamsPlugin pl;
    private final Map<UUID, Long> lastNotice = new HashMap<>();
    private final Set<UUID> bypass = new HashSet<>();

    Protection(LifeTeamsPlugin pl) { this.pl = pl; }

    /** One side of a hit: its team, the entity (null for a pet whose owner is offline) and whether it's an NPC. */
    record Side(String team, Entity entity, boolean npc) { }

    private boolean on(String path) { return pl.getConfig().getBoolean(path, true); }

    /** Toggles the admin bypass for a player. Returns the new state. */
    boolean toggleBypass(UUID player) {
        if (bypass.remove(player)) return false;
        bypass.add(player);
        return true;
    }

    // ------------------------------------------------------------------ who is behind a hit

    /** Whoever is really behind something that does damage: a projectile's shooter, whoever lit the TNT, a pet's owner... */
    Side attacker(Entity d) {
        if (d == null) return null;
        Entity real = d;
        if (d instanceof Projectile p) real = p.getShooter() instanceof Entity en ? en : null;    // dispensers have no team
        else if (d instanceof TNTPrimed t) real = t.getSource();
        else if (d instanceof AreaEffectCloud c) real = c.getSource() instanceof Entity en ? en : null;
        else if (d instanceof EvokerFangs f) real = f.getOwner();
        else if (d instanceof LightningStrike l) real = l.getCausingEntity();
        return real == null ? null : side(real);
    }

    /** An entity's side. A tamed pet is on its owner's side. */
    Side side(Entity e) {
        if (e == null) return null;
        if (e instanceof Tameable t && t.isTamed() && t.getOwnerUniqueId() != null && on("also-block.pets")) {
            Player owner = Bukkit.getPlayer(t.getOwnerUniqueId());
            if (owner != null) return new Side(Bridge.teamOf(owner), owner, Bridge.isNpc(owner));
            return new Side(Bridge.teamOfPlayer(t.getOwnerUniqueId()), null, false);
        }
        return new Side(Bridge.teamOf(e), e, Bridge.isNpc(e));
    }

    /** True if a hit (or a harmful effect) from side a on side v must be stopped. */
    boolean blocks(Side a, Side v) {
        if (a == null || v == null || a.team() == null || !a.team().equals(v.team())) return false;
        if (a.entity() != null && a.entity().equals(v.entity())) return false;           // your own arrow, potion or TNT
        if (!a.npc() && a.entity() instanceof Player p && bypass.contains(p.getUniqueId())) return false;
        return on("protect." + (a.npc() ? "npc" : "player") + "-hits-" + (v.npc() ? "npc" : "player"));
    }

    /** Is this kind of hit switched on in config.yml? */
    private boolean kindOn(Entity damager) {
        if (damager instanceof ThrownPotion || damager instanceof AreaEffectCloud) return on("also-block.harmful-potions");
        if (damager instanceof Projectile) return on("also-block.projectiles");
        if (damager instanceof TNTPrimed) return on("also-block.explosions");
        return true;
    }

    // ------------------------------------------------------------------ events

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent e) {
        Entity d = e.getDamager();
        if (!kindOn(d)) return;
        Side a = attacker(d), v = side(e.getEntity());
        if (!blocks(a, v)) return;
        e.setCancelled(true);
        notice(a, e.getEntity(), v.team());
    }

    /** Fire aspect and flame arrows. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onCombust(EntityCombustByEntityEvent e) {
        if (!on("also-block.fire")) return;
        if (blocks(attacker(e.getCombuster()), side(e.getEntity()))) e.setCancelled(true);
    }

    private static boolean harmful(Collection<PotionEffect> effects) {
        for (PotionEffect pe : effects) if (pe.getType().getCategory() == PotionEffectTypeCategory.HARMFUL) return true;
        return false;
    }

    /** Harmful splash potions skip the thrower's teammates. Healing and other good potions still reach them. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onSplash(PotionSplashEvent e) {
        if (!on("also-block.harmful-potions") || !harmful(e.getPotion().getEffects())) return;
        Side a = attacker(e.getPotion());
        for (LivingEntity le : e.getAffectedEntities())
            if (blocks(a, side(le))) e.setIntensity(le, 0);                      // 0 = not affected at all
    }

    /** Lingering clouds: same rule. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onCloud(AreaEffectCloudApplyEvent e) {
        if (!on("also-block.harmful-potions")) return;
        AreaEffectCloud c = e.getEntity();
        List<PotionEffect> fx = new ArrayList<>(c.getCustomEffects());
        if (c.getBasePotionType() != null) fx.addAll(c.getBasePotionType().getPotionEffects());
        if (!harmful(fx)) return;
        Side a = attacker(c);
        e.getAffectedEntities().removeIf(le -> blocks(a, side(le)));
    }

    /** No hooking and pulling a teammate with a fishing rod. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onFish(PlayerFishEvent e) {
        if (e.getState() != PlayerFishEvent.State.CAUGHT_ENTITY || e.getCaught() == null || !on("also-block.fishing-rod")) return;
        if (blocks(side(e.getPlayer()), side(e.getCaught()))) {
            e.setCancelled(true);
            e.getHook().remove();
        }
    }

    /** Tamed pets never go after their owner's teammates. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onTarget(EntityTargetLivingEntityEvent e) {
        if (e.getTarget() == null || !(e.getEntity() instanceof Tameable t) || !t.isTamed() || !on("also-block.pets")) return;
        if (blocks(side(e.getEntity()), side(e.getTarget()))) e.setCancelled(true);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        lastNotice.remove(e.getPlayer().getUniqueId());
        bypass.remove(e.getPlayer().getUniqueId());
    }

    /** Tells a real player (in the action bar, at most every 1.5 s) why their hit did nothing. */
    private void notice(Side a, Entity victim, String team) {
        if (a == null || a.npc() || !(a.entity() instanceof Player p)) return;
        String msg = pl.getConfig().getString("blocked-message", "");
        if (msg == null || msg.isBlank()) return;
        long now = System.currentTimeMillis();
        Long last = lastNotice.get(p.getUniqueId());
        if (last != null && now - last < 1500) return;
        lastNotice.put(p.getUniqueId(), now);
        String name = ChatColor.stripColor(victim.getName());
        p.sendActionBar(MM.deserialize(msg, Placeholder.unparsed("name", name == null ? "" : name), Placeholder.unparsed("team", team)));
    }
}
