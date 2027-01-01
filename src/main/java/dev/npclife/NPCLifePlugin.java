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
    private LineupManager lineup;
    private VultureManager vultures;
    private PatrolManager patrol;
    private SquadManager squads;
    private DogfightManager dogfights;
    private SceneManager scenes;
    private BattleManager battle;
    private DuelManager duels;
    private ShowManager show;
    private TalkManager talk;
    private TorchManager torches;
    private BossManager boss;
    private AmbushManager ambush;
    private DropManager drop;
    private MountManager mounts;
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
    LineupManager lineup() { return lineup; }
    VultureManager vultures() { return vultures; }
    PatrolManager patrol() { return patrol; }
    SquadManager squads() { return squads; }
    DogfightManager dogfights() { return dogfights; }
    SceneManager scenes() { return scenes; }
    BattleManager battle() { return battle; }
    DuelManager duels() { return duels; }
    ShowManager show() { return show; }
    TalkManager talk() { return talk; }
    TorchManager torches() { return torches; }
    BossManager boss() { return boss; }
    AmbushManager ambush() { return ambush; }
    DropManager drop() { return drop; }

    /** Does one of them have it right now? */
    boolean busy(LifeTrait t) { return lineup.has(t) || vultures.has(t) || patrol.has(t) || squads.has(t) || show.copying(t) || ambush.has(t) || drop.has(t); }
    MountManager mounts() { return mounts; }

    /** One job per soldier: takes them out of whatever march, ring, retreat, line-up or flock they're in (except the one that asks). */
    void release(java.util.List<LifeTrait> ts, Object but) {
        if (but != surround) surround.release(ts);
        if (but != march) march.release(ts);
        if (but != retreat) retreat.release(ts);
        if (but != lineup) lineup.release(ts);
        if (but != vultures) vultures.release(ts);
        if (but != patrol) patrol.release(ts);
        if (but != squads) squads.release(ts);
        if (but != dogfights) dogfights.release(ts);
        show.release(ts);
        ambush.release(ts);
        drop.release(ts);
    }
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
        lineup = new LineupManager(this);
        vultures = new VultureManager(this);
        patrol = new PatrolManager(this);
        squads = new SquadManager(this);
        dogfights = new DogfightManager(this);
        scenes = new SceneManager(this);
        battle = new BattleManager(this);
        duels = new DuelManager(this);
        show = new ShowManager(this);
        talk = new TalkManager(this);
        torches = new TorchManager(this);
        boss = new BossManager(this);
        ambush = new AmbushManager(this);
        drop = new DropManager(this);
        torches.start();
        boss.start();
        mounts = new MountManager(this);
        sequences = new SequenceManager(this);
        sequences.load();
        recorder = new SequenceRecorder(this);
        brains = new BrainManager(this);

        traitInfo = TraitInfo.create(LifeTrait.class);
        try { CitizensAPI.getTraitFactory().registerTrait(traitInfo); } catch (Throwable ex) { getLogger().warning("Trait already registered: " + ex.getMessage()); }
        safety.start();
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getPluginManager().registerEvents(new CombatListener(), this);
        getServer().getPluginManager().registerEvents(mounts, this);
        mounts.start();

        LifeCommand cmd = new LifeCommand(this);
        PluginCommand pc = getCommand("npclife");
        pc.setExecutor(cmd);
        pc.setTabCompleter(cmd);
        brains.start();
        patrol.start();
        show.start();
        Looks.hearts(getConfig().getBoolean("hearts", false));                     // (off: also takes away what a crash has left on the scoreboard)
        // Existing NPCs: attach the trait once Citizens has loaded them (and again later as a safety net).
        getServer().getScheduler().runTaskLater(this, this::attachAll, 40L);
        getServer().getScheduler().runTaskLater(this, this::attachAll, 400L);
        getLogger().info("NPCLife enabled. Head control: " + HeadUtil.describe());
    }

    @Override
    public void onDisable() {
        end(() -> { if (show != null) show.stopAll(); });                        // what they only hold or wear for a scene isn't saved either
        end(() -> { if (brains != null) brains.setFlyersDown(); });             // before anything is saved: nobody is saved in mid-air
        end(() -> { if (safety != null) safety.stop(); });                      // last copy of everyone's data + Citizens save
        end(CombatLog::stopAll);
        end(() -> { if (battle != null) battle.stopAll(); });
        end(() -> { if (duels != null) duels.stopAll(); });
        end(() -> { if (talk != null) talk.stopAll(); });
        end(() -> { if (drop != null) drop.stopAll(); });
        end(() -> { if (ambush != null) ambush.stopAll(); });
        end(() -> { if (boss != null) boss.stopAll(); });
        end(() -> { if (torches != null) torches.stopAll(); });
        end(() -> { if (surround != null) surround.stopAll(); });
        end(() -> { if (retreat != null) retreat.stopAll(); });
        end(() -> { if (lineup != null) lineup.stopAll(); });
        end(() -> { if (vultures != null) vultures.stopAll(); });
        end(() -> { if (patrol != null) patrol.stop(); });
        end(() -> { if (squads != null) squads.stopAll(); });
        end(() -> { if (dogfights != null) dogfights.stopAll(); });
        end(() -> { if (mounts != null) mounts.stop(); });
        end(() -> { if (names != null) names.stop(); });
        end(() -> { if (march != null) march.stopAll(); });
        end(() -> { if (speech != null) speech.stop(null); });
        end(() -> { if (recorder != null) recorder.stop(); });
        end(() -> { if (brains != null) brains.stop(); });
        // the trait stays registered: Citizens saves its NPCs after NPCLife stops, and must still save their NPCLife data
    }

    /** One step of shutting down: if it goes wrong, the others are still done. */
    private void end(Runnable step) { try { step.run(); } catch (Throwable ex) { getLogger().log(java.util.logging.Level.WARNING, "Shutting down", ex); } }

    /** Runs something in so many ticks. While the server is stopping nothing can wait any more: false = it won't happen. */
    static boolean later(long ticks, Runnable r) {
        NPCLifePlugin pl = get();
        if (pl == null || !pl.isEnabled()) return false;
        pl.getServer().getScheduler().runTaskLater(pl, r, Math.max(1, ticks));
        return true;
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
        if (e.getEntity().isInsideVehicle()) e.getEntity().leaveVehicle();       // falls off the horse
        talk.hush(t);
        Poses.dead(t);
        SceneManager.died(e.getEntity().getLocation());
        battle.died(e.getEntity(), t);
        if (e.getEntity() instanceof Player body) Bodies.fell(body);

        if (t.isArmy()) {                                                        // army NPCs: drop the whole kit (other NPCs keep Citizens' normal drops)
            if (getConfig().getBoolean("army-drop-items", true)) {
                if (e instanceof PlayerDeathEvent pde) pde.setKeepInventory(false);
                if (e.getDrops().isEmpty() && e.getEntity() instanceof Player p) {   // make sure the kit really drops
                    PlayerInventory inv = p.getInventory();
                    for (ItemStack it : inv.getContents()) if (it != null && !it.getType().isAir()) e.getDrops().add(it.clone());
                }
                e.getDrops().removeIf(it -> it != null && it.containsEnchantment(org.bukkit.enchantments.Enchantment.VANISHING_CURSE));   // vanishes, as the curse says
            } else {
                e.getDrops().clear();
                e.setDroppedExp(0);
            }
        }

        java.util.List<ItemStack> real = new java.util.ArrayList<>();                              // uniforms and banners are only for show: he drops what's under them
        for (ItemStack it : e.getDrops()) { ItemStack r = Looks.clean(it); if (!Gear.isAir(r)) real.add(r); }
        e.getDrops().clear();
        e.getDrops().addAll(real);
        Props.died(t, e.getDrops());
        torches.died(t, e.getDrops());
        boss.died(t, e.getEntity().getKiller());
        double chance = getConfig().getDouble("death-leave-chance", 100.0 / 3.0);
        if (scenes.holds(t) || battle.fighting(t)) chance = 0;                    // he's needed for the next take
        if (ThreadLocalRandom.current().nextDouble() * 100.0 < chance) {
            leftCount++;
            final String name = org.bukkit.ChatColor.stripColor(n.getName());
            getServer().getScheduler().runTaskLater(this, () -> {                // leaves the game 1 second after dying - gone for good, can't be respawned
                n.destroy();
                if (getConfig().getBoolean("leave-message", true) && !getConfig().getBoolean("clean-screen", false))   // the vanilla yellow "<name> left the game"
                    getServer().sendMessage(net.kyori.adventure.text.Component.translatable("multiplayer.player.left",
                            net.kyori.adventure.text.format.NamedTextColor.YELLOW, net.kyori.adventure.text.Component.text(name)));
            }, 20L);
        }
    }
}
