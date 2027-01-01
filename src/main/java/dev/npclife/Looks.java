package dev.npclife;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.DyedItemColor;
import io.papermc.paper.datacomponent.item.Equippable;
import net.citizensnpcs.api.npc.NPC;
import net.citizensnpcs.api.trait.trait.Equipment;
import net.citizensnpcs.trait.ScoreboardTrait;
import net.kyori.adventure.key.Key;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.scoreboard.Criteria;
import org.bukkit.scoreboard.DisplaySlot;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Scoreboard;

import java.util.List;
import java.util.Locale;

/**
 * How soldiers look: glowing in their team's colour, name tags, hearts under the name, giants and dwarfs, uniforms (their armour
 * dyed in a colour - it protects exactly like before), a banner over the head. All of it the normal game can show.
 */
final class Looks {
    private static NamespacedKey key(String k) { return new NamespacedKey(NPCLifePlugin.get(), k); }

    /** "team", a colour name -> that colour. Null = there's no such colour. */
    static Paint paint(LifeTrait t, String v) {
        if (v == null) return null;
        return v.equals("team") || v.equals("on") ? NPCLifePlugin.get().teams().paint(t.team() != null ? t.team() : t.armyName()) : Paint.of(v);
    }

    /** Everything it's supposed to look like (after it got a kit, or a new body). */
    static void dress(LifeTrait t) {
        NPC n = t.getNPC();
        if (!n.isSpawned() || !(n.getEntity() instanceof Player p)) return;
        size(t, p);
        BossManager.dress(t, p);
        uniform(t, p);
        banner(t, p);
    }

    // ------------------------------------------------------------------ glow, name tags
    static void glow(LifeTrait t, String v) {
        boolean on = v != null && !v.equals("off");
        t.setOpt("glow", on ? v : null);
        MetaUtil.set(t.getNPC(), "GLOWING", on);
        Paint c = on ? paint(t, v) : null;
        try { t.getNPC().getOrAddTrait(ScoreboardTrait.class).setColor(c == null ? ChatColor.WHITE : ChatColor.valueOf(c.text.toString().toUpperCase(Locale.ROOT))); }
        catch (RuntimeException | LinkageError ex) { /* then it glows white */ }
    }

    /** on, off or hover (only when you look right at them). */
    static void tag(LifeTrait t, String v) { MetaUtil.set(t.getNPC(), "NAMEPLATE_VISIBLE", v.equals("hover") ? "hover" : (Object) v.equals("on")); }

    private static final java.util.Map<Integer, Object> hidden = new java.util.HashMap<>();
    /** For as long as he hides: no name over his head; afterwards it's as it was. */
    static void hideTag(LifeTrait t, boolean on) {
        int id = t.getNPC().getId();
        if (on) { if (!hidden.containsKey(id)) { hidden.put(id, MetaUtil.get(t.getNPC(), "NAMEPLATE_VISIBLE", true)); MetaUtil.set(t.getNPC(), "NAMEPLATE_VISIBLE", false); } }
        else if (hidden.containsKey(id)) MetaUtil.set(t.getNPC(), "NAMEPLATE_VISIBLE", hidden.remove(id));
    }

    // ------------------------------------------------------------------ size
    static double scale(LifeTrait t) { String s = t.opt("size"); if (s == null) return 1; try { return Math.max(0.2, Math.min(8, Double.parseDouble(s))); } catch (NumberFormatException ex) { return 1; } }

    private static void size(LifeTrait t, Player p) {
        AttributeInstance a = p.getAttribute(Attribute.SCALE);
        if (a != null && Math.abs(a.getBaseValue() - scale(t)) > 1e-3) a.setBaseValue(scale(t));
        t.brain().combat().longArms = Math.max(1, scale(t));
    }

    // ------------------------------------------------------------------ uniforms
    private static final String[] SLOTS = {"BOOTS", "LEGGINGS", "CHESTPLATE", "HELMET"};

