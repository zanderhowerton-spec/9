package dev.npclife;

import io.papermc.paper.math.Position;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.Light;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * An army with torches at night. They carry them in the left hand, and the light goes with them: it's only on the players' screens
 * (the game's own light block, sent to them), nothing is ever placed in the world. In a fight the torch goes away and what he really
 * had in that hand - shield, totem - is back in it.
 */
final class TorchManager {
    private static final class Bearer { final LifeTrait t; ItemStack had; boolean up; long calm; Bearer(LifeTrait t) { this.t = t; } }

    private final NPCLifePlugin plugin;
    private final Random rng = new Random();
    private final Map<Integer, Bearer> bearers = new LinkedHashMap<>();
    private record Lamp(Location at, int level) { }
    private final Map<World, Map<Long, Lamp>> lit = new HashMap<>();             // where there's light on the screens right now
    private BukkitTask task;

    TorchManager(NPCLifePlugin plugin) { this.plugin = plugin; }
    void start() { task = Bukkit.getScheduler().runTaskTimer(plugin, this::step, 20L, 3L); }

    static final List<String> KINDS = List.of("torch", "soul", "lantern", "soul_lantern", "redstone", "candle");
    private static Material item(String kind) {
        return switch (kind) { case "soul" -> Material.SOUL_TORCH; case "lantern" -> Material.LANTERN; case "soul_lantern" -> Material.SOUL_LANTERN; case "redstone" -> Material.REDSTONE_TORCH; case "candle" -> Material.CANDLE; default -> Material.TORCH; };
    }
    private static int bright(String kind) { return switch (kind) { case "soul", "soul_lantern" -> 11; case "redstone" -> 8; case "candle" -> 6; default -> 14; }; }

    boolean up(LifeTrait t) { Bearer b = bearers.get(t.getNPC().getId()); return b != null && b.up; }

    /** What he really has in his left hand. */
    ItemStack real(LifeTrait t, ItemStack now) { Bearer b = bearers.get(t.getNPC().getId()); return b != null && b.up && Props.is(now) ? b.had : now; }

    // ------------------------------------------------------------------ up and down
    private void raise(Bearer b) {
        if (!(b.t.getNPC().getEntity() instanceof Player p)) return;
        PlayerInventory inv = p.getInventory();
        ItemStack now = inv.getItemInOffHand();
        if (!Props.is(now)) b.had = Gear.isAir(now) ? null : now.clone();             // (a prop without an owner is left over from a crash: nothing to remember)
        ItemStack it = new ItemStack(item(b.t.opt("torch")));
        Props.mark(it);
        inv.setItemInOffHand(it);
        b.up = true;
    }

    /** The torch goes away, the real thing comes back. */
    void lower(LifeTrait t) {
        Bearer b = bearers.get(t.getNPC().getId());
        if (b == null || !b.up) return;
        b.up = false; b.calm = plugin.brains().now();
        if (t.getNPC().isSpawned() && t.getNPC().getEntity() instanceof Player p && Props.is(p.getInventory().getItemInOffHand())) p.getInventory().setItemInOffHand(b.had == null ? new ItemStack(Material.AIR) : b.had);
        b.had = null;
    }

    /** Killed with a torch in his hand: he drops what he really had. */
    void died(LifeTrait t, List<ItemStack> drops) {
        Bearer b = bearers.remove(t.getNPC().getId());
        if (b != null && b.up && b.had != null) drops.add(b.had);
    }

    // ------------------------------------------------------------------ every few ticks
    private void step() {
        long now = plugin.brains().now();
        boolean fresh = now % 21 < 3;
        if (fresh) for (LifeTrait t : plugin.brains().all()) if (t.opt("torch") != null && t.getNPC().isSpawned()) bearers.computeIfAbsent(t.getNPC().getId(), k -> new Bearer(t));
        if (bearers.isEmpty() && lit.isEmpty()) return;
        Map<World, Map<Long, Lamp>> want = new HashMap<>();
        Set<Long> near = new HashSet<>();
        bearers.values().removeIf(b -> b.t.opt("torch") == null || (!b.t.getNPC().isSpawned() && !b.t.awayBriefly()));
        for (Bearer b : bearers.values()) {
            if (!b.t.getNPC().isSpawned() || !(b.t.getNPC().getEntity() instanceof Player p)) continue;
            Brain br = b.t.brain();
            boolean busy = br.combat().engaged() || br.flight.active() || p.isHandRaised();
            if (busy) { lower(b.t); b.calm = now; continue; }
            if (!b.up || !Props.is(p.getInventory().getItemInOffHand())) { if (now - b.calm > 50 + rng.nextInt(30)) raise(b); continue; }
            Block at = p.getEyeLocation().getBlock();
            if (!at.getType().isAir()) continue;
            if (at.getLightFromSky() > 11 && at.getWorld().isDayTime()) continue;     // nobody would see it
            long cell = (((long) (at.getX() >> 2)) & 0xFFFFFFL) << 40 | (((long) (at.getZ() >> 2)) & 0xFFFFFFL) << 16 | ((at.getY() >> 2) & 0xFFFFL);
            if (!near.add(cell ^ at.getWorld().getUID().hashCode())) continue;        // the one beside him lights that up already
            Map<Long, Lamp> m = want.computeIfAbsent(at.getWorld(), w -> new HashMap<>());
            if (m.size() < 90) m.put(at.getBlockKey(), new Lamp(at.getLocation(), bright(b.t.opt("torch"))));
        }
        show(want, fresh && now % 63 < 3);
    }

    /** New lights first, then the old ones out: no flicker in between. */
    private void show(Map<World, Map<Long, Lamp>> want, boolean again) {
        Set<World> ws = new HashSet<>(lit.keySet());
        ws.addAll(want.keySet());
        for (World w : ws) {
            Map<Long, Lamp> old = lit.getOrDefault(w, Map.of()), now = want.getOrDefault(w, Map.of());
            List<Lamp> on = new ArrayList<>(), off = new ArrayList<>();
            for (Map.Entry<Long, Lamp> e : now.entrySet()) if (again || !old.containsKey(e.getKey())) on.add(e.getValue());
            for (Map.Entry<Long, Lamp> e : old.entrySet()) if (!now.containsKey(e.getKey())) off.add(e.getValue());
            if (!on.isEmpty() || !off.isEmpty()) for (Player p : w.getPlayers()) {
                if (Combat.isNpc(p)) continue;
                Map<Position, BlockData> send = new LinkedHashMap<>();
                for (Lamp l : on) if (l.at.distanceSquared(p.getLocation()) < 110 * 110) send.put(Position.block(l.at), light(l.level));
                for (Lamp l : off) if (l.at.distanceSquared(p.getLocation()) < 200 * 200 && w.isChunkLoaded(l.at.getBlockX() >> 4, l.at.getBlockZ() >> 4)) send.put(Position.block(l.at), l.at.getBlock().getBlockData());
                if (!send.isEmpty()) p.sendMultiBlockChange(send);
            }
            if (now.isEmpty()) lit.remove(w); else lit.put(w, now);
        }
    }

    private static final Map<Integer, BlockData> LIGHT = new HashMap<>();
    private static BlockData light(int level) { return LIGHT.computeIfAbsent(level, k -> { Light l = (Light) Material.LIGHT.createBlockData(); l.setLevel(k); return l; }); }

    void stopAll() {
        if (task != null) task.cancel();
        show(Map.of(), false);
        for (Bearer b : new ArrayList<>(bearers.values())) lower(b.t);
        bearers.clear();
    }

    // ------------------------------------------------------------------ /npcx army torches
    static final String USAGE = "/npcx army torches on|off|torch|soul|lantern|soul_lantern|redstone|candle [share=50%] [team=..|army=..|all]";

    void command(CommandSender s, String[] a, ArmyCommand army) {
        String v = a.length > 2 && !a[2].contains("=") && !List.of("all", "selected").contains(a[2].toLowerCase(Locale.ROOT)) ? a[2].toLowerCase(Locale.ROOT) : "on";
        Map<String, String> opt = ArmyCommand.options(a, 2);
        boolean off = List.of("off", "none", "no", "stop").contains(v);
        if (v.equals("on") || v.equals("yes")) v = "torch";
        if (v.endsWith("_torch")) v = v.substring(0, v.length() - 6);
        if (!off && !KINDS.contains(v)) { LifeCommand.err(s, USAGE); return; }
        List<LifeTrait> ts = army.orLed(s, a, opt);
        if (ts.isEmpty()) { LifeCommand.err(s, "Nobody there (select soldiers, or add team=<name> / army=<name> / all)."); return; }
        double share;
        try { share = Math.max(0, Math.min(1, Double.parseDouble(opt.getOrDefault("share", "100").replace("%", "")) / 100)); } catch (NumberFormatException ex) { LifeCommand.err(s, "share= must be a percentage."); return; }
        List<LifeTrait> some = new ArrayList<>(ts);
        java.util.Collections.shuffle(some, rng);
        int n = off ? some.size() : (int) Math.ceil(some.size() * share), k = 0;
        for (LifeTrait t : some) {
            lower(t);
            t.setOpt("torch", !off && k < n ? v : null);
            if (t.opt("torch") != null) k++; else bearers.remove(t.getNPC().getId());
        }
        LifeCommand.say(s, off ? "Torches out." : "<white>" + k + "</white> of them carry " + (v.contains("lantern") ? "lanterns" : v.equals("candle") ? "candles" : "torches") + " now. The light goes with them (in the dark). In a fight they put them away. <gray>/npcx army torches off</gray>");
    }
}
