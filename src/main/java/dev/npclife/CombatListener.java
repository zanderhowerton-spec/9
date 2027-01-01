package dev.npclife;

import org.bukkit.entity.EnderPearl;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.WindCharge;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityResurrectEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.entity.Player;
import org.bukkit.entity.ThrownPotion;
import org.bukkit.event.player.PlayerAnimationEvent;
import org.bukkit.event.player.PlayerAnimationType;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Feeds real game events into the combat brains: hits, swings, totem pops, pearl/wind-charge impacts, teams. */
final class CombatListener implements Listener {
    /** Last arm swing of real players (tick), so NPCs can react to an incoming hit. */
    static final Map<UUID, Long> lastSwing = new HashMap<>();
    /** Last splash-potion throw of real players (tick): NPCs punish an opponent who is potting. */
    static final Map<UUID, Long> lastPot = new HashMap<>();

    private record Knock(long tick, org.bukkit.util.Vector push) { }
    private static final Map<UUID, Knock> knocks = new HashMap<>();

    /** The push a real player got within the last few ticks (their game only shows it a moment later), or null. */
    static org.bukkit.util.Vector knock(Entity e, long now, int ticks) {
        Knock k = knocks.get(e.getUniqueId());
        return k == null || now - k.tick > ticks ? null : k.push.clone();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onKnock(org.bukkit.event.player.PlayerVelocityEvent e) {
        if (!Combat.isNpc(e.getPlayer())) knocks.put(e.getPlayer().getUniqueId(), new Knock(NPCLifePlugin.get().brains().now(), e.getVelocity()));
    }

    /** A block or a bucket of a player's own, where an NPC's web, box or water was a moment ago: his stays. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(org.bukkit.event.block.BlockPlaceEvent e) { Cleanup.own(e.getBlockPlaced(), e.getBlockPlaced().getType()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBucket(org.bukkit.event.player.PlayerBucketEmptyEvent e) { Cleanup.own(e.getBlock(), e.getBucket() == org.bukkit.Material.LAVA_BUCKET ? org.bukkit.Material.LAVA : org.bukkit.Material.WATER); }

    @EventHandler
    public void onPot(ProjectileLaunchEvent e) {
        if (e.getEntity() instanceof ThrownPotion tp && tp.getShooter() instanceof Player p && !Combat.isNpc(p))
            lastPot.put(p.getUniqueId(), NPCLifePlugin.get().brains().now());
    }

    private static java.lang.reflect.Method critM;
    private static boolean critLooked;

    /** Was this hit a critical hit? Paper's EntityDamageByEntityEvent#isCritical when present, otherwise judged from the attacker's fall. */
    static boolean critical(EntityDamageByEntityEvent e, Entity attacker) {
        if (!critLooked) {
            critLooked = true;
            try { critM = EntityDamageByEntityEvent.class.getMethod("isCritical"); } catch (Throwable ex) { critM = null; }
        }
        try { if (critM != null) return (Boolean) critM.invoke(e); } catch (Throwable ex) { critM = null; }
        return attacker instanceof Player p && !p.isOnGround() && p.getFallDistance() > 0f && !p.isSprinting() && !p.isInWater();
    }

    @EventHandler
    public void onSwing(PlayerAnimationEvent e) {
        if (e.getAnimationType() == PlayerAnimationType.ARM_SWING)
            lastSwing.put(e.getPlayer().getUniqueId(), NPCLifePlugin.get().brains().now());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) { lastSwing.remove(e.getPlayer().getUniqueId()); lastPot.remove(e.getPlayer().getUniqueId()); knocks.remove(e.getPlayer().getUniqueId()); }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent e) {
        Entity damager = e.getDamager();
        if (Fireworks.harmless(damager)) { e.setCancelled(true); return; }         // only for show
        if (damager instanceof Projectile pr && pr.getShooter() instanceof Entity shooter) damager = shooter;
        if (damager instanceof org.bukkit.entity.TNTPrimed tnt && tnt.getSource() != null) damager = tnt.getSource();

        TeamManager tm = NPCLifePlugin.get().teams();
        Combat attacker = Combat.of(damager);
        if (attacker != null && e.getDamager() == damager && !Los.clearForAttack(damager, e.getEntity())) { e.setCancelled(true); return; }   // not through webs / blocks
        if (attacker != null && e.getDamager() == damager && e.getCause() == org.bukkit.event.entity.EntityDamageEvent.DamageCause.ENTITY_ATTACK
                && !BossManager.slamming && !attacker.brain.mount.lancing() && !attacker.brain.flight.strike.lancing() && !attacker.lookingAt(e.getEntity(), 6)) { e.setCancelled(true); return; }   // a melee hit only lands if it was looking at you (a lance is aimed by the game itself)
        if (attacker != null && !Combat.cfgB("friendly-fire", false)) {          // army never hurts its own team
            String dt = tm.teamOf(damager), vt = tm.teamOf(e.getEntity());
            if (dt != null && dt.equalsIgnoreCase(vt)) { e.setCancelled(true); return; }
        }
        double force = NPCLifePlugin.get().battle().force(damager, e.getEntity()) * NPCLifePlugin.get().duels().force(damager, e.getEntity()) * (attacker == null ? 1 : BossManager.might(attacker.t));   // (a battle that drags on; a boss)
        if (force != 1) e.setDamage(e.getDamage() * force);
        Combat victim = Combat.of(e.getEntity());
        if (victim != null) {
            if (victim.shieldAbsorbs(damager, e)) { e.setCancelled(true); return; }
            victim.onHurt(damager, e.getFinalDamage(), e.getDamager() == damager && critical(e, damager));
        }
        if (attacker != null && e.getEntity() == attacker.target) attacker.onDealt(e.getFinalDamage());
    }

