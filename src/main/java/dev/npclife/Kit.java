package dev.npclife;

import org.bukkit.inventory.ItemStack;

/** A saved loadout: 36 storage slots (hotbar first), 4 armor pieces (boots, leggings, chestplate, helmet), offhand. */
final class Kit {
    final ItemStack[] storage = new ItemStack[36];
    final ItemStack[] armor = new ItemStack[4];
    ItemStack offhand;
    String armorMix;              // e.g. "iron:1-2,netherite:0-1": that many random armor pieces become that material each time it's put on
}
