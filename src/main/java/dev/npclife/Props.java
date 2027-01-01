package dev.npclife;

import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Something a soldier only holds for a scene: a bow for a volley, a salute, a flag. What he really had in that hand comes back
 * afterwards - also if he dies in the meantime, or the server stops.
 */
final class Props {
    private record Real(LifeTrait who, int slot, ItemStack item) { }
    private static final Map<Integer, Real> hands = new HashMap<>();
    private static NamespacedKey key() { return new NamespacedKey(NPCLifePlugin.get(), "prop"); }

    static boolean is(ItemStack it) { return !Gear.isAir(it) && it.hasItemMeta() && it.getItemMeta().getPersistentDataContainer().has(key(), PersistentDataType.BYTE); }
    static void mark(ItemStack it) { var m = it.getItemMeta(); m.getPersistentDataContainer().set(key(), PersistentDataType.BYTE, (byte) 1); it.setItemMeta(m); }
    static boolean has(LifeTrait t) { return hands.containsKey(t.getNPC().getId()); }

    /** What he really holds right now. */
    static ItemStack real(LifeTrait t) {
        Real r = hands.get(t.getNPC().getId());
        return r != null ? r.item : t.getNPC().isSpawned() && t.getNPC().getEntity() instanceof Player p ? p.getInventory().getItemInMainHand() : null;
    }

    static boolean give(LifeTrait t, ItemStack it) {
        if (!t.getNPC().isSpawned() || !(t.getNPC().getEntity() instanceof Player p)) return false;
        PlayerInventory inv = p.getInventory();
        int id = t.getNPC().getId(), slot = inv.getHeldItemSlot();
        Real had = hands.get(id);
        if (had != null && (had.slot != slot || !is(inv.getItem(slot)))) { take(t); had = null; slot = inv.getHeldItemSlot(); }
        if (had == null) { ItemStack now = inv.getItem(slot); hands.put(id, new Real(t, slot, Gear.isAir(now) ? null : now.clone())); }
        mark(it);
        inv.setItem(slot, it);
        return true;
    }

    static void take(LifeTrait t) {
        Real r = hands.remove(t.getNPC().getId());
        if (r == null || !t.getNPC().isSpawned() || !(t.getNPC().getEntity() instanceof Player p)) return;
        if (p.isHandRaised()) p.clearActiveItem();
        if (is(p.getInventory().getItem(r.slot))) p.getInventory().setItem(r.slot, r.item);   // (he may have got a whole new kit in between)
    }

    /** He was killed with it in his hand: he drops what he really had. */
    static void died(LifeTrait t, List<ItemStack> drops) {
        Real r = hands.remove(t.getNPC().getId());
        boolean prop = drops.removeIf(Props::is);
        if (r != null && prop && r.item != null) drops.add(r.item);
    }

    /** After a crash he may still have something in his hands that was only for a scene: what his kit has there comes back. */
    static void leftovers(LifeTrait t, Player p) {
        Kit k = t.kit() == null ? null : NPCLifePlugin.get().kits().get(t.kit());
        PlayerInventory inv = p.getInventory();
        if (!has(t)) for (int i = 0; i < 36; i++) if (is(inv.getItem(i))) inv.setItem(i, k == null || k.storage[i] == null ? null : k.storage[i].clone());
        if (is(inv.getItemInOffHand()) && !NPCLifePlugin.get().torches().up(t)) inv.setItemInOffHand(k == null || k.offhand == null ? new ItemStack(org.bukkit.Material.AIR) : k.offhand.clone());
    }

    static void takeAll() { for (Real r : new ArrayList<>(hands.values())) take(r.who); hands.clear(); }
}
