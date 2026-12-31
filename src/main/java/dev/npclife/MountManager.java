package dev.npclife;

import io.papermc.paper.event.player.PlayerTrackEntityEvent;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.AbstractHorse;
import org.bukkit.entity.Camel;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.SkeletonHorse;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityCombustByBlockEvent;
import org.bukkit.event.entity.EntityCombustByEntityEvent;
import org.bukkit.event.entity.EntityCombustEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityMountEvent;
import org.bukkit.event.entity.EntityPortalEvent;
import org.bukkit.event.entity.PlayerLeashEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Every soldier's horse: makes them, shows their saddles, keeps them out of trouble, and clears them away again. */
final class MountManager implements Listener {
    private record Stray(AbstractHorse horse, long until) { }

    private final NPCLifePlugin plugin;
    private final NamespacedKey key;
    private final Map<UUID, Mount> owned = new HashMap<>();
    private final Map<UUID, Stray> strays = new HashMap<>();
    private BukkitTask task;
    private boolean warned;

    MountManager(NPCLifePlugin plugin) { this.plugin = plugin; this.key = new NamespacedKey(plugin, "horse"); }

    void start() {
        for (World w : Bukkit.getWorlds()) for (AbstractHorse h : w.getEntitiesByClass(AbstractHorse.class)) if (marked(h)) h.remove();   // left over from a crash or a reload
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::sweep, 20L, 20L);
    }

    void stop() {
        if (task != null) task.cancel();
        for (Mount m : new ArrayList<>(owned.values())) m.stepOff(true);
        for (Stray s : strays.values()) s.horse().remove();
        owned.clear(); strays.clear();
    }

    private boolean marked(Entity e) { return e.getPersistentDataContainer().has(key, PersistentDataType.BYTE); }

    /** The soldier whose horse this is, or null. */
    Mount of(Entity e) { return e == null || owned.isEmpty() ? null : owned.get(e.getUniqueId()); }
    Collection<Mount> all() { return owned.values(); }

    AbstractHorse spawn(Location at, MountSpec spec, Mount m) {
        Entity e;
        try {
            e = at.getWorld().spawnEntity(at, spec.entity(), CreatureSpawnEvent.SpawnReason.CUSTOM, x -> {
                x.getPersistentDataContainer().set(key, PersistentDataType.BYTE, (byte) 1);
                x.setPersistent(false);                                          // never saved with the world: NPCLife puts it back itself
                AbstractHorse h = (AbstractHorse) x;
                h.setAdult();
                h.setTamed(true);
                h.setAware(false);                                               // no mind of its own: the soldier rides it
                h.setRemoveWhenFarAway(false);
                h.setCanPickupItems(false);
                if (h instanceof SkeletonHorse sk) sk.setTrapped(false);
                if (h instanceof Camel c) c.setSitting(false);
                spec.dress(h, true);
                owned.put(h.getUniqueId(), m);                                   // before anyone sees it, so the saddle is there from the start
            });
        } catch (RuntimeException ex) { e = null; if (!warned) plugin.getLogger().warning("Could not make a horse: " + ex); warned = true; }
        if (e instanceof AbstractHorse h && h.isValid()) { m.size(spec); return h; }
        if (e != null) { owned.remove(e.getUniqueId()); e.remove(); }
        if (!warned) { warned = true; plugin.getLogger().warning("Another plugin (or a world setting) stopped a soldier's horse from spawning. They stay on foot there."); }
        return null;
    }

    void forget(AbstractHorse h) { owned.remove(h.getUniqueId()); }

    // ------------------------------------------------------------------ the saddle
    /**
     * The game hands a horse with a real saddle on and a "player" in it over to that player's own client - and an NPC has none, so it
     * would stand still for ever. So the saddle isn't really on it: everyone who sees the horse is told it is.
     */
    void showSaddle(AbstractHorse h) { for (Player p : h.getTrackedBy()) showSaddle(p, h); }

    private void showSaddle(Player p, AbstractHorse h) {
        Mount m = of(h);
        MountSpec s = m == null ? null : m.rider().trait().mountSpec();
        if (s == null) return;
        p.sendEquipmentChange(h, EquipmentSlot.SADDLE, new ItemStack(s.saddle ? Material.SADDLE : Material.AIR));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSee(PlayerTrackEntityEvent e) {
        if (!(e.getEntity() instanceof AbstractHorse h) || of(h) == null) return;
        Player p = e.getPlayer();
        for (long later : new long[]{1, 3}) NPCLifePlugin.later(later, () -> { if (p.isOnline() && h.isValid()) showSaddle(p, h); });
    }

    // ------------------------------------------------------------------ a horse whose rider was killed
    /** Its rider fell: it's just a horse now. It stays for a bit - whoever gets on it can keep it. */
    void stray(AbstractHorse h, MountSpec spec) {
        owned.remove(h.getUniqueId());
        long secs = plugin.getConfig().getLong("horse.riderless-seconds", 30);
        if (secs <= 0) { h.remove(); return; }
        h.setAware(true);
        if (spec != null && spec.saddle && h.getEquipment() != null) h.getEquipment().setItem(EquipmentSlot.SADDLE, new ItemStack(Material.SADDLE));
        strays.put(h.getUniqueId(), new Stray(h, plugin.brains().now() + secs * 20));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMount(EntityMountEvent e) {
        if (!(e.getEntity() instanceof Player p) || Combat.isNpc(p) || strays.remove(e.getMount().getUniqueId()) == null) return;
        AbstractHorse h = (AbstractHorse) e.getMount();
        h.getPersistentDataContainer().remove(key);
        h.setPersistent(true);
        h.setOwner(p);
    }

    private void sweep() {
        long now = plugin.brains().now();
        for (Iterator<Stray> it = strays.values().iterator(); it.hasNext();) {
            Stray s = it.next();
            if (s.horse().isValid() && !s.horse().isDead() && now < s.until()) continue;
            if (s.horse().isValid() && !s.horse().isDead()) s.horse().remove();
            it.remove();
        }
        for (Mount m : new ArrayList<>(owned.values())) {                          // its rider is gone and doesn't come back
            LifeTrait t = m.rider().trait();
            if (!t.getNPC().isSpawned() && !t.awayBriefly()) m.stepOff(true);
        }
    }

    // ------------------------------------------------------------------ keeping them out of trouble
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent e) {
        Mount m = of(e.getEntity());
        if (m == null) return;
        LifeTrait t = m.rider().trait();
        if (t.getNPC().isProtected()) { e.setCancelled(true); return; }            // army vulnerable off: that goes for their horses as well
        if (e.getCause() == EntityDamageEvent.DamageCause.SUFFOCATION && m.riding()) { e.setCancelled(true); return; }
        if (!(e instanceof EntityDamageByEntityEvent by)) return;
        Entity who = by.getDamager();
        if (who instanceof Projectile pr && pr.getShooter() instanceof Entity s) who = s;
        if (who.equals(t.getNPC().getEntity())) { e.setCancelled(true); return; }
        if (Combat.isNpc(who) && !Combat.cfgB("friendly-fire", false)) {           // soldiers never hurt their own side's horses
            String a = plugin.teams().teamOf(who);
            if (a != null && a.equalsIgnoreCase(t.team())) { e.setCancelled(true); return; }
        }
        m.hurt();
        m.rider().combat().horseHurt(who);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onDeath(EntityDeathEvent e) {
        Mount m = of(e.getEntity());
        Stray st = m == null ? strays.remove(e.getEntity().getUniqueId()) : null;
        if (m == null && st == null) return;
        if (!plugin.getConfig().getBoolean("army-drop-items", true)) { e.getDrops().clear(); e.setDroppedExp(0); return; }
        if (m == null) return;                                                    // a riderless one drops what it really wears
        MountSpec s = m.rider().trait().mountSpec();
        e.getDrops().removeIf(it -> it != null && (it.getType() == Material.SADDLE || it.getType().name().endsWith("_HORSE_ARMOR")));
        if (s == null) return;
        if (s.saddle) e.getDrops().add(new ItemStack(Material.SADDLE));
        ItemStack armor = s.wearsArmor() ? s.armorItem() : null;
        if (armor != null) e.getDrops().add(armor);
    }

    /** Zombie horses burn in the sun; a soldier's doesn't. */
    @EventHandler(ignoreCancelled = true)
    public void onBurn(EntityCombustEvent e) {
        if (!(e instanceof EntityCombustByBlockEvent) && !(e instanceof EntityCombustByEntityEvent) && of(e.getEntity()) != null) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onPortal(EntityPortalEvent e) { if (of(e.getEntity()) != null && !plugin.getConfig().getBoolean("npcs-use-portals", false)) e.setCancelled(true); }

    /** Nobody gets on a soldier's horse, feeds it or leads it away while its soldier is around. */
    @EventHandler(ignoreCancelled = true)
    public void onClick(PlayerInteractEntityEvent e) { if (of(e.getRightClicked()) != null) e.setCancelled(true); }

    @EventHandler(ignoreCancelled = true)
    public void onLeash(PlayerLeashEntityEvent e) { if (of(e.getEntity()) != null) e.setCancelled(true); }
}