    /** Who did how much to whom: for the report after a battle. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onAnyDamage(org.bukkit.event.entity.EntityDamageEvent e) {
        Entity by = e instanceof EntityDamageByEntityEvent x ? x.getDamager() : e.getDamageSource().getCausingEntity();
        if (by instanceof Projectile pr && pr.getShooter() instanceof Entity sh) by = sh;
        if (by instanceof org.bukkit.entity.TNTPrimed tnt && tnt.getSource() != null) by = tnt.getSource();
        if (by != null) NPCLifePlugin.get().battle().hit(by, e.getEntity(), e.getFinalDamage());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onAnyDeath(org.bukkit.event.entity.EntityDeathEvent e) { if (!Combat.isNpc(e.getEntity())) NPCLifePlugin.get().battle().died(e.getEntity(), null); }   // (soldiers: NPCLifePlugin.onNpcDeath)

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onItem(org.bukkit.event.entity.ItemSpawnEvent e) { SceneManager.dropped(e.getEntity()); }

    /** TNT dropped from the air: no holes in the ground, unless that was asked for. */
    @EventHandler(ignoreCancelled = true)
    public void onBomb(org.bukkit.event.entity.EntityExplodeEvent e) { if (SquadManager.bomb(e.getEntity())) e.blockList().clear(); }

    /** ... and it doesn't blow up their own side. */
    @EventHandler(ignoreCancelled = true)
    public void onBlast(org.bukkit.event.entity.EntityDamageEvent e) {
        org.bukkit.event.entity.EntityDamageEvent.DamageCause c = e.getCause();
        if (c != org.bukkit.event.entity.EntityDamageEvent.DamageCause.BLOCK_EXPLOSION && c != org.bukkit.event.entity.EntityDamageEvent.DamageCause.ENTITY_EXPLOSION) return;
        Entity by = e.getDamageSource().getCausingEntity();
        if (by == null || !isLifeNpc(by)) return;
        if (by == e.getEntity()) { e.setCancelled(true); return; }
        String t = NPCLifePlugin.get().teams().teamOf(by);
        if (t != null && !Combat.cfgB("friendly-fire", false) && t.equalsIgnoreCase(NPCLifePlugin.get().teams().teamOf(e.getEntity()))) { e.setCancelled(true); return; }
        Combat victim = Combat.of(e.getEntity());
        if (victim != null && !(e instanceof EntityDamageByEntityEvent)) victim.onHurt(by, e.getFinalDamage(), false);
    }

    /** Splash potions thrown in an air raid don't hit their own side. */
    @EventHandler(ignoreCancelled = true)
    public void onSplash(org.bukkit.event.entity.PotionSplashEvent e) {
        if (!SquadManager.bomb(e.getEntity()) || !(e.getEntity().getShooter() instanceof Entity sh)) return;
        String t = NPCLifePlugin.get().teams().teamOf(sh);
        if (t != null) for (org.bukkit.entity.LivingEntity v : e.getAffectedEntities()) if (t.equalsIgnoreCase(NPCLifePlugin.get().teams().teamOf(v))) e.setIntensity(v, 0);
    }

