package dev.npclife;

import net.citizensnpcs.api.npc.NPC;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.SoundCategory;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.FireworkMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

import java.util.HashMap;
import java.util.Map;

/** The elytra and rockets of elytra soldiers: handing them out, and swapping elytra and chestplate. */
final class ElytraGear {
    private static NamespacedKey key() { return new NamespacedKey(NPCLifePlugin.get(), "given"); }

    private static ItemStack mark(ItemStack it, java.util.function.Consumer<ItemMeta> more) {
        ItemMeta m = it.getItemMeta();
        m.getPersistentDataContainer().set(key(), PersistentDataType.BYTE, (byte) 1);
        more.accept(m);
        it.setItemMeta(m);
        return it;
    }

    private static boolean given(ItemStack it) {
        return !Gear.isAir(it) && it.hasItemMeta() && it.getItemMeta().getPersistentDataContainer().has(key(), PersistentDataType.BYTE);
    }

    static ItemStack rockets(int n) {
        return mark(new ItemStack(Material.FIREWORK_ROCKET, n), m -> { if (m instanceof FireworkMeta f) f.setPower(2); });   // no stars: no blast, no damage
    }

    private static boolean chestplate(ItemStack it) { return !Gear.isAir(it) && it.getType().name().endsWith("_CHESTPLATE"); }
    static boolean wearing(Player p) { ItemStack c = p.getInventory().getChestplate(); return !Gear.isAir(c) && c.getType() == Material.ELYTRA; }

    /** Unbreaking III, Mending and Curse of Vanishing (it's gone when the soldier dies, so nobody loots a pile of elytras). True if something was missing. */
    private static boolean enchant(ItemStack it) {
        if (Gear.isAir(it) || it.getType() != Material.ELYTRA) return false;
        if (it.getEnchantmentLevel(Enchantment.UNBREAKING) >= 3 && it.containsEnchantment(Enchantment.MENDING) && it.containsEnchantment(Enchantment.VANISHING_CURSE)) return false;
        ItemMeta m = it.getItemMeta();
        if (m.getEnchantLevel(Enchantment.UNBREAKING) < 3) m.addEnchant(Enchantment.UNBREAKING, 3, true);
        if (!m.hasEnchant(Enchantment.MENDING)) m.addEnchant(Enchantment.MENDING, 1, true);
        if (!m.hasEnchant(Enchantment.VANISHING_CURSE)) m.addEnchant(Enchantment.VANISHING_CURSE, 1, true);
        it.setItemMeta(m);
        return true;
    }

    /** Makes sure an elytra soldier has an elytra and rockets. Never throws away a one-of-a-kind item to make room. */
    static void ensure(Player p) {
        PlayerInventory inv = p.getInventory();
        if (!wearing(p) && Gear.findSlot(inv, Material.ELYTRA) < 0) {
            ItemStack e = mark(new ItemStack(Material.ELYTRA), m -> { });
            enchant(e);
            put(p, e, false);
        }
        for (int i = 0; i < 36; i++) { ItemStack it = inv.getItem(i); if (enchant(it)) inv.setItem(i, it); }   // also one that came with its kit
        ItemStack worn = inv.getChestplate();
        if (enchant(worn)) {
            inv.setChestplate(worn);
            NPC n = net.citizensnpcs.api.CitizensAPI.getNPCRegistry().getNPC(p);
            if (n != null) KitManager.slot(n.getOrAddTrait(net.citizensnpcs.api.trait.trait.Equipment.class), "CHESTPLATE", worn);
        }
        if (Gear.count(inv, Material.FIREWORK_ROCKET) >= 8) return;
        int s = Gear.findSlot(inv, Material.FIREWORK_ROCKET);
        if (s < 0) { put(p, rockets(64), true); return; }
        ItemStack left = inv.getItem(s);                                          // tops up the stack it has, so nothing else has to make room
        left.setAmount(64);
        inv.setItem(s, left);
    }

    /** Tops up rockets (unless elytra.endless-rockets is off: then they only have what they were spawned with). */
    static void refill(Player p) { if (NPCLifePlugin.get().getConfig().getBoolean("elytra.endless-rockets", true)) ensure(p); }