    /** The armour it wears gets the look of dyed leather. Its protection, enchantments and everything else stay as they are. */
    private static void uniform(LifeTrait t, Player p) {
        String v = t.opt("uniform");
        Paint c = paint(t, v == null ? null : v.split(",")[0]);
        List<String> which = v == null || !v.contains(",") ? List.of("CHESTPLATE", "LEGGINGS", "BOOTS", "HELMET") : List.of(v.substring(v.indexOf(',') + 1).toUpperCase(Locale.ROOT).split(","));
        PlayerInventory inv = p.getInventory();
        ItemStack[] worn = inv.getArmorContents();
        boolean change = false;
        for (int i = 0; i < 4; i++) {
            ItemStack it = worn[i];
            if (Gear.isAir(it) || it.getType() == Material.ELYTRA || !armour(it)) continue;
            ItemStack was = it.clone();
            clean(it);
            if (c != null && which.contains(SLOTS[i])) dye(it, c);
            if (!it.equals(was)) { worn[i] = it; change = true; KitManager.slot(t.getNPC().getOrAddTrait(Equipment.class), SLOTS[i], it); }
        }
        if (change) inv.setArmorContents(worn);
        for (int i = 0; i < 36; i++) {                                               // an elytra soldier's chestplate is in his bag while he flies
            ItemStack it = inv.getItem(i);
            if (Gear.isAir(it) || !it.getType().name().endsWith("_CHESTPLATE")) continue;
            ItemStack was = it.clone();
            clean(it);
            if (c != null && which.contains("CHESTPLATE")) dye(it, c);
            if (!it.equals(was)) inv.setItem(i, it);
        }
    }

    private static boolean armour(ItemStack it) { String n = it.getType().name(); return n.endsWith("_HELMET") || n.endsWith("_CHESTPLATE") || n.endsWith("_LEGGINGS") || n.endsWith("_BOOTS"); }

    private static void dye(ItemStack it, Paint c) {
        Equippable e = it.getData(DataComponentTypes.EQUIPPABLE);
        if (e == null) return;
        DyedItemColor own = it.getData(DataComponentTypes.DYED_COLOR);
        it.setData(DataComponentTypes.EQUIPPABLE, e.toBuilder().assetId(Key.key("minecraft:leather")).build());
        it.setData(DataComponentTypes.DYED_COLOR, DyedItemColor.dyedItemColor(c.color));
        var m = it.getItemMeta();
        m.getPersistentDataContainer().set(key("uniform"), PersistentDataType.INTEGER, own == null ? -1 : own.color().asRGB());
        it.setItemMeta(m);
    }

    /** Takes uniform and banner off an item again (also before it's dropped, so nobody picks up a strange helmet). */
    static void clean(ItemStack it) {
        if (Gear.isAir(it) || !it.hasItemMeta()) return;
        var m = it.getItemMeta();
        Integer own = m.getPersistentDataContainer().get(key("uniform"), PersistentDataType.INTEGER);
        boolean flag = m.getPersistentDataContainer().has(key("banner"), PersistentDataType.BYTE);
        if (own == null && !flag) return;
        m.getPersistentDataContainer().remove(key("uniform"));
        m.getPersistentDataContainer().remove(key("banner"));
        it.setItemMeta(m);
        it.resetData(DataComponentTypes.EQUIPPABLE);
        if (own != null) { if (own == -1) it.resetData(DataComponentTypes.DYED_COLOR); else it.setData(DataComponentTypes.DYED_COLOR, DyedItemColor.dyedItemColor(org.bukkit.Color.fromRGB(own))); }
        if (flag) it.resetData(DataComponentTypes.ITEM_MODEL);
    }

