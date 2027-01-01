package dev.npclife;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.DyedItemColor;
import net.citizensnpcs.api.npc.NPC;
import net.citizensnpcs.api.trait.trait.Equipment;
import net.citizensnpcs.trait.ScoreboardTrait;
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
        Props.leftovers(t, p);
        size(t, p);
        BossManager.dress(t, p);
        uniform(t, p);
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

    private static final java.util.Set<Integer> resized = new java.util.HashSet<>();
    private static void size(LifeTrait t, Player p) {
        boolean own = t.opt("size") != null;
        if (!own && !resized.remove(t.getNPC().getId())) return;                     // whatever size he has, it's not from here
        if (own) resized.add(t.getNPC().getId());
        AttributeInstance a = p.getAttribute(Attribute.SCALE);
        if (a != null && Math.abs(a.getBaseValue() - scale(t)) > 1e-3) a.setBaseValue(scale(t));
        t.brain().combat().longArms = 1 + Math.max(0, scale(t) - 1) * 0.43;            // from his height it's a long way down to them
    }

    // ------------------------------------------------------------------ uniforms and banners
    private static final String[] SLOTS = {"BOOTS", "LEGGINGS", "CHESTPLATE", "HELMET"};

    /**
     * What he wears is swapped for dyed leather that protects exactly like the real piece (same armour points, toughness, enchantments and
     * durability). The real piece is kept inside it, and comes back when the uniform goes, or when he drops it.
     */
    private static void uniform(LifeTrait t, Player p) {
        String v = t.opt("uniform");
        Paint c = paint(t, v == null ? null : v.split(",")[0]);
        List<String> which = v == null || !v.contains(",") ? List.of("CHESTPLATE", "LEGGINGS", "BOOTS", "HELMET") : List.of(v.substring(v.indexOf(',') + 1).toUpperCase(Locale.ROOT).split(","));
        Paint flag = paint(t, t.opt("banner"));
        PlayerInventory inv = p.getInventory();
        ItemStack[] worn = inv.getArmorContents();
        boolean change = false;
        for (int i = 0; i < 4; i++) {
            ItemStack it = worn[i], real = clean(it), want;
            if (i == 3 && flag != null) want = carry(real, flag);
            else if (Gear.isAir(real) || real.getType() == Material.ELYTRA || !armour(real)) want = real;
            else want = c != null && which.contains(SLOTS[i]) ? dye(real, SLOTS[i], c) : real;
            if (want == null ? !Gear.isAir(it) : !want.equals(it)) { worn[i] = want; change = true; KitManager.slot(t.getNPC().getOrAddTrait(Equipment.class), SLOTS[i], want); }
        }
        if (change) inv.setArmorContents(worn);
        for (int i = 0; i < 36; i++) {                                               // an elytra soldier's chestplate is in his bag while he flies
            ItemStack it = inv.getItem(i);
            if (Gear.isAir(it) || !it.getType().name().endsWith("_CHESTPLATE")) continue;
            ItemStack real = clean(it), want = c != null && which.contains("CHESTPLATE") ? dye(real, "CHESTPLATE", c) : real;
            if (!want.equals(it)) inv.setItem(i, want);
        }
    }

    private static boolean armour(ItemStack it) { String n = it.getType().name(); return n.endsWith("_HELMET") || n.endsWith("_CHESTPLATE") || n.endsWith("_LEGGINGS") || n.endsWith("_BOOTS"); }

    private static ItemStack dye(ItemStack real, String slot, Paint c) {
        ItemStack out = real.withType(Material.valueOf("LEATHER_" + slot));
        out.resetData(DataComponentTypes.EQUIPPABLE);
        out.resetData(DataComponentTypes.ITEM_MODEL);
        protect(real, out);
        Integer max = real.getData(DataComponentTypes.MAX_DAMAGE);
        if (max != null) out.setData(DataComponentTypes.MAX_DAMAGE, max);
        out.setData(DataComponentTypes.DYED_COLOR, DyedItemColor.dyedItemColor(c.color));
        return remember(real, out);
    }

    /** A flag on his head, the way the captain of a raid carries it. Under it he's protected as if he wore his helmet. */
    private static ItemStack carry(ItemStack real, Paint c) {
        ItemStack out = new ItemStack(Material.valueOf(c.dye.name() + "_BANNER"));
        if (!Gear.isAir(real)) {
            protect(real, out);
            out.addUnsafeEnchantments(real.getEnchantments());
            out.setData(DataComponentTypes.ENCHANTMENT_GLINT_OVERRIDE, false);
        }
        return remember(real, out);
    }

    private static void protect(ItemStack real, ItemStack out) { var m = real.getData(DataComponentTypes.ATTRIBUTE_MODIFIERS); if (m != null) out.setData(DataComponentTypes.ATTRIBUTE_MODIFIERS, m); }

    private static ItemStack remember(ItemStack real, ItemStack out) {
        var m = out.getItemMeta();
        m.getPersistentDataContainer().set(key("worn"), PersistentDataType.BYTE_ARRAY, Gear.isAir(real) ? new byte[0] : real.serializeAsBytes());
        out.setItemMeta(m);
        return out;
    }

    /** The real thing under a uniform or a banner (anything else comes back as it is). Null = there was nothing on his head. */
    static ItemStack clean(ItemStack it) {
        if (Gear.isAir(it) || !it.hasItemMeta()) return it;
        byte[] b = it.getItemMeta().getPersistentDataContainer().get(key("worn"), PersistentDataType.BYTE_ARRAY);
        if (b == null) return it;
        if (b.length == 0) return null;
        ItemStack real = ItemStack.deserializeBytes(b);
        Integer hurt = it.getData(DataComponentTypes.DAMAGE);
        if (hurt != null && it.hasData(DataComponentTypes.MAX_DAMAGE) && real.hasData(DataComponentTypes.MAX_DAMAGE)) { if (hurt > 0) real.setData(DataComponentTypes.DAMAGE, hurt); else real.resetData(DataComponentTypes.DAMAGE); }
        return real;
    }

    static ItemStack[] clean(ItemStack[] its) { for (int i = 0; i < its.length; i++) its[i] = clean(its[i]); return its; }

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