    private static void put(Player p, ItemStack it, boolean hotbar) {
        PlayerInventory inv = p.getInventory();
        if (it.getType() == Material.ELYTRA && Gear.isAir(inv.getChestplate())) { setChest(p, it); return; }   // nothing on the chest: just wears it
        int s = -1;
        if (hotbar) for (int i = 8; i >= 1 && s < 0; i--) if (Gear.isAir(inv.getItem(i))) s = i;
        for (int i = 35; i >= 9 && s < 0; i--) if (Gear.isAir(inv.getItem(i))) s = i;
        for (int i = 8; i >= 1 && s < 0; i--) if (Gear.isAir(inv.getItem(i))) s = i;
        if (s < 0) {                                                             // full: replace one stack of whatever it carries most stacks of
            Map<Material, Integer> n = new HashMap<>();
            for (int i = 9; i < 36; i++) n.merge(inv.getItem(i).getType(), 1, Integer::sum);
            int most = 0;
            for (int i = 35; i >= 9; i--) { Material m = inv.getItem(i).getType(); if (m == Material.ELYTRA || m == Material.FIREWORK_ROCKET || chestplate(inv.getItem(i))) continue; if (n.get(m) > most) { most = n.get(m); s = i; } }
            if (s < 0) return;
        }
        inv.setItem(s, it);
    }

    /** No longer an elytra soldier: chestplate back on, and the elytra and rockets it was handed go. */
    static void takeBack(Player p) {
        wearChestplate(p);
        PlayerInventory inv = p.getInventory();
        if (given(inv.getChestplate())) setChest(p, null);
        for (int i = 0; i < 36; i++) if (given(inv.getItem(i))) inv.setItem(i, null);
    }

    /** Elytra on; the chestplate goes where the elytra was. False if it has none. */
    static boolean wearElytra(Player p) {
        if (wearing(p)) return true;
        PlayerInventory inv = p.getInventory();
        int s = Gear.findSlot(inv, Material.ELYTRA);
        if (s < 0) return false;
        ItemStack ely = inv.getItem(s).clone(), old = inv.getChestplate();
        if (ely.getItemMeta() instanceof Damageable d && d.hasDamage()) { d.setDamage(0); ely.setItemMeta(d); }   // always flight-worthy
        old = old == null ? null : old.clone();
        inv.setItem(s, old);
        setChest(p, ely);
        return true;
    }

    /** The elytra it's wearing never wears out in the air. */
    static void repair(Player p) {
        ItemStack e = p.getInventory().getChestplate();
        if (Gear.isAir(e) || e.getType() != Material.ELYTRA || !(e.getItemMeta() instanceof Damageable d) || d.getDamage() < 40) return;
        d.setDamage(0);
        e.setItemMeta(d);
        p.getInventory().setChestplate(e);
    }

    /** The best chestplate it carries on; the elytra goes where that was. */
    static boolean wearChestplate(Player p) {
        PlayerInventory inv = p.getInventory();
        if (!wearing(p)) return true;
        int best = -1;
        double bestV = -1;
        for (int i = 0; i < 36; i++) {
            ItemStack it = inv.getItem(i);
            if (!chestplate(it)) continue;
            double v = switch (it.getType()) { case NETHERITE_CHESTPLATE -> 6; case DIAMOND_CHESTPLATE -> 5; case IRON_CHESTPLATE -> 4; case CHAINMAIL_CHESTPLATE -> 3; case GOLDEN_CHESTPLATE -> 2; default -> 1; }
                    + it.getEnchantments().size() * 0.05;
            if (v > bestV) { bestV = v; best = i; }
        }
        if (best < 0) return false;
        ItemStack plate = inv.getItem(best).clone(), ely = inv.getChestplate().clone();
        inv.setItem(best, ely);
        setChest(p, plate);
        return true;
    }

    private static void setChest(Player p, ItemStack it) {
        p.getInventory().setChestplate(it);
        NPC n = net.citizensnpcs.api.CitizensAPI.getNPCRegistry().getNPC(p);
        if (n != null) KitManager.slot(n.getOrAddTrait(net.citizensnpcs.api.trait.trait.Equipment.class), "CHESTPLATE", it);   // or Citizens puts the old one back
        if (it == null) return;
        String m = it.getType().name();
        String snd = m.equals("ELYTRA") ? "elytra" : m.startsWith("NETHERITE") ? "netherite" : m.startsWith("DIAMOND") ? "diamond" : m.startsWith("IRON") ? "iron"
                : m.startsWith("GOLDEN") ? "gold" : m.startsWith("CHAINMAIL") ? "chain" : "leather";
        p.getWorld().playSound(p.getLocation(), "item.armor.equip_" + snd, SoundCategory.PLAYERS, 1f, 1f);
    }
}