    // ------------------------------------------------------------------ banners
    /** The helmet stays on, it only looks like a banner over his head - the way a raid captain carries his. */
    private static void banner(LifeTrait t, Player p) {
        Paint c = paint(t, t.opt("banner"));
        ItemStack h = p.getInventory().getHelmet();
        if (c == null) return;                                                       // (uniform() has just taken it off)
        boolean bare = Gear.isAir(h);
        if (bare) h = new ItemStack(Material.LEATHER_HELMET);                        // nothing on his head: a cap to carry it
        if (!armour(h)) return;
        clean(h);
        Equippable e = h.getData(DataComponentTypes.EQUIPPABLE);
        if (e == null) return;
        h.setData(DataComponentTypes.EQUIPPABLE, e.toBuilder().assetId(null).build());
        h.setData(DataComponentTypes.ITEM_MODEL, Key.key("minecraft:" + c.dye.name().toLowerCase(Locale.ROOT) + "_banner"));
        var m = h.getItemMeta();
        m.getPersistentDataContainer().set(key("banner"), PersistentDataType.BYTE, (byte) 1);
        h.setItemMeta(m);
        p.getInventory().setHelmet(h);
        KitManager.slot(t.getNPC().getOrAddTrait(Equipment.class), "HELMET", h);
    }

    static void unbanner(LifeTrait t) {
        t.setOpt("banner", null);
        if (!t.getNPC().isSpawned() || !(t.getNPC().getEntity() instanceof Player p)) return;
        ItemStack h = p.getInventory().getHelmet();
        if (Gear.isAir(h)) return;
        boolean cap = h.getType() == Material.LEATHER_HELMET && h.hasItemMeta() && h.getItemMeta().getPersistentDataContainer().has(key("banner"), PersistentDataType.BYTE) && (t.kit() == null || NPCLifePlugin.get().kits().get(t.kit()) == null || Gear.isAir(NPCLifePlugin.get().kits().get(t.kit()).armor[3]));
        if (cap) h = null; else clean(h);
        p.getInventory().setHelmet(h);
        KitManager.slot(t.getNPC().getOrAddTrait(Equipment.class), "HELMET", h);
        dress(t);
    }

    // ------------------------------------------------------------------ hearts under the name
    private static final String OBJ = "npclife_hearts";
    private static BukkitTask hearts;

    static boolean heartsOn() { return hearts != null; }

    /** False = something else uses that place under the names already. */
    static boolean hearts(boolean on) {
        Scoreboard b = Bukkit.getScoreboardManager().getMainScoreboard();
        Objective o = b.getObjective(OBJ);
        if (!on) {
            if (hearts != null) { hearts.cancel(); hearts = null; }
            if (o != null) o.unregister();
            return true;
        }
        Objective there = b.getObjective(DisplaySlot.BELOW_NAME);
        if (there != null && !there.getName().equals(OBJ)) return false;
        if (o == null) o = b.registerNewObjective(OBJ, Criteria.DUMMY, net.kyori.adventure.text.Component.text("❤", net.kyori.adventure.text.format.NamedTextColor.RED));
        o.setDisplaySlot(DisplaySlot.BELOW_NAME);
        if (hearts == null) hearts = Bukkit.getScheduler().runTaskTimer(NPCLifePlugin.get(), Looks::count, 1L, 5L);
        return true;
    }

    private static void count() {
        Objective o = Bukkit.getScoreboardManager().getMainScoreboard().getObjective(OBJ);
        if (o == null) { if (hearts != null) hearts.cancel(); hearts = null; return; }
        for (LifeTrait t : NPCLifePlugin.get().brains().all()) if (t.getNPC().isSpawned() && t.getNPC().getEntity() instanceof Player p) put(o, p);
        for (Player p : Bukkit.getOnlinePlayers()) put(o, p);
    }

    private static void put(Objective o, Player p) {
        int hp = (int) Math.ceil(p.getHealth() + p.getAbsorptionAmount());
        var s = o.getScore(p.getName());
        if (!s.isScoreSet() || s.getScore() != hp) s.setScore(hp);
    }
}
