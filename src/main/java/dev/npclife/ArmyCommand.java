package dev.npclife;

import net.citizensnpcs.api.CitizensAPI;
import net.citizensnpcs.api.npc.NPC;
import net.citizensnpcs.trait.SkinTrait;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Vector;

import org.bukkit.configuration.file.YamlConfiguration;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/** /npcx army ... : spawn 1-100 NPCs at once, give them a kit/team/skill, select them, respawn the dead. */
final class ArmyCommand {
    static final String[] STYLES = {"aggressive", "defensive", "cowardly", "confident", "tactical", "unpredictable"};

    private final NPCLifePlugin pl;
    private final LifeCommand lc;
    private final Random rng = new Random();

    ArmyCommand(NPCLifePlugin pl, LifeCommand lc) { this.pl = pl; this.lc = lc; }

    void handle(CommandSender s, String[] a) {
        if (a.length < 2) { help(s); return; }
        if (a.length > 2 && a[2].equalsIgnoreCase("me") && s instanceof Player p && List.of("surround", "attack", "vultures", "vulture", "hover", "charge", "fly").contains(a[1].toLowerCase(Locale.ROOT))) { a = a.clone(); a[2] = p.getName(); }
        try {
            switch (a[1].toLowerCase(Locale.ROOT)) {
                case "spawn" -> spawn(s, a);
                case "save" -> saveArmy(s, a);
                case "load" -> loadArmy(s, a);
                case "saves" -> listSaves(s);
                case "deletesave" -> deleteSave(s, a);
                case "respawn" -> respawn(s, a);
                case "remove" -> remove(s, a);
                case "select" -> select(s, a);
                case "list" -> list(s);
                case "kit" -> kit(s, a);
                case "vulnerable" -> vulnerable(s, a);
                case "names" -> names(s, a);
                case "skill" -> skill(s, a);
                case "route" -> pl.march().routeCommand(s, a);
                case "march" -> pl.march().marchCommand(s, a, this, lc);
                case "speech" -> speech(s, a);
                case "charge" -> charge(s, a);
                case "attack" -> attack(s, a);
                case "lineup", "line", "ranks" -> pl.lineup().command(s, a, this);
                case "vultures", "vulture", "hover" -> pl.vultures().command(s, a, this);
                case "patrol", "guard", "guards", "duty" -> pl.patrol().command(s, a, this);
                case "flyby", "flyover" -> pl.squads().flyby(s, a, this);
                case "escort", "bodyguard", "bodyguards", "wingmen" -> pl.squads().escort(s, a, this);
                case "airshow", "show" -> pl.squads().airshow(s, a, this);
                case "airraid", "raid", "bomb" -> pl.squads().airraid(s, a, this);
                case "dogfight", "airfight" -> pl.dogfights().command(s, a, this);
                case "trail", "smoke" -> option(s, a, "trail");
                case "volley", "mimic", "copy", "celebrate", "party", "bow", "salute", "warcry", "battlecry", "roar", "chant", "shout", "wall", "shieldwall", "advance", "write", "spell" -> pl.show().command(s, a, this);
                case "pose" -> lc.pose(s, a, 2, this);
                case "torches", "torch", "lanterns" -> pl.torches().command(s, a, this);
                case "ambush", "trap" -> pl.ambush().command(s, a, this);
                case "drop", "paradrop", "skydive" -> pl.drop().command(s, a, this);
                case "glow", "nametags", "nametag", "tags", "size", "scale", "uniform", "banner", "banners", "flag" -> look(s, a);
                case "hearts" -> hearts(s, a);
                case "bodies", "corpses" -> bodies(s, a);
                case "airstyle", "airattack" -> option(s, a, "air");
                case "horse", "horses", "mount" -> horse(s, a);
                case "spread" -> spread(s, a);
                case "leader" -> leader(s, a);
                case "surround" -> surround(s, a);
                case "follow" -> follow(s, a);
                case "wander" -> wander(s, a);
                case "tp", "teleport" -> teleport(s, a);
                case "info" -> info(s, a);
                case "refresh", "update" -> refresh(s, a);
                case "nodeaggro" -> noDeaggro(s, a);
                case "type" -> type(s, a);
                case "fly" -> fly(s, a);
                case "retreat" -> retreat(s, a);
                case "leavechance" -> leaveChance(s, a);
                case "headweb", "headwebs" -> trap(s, a, "headweb", "Head webs");
                case "deathchamber", "chamber", "death" -> trap(s, a, "chamber", "Death chamber");
                case "torturechamber", "torture", "lid" -> trap(s, a, "torture-chamber", "Torture chamber");
                default -> help(s);
            }
        } catch (NumberFormatException ex) { LifeCommand.err(s, "Invalid number."); }
    }

    private void help(CommandSender s) {
        for (String l : new String[]{
                "army spawn <1-100> <team> [type=normal|elytra|elytra:40,normal:60] [horse=yes|50%|20] [army=name] [kit=name|a:60,b:40] [mix=20/50/30] [style=random|aggressive|...] [formation=grid|circle|line] [spacing=2] [skin=true|false]",
                "army select [army-or-team name] | army select near <radius> [name] [count=<n>]   <gray>- no name = EVERY army NPC, however many batches you spawned</gray>",
                "army type <normal|elytra|elytra:40,normal:60> [team=..|army=..|all]   <gray>- change what kind of soldiers they are; elytra ones get an elytra + rockets</gray>",
                "army fly circle [radius=40] [height=30] [seconds=0] [attack=yes|no] | army fly here | army fly <x y z> | army fly <player> | army fly land   [team=..|army=..|all]   <gray>- elytra soldiers only</gray>",
                "army lineup [here|<x y z>] [size=<soldiers>] [width=<side by side>] [rows=<n>] [spacing=2] [gap=2.5] [face=front|me|<enemy>] [team=..|army=..|all] | lineup width|size|rows|spacing|gap|face <value> | lineup info|stop   <gray>- they stand in ranks and wait for the attack</gray>",
                "army attack [enemyTeam|enemyArmy|player] [team=..|army=..|all]   <gray>- line-ups charge rank by rank, vultures come down on them</gray>",
                "army vultures <enemyTeam|enemyArmy|player> [radius=18] [height=25] [team=..|army=..|all] | army vultures stop   <gray>- elytra soldiers circle over them until you say attack</gray>",
                "army volley <enemy|here|x y z> [waves=3] [pause=2] [fire=yes] [spread=2.5] [team=..|army=..|all] | army volley stop   <gray>- everyone draws, holds and lets go together (here = where you look)</gray>",
                "army ambush [<enemy>] [distance=10] [pose=lie|crouch] [team=..|army=..|all] | army ambush now|stop   <gray>- they lie down and wait, then jump at whoever comes close</gray>",
                "army drop [here|<x y z>|<player>|<enemy>] [height=140] [radius=7] [trail=team] [team=..|army=..|all]   <gray>- elytra soldiers dive out of the sky and land in a ring</gray>",
                "army torches on|off|soul|lantern|redstone|candle [share=50%] [team=..|army=..|all]   <gray>- at night: the light goes with them</gray>",
                "army wall [blocks] [speed=slow|normal] [shields=yes|no] [team=..|army=..|all] | army wall stop   <gray>- a line-up walks forward in step, shields up</gray>",
                "army warcry [text] | army chant <text> | army salute [seconds] | army bow [seconds] | army celebrate [seconds] [fireworks=no]   [team=..|army=..|all]",
                "army mimic on|off [move=no] [team=..|army=..|all]   <gray>- they do everything you do</gray>",
                "army write <text> [spacing=2] [team=..|army=..|all]   <gray>- they stand as letters on the ground</gray>",
                "army pose <salute|point|raise|present|block|aim|horn|sit|lie|crawl|kneel|none> [seconds=..] [team=..|army=..|all]",
                "army uniform <team|color|off> [pieces=chestplate,..] | army banner <team|color|off> [share=10%] | army glow <team|color|off> | army size <0.2-8|normal>   [team=..|army=..|all]",
                "army nametags on|off|hover [team=..|army=..|all] | army hearts on|off | army bodies on|off|<seconds>|clear   <gray>- the fallen stay lying</gray>",
                "army patrol [here|<x y z>|<player>] [radius=60] [height=25] [attack=yes|no] [rest=yes|no] [pairs=auto|yes|no] [team=..|army=..|all] | army patrol stop | info   <gray>- guard duty: elytra soldiers fly their rounds over an area (the others walk), go for enemies who come in, and are still at it after a restart</gray>",
                "army fly <v|arrow|line|diamond|heart|star|...> [radius=50] [height=28] [spacing=3.2] [trail=..] [team=..|army=..|all]   <gray>- round and round in formation</gray>",
                "army flyby [v|arrow|line|diamond|heart|...] [text=GG] [from=front|behind|left|right] [height=18] [passes=1] [trail=..] [team=..|army=..|all] | army flyby stop   <gray>- in formation over your head, or a word across the sky</gray>",
                "army escort [me|<player>|<npcId>] [v|arrow|line|...] [trail=..] [team=..|army=..|all] | army escort stop   <gray>- bodyguards: over your head when you walk, at your wings when you fly</gray>",
                "army airshow [v] [wheel] [helix] [cross] [heart] [star] [tornado] [burst] [halo] [trail=..] [team=..|army=..|all] | army airshow stop   <gray>- no figures named = the whole show</gray>",
                "army airraid <enemyTeam|enemyArmy|player> [with=tnt|wind|potions|arrows|fireworks] [runs=2] [blocks=no] [then=home|attack] [team=..|army=..|all] | army airraid stop",
                "army dogfight <enemyTeam|enemyArmy|player> [seconds=60] [team=..|army=..] | army dogfight stop   <gray>- a battle in the air between elytra soldiers</gray>",
                "army trail <team|rainbow|red|blue|..|off|default> [team=..|army=..|all]   <gray>- coloured smoke behind elytra soldiers</gray>",
                "army airstyle <mix|land|pass|mace|bow|default> [team=..|army=..|all]   <gray>- how elytra soldiers attack: down beside them, low and fast past them, a mace from high up, arrows from above</gray>",
                "army horse on|off [share=50%|count=20] | set | mount | dismount | info   [armor=none|leather|copper|iron|gold|diamond|netherite] [saddle=yes|no] [color=..] [markings=..] [kind=horse|skeleton|zombie|donkey|mule|camel] [speed=10] [jump=2.2] [health=30] [team=..|army=..|all]   <gray>- soldiers on horseback</gray>",
                "army kit save|apply|list|delete <name> [team]   <gray>- kits come from YOUR inventory (armor, hotbar, offhand, everything)</gray>",
                "army kit armormix <kit> iron:1-2 [netherite:0-1] | off   <gray>- random armor pieces swapped to another material each time it's put on</gray>",
                "army kit load <kit> [player] [mixed] | kit load undo   <gray>- put a kit into your (or a player's) inventory</gray>",
                "army kit shulker <kit> [player] [color] [copies=n] [mixed]   <gray>- the kit packed into shulker boxes</gray>",
                "army respawn [team]   <gray>- bring back every dead army NPC at its spawn point, with its kit</gray>",
                "army remove <team|all> | army list | army vulnerable on|off | army names [reload|refill|fix]   <gray>- names + skins of real accounts with real (non-default) skins; fix renames soldiers that have a default skin</gray>",
                "army leader set <team|army> <player|npcId|me> | clear <team|army> | list   <gray>- ONE leader per team/army</gray>",
                "army save <name> [team=<team>|army=<army>|all] | army load <name> [here|original] [team=..] [army=..] [formation=saved|grid|circle|line] [dupes] | army saves | army deletesave <name>   <gray>- keep an army (names, skins, skills, kits) and spawn it back any time</gray>",
                "army surround <enemyTeam|enemyArmy|player> [team=<yours>|army=<yours>|all] [size=<blocks>] | army surround stop | army surround size [blocks|auto] | army surround set <setting> <value> | army surround settings | army surround reset   <gray>- ring round the enemy leader where they stand, no attacking; they can walk out</gray>",
                "army follow [me|player|npcId] [team=<yours>|army=<yours>|all] [size=<blocks>] | army follow stop | army follow size [blocks|auto] | army follow set|settings|reset   <gray>- the army rings round its leader and comes along, no attacking</gray>",
                "army wander [team=<name>|army=<name>|all] [radius=20] [here] [busy=calm|normal|busy] | army wander stop [team=..|army=..|all]   <gray>- go about their day in an area (still fight enemies)</gray>",
                "army nodeaggro on|off|default [team=..|army=..|all]   <gray>- on: never back off to heal, never give up a chase</gray>",
                "army tp <here|player|x y z> [team=..|army=..|all] [near=<radius>] [count=<n>] [formation=keep|grid|circle|line] [spacing=2]   <gray>- teleport soldiers (no team/army = the selection)</gray>",
                "army info [team|army]   <gray>- soldier count, alive/dead, leaders, kits, names</gray>",
                "army refresh [team=..|army=..|all] [names]   <gray>- bring existing soldiers up to date (kit + armor mix, names/skins)</gray>",
                "army remove near <radius> [team|army] [count=<n>] | army remove selected",
                "army names reroll [team=..|army=..|all]   <gray>- everyone gets a new real name + unique skin</gray>",
                "army retreat [team=<yours>|army=<yours>|all] [from=<enemyTeam|enemyArmy|player>] [distance=40] | army retreat stop   <gray>- run (sprint-jump / a pearl) away from the enemy</gray>",
                "army leavechance [0-100]   <gray>- % chance a killed NPC leaves the game 1 s after dying</gray>",
                "army headweb [0-100|on|off|default] [team=..|army=..|all]   <gray>- how likely they go for a web in your head when they hit you against a wall (no group = everybody)</gray>",
                "army deathchamber on|off|<0-100>|default [team=..|army=..|all]   <gray>- blocks round someone who hangs in a head web</gray>",
                "army torturechamber on|off|<0-100>|default [team=..|army=..|all]   <gray>- a lid over someone in a one-block hole</gray>",
                "army route create|add|undo|list|show|delete <name> [x y z]   <gray>- waypoints (add = where you stand)</gray>",
                "army march <route|here|x y z> [loop] [style=coordinated|normal|scattered] [formation=<name>|random] [spacing=2] [speed=walk|jog|sprint|sprintjump] [team=..] [all] [keephome]",
                "army march stop|pause|resume|status|formations   <gray>- formations: column, file, double, line, wide, staggered, wedge, vee, echelon, box, diamond, square, ring, blob, scatter</gray>",
                "army spread <sparse|normal|dense|blocks> [radius=40] [team=..]   <gray>- spread the army out around you (valid, open spots only)</gray>",
                "army charge <enemyTeam|enemyArmy|player> [team=<yours>|army=<yours>]   <gray>- charge an enemy team or army; most sprint-jump on the way</gray>",
                "army speech [seconds] [radius=40] [intensity=low|normal|high] [spread=sparse|normal|dense|blocks] [team=..]  |  army speech density <sparse|normal|dense|blocks>   <gray>- the army faces you and cheers (army speech stop)</gray>",
                "army skill set <0-100> | mix <20/50/30> | style <name|random>   [team=..|army=..|all]   <gray>- no group = the selected NPCs</gray>",
                "team create|delete|list|info|add|remove|hostile   <gray>- put players and NPCs in teams, mark teams as enemies</gray>"})
            LifeCommand.say(s, "<white>/npcx " + l);
    }

    // ------------------------------------------------------------------ helpers
    List<LifeTrait> armyMembers(String team) {
        String g = team == null ? null : group(team);
        List<LifeTrait> out = new ArrayList<>(), all = new ArrayList<>();
        for (NPC n : CitizensAPI.getNPCRegistry()) {
            if (!n.hasTrait(LifeTrait.class)) continue;
            LifeTrait t = n.getOrAddTrait(LifeTrait.class);
            if (!t.isArmy()) continue;
            all.add(t);
            if (g != null && (g.equalsIgnoreCase(t.team()) || g.equalsIgnoreCase(t.armyName()))) out.add(t);
        }
        return g == null || out.isEmpty() && g.equalsIgnoreCase("all") ? all : out;
    }

    /** "red", "team=red" and "army=red" are the same group. */
    private static String group(String v) {
        int eq = v.indexOf('=');
        return eq > 0 && List.of("team", "army").contains(v.substring(0, eq).toLowerCase(Locale.ROOT)) ? v.substring(eq + 1) : v;
    }

    static Map<String, String> options(String[] a, int from) {
        Map<String, String> m = new HashMap<>();
        for (int i = from; i < a.length; i++) {
            int eq = a[i].indexOf('=');
            if (eq > 0) m.put(a[i].substring(0, eq).toLowerCase(Locale.ROOT), a[i].substring(eq + 1));
        }
        return m;
    }

    /** beginner/average/expert[/apex] weights. */
    private static double[] parseMix(String s) {
        double[] w = {20, 50, 30, 0};
        String[] p = s.split("/");
        try { for (int i = 0; i < 4 && i < p.length; i++) w[i] = Math.max(0, Double.parseDouble(p[i].trim())); }
        catch (NumberFormatException ex) { return new double[]{20, 50, 30, 0}; }
        return w[0] + w[1] + w[2] + w[3] <= 0 ? new double[]{20, 50, 30, 0} : w;
    }

    /** weights -> a skill value 0..1. The 4th tier is Apex: skill 1.0, never misses. */
    private double rollSkill(double[] w) {
        double r = rng.nextDouble() * (w[0] + w[1] + w[2] + w[3]);
        if (r < w[0]) return 0.10 + rng.nextDouble() * 0.25;
        if (r < w[0] + w[1]) return 0.40 + rng.nextDouble() * 0.25;
        if (r < w[0] + w[1] + w[2]) return 0.75 + rng.nextDouble() * 0.23;
        return 1.0;
    }

    private String rollStyle(String requested) {
        if (requested != null && !requested.equalsIgnoreCase("random"))
            for (String st : STYLES) if (st.equalsIgnoreCase(requested)) return st;
        return STYLES[rng.nextInt(STYLES.length)];
    }

    private Set<String> usedNames() {
        Set<String> u = new HashSet<>();
        for (NPC n : CitizensAPI.getNPCRegistry()) u.add(n.getName().toLowerCase(Locale.ROOT));
        for (Player p : Bukkit.getOnlinePlayers()) u.add(p.getName().toLowerCase(Locale.ROOT));
        return u;
    }

    private Location standable(World w, double x, double z, int y0) {
        int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
        if (!w.isChunkLoaded(bx >> 4, bz >> 4)) return null;
        int[] order = {0, 1, -1, 2, -2, 3, -3, 4, -4, 5, -5, 6, -6};
        for (int dy : order) {
            int y = y0 + dy;
            if (y < w.getMinHeight() + 1 || y > w.getMaxHeight() - 3) continue;
            Block floor = w.getBlockAt(bx, y - 1, bz), feet = w.getBlockAt(bx, y, bz), head = w.getBlockAt(bx, y + 1, bz);
            if (!floor.getType().isSolid() || !feet.isPassable() || feet.isLiquid() || !head.isPassable() || head.isLiquid()) continue;
            return new Location(w, bx + 0.5, y, bz + 0.5);
        }
        return null;
    }

    private List<Location> formation(Player p, int n, String type, double spacing) { return formation(p.getLocation(), n, type, spacing); }