    @EventHandler
    public void onResurrect(EntityResurrectEvent e) {
        Combat c = Combat.of(e.getEntity());
        if (c != null && !e.isCancelled()) c.onTotem();
    }

    /** NPCs never travel through portals (in case one is pushed in): the teleport is cancelled. */
    @EventHandler(ignoreCancelled = true)
    public void onPlayerPortal(org.bukkit.event.player.PlayerPortalEvent e) {
        if (isLifeNpc(e.getPlayer()) && !NPCLifePlugin.get().getConfig().getBoolean("npcs-use-portals", false)) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onEntityPortal(org.bukkit.event.entity.EntityPortalEvent e) {
        if (isLifeNpc(e.getEntity()) && !NPCLifePlugin.get().getConfig().getBoolean("npcs-use-portals", false)) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onPortalTeleport(org.bukkit.event.player.PlayerTeleportEvent e) {
        org.bukkit.event.player.PlayerTeleportEvent.TeleportCause c = e.getCause();
        if ((c == org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.NETHER_PORTAL || c == org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.END_PORTAL
                || c == org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.END_GATEWAY)
                && isLifeNpc(e.getPlayer()) && !NPCLifePlugin.get().getConfig().getBoolean("npcs-use-portals", false)) e.setCancelled(true);
    }

    private static ElytraFlight flightOf(Entity en) {
        if (!(en instanceof Player) || !isLifeNpc(en)) return null;
        return net.citizensnpcs.api.CitizensAPI.getNPCRegistry().getNPC(en).getOrAddTrait(LifeTrait.class).brain().flight;
    }

    /** The server folds an NPC's wings by itself (it thinks it's on the ground): not while it's flying. */
    @EventHandler(ignoreCancelled = true)
    public void onGlide(org.bukkit.event.entity.EntityToggleGlideEvent e) {
        if (e.isGliding()) return;
        ElytraFlight f = flightOf(e.getEntity());
        if (f != null && f.gliding()) e.setCancelled(true);
    }

    /** Elytra soldiers don't hurt themselves flying or landing. */
    @EventHandler(ignoreCancelled = true)
    public void onFlightDamage(org.bukkit.event.entity.EntityDamageEvent e) {
        org.bukkit.event.entity.EntityDamageEvent.DamageCause c = e.getCause();
        if (c != org.bukkit.event.entity.EntityDamageEvent.DamageCause.FALL && c != org.bukkit.event.entity.EntityDamageEvent.DamageCause.FLY_INTO_WALL) return;
        ElytraFlight f = flightOf(e.getEntity());
        if (f != null && f.soft()) e.setCancelled(true);
    }

    private static boolean isLifeNpc(Entity en) {
        net.citizensnpcs.api.npc.NPC n = net.citizensnpcs.api.CitizensAPI.getNPCRegistry().getNPC(en);
        return n != null && n.hasTrait(LifeTrait.class);
    }

    @EventHandler
    public void onProjectileHit(ProjectileHitEvent e) {
        Projectile pr = e.getEntity();
        if (pr instanceof org.bukkit.entity.AbstractWindCharge) {               // anyone's wind charge: NPCs next to it may fly - that's real
            for (Entity n : pr.getNearbyEntities(5, 5, 5)) { Combat nc = Combat.of(n); if (nc != null) nc.brainRef().launched(60); }
        }
        if (!(pr.getShooter() instanceof Entity shooter)) return;
        Combat c = Combat.of(shooter);
        if (c == null) return;
        if (pr instanceof ThrownPotion) {                                        // louder glass break on top of vanilla's own
            float vol = (float) Combat.cfg("potion-break-volume", 1.6);
            if (vol > 0) pr.getWorld().playSound(pr.getLocation(), "entity.splash_potion.break", org.bukkit.SoundCategory.NEUTRAL, vol,
                    0.9f + (float) Math.random() * 0.1f);
        }
        if (pr instanceof EnderPearl) c.util.pearlLanded(pr.getLocation(), pr);
        else if (pr instanceof WindCharge) c.util.windHit(pr.getLocation());
    }
}
