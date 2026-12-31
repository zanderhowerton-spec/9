package dev.npclife;

import net.citizensnpcs.api.CitizensAPI;
import net.citizensnpcs.api.event.NPCCreateEvent;
import net.citizensnpcs.api.event.NPCSpawnEvent;
import net.citizensnpcs.api.npc.NPC;
import org.bukkit.entity.Player;
import org.bukkit.event.EventPriority;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

import java.util.concurrent.ThreadLocalRandom;
import net.citizensnpcs.api.trait.TraitInfo;
import org.bukkit.command.PluginCommand;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.plugin.java.JavaPlugin;

public final class NPCLifePlugin extends JavaPlugin implements Listener {
    private static NPCLifePlugin instance;
    private PersonalityManager personalities;
    private BrainManager brains;
    private SequenceManager sequences;
    private KitManager kits;
    private TeamManager teams;
    private NameManager names;
    private MarchManager march;
    private SpeechManager speech;
    private SurroundManager surround;
    private RetreatManager retreat;
    private DataSafety safety;
    private int leftCount;
    private SequenceRecorder recorder;
    private TraitInfo traitInfo;

    public static NPCLifePlugin get() { return instance; }
    PersonalityManager personalities() { return personalities; }
    BrainManager brains() { return brains; }
    SequenceManager sequences() { return sequences; }
    KitManager kits() { return kits; }
    TeamManager teams() { return teams; }
    NameManager names() { return names; }
    MarchManager march() { return march; }
    SpeechManager speech() { return speech; }
    SurroundManager surround() { return surround; }
    RetreatManager retreat() { return retreat; }
    int leftCount() { return leftCount; }
    SequenceRecorder recorder() { return recorder; }