    private List<Location> formation(Location c, int n, String type, double spacing) {
        World w = c.getWorld();
        Vector f = c.getDirection().setY(0);
        if (f.lengthSquared() < 0.01) f = new Vector(0, 0, 1);
        f.normalize();
        Vector right = new Vector(-f.getZ(), 0, f.getX());
        List<Location> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            double fo, ro;
            switch (type) {
                case "circle" -> {
                    double r = Math.max(5, n * spacing / (2 * Math.PI)) + (rng.nextDouble() - 0.5) * 1.6, ang = 2 * Math.PI * (i + (rng.nextDouble() - 0.5) * 0.5) / n;   // never a perfect circle
                    fo = Math.cos(ang) * r; ro = Math.sin(ang) * r;
                }
                case "line" -> { fo = 5; ro = (i - (n - 1) / 2.0) * spacing; }
                default -> {
                    int cols = Math.max(5, (int) Math.ceil(Math.sqrt(n)));
                    fo = 5 + (i / cols) * spacing; ro = ((i % cols) - (cols - 1) / 2.0) * spacing;
                }
            }
            double x = c.getX() + f.getX() * fo + right.getX() * ro, z = c.getZ() + f.getZ() * fo + right.getZ() * ro;
            Location spot = Ground.crowdSpot(w, x, z, c.getBlockY());                  // never water/lava, never cramped
            for (int tries = 0; spot == null && tries < 12; tries++)                    // not valid there: look nearby
                spot = Ground.crowdSpot(w, x + (rng.nextDouble() - 0.5) * 8, z + (rng.nextDouble() - 0.5) * 8, c.getBlockY());
            if (spot == null) spot = Ground.crowdSpot(w, c.getX(), c.getZ(), c.getBlockY());
            if (spot == null) spot = Ground.nearest(w, x, z, c.getBlockY());                  // rough land: anywhere it can really stand (never inside a block)
            if (spot == null) spot = c.clone();
            Vector look = c.toVector().subtract(spot.toVector());
            spot.setYaw((float) Math.toDegrees(Math.atan2(-look.getX(), look.getZ())));   // face the player
            out.add(spot);
        }
        return out;
    }

    // ------------------------------------------------------------------ saved armies: same names, skins, skills, kits - spawn them back any time
    private File savesDir() { File d = new File(pl.getDataFolder(), "armies"); d.mkdirs(); return d; }

    private static String saveId(String n) { return n.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]", ""); }

    private void saveArmy(CommandSender s, String[] a) {
        if (a.length < 3) { LifeCommand.err(s, "/npcx army save <name> [team=<team>|army=<army>|all]   (no team/army = your selection)"); return; }
        String id = saveId(a[2]);
        if (id.isEmpty()) { LifeCommand.err(s, "Use letters, numbers, _ or - for the save name."); return; }
        Map<String, String> opt = options(a, 3);
        List<LifeTrait> members = picked(s, a, opt);
        if (members == null) { members = new ArrayList<>(); for (LifeTrait t : lc.targets(s)) if (t.isArmy()) members.add(t); }
        if (members.isEmpty()) { LifeCommand.err(s, "Nobody to save (select your army, or add team=<name> / army=<name> / all)."); return; }
        YamlConfiguration y = new YamlConfiguration();
        List<Map<String, Object>> list = new ArrayList<>();
        double cx = 0, cy = 0, cz = 0;
        int placed = 0;
        String world = null;
        for (LifeTrait t : members) {
            Location l = t.getNPC().isSpawned() ? t.getNPC().getEntity().getLocation() : t.getNPC().getStoredLocation();
            if (l == null || l.getWorld() == null) continue;
            if (world == null) world = l.getWorld().getName();
            if (!l.getWorld().getName().equals(world)) continue;
            cx += l.getX(); cy += l.getY(); cz += l.getZ(); placed++;
        }
        if (placed > 0) { cx /= placed; cy /= placed; cz /= placed; }
        float yaw = s instanceof Player p ? p.getLocation().getYaw() : 0f;
        for (LifeTrait t : members) {
            NPC n = t.getNPC();
            Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("name", n.getName());
            try {
                SkinTrait st = n.getOrAddTrait(SkinTrait.class);
                if (st.getSkinName() != null) m.put("skin-name", st.getSkinName());
                if (st.getTexture() != null) m.put("skin-texture", st.getTexture());
                if (st.getSignature() != null) m.put("skin-signature", st.getSignature());
            } catch (Throwable ex) { /* no skin */ }
            m.put("team", t.team());
            m.put("army", t.armyName());
            m.put("skill", t.skill());
            m.put("type", t.type());
            if (t.style() != null) m.put("style", t.style());
            if (t.kit() != null) m.put("kit", t.kit());
            if (t.mountSpec() != null) m.put("horse", t.mountSpec().save());
            if (t.combatMode() != null) m.put("combat", t.combatMode());
            if (t.ownNoDeaggro() != null) m.put("nodeaggro", t.ownNoDeaggro());
            for (String k : LifeTrait.TRAPS) if (t.ownTrap(k) != null) m.put("trap-" + k, t.ownTrap(k));
            Map<String, String> own = new java.util.TreeMap<>(t.opts());
            String lent = own.remove("lent");                                    // (the crown of a battle that's going on right now)
            if (lent != null) for (String k : lent.split(" ")) own.remove(k);
            own.remove("duty");                                                  // (his guard duty belongs to a place)
            if (!own.isEmpty()) m.put("looks", own);
            for (String g : new String[]{t.team(), t.armyName()})
                if (g != null && n.getUniqueId().equals(pl.teams().leaderOf(g))) m.put("leader-of", g);
            Location l = n.isSpawned() ? n.getEntity().getLocation() : n.getStoredLocation();
            if (l != null && l.getWorld() != null && l.getWorld().getName().equals(world)) {
                m.put("x", l.getX()); m.put("y", l.getY()); m.put("z", l.getZ()); m.put("yaw", (double) l.getYaw());
            }
            list.add(m);
        }
        y.set("saved-by", s.getName());
        y.set("saved-at", System.currentTimeMillis());
        y.set("world", world);
        y.set("center", List.of(cx, cy, cz));
        y.set("facing", (double) yaw);
        y.set("soldiers", list);
        File f = new File(savesDir(), id + ".yml");
        boolean existed = f.exists();
        try { y.save(f); } catch (Exception ex) { LifeCommand.err(s, "Could not save: " + ex.getMessage()); return; }
        LifeCommand.say(s, (existed ? "Overwrote" : "Saved") + " army <white>" + id + "</white> with <white>" + list.size() + "</white> soldier(s) - names, skins, skills, styles, kits, teams and the formation. "
                + "Spawn it back: <white>/npcx army load " + id + "</white>");
    }

    /** Over the void (or nothing but water / lava around): soldiers would just fall out of the world. */
    private static boolean noGround(CommandSender s, Location at) {
        if (Ground.nearest(at.getWorld(), at.getX(), at.getZ(), at.getBlockY()) != null) return false;
        LifeCommand.err(s, "There's no ground here to put soldiers on. Stand somewhere solid first.");
        return true;
    }

    private void loadArmy(CommandSender s, String[] a) {
        if (!(s instanceof Player p)) { LifeCommand.err(s, "Players only (the army spawns around you)."); return; }
        if (a.length < 3) { LifeCommand.err(s, "/npcx army load <name> [here|original] [team=<new team>] [army=<new label>] [formation=saved|grid|circle|line] [spacing=2] [dupes]"); return; }
        File f = new File(savesDir(), saveId(a[2]) + ".yml");
        if (!f.exists()) { LifeCommand.err(s, "No saved army called '" + a[2] + "'. See them: /npcx army saves"); return; }
        YamlConfiguration y = YamlConfiguration.loadConfiguration(f);
        Map<String, String> opt = options(a, 3);
        List<String> flags = new ArrayList<>();
        for (int i = 3; i < a.length; i++) if (!a[i].contains("=")) flags.add(a[i].toLowerCase(Locale.ROOT));
        boolean original = flags.contains("original");
        boolean dupes = flags.contains("dupes");
        String form = opt.getOrDefault("formation", "saved").toLowerCase(Locale.ROOT);
        double spacing = 2;
        try { spacing = Math.max(1, Double.parseDouble(opt.getOrDefault("spacing", "2"))); } catch (NumberFormatException ex) { /* default */ }
        String newTeam = opt.containsKey("team") ? opt.get("team").toLowerCase(Locale.ROOT) : null;
        String newArmy = opt.containsKey("army") ? opt.get("army").toLowerCase(Locale.ROOT) : null;

        List<Map<?, ?>> raw = y.getMapList("soldiers");
        Set<String> used = new HashSet<>();
        for (NPC n : CitizensAPI.getNPCRegistry()) if (n.isSpawned()) used.add(org.bukkit.ChatColor.stripColor(n.getName()).toLowerCase(Locale.ROOT));
        for (Player op : Bukkit.getOnlinePlayers()) used.add(op.getName().toLowerCase(Locale.ROOT));
        List<Map<?, ?>> todo = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        for (Map<?, ?> m : raw) {
            String name = String.valueOf(m.get("name"));
            if (!dupes && !used.add(org.bukkit.ChatColor.stripColor(name).toLowerCase(Locale.ROOT))) { skipped.add(name); continue; }
            todo.add(m);
        }
        if (todo.isEmpty()) { LifeCommand.err(s, "Everyone in '" + a[2] + "' is already in the world" + (skipped.isEmpty() ? "" : " (add <white>dupes</white> to spawn copies anyway)") + "."); return; }
        int max = pl.getConfig().getInt("army-max", 100);
        if (todo.size() > max) todo = todo.subList(0, max);

        // where each one goes
        World w = p.getWorld();
        List<Location> spots = new ArrayList<>();
        List<Double> c = y.getDoubleList("center");
        boolean haveShape = c.size() == 3 && todo.stream().allMatch(m -> m.get("x") instanceof Number && m.get("z") instanceof Number);
        if (original) {
            World ow = Bukkit.getWorld(y.getString("world", ""));
            if (ow == null || !haveShape) { LifeCommand.err(s, "The saved spots aren't available (world missing or not saved) - loading around you instead."); original = false; }
            else for (Map<?, ?> m : todo) {
                double x = ((Number) m.get("x")).doubleValue(), z = ((Number) m.get("z")).doubleValue(), yy = m.get("y") instanceof Number n ? n.doubleValue() : 64;
                Location spot = Ground.crowdSpot(ow, x, z, (int) Math.floor(yy));
                if (spot == null) spot = new Location(ow, x, yy, z);
                spot.setYaw(m.get("yaw") instanceof Number n ? n.floatValue() : 0f);
                spots.add(spot);
            }
        }
        if (!original) {
            if (noGround(s, p.getLocation())) return;
            if (form.equals("saved") && haveShape) {                            // the same shape, turned to face the way you face
                double rot = Math.toRadians(p.getLocation().getYaw() - y.getDouble("facing", 0));
                Location me = p.getLocation();
                Vector f0 = me.getDirection().setY(0);
                if (f0.lengthSquared() < 0.01) f0 = new Vector(0, 0, 1);
                f0.normalize().multiply(4);                                     // a few blocks in front of you
                for (Map<?, ?> m : todo) {
                    double dx = ((Number) m.get("x")).doubleValue() - c.get(0), dz = ((Number) m.get("z")).doubleValue() - c.get(2);
                    double rx = dx * Math.cos(rot) - dz * Math.sin(rot), rz = dx * Math.sin(rot) + dz * Math.cos(rot);
                    double x = me.getX() + f0.getX() + rx, z = me.getZ() + f0.getZ() + rz;
                    Location spot = Ground.crowdSpot(w, x, z, me.getBlockY());
                    for (int tries = 0; spot == null && tries < 12; tries++) spot = Ground.crowdSpot(w, x + (rng.nextDouble() - 0.5) * 6, z + (rng.nextDouble() - 0.5) * 6, me.getBlockY());
                    if (spot == null) spot = Ground.nearest(w, x, z, me.getBlockY());
                    if (spot == null) spot = me.clone();
                    float sy = m.get("yaw") instanceof Number n ? n.floatValue() : me.getYaw();
                    spot.setYaw((float) (sy + Math.toDegrees(rot)));
                    spots.add(spot);
                }
            } else spots = formation(p, todo.size(), form.equals("saved") ? "grid" : form, spacing);
        }

        final List<Map<?, ?>> go = todo;
        final List<Location> where = spots;
        final boolean vulnerable = pl.getConfig().getBoolean("army-vulnerable", true);
        final int perTick = Math.max(1, pl.getConfig().getInt("army-spawn-per-tick", 4));
        final List<Integer> ids = new ArrayList<>();
        LifeCommand.say(s, "Loading army <white>" + saveId(a[2]) + "</white>: <white>" + go.size() + "</white> soldier(s)"
                + (skipped.isEmpty() ? "" : " (" + skipped.size() + " already in the world, skipped - add <white>dupes</white> to spawn copies)") + "...");
        new BukkitRunnable() {
            int i = 0;
            @Override public void run() {
                for (int k = 0; k < perTick && i < go.size(); k++, i++) {
                    Map<?, ?> m = go.get(i);
                    String name = String.valueOf(m.get("name"));
                    String team = newTeam != null ? newTeam : m.get("team") != null ? String.valueOf(m.get("team")) : "army";
                    String label = newArmy != null ? newArmy : newTeam != null ? newTeam : m.get("army") != null ? String.valueOf(m.get("army")) : team;
                    if (!pl.teams().exists(team)) pl.teams().create(team);
                    NPC npc = CitizensAPI.getNPCRegistry().createNPC(EntityType.PLAYER, name);
                    LifeTrait t = npc.getOrAddTrait(LifeTrait.class);
                    t.setArmy(true);
                    t.setTeam(team);
                    t.setArmyName(label);
                    t.setSkill(m.get("skill") instanceof Number n ? n.doubleValue() : 0.5);
                    if (m.get("style") != null) t.setStyle(String.valueOf(m.get("style")));
                    if (m.get("kit") != null && pl.kits().get(String.valueOf(m.get("kit"))) != null) t.setKit(String.valueOf(m.get("kit")));
                    if (m.get("combat") != null) t.setCombatMode(String.valueOf(m.get("combat")));
                    if (m.get("nodeaggro") instanceof Boolean nd) t.setNoDeaggro(nd);
                    for (String trap : LifeTrait.TRAPS) if (m.get("trap-" + trap) instanceof Number n) t.setTrap(trap, n.doubleValue());
                    if (m.get("looks") instanceof Map<?, ?> own) {
                        for (Map.Entry<?, ?> e : own.entrySet()) t.setOpt(String.valueOf(e.getKey()), String.valueOf(e.getValue()));
                        if (t.opt("glow") != null) Looks.glow(t, t.opt("glow"));
                        if (t.opt("tags") != null) Looks.tag(t, t.opt("tags"));
                    }
                    if (m.get("type") != null) t.setType(String.valueOf(m.get("type")));
                    if (m.get("horse") != null) t.setMount(MountSpec.load(String.valueOf(m.get("horse"))), true);
                    npc.setProtected(!vulnerable);
                    MetaUtil.set(npc, "RESPAWN_DELAY", -1);
                    try {
                        SkinTrait st = npc.getOrAddTrait(SkinTrait.class);
                        Object tex = m.get("skin-texture"), sig = m.get("skin-signature"), sn = m.get("skin-name");
                        if (tex != null && sig != null) st.setSkinPersistent(sn != null ? String.valueOf(sn) : name, String.valueOf(sig), String.valueOf(tex));   // the exact saved skin
                        else st.setSkinName(sn != null ? String.valueOf(sn) : name);
                    } catch (Throwable ex) { /* skins are optional */ }
                    npc.spawn(where.get(Math.min(i, where.size() - 1)));
                    ids.add(npc.getId());
                    Object lead = m.get("leader-of");
                    if (lead != null) {                                         // they led their team/army when saved: lead it again
                        String g = newTeam != null && String.valueOf(lead).equalsIgnoreCase(String.valueOf(m.get("team"))) ? newTeam
                                : newArmy != null && String.valueOf(lead).equalsIgnoreCase(String.valueOf(m.get("army"))) ? newArmy : String.valueOf(lead);
                        pl.teams().setLeader(g, npc.getUniqueId());
                    }
                }
                if (i >= go.size()) {
                    cancel();
                    lc.setSelection(s, new LinkedHashSet<>(ids));
                    LifeCommand.say(s, "Army <white>" + saveId(a[2]) + "</white> is back: <white>" + ids.size() + "</white> soldier(s), selected.");
                }
            }
        }.runTaskTimer(pl, 1L, 1L);
    }

    private void listSaves(CommandSender s) {
        File[] fs = savesDir().listFiles((d, n) -> n.endsWith(".yml"));
        if (fs == null || fs.length == 0) { LifeCommand.say(s, "No saved armies yet. Save one: <white>/npcx army save <name> team=<team></white>"); return; }
        java.util.Arrays.sort(fs);
        LifeCommand.say(s, "Saved armies:");
        for (File f : fs) {
            YamlConfiguration y = YamlConfiguration.loadConfiguration(f);
            int n = y.getMapList("soldiers").size();
            Set<String> teams = new java.util.TreeSet<>();
            for (Map<?, ?> m : y.getMapList("soldiers")) if (m.get("team") != null) teams.add(String.valueOf(m.get("team")));
            LifeCommand.say(s, "  <white>" + f.getName().replace(".yml", "") + "</white> - " + n + " soldier(s), team " + String.join("/", teams)
                    + " <gray>(" + new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm").format(new java.util.Date(y.getLong("saved-at"))) + ")</gray>");
        }
    }

    private void deleteSave(CommandSender s, String[] a) {
        if (a.length < 3) { LifeCommand.err(s, "/npcx army deletesave <name>"); return; }
        File f = new File(savesDir(), saveId(a[2]) + ".yml");
        if (!f.exists()) { LifeCommand.err(s, "No saved army called '" + a[2] + "'."); return; }
        LifeCommand.say(s, f.delete() ? "Deleted saved army <white>" + saveId(a[2]) + "</white>." : "Could not delete it.");
    }

    private List<String> saveNames() {
        List<String> out = new ArrayList<>();
        File[] fs = savesDir().listFiles((d, n) -> n.endsWith(".yml"));
        if (fs != null) for (File f : fs) out.add(f.getName().replace(".yml", ""));
        return out;
    }

    // ------------------------------------------------------------------ spawn
    private void spawn(CommandSender s, String[] a) {
        if (!(s instanceof Player p)) { LifeCommand.err(s, "Players only (the army spawns around you)."); return; }
        if (a.length < 4) { LifeCommand.err(s, "/npcx army spawn <1-100> <team> [type=normal|elytra|elytra:40,normal:60] [kit=..] [mix=20/50/30] [style=..] [formation=..] [spacing=..]"); return; }
        int max = pl.getConfig().getInt("army-max", 100);
        int count = Integer.parseInt(a[2]);
        if (count < 1 || count > max) { LifeCommand.err(s, "Count must be 1-" + max + "."); return; }
        String team = a[3].toLowerCase(Locale.ROOT);
        Map<String, String> opt = options(a, 4);

        final String kitSpec = opt.get("kit");
        if (kitSpec != null && pl.kits().pick(kitSpec) == null) { LifeCommand.err(s, "No such kit. Save one first: /npcx army kit save <name>"); return; }
        final double[] mix = parseMix(opt.getOrDefault("mix", pl.getConfig().getString("army-default-mix", "20/50/30")));
        final String style = opt.get("style");
        double spacing = 2;
        try { spacing = Math.max(1, Double.parseDouble(opt.getOrDefault("spacing", "2"))); } catch (NumberFormatException ex) { /* keep default */ }
        final boolean skins = Boolean.parseBoolean(opt.getOrDefault("skin", "true"));
        final boolean vulnerable = pl.getConfig().getBoolean("army-vulnerable", true);
        final int perTick = Math.max(1, pl.getConfig().getInt("army-spawn-per-tick", 4));

        final String typeSpec = opt.getOrDefault("type", pl.getConfig().getString("army-default-type", SoldierType.NORMAL));
        String badType = SoldierType.check(typeSpec);
        if (badType != null) { LifeCommand.err(s, badType); return; }
        final List<String> types = SoldierType.deal(typeSpec, count);
        final MountSpec horse = MountSpec.fromConfig();
        String badHorse = horse.read(opt, null);
        if (badHorse != null) { LifeCommand.err(s, badHorse); return; }
        final int riders = opt.containsKey("horse") ? share(opt.get("horse"), count) : 0;
        if (riders < 0) { LifeCommand.err(s, "horse= must be yes, no, a share like 50% or a number of soldiers."); return; }
        for (String k : opt.keySet()) if (riders == 0 && MountSpec.isKey(k)) { LifeCommand.err(s, k + "= is about horses. Add horse=yes (or horse=50%) to put them on horses."); return; }
        final List<Boolean> rides = new ArrayList<>();
        for (int i = 0; i < count; i++) rides.add(i < riders);
        java.util.Collections.shuffle(rides, rng);
        if (noGround(s, p.getLocation())) return;

        final String armyLabel = opt.getOrDefault("army", team).toLowerCase(Locale.ROOT);    // name several batches the same to select them as ONE army
        if (!pl.teams().exists(team)) { pl.teams().create(team); LifeCommand.say(s, "Created team <white>" + team + "</white>."); }
        final List<NameManager.Pick> names = pl.names().take(count, usedNames());
        long fillers = names.stream().filter(n -> !n.real()).count();
        if (fillers > 0) LifeCommand.say(s, "<yellow>Only " + (count - fillers) + " checked real-account names with real skins are ready yet (" + pl.names().pendingCount()
                + " being checked). " + fillers + " get a placeholder name" + (names.stream().anyMatch(NameManager.Pick::hasSkin) ? " wearing a real player's skin" : "")
                + " and are renamed automatically once more are found.</yellow>");
        final List<Location> spots = formation(p, count, opt.getOrDefault("formation", "grid").toLowerCase(Locale.ROOT), spacing);
        final List<Integer> ids = new ArrayList<>();
        final int total = count;

        LifeCommand.say(s, "Spawning <white>" + count + "</white> NPCs for team <white>" + team + "</white>" + (types.contains(SoldierType.ELYTRA) ? " (<white>" + java.util.Collections.frequency(types, SoldierType.ELYTRA) + "</white> with elytra)" : "")
                + (riders > 0 ? " (<white>" + riders + "</white> on horseback)" : "") + "...");
        new BukkitRunnable() {
            int i = 0;
            @Override public void run() {
                for (int k = 0; k < perTick && i < total; k++, i++) {
                    NameManager.Pick pk = names.get(i);
                    NPC npc = CitizensAPI.getNPCRegistry().createNPC(EntityType.PLAYER, pk.name());
                    LifeTrait t = npc.getOrAddTrait(LifeTrait.class);
                    t.setArmy(true);
                    t.setTeam(team);
                    t.setArmyName(armyLabel);
                    t.setSkill(rollSkill(mix));
                    t.setStyle(rollStyle(style));
                    t.setKit(pl.kits().pick(kitSpec));
                    t.setType(types.get(i));
                    if (rides.get(i)) t.setMount(horse.copy().settle(rng), true);
                    npc.setProtected(!vulnerable);
                    MetaUtil.set(npc, "RESPAWN_DELAY", -1);          // dead NPCs stay dead until /npcx army respawn
                    if (skins && (pk.real() || pk.hasSkin())) NameManager.applySkin(npc, pk);   // a checked, real (non-default) skin
                    npc.spawn(spots.get(i));
                    ids.add(npc.getId());
                }
                if (i >= total) {
                    cancel();
                    lc.setSelection(s, new LinkedHashSet<>(ids));
                    pl.names().requestRefill();
                    LifeCommand.say(s, "Spawned <white>" + ids.size() + "</white> NPCs and selected them all. Next: <white>/npcx army kit apply <kit></white>");
                }
            }
        }.runTaskTimer(pl, 1L, 1L);
    }

    // ------------------------------------------------------------------ respawn / remove / select / list
    private void respawn(CommandSender s, String[] a) {
        String team = a.length > 2 ? a[2] : null;
        final List<LifeTrait> dead = new ArrayList<>();
        List<LifeTrait> all = armyMembers(team);
        if (all.isEmpty() && team != null) { LifeCommand.err(s, "No soldiers in a team or army called '" + group(team) + "'."); return; }
        for (LifeTrait t : all) if (!t.getNPC().isSpawned()) dead.add(t);
        if (dead.isEmpty()) { LifeCommand.say(s, "Nobody to respawn: they're all alive."); return; }
        final int perTick = Math.max(1, pl.getConfig().getInt("army-spawn-per-tick", 4));
        final Set<Integer> ids = new LinkedHashSet<>();
        new BukkitRunnable() {
            int ticks = 0;
            @Override public void run() {
                int k = 0;
                for (java.util.Iterator<LifeTrait> it = dead.iterator(); it.hasNext() && k < perTick;) {
                    LifeTrait t = it.next();
                    if (bodyThere(t.getNPC()) && ticks < 60) continue;               // killed only just now: once its body is gone
                    it.remove();
                    k++;
                    if (t.getNPC().isSpawned()) continue;
                    Location at = t.center() != null ? t.center() : t.getNPC().getStoredLocation();
                    if (at != null && t.getNPC().spawn(at)) ids.add(t.getNPC().getId());   // kit is re-applied on spawn
                }
                ticks++;
                if (dead.isEmpty()) {
                    cancel();
                    lc.setSelection(s, new LinkedHashSet<>(ids));
                    LifeCommand.say(s, "Respawned <white>" + ids.size() + "</white> NPC(s) with their kits.");
                }
            }
        }.runTaskTimer(pl, 1L, 1L);
    }

    /** Is the body of the one that was killed still lying around? (The server doesn't take a second one with the same id.) */
    static boolean bodyThere(NPC n) {
        try { return Bukkit.getEntity(n.getMinecraftUniqueId()) != null; } catch (LinkageError ex) { return false; }   // (an older Citizens)
    }

    private void remove(CommandSender s, String[] a) {
        if (a.length < 3) { LifeCommand.err(s, "/npcx army remove <team|all> | army remove near <radius> [team|army] [count=<n>] | army remove selected"); return; }
        if (a[2].equalsIgnoreCase("selected") || a[2].equalsIgnoreCase("selection")) {
            List<LifeTrait> sel = new ArrayList<>(lc.targets(s));
            sel.removeIf(t -> !t.isArmy());
            for (LifeTrait t : sel) t.getNPC().destroy();
            lc.setSelection(s, new LinkedHashSet<>());
            LifeCommand.say(s, "Removed <white>" + sel.size() + "</white> selected soldier(s).");
            return;
        }
        if (a[2].equalsIgnoreCase("near")) {
            if (!(s instanceof Player p)) { LifeCommand.err(s, "Players only."); return; }
            double r;
            try { r = a.length > 3 ? Double.parseDouble(a[3]) : 10; } catch (NumberFormatException ex) { LifeCommand.err(s, "/npcx army remove near <radius> [team|army] [count=<n>]"); return; }
            Map<String, String> o = options(a, 4);
            String grp = a.length > 4 && !a[4].contains("=") ? a[4] : o.getOrDefault("team", o.get("army"));
            List<LifeTrait> close = new ArrayList<>();
            for (LifeTrait t : armyMembers(grp)) {
                if (!t.getNPC().isSpawned()) continue;
                Entity e = t.getNPC().getEntity();
                if (e.getWorld() == p.getWorld() && e.getLocation().distance(p.getLocation()) <= r) close.add(t);
            }
            close.sort(Comparator.comparingDouble(t -> t.getNPC().getEntity().getLocation().distance(p.getLocation())));
            if (o.containsKey("count")) try { int k = Math.max(1, Integer.parseInt(o.get("count"))); if (close.size() > k) close = new ArrayList<>(close.subList(0, k)); } catch (NumberFormatException ex) { /* all */ }
            for (LifeTrait t : close) t.getNPC().destroy();
            lc.setSelection(s, new LinkedHashSet<>());
            LifeCommand.say(s, "Removed <white>" + close.size() + "</white> soldier(s) within " + (long) r + " blocks" + (grp != null ? " from <white>" + grp + "</white>" : "") + ".");
            return;
        }
        String team = a[2].equalsIgnoreCase("all") ? null : a[2];
        List<LifeTrait> list = armyMembers(team);
        if (list.isEmpty() && team != null) { LifeCommand.err(s, "No soldiers in a team or army called '" + group(team) + "'."); return; }
        for (LifeTrait t : list) t.getNPC().destroy();
        lc.setSelection(s, new LinkedHashSet<>());
        LifeCommand.say(s, "Removed <white>" + list.size() + "</white> NPC(s).");
    }

    private void select(CommandSender s, String[] a) {
        if (a.length > 2 && a[2].equalsIgnoreCase("near")) {            // /npcx army select near <radius> [team]
            if (!(s instanceof Player p)) { LifeCommand.err(s, "Players only."); return; }
            double r = a.length > 3 ? Double.parseDouble(a[3]) : 30;
            Map<String, String> o = options(a, 4);
            String grp = a.length > 4 && !a[4].contains("=") ? a[4] : o.getOrDefault("team", o.get("army"));
            List<LifeTrait> close = new ArrayList<>();
            for (LifeTrait t : armyMembers(grp)) {
                if (!t.getNPC().isSpawned()) continue;
                org.bukkit.entity.Entity e = t.getNPC().getEntity();
                if (e.getWorld() == p.getWorld() && e.getLocation().distance(p.getLocation()) <= r) close.add(t);
            }
            close.sort(Comparator.comparingDouble(t -> t.getNPC().getEntity().getLocation().distance(p.getLocation())));
            if (o.containsKey("count")) try { int k = Math.max(1, Integer.parseInt(o.get("count"))); if (close.size() > k) close = new ArrayList<>(close.subList(0, k)); } catch (NumberFormatException ex) { /* all */ }
            Set<Integer> near = new LinkedHashSet<>();
            for (LifeTrait t : close) near.add(t.getNPC().getId());
            lc.setSelection(s, near);
            LifeCommand.say(s, "Selected <white>" + near.size() + "</white> army NPC(s) within " + (long) r + " blocks.");
            return;
        }
        List<LifeTrait> list = armyMembers(a.length > 2 ? a[2] : null);
        if (list.isEmpty() && a.length > 2) { LifeCommand.err(s, "No soldiers in a team or army called '" + group(a[2]) + "'."); return; }
        Set<Integer> ids = new LinkedHashSet<>();
        for (LifeTrait t : list) ids.add(t.getNPC().getId());
        lc.setSelection(s, ids);
        LifeCommand.say(s, "Selected <white>" + ids.size() + "</white> army NPC(s).");
    }

    private void list(CommandSender s) {
        Map<String, int[]> counts = new TreeMap<>();
        for (LifeTrait t : armyMembers(null)) {
            int[] c = counts.computeIfAbsent(t.team() == null ? "(no team)" : t.team(), x -> new int[2]);
            c[0]++;
            if (t.getNPC().isSpawned()) c[1]++;
        }
        if (counts.isEmpty()) { LifeCommand.say(s, "No army NPCs." + (pl.leftCount() > 0 ? " " + pl.leftCount() + " left for good after dying this session." : "")); return; }
        for (Map.Entry<String, int[]> en : counts.entrySet())
            LifeCommand.say(s, "<white>" + en.getKey() + "</white>: " + en.getValue()[1] + " alive / " + en.getValue()[0] + " total");
        if (pl.leftCount() > 0) LifeCommand.say(s, pl.leftCount() + " left for good after dying this session.");
    }

    private void vulnerable(CommandSender s, String[] a) {
        boolean on = a.length < 3 || !(a[2].equalsIgnoreCase("off") || a[2].equalsIgnoreCase("false"));
        pl.getConfig().set("army-vulnerable", on);
        for (LifeTrait t : armyMembers(null)) t.getNPC().setProtected(!on);
        LifeCommand.say(s, "Army NPCs are now <white>" + (on ? "vulnerable (they can die)" : "invulnerable") + "</white>. Put army-vulnerable in config.yml to keep it after a restart.");
    }

    private void names(CommandSender s, String[] a) {
        if (a.length > 2 && a[2].equalsIgnoreCase("reload")) pl.names().load();
        if (a.length > 2 && a[2].equalsIgnoreCase("refill")) pl.names().requestRefill();
        if (a.length > 2 && (a[2].equalsIgnoreCase("reroll") || a[2].equalsIgnoreCase("new"))) {
            Map<String, String> opt = options(a, 3);
            List<LifeTrait> picked = picked(s, a, opt);
            List<LifeTrait> ts = picked != null ? picked : lc.targets(s);
            if (ts.isEmpty()) { LifeCommand.err(s, "/npcx army names reroll [team=<name>|army=<name>|all]   (no team/army = your selection)"); return; }
            int[] r = pl.names().renameSoldiers(ts, true);
            LifeCommand.say(s, "<white>" + r[0] + "</white> soldier(s) got a new real player's name and their own unique skin."
                    + (r[1] > 0 ? " <yellow>" + r[1] + " kept their old name - not enough checked names ready yet (" + pl.names().verifiedCount() + " ready). Run it again in a few minutes.</yellow>" : ""));
            return;
        }
        if (a.length > 2 && a[2].equalsIgnoreCase("fix")) {
            Map<String, String> opt = options(a, 3);
            List<LifeTrait> picked = picked(s, a, opt);
            int[] r = pl.names().renameSoldiers(picked != null ? picked : armyMembers(null), false);
            LifeCommand.say(s, r[0] > 0 ? "<white>" + r[0] + "</white> soldier(s) with a default skin, a fake name or a skin another NPC also wears got a real player's name and their own skin."
                    + (r[1] > 0 ? " <yellow>" + r[1] + " still waiting - not enough checked names ready.</yellow>" : "")
                    : "Every soldier already has a checked name and a unique skin" + (r[1] > 0 ? " (" + r[1] + " waiting for checked names)" : "") + ". Names still being checked: " + pl.names().pendingCount() + ".");
        }
        LifeCommand.say(s, "Real-account names WITH real skins ready: <white>" + pl.names().verifiedCount() + "</white> (target "
                + pl.getConfig().getInt("names-pool-target", 1000) + ", filled in the background). Being checked: " + pl.names().pendingCount()
                + ". Skipped for a default skin: " + pl.names().defaultSkipped() + ", for a skin someone else already has: " + pl.names().dupSkipped()
                + ". Built-in real usernames left to try: " + pl.names().seedLeft() + "/" + pl.names().seedCount() + ". names.txt candidates: " + pl.names().fileCount() + ".");
        if (pl.names().lastError() != null) LifeCommand.say(s, "<red>Last lookup problem:</red> " + pl.names().lastError());
        if (pl.names().verifiedCount() > 0) LifeCommand.say(s, "<gray>e.g. " + String.join(", ", pl.names().sample(6)));
    }

    // ------------------------------------------------------------------ leader / surround / leave chance
    private boolean groupExists(String g) { return pl.teams().exists(g) || armyNames().contains(g.toLowerCase(Locale.ROOT)); }

    private static String nameOf(UUID id) {
        Entity e = Bukkit.getEntity(id);
        if (e != null) return e.getName();
        NPC n = CitizensAPI.getNPCRegistry().getByUniqueId(id);
        if (n != null) return n.getName();
        String p = Bukkit.getOfflinePlayer(id).getName();
        return p == null ? id.toString().substring(0, 8) : p;
    }

    private static Entity entityOf(UUID id) {
        Entity e = Bukkit.getEntity(id);
        if (e != null) return e;
        NPC n = CitizensAPI.getNPCRegistry().getByUniqueId(id);
        return n != null && n.isSpawned() ? n.getEntity() : null;
    }

    private void leader(CommandSender s, String[] a) {
        String sub = a.length > 2 ? a[2].toLowerCase(Locale.ROOT) : "list";
        switch (sub) {
            case "list" -> {
                if (pl.teams().leaders().isEmpty()) { LifeCommand.say(s, "No leaders set. /npcx army leader set <team|army> <player|npcId|me>"); return; }
                for (Map.Entry<String, UUID> en : pl.teams().leaders().entrySet())
                    LifeCommand.say(s, "<white>" + en.getKey() + "</white> is led by <white>" + nameOf(en.getValue()) + "</white>");
            }
            case "clear" -> {
                if (a.length < 4 || !pl.teams().clearLeader(group(a[3]))) LifeCommand.err(s, "That team/army has no leader.");
                else LifeCommand.say(s, "Leader cleared.");
            }
            case "set" -> {
                if (a.length < 5) { LifeCommand.err(s, "/npcx army leader set <team|army> <player|npcId|me>"); return; }
                String group = group(a[3]).toLowerCase(Locale.ROOT);
                if (!groupExists(group)) { LifeCommand.err(s, "No team or army called '" + group(a[3]) + "'."); return; }
                UUID id = null;
                if (a[4].equalsIgnoreCase("me") && s instanceof Player p) id = p.getUniqueId();
                else {
                    Player p = Bukkit.getPlayerExact(a[4]);
                    if (p != null) id = p.getUniqueId();
                    else try {
                        NPC n = CitizensAPI.getNPCRegistry().getById(Integer.parseInt(a[4]));
                        if (n != null) id = n.getUniqueId();
                    } catch (NumberFormatException ex) { /* not an id */ }
                }
                if (id == null) { LifeCommand.err(s, "No online player or NPC id '" + a[4] + "'."); return; }
                UUID old = pl.teams().setLeader(group, id);
                LifeCommand.say(s, "<white>" + nameOf(id) + "</white> now leads <white>" + group + "</white>"
                        + (old != null && !old.equals(id) ? " (replacing " + nameOf(old) + " - there is only ever one leader)" : "") + ".");
            }
            default -> LifeCommand.err(s, "/npcx army leader set|clear|list");
        }
    }

    private void surround(CommandSender s, String[] a) {
        if (a.length < 3) { LifeCommand.err(s, "/npcx army surround <enemyTeam|enemyArmy|player> [team=<yours>|army=<yours>|all]  |  army surround stop"); return; }
        if (a[2].equalsIgnoreCase("stop")) { int n = pl.surround().stop(false, picked(s, a, options(a, 3))); LifeCommand.say(s, n > 0 ? "The soldiers break the circle." : "Nobody is surrounding anyone."); return; }
        if (a[2].equalsIgnoreCase("size")) { ringSize(s, a, "surround"); return; }
        if (a[2].equalsIgnoreCase("set")) { ringSet(s, a, "surround"); return; }
        if (a[2].equalsIgnoreCase("settings")) { ringSettings(s, "surround"); return; }
        if (a[2].equalsIgnoreCase("reset")) { ringReset(s, "surround"); return; }
        Entity leader = Bukkit.getPlayerExact(a[2]);
        if (leader == null) {
            UUID id = pl.teams().leaderOf(a[2]);
            if (id == null) { LifeCommand.err(s, "'" + a[2] + "' has no leader. Set one: /npcx army leader set " + a[2] + " <player|npcId>"); return; }
            leader = entityOf(id);
            if (leader == null) { LifeCommand.err(s, "The leader of " + a[2] + " (" + nameOf(id) + ") isn't in the world right now."); return; }
        }
        Map<String, String> opt = options(a, 3);
        List<LifeTrait> soldiers;
        if (opt.containsKey("team")) soldiers = armyMembers(opt.get("team"));
        else if (opt.containsKey("army")) soldiers = armyMembers(opt.get("army"));
        else if (Arrays.asList(a).contains("all")) soldiers = armyMembers(null);
        else soldiers = lc.targets(s);
        double size = 0;
        try { if (opt.containsKey("size")) size = Math.max(1.5, Double.parseDouble(opt.get("size"))); } catch (NumberFormatException ex) { LifeCommand.err(s, "size= must be a number of blocks."); return; }
        int n = pl.surround().start(s, leader, soldiers, false, size);
        if (n == 0) LifeCommand.err(s, "Nobody to surround with (select your army, or add team=<name> / army=<name> / all).");
        else LifeCommand.say(s, "<white>" + n + "</white> soldier(s) move in to surround <white>" + leader.getName() + "</white> - they won't attack. <gray>/npcx army surround stop</gray>");
    }

    /** army surround|follow size [blocks|auto]: the inner ring's distance from the leader, saved to config.yml. */
    private void ringSize(CommandSender s, String[] a, String key) {
        if (a.length < 4) {
            double r = pl.getConfig().getDouble(key + ".radius", 0);
            LifeCommand.say(s, key + " size: <white>" + (r > 0 ? r + " blocks" : "auto (" + pl.getConfig().getDouble(key + ".min-radius", 5) + "-" + pl.getConfig().getDouble(key + ".max-radius", 9) + " blocks, grows with the army)") + "</white>");
            return;
        }
        double v = 0;
        if (!a[3].equalsIgnoreCase("auto")) {
            try { v = Math.max(1.5, Math.min(64, Double.parseDouble(a[3]))); } catch (NumberFormatException ex) { LifeCommand.err(s, "Give a number of blocks, or auto."); return; }
        }
        pl.getConfig().set(key + ".radius", v);
        pl.saveConfig();
        pl.surround().reshape(key.equals("follow"));
        LifeCommand.say(s, key + " size set to <white>" + (v > 0 ? v + " blocks" : "auto") + "</white> (saved). Takes effect next time a ring forms or someone falls.");
    }

    static final List<String> RING_KEYS = List.of("messiness", "spacing", "radius", "min-radius", "max-radius", "min-distance", "ring-gap",
            "eat-gap-min-seconds", "eat-gap-max-seconds");
    private static final Map<String, String> RING_INFO = Map.of(
            "messiness", "0 = neat even circle, 1 = very loose (also 0-100%)",
            "spacing", "blocks between neighbours",
            "radius", "inner ring distance from the leader (auto = just big enough)",
            "min-radius", "auto ring is never smaller than this",
            "max-radius", "auto ring is never bigger than this (then extra rings)",
            "min-distance", "nobody stands closer to the leader than this",
            "ring-gap", "distance between rings in a big army",
            "eat-gap-min-seconds", "shortest gap between soldiers eating",
            "eat-gap-max-seconds", "longest gap between soldiers eating");

    private static String ringKey(String k) {
        k = k.toLowerCase(Locale.ROOT);
        return switch (k) {
            case "size", "distance" -> "radius";
            case "mess", "messy", "scatter", "scattered", "loose", "looseness" -> "messiness";
            case "gap", "space" -> "spacing";
            case "closest", "min" -> "min-distance";
            case "rings", "ringgap" -> "ring-gap";
            default -> k;
        };
    }

    /** army surround|follow set <setting> <value>: changes a ring setting, saves it, and re-forms the rings that are up right now. */
    private void ringSet(CommandSender s, String[] a, String sec) {
        if (a.length < 5) {
            LifeCommand.err(s, "/npcx army " + sec + " set <setting> <value>   settings: " + String.join(", ", RING_KEYS) + "  (see them: /npcx army " + sec + " settings)");
            return;
        }
        String k = ringKey(a[3]);
        if (!RING_KEYS.contains(k)) { LifeCommand.err(s, "Unknown setting '" + a[3] + "'. Pick: " + String.join(", ", RING_KEYS)); return; }
        String raw = a[4].trim().toLowerCase(Locale.ROOT);
        double v;
        if (raw.equals("auto") && k.equals("radius")) v = 0;
        else {
            boolean pct = raw.endsWith("%");
            try { v = Double.parseDouble(pct ? raw.substring(0, raw.length() - 1) : raw); } catch (NumberFormatException ex) { LifeCommand.err(s, "Give a number" + (k.equals("radius") ? " or auto." : ".")); return; }
            if (k.equals("messiness")) { if (pct || v > 1) v /= 100.0; v = Math.max(0, Math.min(1, v)); }
            else if (k.equals("spacing")) v = Math.max(0.8, Math.min(16, v));
            else if (k.startsWith("eat-gap")) v = Math.max(0, Math.min(600, v));
            else v = Math.max(0, Math.min(64, v));
        }
        pl.getConfig().set(sec + "." + k, v);
        pl.saveConfig();
        int n = pl.surround().reshape(sec.equals("follow"));
        LifeCommand.say(s, sec + " <white>" + k + "</white> = <white>" + (k.equals("radius") && v == 0 ? "auto" : Math.round(v * 100) / 100.0) + "</white> (saved)"
                + (n > 0 ? " - " + n + " ring(s) re-formed now." : "."));
    }

    private void ringSettings(CommandSender s, String sec) {
        LifeCommand.say(s, "<white>" + sec + "</white> settings  <gray>(change: /npcx army " + sec + " set <setting> <value>, defaults: /npcx army " + sec + " reset)</gray>");
        for (String k : RING_KEYS) {
            double v = pl.getConfig().getDouble(sec + "." + k);
            LifeCommand.say(s, "  " + k + ": <white>" + (k.equals("radius") && v == 0 ? "auto" : Math.round(v * 100) / 100.0) + "</white>  <gray>" + RING_INFO.get(k) + "</gray>");
        }
    }

    private void ringReset(CommandSender s, String sec) {
        for (String k : RING_KEYS) pl.getConfig().set(sec + "." + k, null);
        pl.saveConfig();
        pl.reloadConfig();
        int n = pl.surround().reshape(sec.equals("follow"));
        LifeCommand.say(s, sec + " settings are back to the defaults" + (n > 0 ? " - " + n + " ring(s) re-formed." : "."));
    }

    /** team= / army= / all, or null if none of them was given. */
    List<LifeTrait> picked(CommandSender s, String[] a, Map<String, String> opt) {
        if (opt.containsKey("team")) return armyMembers(opt.get("team"));
        if (opt.containsKey("army")) return armyMembers(opt.get("army"));
        if (Arrays.stream(a).anyMatch("all"::equalsIgnoreCase)) return armyMembers(null);
        if (Arrays.stream(a).skip(2).anyMatch("selected"::equalsIgnoreCase)) return lc.targets(s);
        return null;
    }

    /** Like picked(); with nothing given it's the groups you lead, else your selection. */
    List<LifeTrait> orLed(CommandSender s, String[] a, Map<String, String> opt) {
        List<LifeTrait> out = picked(s, a, opt);
        if (out != null) return new ArrayList<>(out);
        out = new ArrayList<>();
        Set<Integer> sel = lc.selection(s);
        if (s instanceof Player p && (sel == null || sel.isEmpty()))
            for (Map.Entry<String, UUID> en : pl.teams().leaders().entrySet())
                if (en.getValue().equals(p.getUniqueId())) for (LifeTrait t : armyMembers(en.getKey())) if (!out.contains(t)) out.add(t);
        return out.isEmpty() ? new ArrayList<>(lc.targets(s)) : out;
    }

    private void follow(CommandSender s, String[] a) {
        if (a.length >= 3 && a[2].equalsIgnoreCase("stop")) { int n = pl.surround().stop(true, picked(s, a, options(a, 3))); LifeCommand.say(s, n > 0 ? "<white>" + n + "</white> soldier(s) stop following." : "Nobody is following anyone."); return; }
        if (a.length >= 3 && a[2].equalsIgnoreCase("size")) { ringSize(s, a, "follow"); return; }
        if (a.length >= 3 && a[2].equalsIgnoreCase("set")) { ringSet(s, a, "follow"); return; }
        if (a.length >= 3 && a[2].equalsIgnoreCase("settings")) { ringSettings(s, "follow"); return; }
        if (a.length >= 3 && a[2].equalsIgnoreCase("reset")) { ringReset(s, "follow"); return; }
        Map<String, String> opt = options(a, 2);
        Entity leader = null;
        String who = a.length >= 3 && !a[2].contains("=") && !a[2].equalsIgnoreCase("all") ? a[2] : "me";
        if (who.equalsIgnoreCase("me")) { if (s instanceof Player p) leader = p; }
        else {
            leader = Bukkit.getPlayerExact(who);
            if (leader == null) try { NPC n = CitizensAPI.getNPCRegistry().getById(Integer.parseInt(who)); if (n != null && n.isSpawned()) leader = n.getEntity(); } catch (NumberFormatException ex) { /* not an id */ }
        }
        if (leader == null) { LifeCommand.err(s, "/npcx army follow [me|player|npcId] [team=..|army=..|all] [size=blocks]  |  army follow stop"); return; }
        List<LifeTrait> soldiers = picked(s, a, opt);
        if (soldiers == null) {                                                  // the groups this leader leads, else the selection
            soldiers = new ArrayList<>();
            for (Map.Entry<String, UUID> en : pl.teams().leaders().entrySet())
                if (en.getValue().equals(leader.getUniqueId())) for (LifeTrait t : armyMembers(en.getKey())) if (!soldiers.contains(t)) soldiers.add(t);
            if (soldiers.isEmpty()) soldiers = lc.targets(s);
        }
        double size = 0;
        try { if (opt.containsKey("size")) size = Math.max(1.5, Double.parseDouble(opt.get("size"))); } catch (NumberFormatException ex) { LifeCommand.err(s, "size= must be a number of blocks."); return; }
        int n = pl.surround().start(s, leader, soldiers, true, size);
        if (n == 0) LifeCommand.err(s, "Nobody to follow with (make yourself leader: /npcx army leader set <team|army> me, or select your army, or add team=/army=/all).");
        else LifeCommand.say(s, "<white>" + n + "</white> soldier(s) now follow <white>" + leader.getName() + "</white> - they won't attack. <gray>/npcx army follow stop</gray>");
    }

    private void retreat(CommandSender s, String[] a) {
        if (a.length >= 3 && a[2].equalsIgnoreCase("stop")) { int n = pl.retreat().stop(picked(s, a, options(a, 3))); LifeCommand.say(s, n > 0 ? "<white>" + n + "</white> soldier(s) stop retreating." : "Nobody is retreating."); return; }
        Map<String, String> opt = options(a, 2);
        List<LifeTrait> soldiers = picked(s, a, opt);
        if (soldiers == null) {
            soldiers = new ArrayList<>();
            if (s instanceof Player p)
                for (Map.Entry<String, UUID> en : pl.teams().leaders().entrySet())
                    if (en.getValue().equals(p.getUniqueId())) for (LifeTrait t : armyMembers(en.getKey())) if (!soldiers.contains(t)) soldiers.add(t);
            if (soldiers.isEmpty()) soldiers = lc.targets(s);
        }
        List<Entity> enemies = new ArrayList<>();
        if (opt.containsKey("from")) {
            String enemy = opt.get("from");
            Player named = Bukkit.getPlayerExact(enemy);
            if (named != null) enemies.add(named);
            else {
                for (Entity e : pl.brains().pool()) { String ct = pl.teams().teamOf(e); if (ct != null && ct.equalsIgnoreCase(enemy)) enemies.add(e); }
                for (LifeTrait t : armyMembers(null)) if (enemy.equalsIgnoreCase(t.armyName()) && t.getNPC().isSpawned() && !enemies.contains(t.getNPC().getEntity())) enemies.add(t.getNPC().getEntity());
            }
            if (enemies.isEmpty()) { LifeCommand.err(s, "No team, army or player called '" + enemy + "' is in the world right now."); return; }
            soldiers = new ArrayList<>(soldiers);
            soldiers.removeIf(t -> t.getNPC().isSpawned() && enemies.contains(t.getNPC().getEntity()));   // nobody runs from himself
        }
        double dist = pl.getConfig().getDouble("retreat.distance", 40);
        try { if (opt.containsKey("distance")) dist = Math.max(8, Math.min(200, Double.parseDouble(opt.get("distance")))); } catch (NumberFormatException ex) { LifeCommand.err(s, "distance= must be a number."); return; }
        int n = pl.retreat().start(s, soldiers, enemies, dist);
        if (n == 0) LifeCommand.err(s, "Nobody to retreat (select your army, or add team=<name> / army=<name> / all).");
        else LifeCommand.say(s, "<white>" + n + "</white> soldier(s) retreat! <gray>/npcx army retreat stop</gray>");
    }

    /**
     * army wander [team=|army=|all] [radius=20] [here] [busy=calm|normal|busy] | army wander stop [team=|army=|all]
     * The soldiers go about their day in an area: strolling, going over to each other, looking around, a jog now and then.
     * They still fight anyone hostile that turns up, then go back to it.
     */
    private void wander(CommandSender s, String[] a) {
        boolean stop = a.length >= 3 && (a[2].equalsIgnoreCase("stop") || a[2].equalsIgnoreCase("off"));
        Map<String, String> opt = options(a, 2);
        List<LifeTrait> picked = picked(s, a, opt);
        List<LifeTrait> soldiers = new ArrayList<>(picked != null ? picked : lc.targets(s));
        soldiers.removeIf(t -> !t.isArmy());
        if (soldiers.isEmpty()) { LifeCommand.err(s, "Nobody to " + (stop ? "stop" : "send wandering") + " (select soldiers, or add team=<name> / army=<name> / all)."); return; }
        if (stop) {
            int n = 0;
            for (LifeTrait t : soldiers) {
                if (!t.isEnabled()) continue;
                t.setEnabled(false);
                if (t.getNPC().isSpawned() && t.brain().navigator().isNavigating()) t.brain().navigator().cancelNavigation();
                n++;
            }
            LifeCommand.say(s, "<white>" + n + "</white> soldier(s) stop wandering and stand where they are.");
            return;
        }
        double radius = pl.getConfig().getDouble("wander.radius", 20);
        try { if (opt.containsKey("radius")) radius = Math.max(3, Math.min(pl.getConfig().getDouble("max-wander-radius", 100), Double.parseDouble(opt.get("radius")))); }
        catch (NumberFormatException ex) { LifeCommand.err(s, "radius= must be a number."); return; }
        String busy = opt.getOrDefault("busy", pl.getConfig().getString("wander.busy", "normal")).toLowerCase(Locale.ROOT);
        double level = switch (busy) { case "calm", "low", "lazy" -> 0.6; case "busy", "high", "lively" -> 1.6; default -> 1.0; };
        boolean here = Arrays.asList(a).contains("here") && s instanceof Player;
        pl.release(soldiers, null);
        // each group wanders round its own middle (or round you with "here")
        Map<String, double[]> mid = new HashMap<>();
        Map<String, World> midW = new HashMap<>();
        for (LifeTrait t : soldiers) {
            if (!t.getNPC().isSpawned()) continue;
            Location l = t.getNPC().getEntity().getLocation();
            String g = t.armyName() != null ? t.armyName() : String.valueOf(t.team());
            if (midW.containsKey(g) && midW.get(g) != l.getWorld()) continue;
            midW.putIfAbsent(g, l.getWorld());
            double[] m = mid.computeIfAbsent(g, k -> new double[4]);
            m[0] += l.getX(); m[1] += l.getY(); m[2] += l.getZ(); m[3]++;
        }
        int n = 0;
        for (LifeTrait t : soldiers) {
            if (!t.getNPC().isSpawned()) continue;
            String g = t.armyName() != null ? t.armyName() : String.valueOf(t.team());
            Location c;
            if (here) c = ((Player) s).getLocation();
            else {
                double[] m = mid.get(g);
                c = m == null || m[3] == 0 || midW.get(g) != t.getNPC().getEntity().getWorld() ? t.getNPC().getEntity().getLocation()
                        : new Location(midW.get(g), m[0] / m[3], m[1] / m[3], m[2] / m[3]);
            }
            t.brain().flight.newOrder();                                         // circling up there: comes down first
            t.setCenter(c);
            t.setRadius(radius);
            t.setGroup(g);                                                       // they drift towards their own people
            t.applyPersonality(Personality.bustle(rng, level));
            t.setRadius(radius);
            t.setEnabled(true);
            n++;
        }
        LifeCommand.say(s, "<white>" + n + "</white> soldier(s) go about their day within <white>" + (int) radius + "</white> blocks of "
                + (here ? "here" : "where their group is") + " (" + busy + "). They still fight enemies that turn up. <gray>/npcx army wander stop</gray>");
    }

    /** army nodeaggro on|off|default [team=|army=|all]: on = never backs off to heal/run, never gives up a chase. */
    private void noDeaggro(CommandSender s, String[] a) {
        if (a.length < 3 || !List.of("on", "off", "default").contains(a[2].toLowerCase(Locale.ROOT))) {
            LifeCommand.err(s, "/npcx army nodeaggro on|off|default [team=<name>|army=<name>|all]   (on = they never back off or give up)");
            return;
        }
        Map<String, String> opt = options(a, 3);
        List<LifeTrait> picked = picked(s, a, opt);
        List<LifeTrait> ts = new ArrayList<>(picked != null ? picked : lc.targets(s));
        if (ts.isEmpty()) { LifeCommand.err(s, "Nobody to change (select soldiers, or add team=<name> / army=<name> / all)."); return; }
        String v = a[2].toLowerCase(Locale.ROOT);
        Boolean val = v.equals("default") ? null : v.equals("on");
        for (LifeTrait t : ts) t.setNoDeaggro(val);
        LifeCommand.say(s, "<white>" + ts.size() + "</white> NPC(s): " + (val == null ? "back to the config default (combat.no-deaggro: " + pl.getConfig().getBoolean("combat.no-deaggro", false) + ")"
                : val ? "<green>never de-aggro</green> - no running off to heal, no giving up a chase (they heal on the spot)" : "normal de-aggro (back off to heal, can give up a chase)") + ".");
    }

    /**
     * army tp <here|player|x y z> [team=|army=|all] [near=<radius>] [count=<n>] [formation=keep|grid|circle|line] [spacing=2]
     * Who: team=/army=/all, else the selection. near= keeps only those within that many blocks of you, count= only that many (the closest).
     */
    private void teleport(CommandSender s, String[] a) {
        String usage = "/npcx army tp <here|player|x y z> [team=..|army=..|all] [near=<radius>] [count=<n>] [formation=keep|grid|circle|line] [spacing=2]";
        if (a.length < 3) { LifeCommand.err(s, usage); return; }
        Location dest;
        int optFrom;
        if (a.length >= 5 && isNum(a[2]) && isNum(a[3]) && isNum(a[4])) {
            World w = s instanceof Player p ? p.getWorld() : Bukkit.getWorlds().get(0);
            dest = new Location(w, Double.parseDouble(a[2]), Double.parseDouble(a[3]), Double.parseDouble(a[4]));
            if (s instanceof Player p) dest.setYaw(p.getLocation().getYaw());
            optFrom = 5;
        } else if (a[2].equalsIgnoreCase("here") || a[2].equalsIgnoreCase("me")) {
            if (!(s instanceof Player p)) { LifeCommand.err(s, "Players only - or give a player / x y z."); return; }
            dest = p.getLocation();
            optFrom = 3;
        } else {
            Player tp = Bukkit.getPlayerExact(a[2]);
            if (tp == null) { LifeCommand.err(s, "No player '" + a[2] + "' online. " + usage); return; }
            dest = tp.getLocation();
            optFrom = 3;
        }
        Map<String, String> opt = options(a, optFrom);
        List<LifeTrait> picked = picked(s, a, opt);
        List<LifeTrait> ts = new ArrayList<>(picked != null ? picked : lc.targets(s));
        ts.removeIf(t -> !t.getNPC().isSpawned());
        Location from = s instanceof Player p ? p.getLocation() : dest;
        if (opt.containsKey("near")) {
            double r;
            try { r = Double.parseDouble(opt.get("near")); } catch (NumberFormatException ex) { LifeCommand.err(s, "near= must be a number of blocks."); return; }
            ts.removeIf(t -> t.getNPC().getEntity().getWorld() != from.getWorld() || t.getNPC().getEntity().getLocation().distance(from) > r);
        }
        if (opt.containsKey("count")) {
            int k;
            try { k = Math.max(1, Integer.parseInt(opt.get("count"))); } catch (NumberFormatException ex) { LifeCommand.err(s, "count= must be a whole number."); return; }
            ts.sort(Comparator.comparingDouble(t -> t.getNPC().getEntity().getWorld() == from.getWorld() ? t.getNPC().getEntity().getLocation().distance(from) : 1e9));
            if (ts.size() > k) ts = new ArrayList<>(ts.subList(0, k));
        }
        if (ts.isEmpty()) { LifeCommand.err(s, "Nobody to teleport (select soldiers, or add team=<name> / army=<name> / all, and check near=)."); return; }
        String form = opt.getOrDefault("formation", "keep").toLowerCase(Locale.ROOT);
        double spacing = 2;
        try { spacing = Math.max(1, Double.parseDouble(opt.getOrDefault("spacing", "2"))); } catch (NumberFormatException ex) { /* default */ }
        List<Location> spots = new ArrayList<>();
        if (form.equals("keep")) {                                               // same shape as they're standing in now, moved to the spot
            double cx = 0, cz = 0;
            int m = 0;
            World w0 = ts.get(0).getNPC().getEntity().getWorld();
            for (LifeTrait t : ts) { Location l = t.getNPC().getEntity().getLocation(); if (l.getWorld() != w0) continue; cx += l.getX(); cz += l.getZ(); m++; }
            cx /= Math.max(1, m); cz /= Math.max(1, m);
            for (LifeTrait t : ts) {
                Location l = t.getNPC().getEntity().getLocation();
                double dx = l.getWorld() == w0 ? l.getX() - cx : (rng.nextDouble() - 0.5) * 6, dz = l.getWorld() == w0 ? l.getZ() - cz : (rng.nextDouble() - 0.5) * 6;
                double x = dest.getX() + dx, z = dest.getZ() + dz;
                Location spot = Ground.standable(dest.getWorld(), x, z, dest.getBlockY());
                for (int tries = 0; spot == null && tries < 12; tries++) spot = Ground.standable(dest.getWorld(), x + (rng.nextDouble() - 0.5) * 6, z + (rng.nextDouble() - 0.5) * 6, dest.getBlockY());
                if (spot == null) spot = Ground.nearest(dest.getWorld(), x, z, dest.getBlockY());
                if (spot == null) spot = dest.clone();
                spot.setYaw(l.getYaw());
                spots.add(spot);
            }
        } else spots = formation(dest, ts.size(), form, spacing);
        pl.release(ts, null);
        int n = 0;
        for (int i = 0; i < ts.size(); i++) {
            LifeTrait t = ts.get(i);
            if (t.brain().navigator().isNavigating()) t.brain().navigator().cancelNavigation();
            Location to = spots.get(Math.min(i, spots.size() - 1));
            Location old = t.getNPC().getEntity().getLocation();
            t.brain().flight.abort();
            t.brain().mount.teleport(to);
            Location c = t.center();                                             // wandering: the area moves with them
            if (t.isEnabled() && c != null && c.getWorld() == old.getWorld()) t.setCenter(to.clone().add(c.getX() - old.getX(), 0, c.getZ() - old.getZ()));
            else if (t.isEnabled()) t.setCenter(to);
            n++;
        }
        Set<Integer> ids = new LinkedHashSet<>();
        for (LifeTrait t : ts) ids.add(t.getNPC().getId());
        lc.setSelection(s, ids);
        LifeCommand.say(s, "Teleported <white>" + n + "</white> soldier(s) (" + form + "). They're selected.");
    }

    /** army info [team|army]: how many soldiers, alive / dead, leaders, kits, skill, who they are. */
    private void info(CommandSender s, String[] a) {
        if (a.length < 3) {                                                     // an overview of every group
            Map<String, List<LifeTrait>> groups = new TreeMap<>();
            for (LifeTrait t : armyMembers(null)) groups.computeIfAbsent(t.armyName() != null ? t.armyName() : String.valueOf(t.team()), k -> new ArrayList<>()).add(t);
            if (groups.isEmpty()) { LifeCommand.say(s, "No army NPCs."); return; }
            LifeCommand.say(s, "Armies <gray>(details: /npcx army info <name>)</gray>:");
            for (Map.Entry<String, List<LifeTrait>> en : groups.entrySet()) {
                long alive = en.getValue().stream().filter(t -> t.getNPC().isSpawned()).count();
                LifeCommand.say(s, "  <white>" + en.getKey() + "</white>: " + alive + " alive / " + en.getValue().size() + " soldiers, leader: <white>" + leaderNames(en.getKey(), en.getValue()) + "</white>");
            }
            return;
        }
        String g = group(a[2]).toLowerCase(Locale.ROOT);
        List<LifeTrait> ms = armyMembers(g);
        if (ms.isEmpty()) { LifeCommand.err(s, "No army or team called '" + group(a[2]) + "'."); return; }
        long alive = ms.stream().filter(t -> t.getNPC().isSpawned()).count();
        Map<String, Integer> teams = new TreeMap<>(), labels = new TreeMap<>(), kitsUsed = new TreeMap<>(), styles = new TreeMap<>();
        double skill = 0;
        int nod = 0, wander = 0, wings = 0, inAir = 0, horses = 0, saddle = 0;
        for (LifeTrait t : ms) {
            teams.merge(String.valueOf(t.team()), 1, Integer::sum);
            labels.merge(String.valueOf(t.armyName()), 1, Integer::sum);
            kitsUsed.merge(t.kit() == null ? "(none)" : t.kit(), 1, Integer::sum);
            styles.merge(t.style() == null ? "(default)" : t.style(), 1, Integer::sum);
            skill += t.skill();
            if (t.noDeaggro()) nod++;
            if (t.flyer()) wings++;
            if (t.mountSpec() != null) horses++;
            if (t.brain().mount.riding()) saddle++;
            if (t.getNPC().isSpawned() && t.brain().flight.active()) inAir++;
            if (t.isEnabled()) wander++;
        }
        LifeCommand.say(s, "<white>" + g + "</white>: <white>" + ms.size() + "</white> soldiers - <green>" + alive + " alive</green>, <red>" + (ms.size() - alive) + " dead/despawned</red>");
        LifeCommand.say(s, "  Leader(s): <white>" + leaderNames(g, ms) + "</white>");
        LifeCommand.say(s, "  Teams: " + teams + "   Army names: " + labels);
        LifeCommand.say(s, "  Kits: " + kitsUsed + "   Styles: " + styles);
        LifeCommand.say(s, "  Average skill: <white>" + Math.round(skill / ms.size() * 100) + "</white>   Never de-aggro: " + nod + "   Wandering: " + wander);
        LifeCommand.say(s, "  Types: <white>" + (ms.size() - wings) + "</white> normal, <white>" + wings + "</white> elytra" + (wings > 0 ? " (" + inAir + " in the air)" : "")
                + (horses > 0 ? ". Horses: <white>" + horses + "</white> (" + saddle + " in the saddle)" : ""));
        LifeCommand.say(s, "  Head webs: " + shares(ms, "headweb") + "   Death chamber: " + shares(ms, "chamber") + "   Torture chamber: " + shares(ms, "torture-chamber"));
        List<String> names = new ArrayList<>();
        for (LifeTrait t : ms) names.add((t.getNPC().isSpawned() ? "" : "<gray>") + org.bukkit.ChatColor.stripColor(t.getNPC().getName()) + (t.getNPC().isSpawned() ? "" : "</gray>"));
        LifeCommand.say(s, "  Soldiers: " + String.join(", ", names));
    }

    /** The leader of the group itself, plus the leaders of the teams/armies its soldiers belong to. */
    private String leaderNames(String g, List<LifeTrait> ms) {
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        Set<String> groups = new java.util.LinkedHashSet<>();
        groups.add(g.toLowerCase(Locale.ROOT));
        for (LifeTrait t : ms) { if (t.team() != null) groups.add(t.team().toLowerCase(Locale.ROOT)); if (t.armyName() != null) groups.add(t.armyName().toLowerCase(Locale.ROOT)); }
        for (String x : groups) {
            java.util.UUID u = pl.teams().leaderOf(x);
            if (u == null) continue;
            String name = null;
            Player op = Bukkit.getPlayer(u);
            if (op != null) name = op.getName();
            if (name == null) { NPC n = CitizensAPI.getNPCRegistry().getByUniqueId(u); if (n != null) name = org.bukkit.ChatColor.stripColor(n.getName()) + (n.isSpawned() ? "" : " (dead)"); }
            if (name == null) { org.bukkit.OfflinePlayer of = Bukkit.getOfflinePlayer(u); name = of.getName() != null ? of.getName() + " (offline)" : u.toString().substring(0, 8); }
            out.add(name + (groups.size() > 1 ? " [" + x + "]" : ""));
        }
        return out.isEmpty() ? "none" : String.join(", ", out);
    }

    /**
     * army refresh [team=|army=|all] [names]: brings existing soldiers up to date with the newest features -
     * kit re-applied (armor mix rolled), fake/default-skin names and shared skins replaced; "names" gives everyone new names + skins.
     */
    private void refresh(CommandSender s, String[] a) {
        Map<String, String> opt = options(a, 2);
        List<LifeTrait> picked = picked(s, a, opt);
        List<LifeTrait> ts = new ArrayList<>(picked != null ? picked : lc.targets(s));
        ts.removeIf(t -> !t.isArmy());
        if (ts.isEmpty()) { LifeCommand.err(s, "/npcx army refresh [team=<name>|army=<name>|all] [names]   (no team/army = your selection)"); return; }
        boolean allNames = Arrays.asList(a).contains("names");
        int kitted = 0;
        for (LifeTrait t : ts) {
            Kit k = t.kit() == null ? null : pl.kits().get(t.kit());
            if (k != null && t.getNPC().isSpawned() && !t.brain().combat().engaged()) { KitManager.apply(t.getNPC(), k); kitted++; }
        }
        int[] r = pl.names().renameSoldiers(ts, allNames);
        LifeCommand.say(s, "Refreshed <white>" + ts.size() + "</white> soldier(s): kit re-applied to " + kitted + " (armor mix rolled, fighting ones skipped), "
                + r[0] + (allNames ? " got new names + skins" : " fake/default/shared-skin names replaced") + (r[1] > 0 ? ", <yellow>" + r[1] + " waiting for more checked names</yellow>" : "")
                + ". Real-food eating and the other AI changes already apply to everyone.");
    }

    /** army type <normal|elytra|mix> [team=|army=|all] */
    private void type(CommandSender s, String[] a) {
        if (a.length < 3) { LifeCommand.err(s, "/npcx army type <normal|elytra|elytra:40,normal:60> [team=<name>|army=<name>|all]   (no team/army = your selection)"); return; }
        String bad = SoldierType.check(a[2]);
        if (bad != null) { LifeCommand.err(s, bad); return; }
        List<LifeTrait> picked = picked(s, a, options(a, 3));
        List<LifeTrait> ts = new ArrayList<>(picked != null ? picked : lc.targets(s));
        ts.removeIf(t -> !t.isArmy());
        if (ts.isEmpty()) { LifeCommand.err(s, "Nobody to change (select soldiers, or add team=<name> / army=<name> / all)."); return; }
        List<String> types = SoldierType.deal(a[2], ts.size());
        for (int i = 0; i < ts.size(); i++) ts.get(i).setType(types.get(i));
        int e = java.util.Collections.frequency(types, SoldierType.ELYTRA);
        LifeCommand.say(s, "<white>" + ts.size() + "</white> soldier(s): <white>" + e + "</white> elytra, <white>" + (ts.size() - e) + "</white> normal."
                + (e > 0 ? " The elytra ones have an elytra and rockets and fly to anything more than " + (int) ElytraFlight.cfg("min-distance", 40) + " blocks away." : ""));
    }

    /** army fly circle|here|<x y z>|<player>|land [radius=] [height=] [seconds=] [attack=] [team=|army=|all] */
    private void fly(CommandSender s, String[] a) {
        String usage = "/npcx army fly circle [radius=40] [height=30] [seconds=0] [attack=yes|no] | here | <x y z> | <player> | land   [team=<name>|army=<name>|all]";
        if (a.length < 3) { LifeCommand.err(s, usage); return; }
        Map<String, String> opt = options(a, 3);
        List<LifeTrait> picked = picked(s, a, opt);
        List<LifeTrait> ts = new ArrayList<>(picked != null ? picked : lc.targets(s));
        ts.removeIf(t -> !t.flyer() || !t.getNPC().isSpawned());
        if (ts.isEmpty()) { LifeCommand.err(s, "No elytra soldiers there. Make some: /npcx army type elytra team=<name>   or   /npcx army spawn 100 <team> type=elytra"); return; }
        String what = a[2].toLowerCase(Locale.ROOT);
        if (Shapes.parse(what) != null && !what.equals("circle")) { pl.squads().round(s, a, Shapes.parse(what), this); return; }
        if (what.equals("land") || what.equals("stop")) {
            pl.march().release(ts);
            pl.squads().release(ts);
            pl.vultures().release(ts);
            pl.patrol().release(ts);
            int n = 0;
            for (LifeTrait t : ts) { ElytraFlight f = t.brain().flight; if (f.active()) { f.land(); f.settleWhenDown(); n++; } else f.newOrder(); }
            LifeCommand.say(s, n > 0 ? "<white>" + n + "</white> soldier(s) come down." : "Nobody is flying.");
            return;
        }
        Location to;
        Player at = Bukkit.getPlayerExact(a[2]);
        if (a.length >= 5 && isNum(a[2]) && isNum(a[3]) && isNum(a[4]))
            to = new Location(s instanceof Player p ? p.getWorld() : ts.get(0).getNPC().getEntity().getWorld(), Double.parseDouble(a[2]), Double.parseDouble(a[3]), Double.parseDouble(a[4]));
        else if (what.equals("here") || what.equals("circle")) {
            if (!(s instanceof Player p)) { LifeCommand.err(s, "Players only - or give x y z."); return; }
            to = p.getLocation();
        } else if (at != null) to = at.getLocation();
        else { LifeCommand.err(s, usage); return; }
        boolean circle = what.equals("circle"), cave = ElytraFlight.roofed(to);
        if (circle && cave) { LifeCommand.err(s, "There's a roof over this whole world: too tight to fly in here, they'd only hit walls. (On top of the roof they can.)"); return; }
        double radius, height, seconds;
        try {
            radius = Math.max(12, Math.min(200, Double.parseDouble(opt.getOrDefault("radius", "40"))));
            height = Math.max(5, Math.min(150, Double.parseDouble(opt.getOrDefault("height", "30"))));
            seconds = Math.max(0, Double.parseDouble(opt.getOrDefault("seconds", "0")));
        } catch (NumberFormatException ex) { LifeCommand.err(s, "radius=, height= and seconds= must be numbers."); return; }
        pl.release(ts, null);
        if (cave) {
            pl.march().walk(null, ts, to);
            LifeCommand.say(s, "There's a roof over this whole world, too tight to fly in here: <white>" + ts.size() + "</white> soldier(s) go there on foot.");
            return;
        }
        double spread = Math.sqrt(ts.size()) * 1.6;
        boolean fight = !List.of("no", "false", "off").contains(opt.getOrDefault("attack", "yes").toLowerCase(Locale.ROOT));
        int n = 0, under = 0;
        for (LifeTrait t : ts) {
            ElytraFlight f = t.brain().flight;
            double ang = rng.nextDouble() * Math.PI * 2, r = spread * Math.sqrt(rng.nextDouble());
            boolean rides = t.brain().mount.riding();                               // (gets off its horse first, then it's away)
            if (circle ? f.circle(to, radius, height, seconds, fight) : f.order(to.clone().add(Math.cos(ang) * r, 0, Math.sin(ang) * r)) || rides) n++;
            else if (!circle && f.covered()) under++;
        }
        List<String> msg = new ArrayList<>();
        if (n > 0) msg.add("<white>" + n + "</white> soldier(s) take off" + (circle ? " and circle" + (seconds > 0 ? " for " + (int) seconds + " s" : "") + ". <gray>/npcx army fly land</gray>" : "."));
        if (under > 0) msg.add("<yellow>" + under + " can't take off where they stand (under a roof) and go on foot until they're outside.</yellow>");
        if (n + under < ts.size()) msg.add("<yellow>" + (ts.size() - n - under) + " can't take off this moment (" + (circle ? "under a roof, " : "") + "in water, eating or mid-jump) - they'll keep trying for 15 seconds.</yellow>");
        LifeCommand.say(s, String.join(" ", msg));
    }

    /** army trail / airstyle <value|default> [team=|army=|all]: the same rules as for head webs - without a group it's for everybody, and saved. */
    private void option(CommandSender s, String[] a, String key) {
        boolean trail = key.equals("trail");
        List<String> ok = trail ? new ArrayList<>(Paint.names()) : AirStrike.STYLES;
        if (trail) ok.addAll(0, List.of("off", "team", "rainbow"));
        String path = trail ? "elytra.trail" : "elytra.attack-style", usual = trail ? "off" : "mix", name = trail ? "Smoke behind elytra soldiers" : "How elytra soldiers attack",
                cmd = "/npcx army " + a[1].toLowerCase(Locale.ROOT) + " <" + (trail ? "team|rainbow|red|blue|..|off" : String.join("|", ok)) + "|default> [team=..|army=..|all]";
        List<LifeTrait> who = picked(s, a, options(a, 2));
        String v = null;
        for (int i = 2; i < a.length && v == null; i++) if (!a[i].contains("=") && !a[i].equalsIgnoreCase("all") && !a[i].equalsIgnoreCase("selected")) v = a[i].toLowerCase(Locale.ROOT);
        if (v == null) {
            Map<String, Integer> n = new TreeMap<>();
            for (LifeTrait t : who != null ? who : armyMembers(null)) n.merge(t.opt(key) == null ? pl.getConfig().getString(path, usual) : t.opt(key), 1, Integer::sum);
            List<String> parts = new ArrayList<>();
            n.forEach((k, c) -> parts.add("<white>" + k + "</white> (" + c + ")"));
            LifeCommand.say(s, name + ": " + (parts.isEmpty() ? pl.getConfig().getString(path, usual) : String.join(", ", parts)) + ". <gray>" + cmd + "</gray>");
            return;
        }
        boolean back = List.of("default", "reset").contains(v);
        if (trail && List.of("none", "no", "stop").contains(v)) v = "off";
        if (trail && Paint.of(v) != null) v = Paint.of(v).name().toLowerCase(Locale.ROOT);
        if (!back && !ok.contains(v)) { LifeCommand.err(s, "'" + v + "'? Use " + String.join(", ", ok) + " or default. " + cmd); return; }
        if (who != null && Arrays.stream(a).noneMatch("all"::equalsIgnoreCase)) {
            if (who.isEmpty()) { LifeCommand.err(s, "No soldiers there."); return; }
            for (LifeTrait t : who) t.setOpt(key, back ? null : v);
            LifeCommand.say(s, name + ": <white>" + (back ? "as usual (" + pl.getConfig().getString(path, usual) + ")" : v) + "</white> for <white>" + who.size() + "</white> soldier(s).");
            return;
        }
        pl.getConfig().set(path, back ? usual : v);
        pl.saveConfig();
        for (LifeTrait t : armyMembers(null)) t.setOpt(key, null);
        LifeCommand.say(s, name + ": <white>" + (back ? usual : v) + "</white> for everybody, new soldiers too (saved).");
    }

    /** army glow|nametags|size|uniform|banner: how they look. */
    private void look(CommandSender s, String[] a) {
        String what = switch (a[1].toLowerCase(Locale.ROOT)) { case "nametag", "tags", "nametags" -> "nametags"; case "scale", "size" -> "size"; case "banners", "flag", "banner" -> "banner"; default -> a[1].toLowerCase(Locale.ROOT); };
        Map<String, String> opt = options(a, 2);
        String colors = "team|red|blue|..|off", usage = "/npcx army " + switch (what) {
            case "glow" -> "glow <" + colors + ">";
            case "nametags" -> "nametags <on|off|hover>";
            case "size" -> "size <0.2-8|normal>   (1 = normal, 3 = a giant, 0.5 = a dwarf)";
            case "uniform" -> "uniform <" + colors + "> [pieces=chestplate,leggings,boots,helmet]";
            default -> "banner <" + colors + "> [share=10%|count=5]";
        } + " [team=..|army=..|all]";
        String v = a.length > 2 && !a[2].contains("=") && !List.of("all", "selected").contains(a[2].toLowerCase(Locale.ROOT)) ? a[2].toLowerCase(Locale.ROOT) : null;
        if (v == null) { LifeCommand.err(s, usage); return; }
        for (String k : opt.keySet()) if (!List.of("team", "army", "pieces", "share", "count").contains(k)) { LifeCommand.err(s, "Unknown setting '" + k + "'. " + usage); return; }
        boolean off = List.of("off", "none", "no", "normal", "default", "reset").contains(v);
        if (List.of("glow", "uniform", "banner").contains(what) && !off && !v.equals("team") && !v.equals("on") && Paint.of(v) == null) { LifeCommand.err(s, "There's no colour '" + v + "'. Use team, off or " + String.join(", ", Paint.names()) + "."); return; }
        if (what.equals("nametags") && !List.of("on", "off", "hover").contains(v)) { LifeCommand.err(s, usage); return; }
        if (what.equals("size") && !off) try { double d = Double.parseDouble(v); if (d < 0.2 || d > 8) { LifeCommand.err(s, "Between 0.2 and 8, please."); return; } } catch (NumberFormatException ex) { LifeCommand.err(s, usage); return; }
        String pieces = null;
        if (opt.containsKey("pieces")) {
            List<String> ok = new ArrayList<>();
            for (String p : opt.get("pieces").toLowerCase(Locale.ROOT).split(",")) {
                String q = switch (p.trim()) { case "chest", "chestplate", "shirt", "body" -> "chestplate"; case "legs", "leggings", "pants" -> "leggings"; case "boots", "feet" -> "boots"; case "helmet", "head", "hat" -> "helmet"; default -> null; };
                if (q == null) { LifeCommand.err(s, "pieces= chestplate, leggings, boots, helmet."); return; }
                ok.add(q);
            }
            pieces = String.join(",", ok);
        }
        List<LifeTrait> picked = picked(s, a, opt), ts = new ArrayList<>(picked != null ? picked : lc.targets(s));
        ts.removeIf(t -> t.getNPC().isSpawned() && !(t.getNPC().getEntity() instanceof Player));
        if (ts.isEmpty()) { LifeCommand.err(s, "Nobody there (select soldiers, or add team=<name> / army=<name> / all)."); return; }
        if (what.equals("banner") && !off) {                                          // a few of them carry one: the ones who have one already first
            int n = opt.containsKey("count") ? share(opt.get("count").replace("%", ""), ts.size()) : opt.containsKey("share") ? share(opt.get("share").endsWith("%") ? opt.get("share") : opt.get("share") + "%", ts.size()) : picked == null ? ts.size() : Math.max(1, ts.size() / 10);
            if (n < 0) { LifeCommand.err(s, usage); return; }
            java.util.Collections.shuffle(ts, rng);
            ts.sort(Comparator.comparing(t -> t.opt("banner") == null));
            for (LifeTrait t : ts.subList(n, ts.size())) { t.setOpt("banner", null); Looks.dress(t); }
            ts = new ArrayList<>(ts.subList(0, n));
        }
        for (LifeTrait t : ts) switch (what) {
            case "glow" -> Looks.glow(t, off ? null : v);
            case "nametags" -> { t.setOpt("tags", v.equals("on") ? null : v); Looks.tag(t, v); }
            case "size" -> { t.setOpt("size", off || Double.parseDouble(v) == 1 ? null : v); Looks.dress(t); }
            case "uniform" -> { t.setOpt("uniform", off ? null : pieces == null ? v : v + "," + pieces); Looks.dress(t); }
            default -> { t.setOpt("banner", off ? null : v); Looks.dress(t); }
        }
        LifeCommand.say(s, "<white>" + ts.size() + "</white> of them: " + switch (what) {
            case "glow" -> off ? "no more glow" : "glow " + (v.equals("team") || v.equals("on") ? "in the colour of their team" : v);
            case "nametags" -> v.equals("off") ? "no name tags" : v.equals("hover") ? "name tags only when you look right at them" : "name tags";
            case "size" -> off ? "back to normal size" : "size " + v;
            case "uniform" -> off ? "their own armour again" : "a " + (v.equals("team") || v.equals("on") ? "uniform in the colour of their team" : v + " uniform") + " <gray>(their armour protects exactly as before)</gray>";
            default -> off ? "no more banners" : "a banner over their heads";
        } + ".");
    }

    private void hearts(CommandSender s, String[] a) {
        if (a.length < 3) { LifeCommand.say(s, "Hearts under the names: " + (Looks.heartsOn() ? "on" : "off") + ". <gray>/npcx army hearts on|off</gray>"); return; }
        boolean on = List.of("on", "yes", "true").contains(a[2].toLowerCase(Locale.ROOT));
        if (!Looks.hearts(on)) { LifeCommand.err(s, "Another plugin shows something under the names already."); return; }
        pl.getConfig().set("hearts", on);
        pl.saveConfig();
        LifeCommand.say(s, on ? "Everyone's hearts are shown under his name (from up close, like the game does it)." : "No more hearts under the names.");
    }

    private void bodies(CommandSender s, String[] a) {
        String v = a.length > 2 ? a[2].toLowerCase(Locale.ROOT) : "";
        if (v.equals("clear")) { LifeCommand.say(s, "<white>" + Bodies.clear(null, null) + "</white> bodies cleared away."); return; }
        double sec;
        if (v.equals("on")) sec = Bodies.seconds() > 0 ? Bodies.seconds() : 60;
        else if (List.of("off", "no").contains(v)) sec = 0;
        else try { sec = Math.max(0, Math.min(86400, Double.parseDouble(v))); } catch (NumberFormatException ex) { LifeCommand.say(s, "The fallen stay lying: " + (Bodies.seconds() > 0 ? "for " + trim(Bodies.seconds()) + " seconds" : "no") + ". <gray>/npcx army bodies on|off|<seconds>|clear</gray>"); return; }
        pl.getConfig().set("bodies.seconds", sec);
        pl.saveConfig();
        LifeCommand.say(s, sec > 0 ? "From now on the fallen stay lying for <white>" + trim(sec) + "</white> seconds." : "The fallen don't stay lying any more.");
    }

    private static boolean isNum(String x) { try { Double.parseDouble(x); return true; } catch (NumberFormatException ex) { return false; } }

    /**
     * army headweb|deathchamber|torturechamber [on|off|0-100|default] [team=|army=|all]: whether, and how likely, they go for that trap whenever
     * they could. Without a group it's the setting for everybody, new soldiers too; with one it's only for those.
     */
    private void trap(CommandSender s, String[] a, String key, String name) {
        List<String> words = new ArrayList<>();
        for (int i = 2; i < a.length; i++) if (!a[i].contains("=") && !a[i].equalsIgnoreCase("all") && !a[i].equalsIgnoreCase("selected")) words.add(a[i]);
        String v = words.isEmpty() ? null : words.get(0).toLowerCase(Locale.ROOT);
        List<LifeTrait> who = picked(s, a, options(a, 2));
        if (who == null && words.size() > 1) {                                     // "headweb 80 red"
            who = armyMembers(words.get(1));
            if (who.isEmpty()) { LifeCommand.err(s, "No soldiers in a team or army called '" + words.get(1) + "'."); return; }
        }
        String cmd = "/npcx army " + a[1].toLowerCase(Locale.ROOT);
        org.bukkit.configuration.file.FileConfiguration cfg = pl.getConfig();
        double usual = cfg.getDouble("combat." + key + "-chance", 0.6), now = cfg.getBoolean("combat." + key, true) ? usual : 0;
        if (v == null) {
            LifeCommand.say(s, name + ": " + percent(key, now) + (who == null ? "" : " usually, " + (who.isEmpty() ? "nobody there" : shares(who, key) + " for these " + who.size())) + ". <gray>" + cmd + " <on|off|0-100> [team=..|army=..]</gray>");
            if (who == null) {
                Map<String, List<LifeTrait>> own = new TreeMap<>();
                for (LifeTrait t : armyMembers(null)) if (t.ownTrap(key) != null) own.computeIfAbsent(t.armyName() != null ? t.armyName() : String.valueOf(t.team()), k -> new ArrayList<>()).add(t);
                for (Map.Entry<String, List<LifeTrait>> e : own.entrySet()) LifeCommand.say(s, "  <white>" + e.getKey() + "</white>: " + shares(e.getValue(), key) + " (" + e.getValue().size() + " soldier(s))");
            }
            return;
        }
        Double chance;                                                          // null = back to the usual
        switch (v) {
            case "on", "yes", "true" -> chance = usual > 0 ? usual : 0.6;
            case "off", "no", "false", "never" -> chance = 0.0;
            case "default", "reset" -> chance = null;
            case "always" -> chance = 1.0;
            default -> {
                try { chance = Math.max(0, Math.min(100, Double.parseDouble(v.replace("%", "")))) / 100; }
                catch (NumberFormatException ex) { LifeCommand.err(s, cmd + " <0-100|on|off|default> [team=..|army=..|all]   (0 = never, 100 = every time they can)"); return; }
            }
        }
        if (who != null && Arrays.stream(a).noneMatch("all"::equalsIgnoreCase)) {
            if (who.isEmpty()) { LifeCommand.err(s, "No soldiers there."); return; }
            for (LifeTrait t : who) t.setTrap(key, chance);
            LifeCommand.say(s, name + ": " + (chance == null ? "as usual, " + percent(key, now) : percent(key, chance)) + " for <white>" + who.size() + "</white> soldier(s)." + needs(key, chance));
            return;
        }
        if (chance == null) chance = 0.6;
        cfg.set("combat." + key, chance > 0);
        if (chance > 0) cfg.set("combat." + key + "-chance", chance);
        pl.saveConfig();
        for (LifeTrait t : armyMembers(null)) t.setTrap(key, null);                 // that goes for all of them
        LifeCommand.say(s, name + ": " + percent(key, chance) + " for everybody, new soldiers too (saved)." + needs(key, chance));
    }

    /** "off", "60%" - or "on (60%)" for the chambers, which are switched on and off more than anything. */
    private static String percent(String key, double chance) {
        String n = trim(Math.round(chance * 1000) / 10.0) + "%";
        return chance <= 0 ? "<red>off</red>" : key.equals("headweb") ? "<white>" + n + "</white>" : "<green>on</green> (" + n + ")";
    }

    /** What they need for it, so nobody wonders why nothing happens. */
    private String needs(String key, Double chance) {
        if (chance == null || chance <= 0) return "";
        double min = pl.getConfig().getDouble("combat." + (key.equals("headweb") ? "headweb" : "chamber") + "-min-skill", key.equals("headweb") ? 0.3 : 0.7);
        return " <gray>They need " + (key.equals("headweb") ? "cobwebs" : "solid blocks") + " in the kit" + (chance < 0.995 && min > 0 ? ", and a skill of at least " + Math.round(min * 100) : "") + ".</gray>";
    }

    /** "60%", or "off to 100%" if they differ. */
    private static String shares(List<LifeTrait> ts, String key) {
        double lo = 1, hi = 0;
        for (LifeTrait t : ts) { lo = Math.min(lo, t.trap(key)); hi = Math.max(hi, t.trap(key)); }
        return hi - lo < 0.001 ? percent(key, hi) : percent(key, lo) + " to " + percent(key, hi);
    }

    private void leaveChance(CommandSender s, String[] a) {
        if (a.length < 3) {
            LifeCommand.say(s, "Leave chance: <white>" + pl.getConfig().getDouble("death-leave-chance", 100.0 / 3.0) + "%</white> (a killed NPC leaves the game 1 s after dying).");
            return;
        }
        double v;
        try { v = Math.max(0, Math.min(100, Double.parseDouble(a[2].replace("%", "")))); } catch (NumberFormatException ex) { LifeCommand.err(s, "Give a number 0-100."); return; }
        pl.getConfig().set("death-leave-chance", v);
        pl.saveConfig();
        LifeCommand.say(s, "Leave chance set to <white>" + v + "%</white> (saved to config.yml).");
    }

    // ------------------------------------------------------------------ kits
    private void kit(CommandSender s, String[] a) {
        if (a.length < 3) { LifeCommand.err(s, "/npcx army kit save|apply|list|delete <name> [team]"); return; }
        KitManager km = pl.kits();
        String sub = a[2].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "list" -> {
                if (km.names().isEmpty()) { LifeCommand.say(s, "Kits: <white>none</white>"); return; }
                LifeCommand.say(s, "Kits:");
                for (String n : km.names()) { Kit k = km.get(n); LifeCommand.say(s, "  <white>" + n + "</white>" + (k.armorMix != null ? " <gray>(armor mix: " + k.armorMix + ")</gray>" : "")); }
            }
            case "save" -> {
                if (!(s instanceof Player p)) { LifeCommand.err(s, "Players only: the kit is copied from your inventory."); return; }
                if (a.length < 4) { LifeCommand.err(s, "/npcx army kit save <name>"); return; }
                km.saveFrom(p, a[3]);
                LifeCommand.say(s, "Saved kit <white>" + a[3].toLowerCase(Locale.ROOT) + "</white> from your inventory (armor, hotbar, offhand, everything).");
            }
            case "delete" -> {
                if (a.length < 4 || !km.delete(a[3])) LifeCommand.err(s, "No such kit.");
                else LifeCommand.say(s, "Deleted.");
            }
            case "apply" -> {
                if (a.length < 4) { LifeCommand.err(s, "/npcx army kit apply <kit|kitA:60,kitB:40> [team]"); return; }
                if (km.pick(a[3]) == null) { LifeCommand.err(s, "No such kit."); return; }
                List<LifeTrait> targets = a.length > 4 ? armyMembers(a[4]) : lc.targets(s);
                int n = 0;
                for (LifeTrait t : targets) {
                    String name = km.pick(a[3]);
                    t.setKit(name);
                    if (t.getNPC().isSpawned()) KitManager.apply(t.getNPC(), km.get(name));
                    n++;
                }
                LifeCommand.say(s, "Applied kit to <white>" + n + "</white> NPC(s). It is re-applied whenever they respawn.");
            }
            case "armormix", "mix" -> {
                if (a.length < 5) { LifeCommand.err(s, "/npcx army kit armormix <kit> <material:count ...> | off      e.g. iron:1  or  iron:1-2 netherite:0-1"); return; }
                Kit k = km.get(a[3]);
                if (k == null) { LifeCommand.err(s, "No such kit."); return; }
                if (a[4].equalsIgnoreCase("off") || a[4].equalsIgnoreCase("none")) {
                    km.setArmorMix(a[3], null);
                    LifeCommand.say(s, "Kit <white>" + a[3].toLowerCase(Locale.ROOT) + "</white>: armor exactly as saved.");
                    return;
                }
                String spec = String.join(",", Arrays.copyOfRange(a, 4, a.length)).replace(",,", ",");
                String bad = KitManager.checkMix(spec);
                if (bad != null) { LifeCommand.err(s, "Armor mix: " + bad); return; }
                km.setArmorMix(a[3], spec.toLowerCase(Locale.ROOT));
                LifeCommand.say(s, "Kit <white>" + a[3].toLowerCase(Locale.ROOT) + "</white>: each time it's put on, <white>" + spec.toLowerCase(Locale.ROOT)
                        + "</white> random armor piece(s) are swapped to that material (enchants kept). Re-apply it to soldiers that have it: <white>/npcx army kit apply " + a[3].toLowerCase(Locale.ROOT) + " <team></white>");
            }
            case "load", "give" -> {
                if (a.length >= 4 && a[3].equalsIgnoreCase("undo")) {
                    if (!(s instanceof Player p)) { LifeCommand.err(s, "Players only."); return; }
                    ItemStack[] back = kitBackups.remove(p.getUniqueId());
                    if (back == null) { LifeCommand.err(s, "Nothing to undo."); return; }
                    p.getInventory().setContents(back);
                    LifeCommand.say(s, "Your inventory is back to how it was.");
                    return;
                }
                if (a.length < 4) { LifeCommand.err(s, "/npcx army kit load <kit> [player] [mixed]   |   kit load undo"); return; }
                Kit k = km.get(a[3]);
                if (k == null) { LifeCommand.err(s, "No such kit."); return; }
                Player to = a.length > 4 && !a[4].equalsIgnoreCase("mixed") ? Bukkit.getPlayerExact(a[4]) : s instanceof Player p ? p : null;
                if (to == null) { LifeCommand.err(s, a.length > 4 ? "No player '" + a[4] + "' online." : "Players only - or name a player."); return; }
                boolean mixed = Arrays.asList(a).contains("mixed");
                PlayerInventory inv = to.getInventory();
                kitBackups.put(to.getUniqueId(), Arrays.stream(inv.getContents()).map(it -> it == null ? null : it.clone()).toArray(ItemStack[]::new));
                inv.clear();
                inv.setStorageContents(KitManager.copy(k.storage));
                inv.setArmorContents(mixed ? KitManager.rollArmor(k) : KitManager.copy(k.armor));
                inv.setItemInOffHand(k.offhand == null ? new ItemStack(Material.AIR) : k.offhand.clone());
                LifeCommand.say(s, "Loaded kit <white>" + a[3].toLowerCase(Locale.ROOT) + "</white> into " + (to == s ? "your" : to.getName() + "'s") + " inventory"
                        + (mixed ? " (armor mix rolled)" : "") + ". The old inventory is kept: <white>/npcx army kit load undo</white>" + (to == s ? "" : " (run by " + to.getName() + ")"));
            }
            case "shulker", "shulkers", "box" -> {
                if (a.length < 4) { LifeCommand.err(s, "/npcx army kit shulker <kit> [player] [color] [copies=1] [mixed]"); return; }
                Kit k = km.get(a[3]);
                if (k == null) { LifeCommand.err(s, "No such kit."); return; }
                Player to = s instanceof Player p ? p : null;
                Material box = Material.SHULKER_BOX;
                int copies = 1;
                boolean mixed = false;
                for (int i = 4; i < a.length; i++) {
                    String x = a[i].toLowerCase(Locale.ROOT);
                    if (x.startsWith("copies=")) { try { copies = Math.max(1, Math.min(27, Integer.parseInt(x.substring(7)))); } catch (NumberFormatException ex) { /* 1 */ } }
                    else if (x.equals("mixed")) mixed = true;
                    else if (Material.matchMaterial(x + "_shulker_box") != null) box = Material.matchMaterial(x + "_shulker_box");
                    else if (Bukkit.getPlayerExact(a[i]) != null) to = Bukkit.getPlayerExact(a[i]);
                    else { LifeCommand.err(s, "'" + a[i] + "' isn't an online player, a color, copies=<n> or mixed."); return; }
                }
                if (to == null) { LifeCommand.err(s, "Players only - or name a player."); return; }
                int boxes = 0, dropped = 0;
                for (int c = 0; c < copies; c++) {
                    List<ItemStack> items = new ArrayList<>();
                    for (ItemStack it : (mixed ? KitManager.rollArmor(k) : k.armor)) if (it != null && !it.getType().isAir()) items.add(it.clone());
                    if (k.offhand != null && !k.offhand.getType().isAir()) items.add(k.offhand.clone());
                    for (ItemStack it : k.storage) if (it != null && !it.getType().isAir()) items.add(it.clone());
                    int parts = Math.max(1, (int) Math.ceil(items.size() / 27.0));
                    for (int b = 0; b < parts; b++) {
                        ItemStack sb = new ItemStack(box);
                        org.bukkit.inventory.meta.BlockStateMeta meta = (org.bukkit.inventory.meta.BlockStateMeta) sb.getItemMeta();
                        org.bukkit.block.ShulkerBox state = (org.bukkit.block.ShulkerBox) meta.getBlockState();
                        List<ItemStack> chunk = items.subList(b * 27, Math.min(items.size(), (b + 1) * 27));
                        state.getInventory().setContents(chunk.toArray(new ItemStack[0]));
                        meta.setBlockState(state);
                        meta.displayName(net.kyori.adventure.text.Component.text(a[3].toLowerCase(Locale.ROOT) + " kit" + (parts > 1 ? " (" + (b + 1) + "/" + parts + ")" : "")
                                + (copies > 1 ? " #" + (c + 1) : "")).decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false));
                        sb.setItemMeta(meta);
                        for (ItemStack left : to.getInventory().addItem(sb).values()) { to.getWorld().dropItemNaturally(to.getLocation(), left); dropped++; }
                        boxes++;
                    }
                }
                LifeCommand.say(s, "Gave " + (to == s ? "you" : to.getName()) + " <white>" + boxes + "</white> shulker box(es) with kit <white>" + a[3].toLowerCase(Locale.ROOT) + "</white>"
                        + (dropped > 0 ? " (" + dropped + " dropped at their feet - inventory full)" : "") + ".");
            }
            default -> LifeCommand.err(s, "/npcx army kit save|apply|list|delete|armormix|load|shulker");
        }
    }

    private final Map<java.util.UUID, ItemStack[]> kitBackups = new HashMap<>();

    // ------------------------------------------------------------------ skill / style (used by the combat stages)
    private void skill(CommandSender s, String[] a) {
        if (a.length < 4) { LifeCommand.err(s, "/npcx army skill set <0-100> | mix <20/50/30> | style <name|random>"); return; }
        List<LifeTrait> picked = picked(s, a, options(a, 3));
        if (picked == null && a.length > 4) picked = armyMembers(a[4]);
        List<LifeTrait> ts = picked != null ? picked : lc.targets(s);
        if (ts.isEmpty()) { if (picked != null) LifeCommand.err(s, "No soldiers in that team or army."); return; }
        switch (a[2].toLowerCase(Locale.ROOT)) {
            case "set" -> { double v = Math.max(0, Math.min(100, Double.parseDouble(a[3]))) / 100.0; ts.forEach(t -> t.setSkill(v)); }
            case "mix" -> { double[] w = parseMix(a[3]); ts.forEach(t -> t.setSkill(rollSkill(w))); }
            case "style" -> ts.forEach(t -> t.setStyle(rollStyle(a[3])));
            default -> { LifeCommand.err(s, "set | mix | style"); return; }
        }
        LifeCommand.say(s, "Updated " + ts.size() + " NPC(s).");
    }

    // ------------------------------------------------------------------ charge
    /** Army labels (army=... at spawn) that currently exist. */
    List<String> armyNames() {
        java.util.TreeSet<String> out = new java.util.TreeSet<>();
        for (LifeTrait t : armyMembers(null)) if (t.armyName() != null) out.add(t.armyName());
        return new ArrayList<>(out);
    }

    /**
     * /npcx army charge <enemy>: the enemy can be a team, an army label (army=... at spawn) or a player.
     * Who charges: team=<name> or army=<name>, otherwise the selected NPCs. Every NPC picks one of the few nearest enemies,
     * so the army fans out over the enemy line instead of all running at one victim.
     */
    private void charge(CommandSender s, String[] a) {
        if (a.length < 3) { LifeCommand.err(s, "/npcx army charge <enemyTeam|enemyArmy|player> [team=<yours>|army=<yours>]"); return; }
        Map<String, String> opt = options(a, 3);
        List<LifeTrait> picked = picked(s, a, opt), members = picked != null ? picked : lc.targets(s);
        List<Entity> victims = pl.brains().group(a[2]);
        if (victims.isEmpty()) { LifeCommand.err(s, "No team, army or player called '" + a[2] + "' is in the world right now."); return; }
        int n = 0;
        for (LifeTrait t : members) {
            if (!t.getNPC().isSpawned()) continue;
            final Entity me = t.getNPC().getEntity();
            if (victims.contains(me)) continue;                                  // never charges its own side
            List<Entity> sorted = new ArrayList<>(victims);
            sorted.removeIf(v -> v.getWorld() != me.getWorld());
            if (sorted.isEmpty()) continue;
            sorted.sort(Comparator.comparingDouble(v -> v.getLocation().distanceSquared(me.getLocation())));
            Entity pick = sorted.get(rng.nextInt(Math.min(5, sorted.size())));      // one of the nearest few: the army fans out instead of picking one victim
            if (!t.combatOn()) t.setCombatMode("on");
            List<LifeTrait> one = List.of(t);
            pl.surround().release(one); pl.retreat().release(one); pl.lineup().release(one); pl.vultures().release(one);
            t.brain().combat().chargeAt(pick);
            n++;
        }
        if (n == 0) LifeCommand.err(s, "Nobody to charge with (select your army, or add team=<name> / army=<name>).");
        else LifeCommand.say(s, "<white>" + n + "</white> NPC(s) charge <white>" + a[2] + "</white>!" + atPeace(a[2], members));
    }

    /** They were sent at a team theirs isn't at war with: each of them only fights the one he was sent at. Says how to change that. */
    private String atPeace(String enemy, List<LifeTrait> mine) {
        if (enemy == null || mine == null || Bukkit.getPlayerExact(enemy) != null || pl.teams().names().stream().noneMatch(enemy::equalsIgnoreCase)) return "";
        for (LifeTrait t : mine)
            if (t.team() != null && !t.team().equalsIgnoreCase(enemy) && !pl.teams().areHostile(t.team(), enemy))
                return " <gray>(" + t.team() + " and " + enemy + " aren't enemies, so each soldier stops after his first opponent. To make it a war: /npcx team hostile " + t.team() + " " + enemy + " on)</gray>";
        return "";
    }

    /** army attack [enemy] [team=|army=|all]: the ones lined up charge rank by rank, the ones circling overhead come down; anyone else named charges. */
    private void attack(CommandSender s, String[] a) {
        String enemy = a.length > 2 && !a[2].contains("=") && !a[2].equalsIgnoreCase("all") ? a[2] : null;
        List<Entity> victims = enemy == null ? null : pl.brains().group(enemy);
        if (victims != null && victims.isEmpty()) { LifeCommand.err(s, "No team, army or player called '" + enemy + "' is in the world right now."); return; }
        List<LifeTrait> who = picked(s, a, options(a, 2));
        List<LifeTrait> sent = new ArrayList<>(who != null ? who : armyMembers(null));
        sent.removeIf(t -> !pl.lineup().has(t) && !pl.vultures().has(t));
        int line = pl.lineup().attack(s, who, victims), down = pl.vultures().attack(who, victims);
        if (line > 0 || down > 0)
            LifeCommand.say(s, "Attack! " + (line > 0 ? "<white>" + line + "</white> soldier(s) charge, rank by rank" : "") + (line > 0 && down > 0 ? ", and " : "") + (down > 0 ? "<white>" + down + "</white> come down from the sky" : "") + "." + atPeace(enemy, sent));
        else if (enemy != null) charge(s, a);
        else if (line < 0) LifeCommand.err(s, "Attack whom? Nobody hostile is near them. /npcx army attack <enemyTeam|enemyArmy|player>");
        else LifeCommand.err(s, "Nobody is lined up or circling. Name the enemy to send your soldiers: /npcx army attack <enemyTeam|enemyArmy|player> [team=<yours>]");
    }

    // ------------------------------------------------------------------ horses
    /** "yes", "no", "50%" or a number of soldiers -> how many of n. -1 = none of these. */
    private static int share(String v, int n) {
        v = v.trim().toLowerCase(Locale.ROOT);
        if (List.of("yes", "true", "on", "all", "everyone").contains(v)) return n;
        if (List.of("no", "false", "off", "none").contains(v)) return 0;
        try {
            double d = Double.parseDouble(v.replace("%", ""));
            if (!(d >= 0)) return -1;
            return (int) Math.min(n, v.endsWith("%") ? Math.round(d / 100 * n) : Math.round(d));
        } catch (NumberFormatException ex) { return -1; }
    }

    /** army horse on|off|set|mount|dismount|info [share=|count=] [kind= armor= saddle= color= markings= speed= jump= health=] [team=|army=|all] */
    void horse(CommandSender s, String[] a) {
        String usage = "/npcx army horse on|off [share=50%|count=20] | set | mount | dismount | info   [armor=..] [saddle=yes|no] [color=..] [markings=..] [kind=..] [speed=10] [jump=2.2] [health=30]   [team=..|army=..|all]";
        String sub = a.length > 2 ? a[2].toLowerCase(Locale.ROOT) : "info";
        Map<String, String> opt = options(a, 2);
        if (sub.contains("=") || sub.equals("all")) sub = opt.keySet().stream().anyMatch(MountSpec::isKey) ? "set" : "info";
        for (String k : opt.keySet()) if (!MountSpec.isKey(k) && !List.of("team", "army", "share", "count").contains(k)) { LifeCommand.err(s, "Unknown option '" + k + "'. " + usage); return; }
        String bad = new MountSpec().read(opt, null);
        if (bad != null) { LifeCommand.err(s, bad); return; }
        List<LifeTrait> who = picked(s, a, opt);
        List<LifeTrait> ts = new ArrayList<>(who != null ? who : lc.targets(s));
        ts.removeIf(t -> t.getNPC().isSpawned() && !(t.getNPC().getEntity() instanceof Player));   // only player NPCs ride
        if (ts.isEmpty()) { LifeCommand.err(s, "Nobody there (select soldiers, or add team=<name> / army=<name> / all). " + usage); return; }
        switch (sub) {
            case "on", "yes", "give" -> {
                int n = opt.containsKey("count") ? share(opt.get("count").replace("%", ""), ts.size()) : opt.containsKey("share") ? share(opt.get("share").endsWith("%") ? opt.get("share") : opt.get("share") + "%", ts.size()) : ts.size();
                if (n < 0) { LifeCommand.err(s, "share= must be a percentage like 50%, count= a number of soldiers."); return; }
                java.util.Collections.shuffle(ts, rng);
                ts.sort(Comparator.comparing(t -> t.mountSpec() == null));            // the ones that have a horse already keep it
                for (int i = 0; i < ts.size(); i++) {
                    LifeTrait t = ts.get(i);
                    if (i >= n) { if (t.mountSpec() != null) t.setMount(null, false); continue; }
                    MountSpec m = t.mountSpec() != null ? t.mountSpec().copy() : MountSpec.fromConfig();
                    m.read(opt, null);
                    t.setMount(m.settle(rng), true);
                }
                LifeCommand.say(s, "<white>" + n + "</white> soldier(s) get on their horses" + (n < ts.size() ? ", <white>" + (ts.size() - n) + "</white> go on foot" : "") + ". " + looks(ts.subList(0, n), opt));
            }
            case "off", "no", "remove", "none" -> {
                int n = 0;
                for (LifeTrait t : ts) if (t.mountSpec() != null) { t.setMount(null, false); n++; }
                LifeCommand.say(s, n > 0 ? "<white>" + n + "</white> soldier(s) give up their horses and go on foot." : "None of them has a horse.");
            }
            case "set", "change" -> {
                if (opt.keySet().stream().noneMatch(MountSpec::isKey)) { LifeCommand.err(s, "What should change? For example: /npcx army horse set armor=diamond saddle=no color=black team=<name>"); return; }
                ts.removeIf(t -> t.mountSpec() == null);
                if (ts.isEmpty()) { LifeCommand.err(s, "None of them has a horse yet. Give them one: /npcx army horse on [armor=diamond ...] team=<name>"); return; }
                for (LifeTrait t : ts) { MountSpec m = t.mountSpec().copy(); m.read(opt, null); t.setMount(m.settle(rng), false); }
                LifeCommand.say(s, "Changed <white>" + ts.size() + "</white> horse(s). " + looks(ts, opt));
            }
            case "mount", "ride", "up" -> {
                ts.removeIf(t -> t.mountSpec() == null);
                if (ts.isEmpty()) { LifeCommand.err(s, "None of them has a horse. Give them one: /npcx army horse on team=<name>"); return; }
                for (LifeTrait t : ts) if (!t.brain().mount.riding()) t.brain().mount.update(true);
                LifeCommand.say(s, "<white>" + ts.size() + "</white> soldier(s) mount up.");
            }
            case "dismount", "down", "foot" -> {
                int n = 0;
                for (LifeTrait t : ts) if (t.mountSpec() != null && !t.brain().mount.down()) { t.brain().mount.stayDown(true); n++; }
                LifeCommand.say(s, n > 0 ? "<white>" + n + "</white> soldier(s) get off; their horses wait. <gray>/npcx army horse mount</gray>" : "None of them is on a horse.");
            }
            case "info" -> {
                int have = 0, up = 0, told = 0, killed = 0;
                for (LifeTrait t : ts) {
                    if (t.mountSpec() == null) continue;
                    have++;
                    Mount m = t.brain().mount;
                    if (m.riding()) up++; else if (m.down()) told++; else if (m.lost()) killed++;
                }
                LifeCommand.say(s, "<white>" + have + "</white> of " + ts.size() + " soldier(s) have a horse: <white>" + up + "</white> in the saddle" + (told > 0 ? ", " + told + " told to stay on foot" : "") + (killed > 0 ? ", " + killed + " whose horse was killed" : "")
                        + (have - up - told - killed > 0 ? ", " + (have - up - told - killed) + " on foot for now (flying, dead, or no room for a horse)" : "") + ".");
                Map<String, Integer> kinds = new TreeMap<>();
                for (LifeTrait t : ts) if (t.mountSpec() != null) { MountSpec m = t.mountSpec(); kinds.merge(m.look() + ", speed " + trim(m.speed) + ", jump " + trim(m.jump) + ", health " + trim(m.health), 1, Integer::sum); }
                kinds.entrySet().stream().sorted((x, y) -> y.getValue() - x.getValue()).limit(8).forEach(e -> LifeCommand.say(s, "  " + e.getValue() + " x " + e.getKey()));
                if (kinds.size() > 8) LifeCommand.say(s, "  ... and " + (kinds.size() - 8) + " more kinds");
                if (have == 0) LifeCommand.say(s, "<gray>" + usage + "</gray>");
            }
            default -> LifeCommand.err(s, usage);
        }
    }

    private static String trim(double v) { return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(Math.round(v * 100) / 100.0); }

    /** One line about what those horses look like, and about armor that doesn't fit the animal. */
    private static String looks(List<LifeTrait> ts, Map<String, String> opt) {
        if (ts.isEmpty()) return "";
        Set<String> kinds = new java.util.TreeSet<>();
        boolean bare = false;
        for (LifeTrait t : ts) {
            MountSpec m = t.mountSpec();
            if (m == null) continue;
            kinds.add((m.kind.equals("skeleton") || m.kind.equals("zombie") ? m.kind + " horse" : m.kind) + (m.wearsArmor() ? ", " + (m.armor.equals("none") ? "no armor" : m.armor + " armor") : "") + ", " + (m.saddle ? "saddle" : "no saddle"));
            if (!m.wearsArmor() && opt.containsKey("armor") && !m.armor.equals("none")) bare = true;
        }
        return "<gray>(" + String.join(" / ", kinds.stream().limit(4).toList()) + (kinds.size() > 4 ? " / ..." : "") + ")</gray>" + (bare ? " <yellow>Horse armor only fits horses and zombie horses.</yellow>" : "");
    }

    // ------------------------------------------------------------------ speech
    private List<LifeTrait> audience(CommandSender s, Player p, String[] a, Map<String, String> opt, double radius) {
        List<LifeTrait> audience = new ArrayList<>(), picked = picked(s, a, opt);
        Set<Integer> sel = lc.selection(s);
        if (picked == null && sel != null && !sel.isEmpty()) return lc.targets(s);
        for (LifeTrait t : picked != null ? picked : armyMembers(null)) {
            if (!t.getNPC().isSpawned()) continue;
            org.bukkit.entity.Entity e = t.getNPC().getEntity();
            if (e.getWorld() == p.getWorld() && e.getLocation().distance(p.getLocation()) <= radius) audience.add(t);
        }
        return audience;
    }

    private void speech(CommandSender s, String[] a) {
        if (!(s instanceof Player p)) { LifeCommand.err(s, "Players only (the army turns to face YOU)."); return; }
        if (a.length > 2 && a[2].equalsIgnoreCase("stop")) {
            int n = pl.speech().stop(p);
            LifeCommand.say(s, n > 0 ? "Speech over - the army goes back to what it was doing." : "No speech is running.");
            return;
        }
        if (a.length > 2 && a[2].equalsIgnoreCase("density")) {                      // change the crowd while the speech is running
            double sp = a.length > 3 ? SpeechManager.density(a[3]) : -1;
            if (sp <= 0) { LifeCommand.err(s, "/npcx army speech density <sparse|normal|dense|blocks>"); return; }
            if (pl.speech().setDensity(p, sp)) LifeCommand.say(s, "Crowd re-spreading with <white>" + sp + "</white> blocks between NPCs.");
            else LifeCommand.err(s, "No speech is running.");
            return;
        }
        Map<String, String> opt = options(a, 2);
        int seconds = 30;
        for (int i = 2; i < a.length; i++) if (a[i].matches("\\d+")) seconds = Integer.parseInt(a[i]);
        double radius = 40;
        try {
            seconds = Integer.parseInt(opt.getOrDefault("seconds", String.valueOf(seconds)));
            radius = Double.parseDouble(opt.getOrDefault("radius", "40"));
        } catch (NumberFormatException ex) { LifeCommand.err(s, "Invalid number."); return; }
        String in = opt.getOrDefault("intensity", "normal").toLowerCase(Locale.ROOT);
        double intensity = in.equals("low") ? 0.6 : in.equals("high") ? 1.6 : 1.0;
        double spacing = opt.containsKey("spread") ? SpeechManager.density(opt.get("spread")) : 0;
        if (opt.containsKey("spread") && spacing <= 0) { LifeCommand.err(s, "spread=sparse|normal|dense|<blocks>"); return; }
        int n = pl.speech().start(p, audience(s, p, a, opt, radius), seconds, intensity, spacing, true);
        if (n == 0) LifeCommand.err(s, "Nobody within " + (long) radius + " blocks to hear you (spawn an army, or select NPCs).");
        else LifeCommand.say(s, "<white>" + n + "</white> NPC(s) turn to listen for " + seconds + "s" + (spacing > 0 ? ", spread " + spacing + " blocks apart" : "")
                + ". <gray>/npcx army speech density <sparse|normal|dense></gray> changes the crowd, <gray>stop</gray> ends it.");
    }

    /** /npcx army spread <density>: walk the army out into a spread-out crowd around you (valid spots only). */
    private void spread(CommandSender s, String[] a) {
        if (!(s instanceof Player p)) { LifeCommand.err(s, "Players only (they spread out around you)."); return; }
        if (a.length < 3 || SpeechManager.density(a[2]) <= 0) { LifeCommand.err(s, "/npcx army spread <sparse|normal|dense|blocks> [radius=40] [team=..]"); return; }
        Map<String, String> opt = options(a, 3);
        double radius = 40;
        try { radius = Double.parseDouble(opt.getOrDefault("radius", "40")); } catch (NumberFormatException ex) { LifeCommand.err(s, "Invalid radius."); return; }
        int n = pl.speech().start(p, audience(s, p, a, opt, radius), 120, 1.0, SpeechManager.density(a[2]), false);
        if (n == 0) LifeCommand.err(s, "Nobody to spread out.");
        else LifeCommand.say(s, "<white>" + n + "</white> NPC(s) spreading out (<white>" + a[2] + "</white>).");
    }

    // ------------------------------------------------------------------ tab completion
    private void groups(List<String> out) { for (String t : pl.teams().names()) out.add("team=" + t); for (String ar : armyNames()) out.add("army=" + ar); }

    /** Suggestions for battles, duels, scenes and poses. */
    List<String> tabShow(String[] a) {
        List<String> out = new ArrayList<>(), groups = new ArrayList<>(pl.teams().names());
        groups.addAll(armyNames());
        String sub = a[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "battle" -> {
                if (a.length == 2) out.addAll(List.of("start", "again", "reset", "stop", "report"));
                else if (a[1].equalsIgnoreCase("start")) { if (a.length <= 4) out.addAll(groups); else out.addAll(List.of("countdown=5", "rounds=3", "length=120", "king=yes", "lineup=no", "width=20", "distance=50", "time=300")); }
            }
            case "duel" -> { if (a.length <= 3) { out.addAll(groups); for (Player p : Bukkit.getOnlinePlayers()) out.add(p.getName()); if (a.length == 2) out.add("stop"); } else out.addAll(List.of("ring=no", "countdown=3", "length=60", "then=battle")); }
            case "scene" -> {
                if (a.length == 2) out.addAll(List.of("save", "reset", "list", "delete"));
                else if (a.length == 3 && !a[1].equalsIgnoreCase("save")) out.addAll(pl.scenes().names());
                else if (a[1].equalsIgnoreCase("save")) { out.addAll(List.of("all", "radius=80")); groups(out); }
            }
            case "pose" -> { if (a.length == 2) out.addAll(Poses.NAMES); else out.add("seconds=4"); }
            case "clean" -> out.addAll(List.of("on", "off"));
            case "boss" -> { if (a.length == 2) out.add("off"); out.addAll(List.of("health=300", "size=2.5", "damage=1.5", "color=purple")); }
            default -> { }
        }
        String last = a[a.length - 1].toLowerCase(Locale.ROOT);
        out.removeIf(x -> !x.toLowerCase(Locale.ROOT).startsWith(last));
        return new ArrayList<>(new LinkedHashSet<>(out));
    }

    /** Suggestions for what flies. */
    private void tabAir(String[] a, List<String> out) {
        List<String> foes = new ArrayList<>(pl.teams().names()), smoke = new ArrayList<>(List.of("trail=team", "trail=rainbow", "trail=red", "trail=blue", "trail=white"));
        foes.addAll(armyNames());
        for (Player p : Bukkit.getOnlinePlayers()) foes.add(p.getName());
        boolean first = a.length == 3;
        switch (a[1].toLowerCase(Locale.ROOT)) {
            case "patrol", "guard" -> { if (first) { out.addAll(List.of("here", "stop", "info")); for (Player p : Bukkit.getOnlinePlayers()) out.add(p.getName()); } out.addAll(List.of("radius=60", "height=25", "attack=no", "rest=no", "pairs=yes", "pairs=no", "all")); }
            case "flyby" -> { if (first) out.add("stop"); out.addAll(Shapes.NAMES); out.addAll(List.of("text=", "from=front", "from=behind", "from=left", "from=right", "height=18", "passes=2", "spacing=3.2", "speed=1.15", "all")); out.addAll(smoke); }
            case "escort" -> { if (first) { out.addAll(List.of("me", "stop")); for (Player p : Bukkit.getOnlinePlayers()) out.add(p.getName()); } out.addAll(Shapes.NAMES); out.addAll(List.of("spacing=3.6", "height=11", "all")); out.addAll(smoke); }
            case "airshow" -> { if (first) out.add("stop"); out.addAll(AirShow.FIGURES); out.addAll(List.of("height=26", "distance=42", "trail=show", "all")); out.addAll(smoke); }
            case "airraid" -> { if (first) { out.add("stop"); out.addAll(foes); } else { for (String l : SquadManager.LOADS) out.add("with=" + l); out.addAll(List.of("runs=2", "height=18", "blocks=yes", "then=attack", "all")); out.addAll(smoke); } }
            case "dogfight" -> { if (first) { out.add("stop"); out.addAll(foes); } else out.add("seconds=60"); }
            case "trail", "smoke" -> { if (first) { out.addAll(List.of("off", "team", "rainbow", "default")); out.addAll(Paint.names()); } out.add("all"); }
            case "airstyle" -> { if (first) { out.addAll(AirStrike.STYLES); out.add("default"); } out.add("all"); }
            case "volley" -> { if (first) { out.addAll(List.of("here", "stop")); out.addAll(foes); } else out.addAll(List.of("waves=3", "pause=2", "fire=yes", "spread=2.5", "all")); }
            case "torches" -> { if (first) { out.addAll(List.of("on", "off")); out.addAll(TorchManager.KINDS); } out.addAll(List.of("share=50%", "all")); }
            case "ambush" -> { if (first) { out.addAll(List.of("now", "stop")); out.addAll(foes); } out.addAll(List.of("distance=10", "pose=crouch", "all")); }
            case "drop" -> { if (first) { out.add("here"); out.addAll(foes); } out.addAll(List.of("height=140", "radius=7", "trail=rainbow", "all")); }
            case "mimic" -> { if (first) out.addAll(List.of("on", "off")); out.addAll(List.of("move=no", "all")); }
            case "celebrate" -> out.addAll(List.of("10", "fireworks=no", "all"));
            case "salute", "bow", "warcry", "chant", "write" -> out.add("all");
            case "wall" -> { if (first) out.addAll(List.of("20", "40", "stop")); out.addAll(List.of("speed=slow", "speed=normal", "shields=no", "all")); }
            case "pose" -> { if (first) out.addAll(Poses.NAMES); out.addAll(List.of("seconds=4", "all")); }
            case "glow", "uniform", "banner" -> { if (first) { out.addAll(List.of("team", "off")); out.addAll(Paint.names()); } if (a[1].equalsIgnoreCase("banner")) out.addAll(List.of("share=10%", "count=5")); if (a[1].equalsIgnoreCase("uniform")) out.add("pieces=chestplate"); out.add("all"); }
            case "nametags" -> { if (first) out.addAll(List.of("on", "off", "hover")); out.add("all"); }
            case "size" -> { if (first) out.addAll(List.of("normal", "0.5", "1.5", "2", "3", "5")); out.add("all"); }
            case "hearts" -> { out.addAll(List.of("on", "off")); return; }
            case "bodies" -> { out.addAll(List.of("on", "off", "30", "120", "clear")); return; }
            case "fly" -> { if (first) { out.addAll(Shapes.NAMES); out.remove("circle"); out.add("circle"); } else if (Shapes.parse(a[2]) != null && !a[2].equalsIgnoreCase("circle")) { out.addAll(List.of("radius=50", "height=28", "spacing=3.2", "speed=1.0")); out.addAll(smoke); } }
            default -> { return; }
        }
        groups(out);
    }

    List<String> tab(String[] a) {
        List<String> out = new ArrayList<>();
        if (a.length >= 3) tabAir(a, out);
        if (a.length == 2) out.addAll(List.of("patrol", "flyby", "escort", "airshow", "airraid", "dogfight", "trail", "airstyle", "volley", "ambush", "drop", "torches", "wall", "warcry", "chant", "salute", "bow", "celebrate", "mimic", "write", "pose", "glow", "uniform", "banner", "size", "nametags", "hearts", "bodies", "spawn", "respawn", "remove", "select", "list", "kit", "vulnerable", "names", "skill", "route", "march", "speech", "charge", "spread", "leader", "surround", "follow", "retreat", "leavechance", "save", "load", "saves", "deletesave", "wander", "nodeaggro", "tp", "info", "refresh", "type", "fly", "lineup", "attack", "vultures", "horse", "headweb", "deathchamber", "torturechamber"));
        else if (a.length == 3) {
            switch (a[1].toLowerCase(Locale.ROOT)) {
                case "march" -> { out.addAll(pl.march().routeNames()); out.addAll(List.of("here", "stop", "pause", "resume", "status", "formations")); }
                case "route" -> out.addAll(List.of("create", "add", "undo", "list", "show", "delete"));
                case "speech" -> out.addAll(List.of("stop", "density"));
                case "spread" -> out.addAll(List.of("sparse", "normal", "dense"));
                case "leader" -> out.addAll(List.of("set", "clear", "list"));
                case "follow" -> { out.addAll(List.of("me", "stop", "size", "set", "settings", "reset", "team=", "army=", "all")); for (Player p : Bukkit.getOnlinePlayers()) out.add(p.getName()); }
                case "retreat" -> out.addAll(List.of("stop", "team=", "army=", "all", "from=", "distance="));
                case "nodeaggro" -> out.addAll(List.of("on", "off", "default"));
                case "headweb" -> { out.addAll(List.of("0", "20", "40", "60", "80", "100", "on", "off", "default")); groups(out); }
                case "deathchamber", "torturechamber" -> { out.addAll(List.of("on", "off", "50", "100", "default")); groups(out); }
                case "type" -> out.addAll(List.of("normal", "elytra", "elytra:50,normal:50"));
                case "fly" -> { out.addAll(List.of("circle", "here", "land")); for (Player op : Bukkit.getOnlinePlayers()) out.add(op.getName()); }
                case "lineup", "line" -> { out.addAll(List.of("here", "width", "size", "rows", "spacing", "gap", "face", "info", "stop", "all", "width=10", "size=50", "face=me")); groups(out); }
                case "attack" -> { out.addAll(pl.teams().names()); out.addAll(armyNames()); out.add("all"); groups(out); for (Player op : Bukkit.getOnlinePlayers()) out.add(op.getName()); }
                case "vultures", "vulture" -> { out.add("stop"); out.addAll(pl.teams().names()); out.addAll(armyNames()); for (Player op : Bukkit.getOnlinePlayers()) out.add(op.getName()); }
                case "horse", "horses" -> out.addAll(List.of("on", "off", "set", "mount", "dismount", "info"));
                case "tp", "teleport" -> { out.add("here"); for (Player op : Bukkit.getOnlinePlayers()) out.add(op.getName()); }
                case "wander" -> out.addAll(List.of("stop", "team=", "army=", "all", "radius=", "here", "busy=calm", "busy=normal", "busy=busy"));
                case "surround" -> { out.addAll(List.of("stop", "size", "set", "settings", "reset")); out.addAll(pl.teams().names()); out.addAll(armyNames()); for (Player p : Bukkit.getOnlinePlayers()) out.add(p.getName()); }
                case "leavechance" -> out.addAll(List.of("0", "33.3", "50", "100"));
                case "names" -> out.addAll(List.of("reload", "refill", "fix", "reroll"));
                case "info" -> { out.addAll(pl.teams().names()); out.addAll(armyNames()); }
                case "refresh", "update" -> out.addAll(List.of("all", "names", "team=", "army="));
                case "load", "deletesave" -> out.addAll(saveNames());
                case "save" -> { out.addAll(saveNames()); }
                case "charge" -> { out.addAll(pl.teams().names()); out.addAll(armyNames()); }
                case "kit" -> out.addAll(List.of("save", "apply", "list", "delete", "armormix", "load", "shulker"));
                case "skill" -> out.addAll(List.of("set", "mix", "style"));
                case "vulnerable" -> out.addAll(List.of("on", "off"));
                case "remove", "select", "respawn" -> { out.addAll(pl.teams().names()); out.addAll(armyNames()); if (a[1].equalsIgnoreCase("remove")) out.addAll(List.of("all", "near", "selected")); if (a[1].equalsIgnoreCase("select")) out.add("near"); }
                default -> { }
            }
        } else if (a.length == 4 && a[1].equalsIgnoreCase("kit")) { out.addAll(pl.kits().names()); if (a[2].equalsIgnoreCase("load")) out.add("undo"); }
        else if (a.length >= 5 && a[1].equalsIgnoreCase("kit") && (a[2].equalsIgnoreCase("armormix") || a[2].equalsIgnoreCase("mix")))
            out.addAll(List.of("off", "iron:1", "iron:1-2", "diamond:1", "netherite:0-1", "chainmail:1", "golden:1", "leather:1"));
        else if (a.length >= 5 && a[1].equalsIgnoreCase("kit") && (a[2].equalsIgnoreCase("load") || a[2].equalsIgnoreCase("give"))) { out.add("mixed"); for (Player op : Bukkit.getOnlinePlayers()) out.add(op.getName()); }
        else if (a.length >= 5 && a[1].equalsIgnoreCase("kit") && a[2].toLowerCase(Locale.ROOT).startsWith("shulker")) {
            out.addAll(List.of("copies=", "mixed", "white", "orange", "magenta", "light_blue", "yellow", "lime", "pink", "gray", "light_gray", "cyan", "purple", "blue", "brown", "green", "red", "black"));
            for (Player op : Bukkit.getOnlinePlayers()) out.add(op.getName());
        }
        else if (a.length == 4 && a[1].equalsIgnoreCase("spawn")) out.addAll(pl.teams().names());
        else if (a.length >= 4 && (a[1].equalsIgnoreCase("tp") || a[1].equalsIgnoreCase("teleport"))) {
            out.addAll(List.of("all", "near=", "count=", "formation=keep", "formation=grid", "formation=circle", "formation=line", "spacing="));
            for (String t : pl.teams().names()) out.add("team=" + t);
            for (String ar : armyNames()) out.add("army=" + ar);
        }
        else if (a.length == 4 && a[1].equalsIgnoreCase("lineup") && List.of("width", "size", "rows", "spacing", "gap", "face", "set").contains(a[2].toLowerCase(Locale.ROOT))) {
            switch (a[2].toLowerCase(Locale.ROOT)) {
                case "width" -> out.addAll(List.of("auto", "5", "10", "20", "25"));
                case "size" -> out.addAll(List.of("all", "10", "25", "50", "100"));
                case "rows" -> out.addAll(List.of("1", "2", "4", "5"));
                case "face" -> { out.addAll(List.of("me", "front")); out.addAll(pl.teams().names()); out.addAll(armyNames()); }
                case "set" -> out.addAll(List.of("width", "size", "rows", "spacing", "gap", "face"));
                default -> out.addAll(List.of("1.5", "2", "3", "4"));
            }
        }
        else if (a.length >= 4 && a[1].equalsIgnoreCase("lineup")) { out.addAll(List.of("size=", "width=", "rows=", "spacing=", "gap=", "face=me", "all")); for (String t : pl.teams().names()) out.add("face=" + t); groups(out); }
        else if (a.length >= 4 && (a[1].equalsIgnoreCase("attack") || a[1].equalsIgnoreCase("vultures"))) { if (a[1].equalsIgnoreCase("vultures")) out.addAll(List.of("radius=18", "height=25")); out.add("all"); groups(out); }
        else if (a.length >= 4 && (a[1].equalsIgnoreCase("horse") || a[1].equalsIgnoreCase("horses"))) {
            if (List.of("on", "set").contains(a[2].toLowerCase(Locale.ROOT)) || a[2].contains("=")) out.addAll(MountSpec.tab());
            if (a[2].equalsIgnoreCase("on")) out.addAll(List.of("share=50%", "count=20"));
            out.add("all"); groups(out);
        }
        else if (a.length >= 4 && a[1].equalsIgnoreCase("fly")) {
            if (a[2].equalsIgnoreCase("circle")) out.addAll(List.of("radius=40", "height=30", "seconds=60", "attack=no"));
            out.add("all"); for (String t : pl.teams().names()) out.add("team=" + t); for (String ar : armyNames()) out.add("army=" + ar);
        }
        else if (a.length >= 4 && (a[1].equalsIgnoreCase("nodeaggro") || a[1].equalsIgnoreCase("type"))) { out.add("all"); for (String t : pl.teams().names()) out.add("team=" + t); for (String ar : armyNames()) out.add("army=" + ar); }
        else if (a.length >= 4 && a[1].equalsIgnoreCase("wander")) out.addAll(List.of("team=", "army=", "all", "radius=", "here", "busy=calm", "busy=normal", "busy=busy"));
        else if (a.length >= 4 && a[1].equalsIgnoreCase("load")) out.addAll(List.of("here", "original", "team=", "army=", "formation=saved", "formation=grid", "formation=circle", "formation=line", "spacing=", "dupes"));
        else if (a.length >= 4 && a[1].equalsIgnoreCase("save")) { out.addAll(List.of("all")); for (String t : pl.teams().names()) out.add("team=" + t); for (String ar : armyNames()) out.add("army=" + ar); }
        else if (a.length == 4 && (a[1].equalsIgnoreCase("surround") || a[1].equalsIgnoreCase("follow")) && a[2].equalsIgnoreCase("set")) out.addAll(RING_KEYS);
        else if (a.length == 5 && (a[1].equalsIgnoreCase("surround") || a[1].equalsIgnoreCase("follow")) && a[2].equalsIgnoreCase("set"))
            out.addAll(ringKey(a[3]).equals("messiness") ? List.of("0", "0.1", "0.2", "0.4", "0.7", "1") : ringKey(a[3]).equals("radius") ? List.of("auto", "4", "6", "8", "12") : List.of("1.5", "2", "3"));
        else if (a.length >= 4 && a[1].equalsIgnoreCase("march")) {
            out.addAll(List.of("style=coordinated", "style=normal", "style=scattered", "loop", "all", "keephome", "spacing=", "speed=walk", "speed=jog",
                    "speed=sprint", "speed=sprintjump", "team="));
            for (String f : MarchManager.FORMATIONS) out.add("formation=" + f);
            out.add("formation=random");
        }
        else if (a.length >= 5 && a[1].equalsIgnoreCase("spawn")) out.addAll(Arrays.asList("type=normal", "type=elytra", "type=elytra:50,normal:50", "army=", "kit=", "mix=", "style=", "formation=", "spacing=", "skin=", "horse=yes", "horse=50%"));
        if (a.length >= 5 && a[1].equalsIgnoreCase("spawn") && Arrays.stream(a).anyMatch(x -> x.startsWith("horse="))) out.addAll(MountSpec.tab());
        String sub = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "";
        if (a.length >= 4 && List.of("charge", "surround", "follow", "retreat", "speech", "spread", "march", "wander", "refresh", "update", "headweb", "deathchamber", "torturechamber").contains(sub) && !a[2].equalsIgnoreCase("set")
                || a.length >= 5 && sub.equals("skill")) { out.add("all"); groups(out); }
        if (a.length >= 5 && List.of("remove", "select").contains(sub) && a[2].equalsIgnoreCase("near")) { out.add("count="); groups(out); }
        String last = a[a.length - 1].toLowerCase(Locale.ROOT);
        out.removeIf(x -> !x.toLowerCase(Locale.ROOT).startsWith(last));
        return new ArrayList<>(new LinkedHashSet<>(out));
    }
}