    @Override
    public void onEnable() {
        instance = this;
        safety = new DataSafety(this);
        safety.beforeLoad();                                                    // backs up data on a new version, adds new config settings
        // 0.9.10: the ring settings changed (old ones made it too spread out). Drop the old values so the new defaults apply.
        boolean migrated = false;
        for (String sec : new String[]{"surround", "follow"}) {
            if (!getConfig().isSet(sec + ".spacing-min")) continue;
            for (String k : new String[]{"spacing-min", "spacing-max", "min-radius", "max-radius", "min-distance", "ring-gap"}) getConfig().set(sec + "." + k, null);
            migrated = true;
        }
        if (getConfig().getInt("names-pool-target", 1000) == 300) { getConfig().set("names-pool-target", 1000); migrated = true; }   // 0.9.16: a bigger pool
        if (migrated) { saveConfig(); getLogger().info("Updated the surround/follow ring settings to the new tighter defaults."); }
        if (getServer().getPluginManager().getPlugin("Citizens") == null) {
            getLogger().severe("Citizens is not installed - disabling.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        personalities = new PersonalityManager(this);
        personalities.load();
        kits = new KitManager(this);
        kits.load();
        teams = new TeamManager(this);
        teams.load();
        names = new NameManager(this);
        names.load();
        march = new MarchManager(this);
        march.load();
        speech = new SpeechManager(this);
        surround = new SurroundManager(this);
        retreat = new RetreatManager(this);
        sequences = new SequenceManager(this);
        sequences.load();
        recorder = new SequenceRecorder(this);
        brains = new BrainManager(this);

        traitInfo = TraitInfo.create(LifeTrait.class);
        try { CitizensAPI.getTraitFactory().registerTrait(traitInfo); } catch (Throwable ex) { getLogger().warning("Trait already registered: " + ex.getMessage()); }
        safety.start();
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getPluginManager().registerEvents(new CombatListener(), this);

        LifeCommand cmd = new LifeCommand(this);
        PluginCommand pc = getCommand("npclife");
        pc.setExecutor(cmd);
        pc.setTabCompleter(cmd);
        brains.start();
        // Existing NPCs: attach the trait once Citizens has loaded them (and again later as a safety net).
        getServer().getScheduler().runTaskLater(this, this::attachAll, 40L);
        getServer().getScheduler().runTaskLater(this, this::attachAll, 400L);
        getLogger().info("NPCLife enabled. Head control: " + HeadUtil.describe());
    }

    @Override
    public void onDisable() {
        if (brains != null) brains.setFlyersDown();                             // before anything is saved: nobody is saved in mid-air
        if (safety != null) safety.stop();                                      // last copy of everyone's data + Citizens save
        CombatLog.stopAll();
        if (surround != null) surround.stopAll();
        if (retreat != null) retreat.stopAll();
        if (names != null) names.stop();
        if (march != null) march.stopAll();
        if (speech != null) speech.stop(null);
        if (recorder != null) recorder.stop();
        if (brains != null) brains.stop();
        // the trait stays registered: Citizens saves its NPCs after NPCLife stops, and must still save their NPCLife data
    }

    void reload() {
        reloadConfig();
        personalities.load();
        sequences.load();
        kits.load();
        teams.load();
        names.load();
        march.load();
    }

    private void attachAll() {
        for (NPC n : CitizensAPI.getNPCRegistry()) {
            LifeTrait lt = n.getOrAddTrait(LifeTrait.class);
            if (n.isSpawned()) { lt.ensureCenter(); brains.register(lt); }
        }
    }

    /** Gives every new NPC the (inert) trait so its spawn location becomes its wander centre. */
    @EventHandler
    public void onCreate(NPCCreateEvent e) {
        if (getConfig().getBoolean("auto-attach", true)) e.getNPC().getOrAddTrait(LifeTrait.class);
    }

    /** Covers NPCs that spawn later (chunk loads, /npc spawn): the trait records the spawn point as the home centre. */
    @EventHandler
    public void onNpcSpawn(NPCSpawnEvent e) {
        NPC n = e.getNPC();
        LifeTrait lt = n.getOrAddTrait(LifeTrait.class);
        getServer().getScheduler().runTask(this, () -> { if (n.isSpawned()) { lt.ensureCenter(); brains.register(lt); } });
    }

    /**
     * Army NPCs drop their whole kit (inventory, armor, offhand) when killed, and have a chance
     * (army-leave-chance, default 30%) to leave for good instead of waiting for /npcx army respawn.
     */
    @EventHandler(priority = EventPriority.HIGH)
    public void onNpcDeath(EntityDeathEvent e) {
        NPC n = CitizensAPI.getNPCRegistry().getNPC(e.getEntity());
        if (n == null || !n.hasTrait(LifeTrait.class)) return;
        LifeTrait t = n.getOrAddTrait(LifeTrait.class);

        if (t.isArmy()) {                                                        // army NPCs: drop the whole kit (other NPCs keep Citizens' normal drops)
            if (getConfig().getBoolean("army-drop-items", true)) {
                if (e instanceof PlayerDeathEvent pde) pde.setKeepInventory(false);
                if (e.getDrops().isEmpty() && e.getEntity() instanceof Player p) {   // make sure the kit really drops
                    PlayerInventory inv = p.getInventory();
                    for (ItemStack it : inv.getContents()) if (it != null && !it.getType().isAir()) e.getDrops().add(it.clone());
                }
            } else {
                e.getDrops().clear();
                e.setDroppedExp(0);
            }
        }

        double chance = getConfig().getDouble("death-leave-chance", 100.0 / 3.0);
        if (ThreadLocalRandom.current().nextDouble() * 100.0 < chance) {
            leftCount++;
            final String name = org.bukkit.ChatColor.stripColor(n.getName());
            getServer().getScheduler().runTaskLater(this, () -> {                // leaves the game 1 second after dying - gone for good, can't be respawned
                n.destroy();
                if (getConfig().getBoolean("leave-message", true))           // the vanilla yellow "<name> left the game"
                    getServer().sendMessage(net.kyori.adventure.text.Component.translatable("multiplayer.player.left",
                            net.kyori.adventure.text.format.NamedTextColor.YELLOW, net.kyori.adventure.text.Component.text(name)));
            }, 20L);
        }
    }
}
