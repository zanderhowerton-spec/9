package dev.npclife;

import net.citizensnpcs.api.npc.NPC;
import net.citizensnpcs.api.trait.trait.Equipment;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;

/** Kits are saved from a player's inventory into plugins/NPCLife/kits.yml and applied to NPCs. */
final class KitManager {
    private final NPCLifePlugin plugin;
    private final Map<String, Kit> kits = new TreeMap<>();
    private final Random rng = new Random();

    KitManager(NPCLifePlugin plugin) { this.plugin = plugin; }

    private File file() { return new File(plugin.getDataFolder(), "kits.yml"); }

    void load() {
        kits.clear();
        if (!file().exists()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file());
        for (String name : y.getKeys(false)) {
            ConfigurationSection s = y.getConfigurationSection(name);
            if (s == null) continue;
            Kit k = new Kit();
            fill(k.storage, s.getList("storage"));
            fill(k.armor, s.getList("armor"));
            k.offhand = s.getItemStack("offhand");
            k.armorMix = s.getString("armormix", null);
            kits.put(name.toLowerCase(Locale.ROOT), k);
        }
    }

    private static void fill(ItemStack[] target, List<?> src) {
        if (src == null) return;
        for (int i = 0; i < target.length && i < src.size(); i++) target[i] = src.get(i) instanceof ItemStack it ? it : null;
    }

    private void save() {
        YamlConfiguration y = new YamlConfiguration();
        for (Map.Entry<String, Kit> en : kits.entrySet()) {
            Kit k = en.getValue();
            y.set(en.getKey() + ".storage", Arrays.asList(k.storage));
            y.set(en.getKey() + ".armor", Arrays.asList(k.armor));
            y.set(en.getKey() + ".offhand", k.offhand);
            y.set(en.getKey() + ".armormix", k.armorMix);
        }
        try { plugin.getDataFolder().mkdirs(); y.save(file()); }
        catch (IOException ex) { plugin.getLogger().warning("Could not save kits: " + ex); }
    }

    Kit saveFrom(Player p, String name) {
        PlayerInventory inv = p.getInventory();
        Kit k = new Kit();
        ItemStack[] st = inv.getStorageContents();
        for (int i = 0; i < 36 && i < st.length; i++) k.storage[i] = st[i] == null ? null : st[i].clone();
        ItemStack[] ar = inv.getArmorContents();
        for (int i = 0; i < 4 && i < ar.length; i++) k.armor[i] = ar[i] == null ? null : ar[i].clone();
        ItemStack off = inv.getItemInOffHand();
        k.offhand = off == null ? null : off.clone();
        Kit old = kits.get(name.toLowerCase(Locale.ROOT));
        if (old != null) k.armorMix = old.armorMix;                             // re-saving a kit keeps its armor mix
        kits.put(name.toLowerCase(Locale.ROOT), k);
        save();
        return k;
    }

    Kit get(String name) { return name == null ? null : kits.get(name.toLowerCase(Locale.ROOT)); }
    Set<String> names() { return kits.keySet(); }
    boolean delete(String name) { boolean r = kits.remove(name.toLowerCase(Locale.ROOT)) != null; if (r) save(); return r; }

    /** "knight" -> knight;  "knight:60,archer:40" -> weighted random pick. Returns null if no valid kit. */
    String pick(String spec) {
        if (spec == null || spec.isBlank()) return null;
        String[] parts = spec.split(",");
        String[] names = new String[parts.length];
        double[] w = new double[parts.length];
        double sum = 0;
        int n = 0;
        for (String part : parts) {
            String[] kv = part.split(":");
            String name = kv[0].trim().toLowerCase(Locale.ROOT);
            if (!kits.containsKey(name)) continue;
            double weight = 1;
            if (kv.length > 1) { try { weight = Double.parseDouble(kv[1].replace("%", "").trim()); } catch (NumberFormatException ex) { weight = 1; } }
            names[n] = name; w[n] = Math.max(0, weight); sum += w[n]; n++;
        }
        if (n == 0) return null;
        if (sum <= 0) return names[rng.nextInt(n)];
        double r = rng.nextDouble() * sum;
        for (int i = 0; i < n; i++) { r -= w[i]; if (r <= 0) return names[i]; }
        return names[n - 1];
    }

    void setArmorMix(String name, String spec) { Kit k = get(name); if (k != null) { k.armorMix = spec; save(); } }

    /** Checks an armor mix like "iron:1-2,netherite:0-1". Returns an error message, or null if it's fine. */
    static String checkMix(String spec) {
        int most = 0;
        for (String part : spec.split(",")) {
            String[] kv = part.trim().split(":");
            if (kv.length != 2 || tierOf(kv[0]) == null) return "'" + part.trim() + "' - use <material>:<count> or <material>:<min>-<max> (leather, chainmail, iron, golden, diamond, netherite)";
            int[] r = range(kv[1]);
            if (r == null) return "'" + kv[1] + "' isn't a count like 1 or 1-2";
            most += r[1];
        }
        return most > 4 ? "that's more than 4 pieces in total at most" : null;
    }

    private static String tierOf(String t) {
        return switch (t.trim().toLowerCase(Locale.ROOT)) {
            case "leather" -> "LEATHER";
            case "chain", "chainmail" -> "CHAINMAIL";
            case "iron" -> "IRON";
            case "gold", "golden" -> "GOLDEN";
            case "diamond", "dia" -> "DIAMOND";
            case "netherite", "neth" -> "NETHERITE";
            default -> null;
        };
    }

    private static int[] range(String s) {
        try {
            String[] ab = s.trim().split("-");
            int a = Integer.parseInt(ab[0].trim()), b = ab.length > 1 ? Integer.parseInt(ab[1].trim()) : a;
            if (a < 0 || b < a || b > 4) return null;
            return new int[]{a, b};
        } catch (NumberFormatException ex) { return null; }
    }

    private static final Random MIX = new Random();

    /** The kit's armor, with its armor mix rolled: random pieces swapped to another material, keeping enchantments, trims and names. */
    static ItemStack[] rollArmor(Kit k) {
        ItemStack[] armor = copy(k.armor);
        if (k.armorMix == null || k.armorMix.isBlank()) return armor;
        java.util.List<Integer> free = new java.util.ArrayList<>();
        for (int i = 0; i < 4; i++) if (armor[i] != null && piece(armor[i].getType()) != null) free.add(i);
        java.util.Collections.shuffle(free, MIX);
        for (String part : k.armorMix.split(",")) {
            String[] kv = part.trim().split(":");
            if (kv.length != 2) continue;
            String tier = tierOf(kv[0]);
            int[] r = range(kv[1]);
            if (tier == null || r == null) continue;
            int n = r[0] + MIX.nextInt(r[1] - r[0] + 1);
            for (int j = 0; j < n && !free.isEmpty(); j++) {
                int i = free.remove(free.size() - 1);
                armor[i] = swap(armor[i], tier);
            }
        }
        return armor;
    }

    private static String piece(Material m) {
        String n = m.name();
        for (String suf : new String[]{"_HELMET", "_CHESTPLATE", "_LEGGINGS", "_BOOTS"}) if (n.endsWith(suf)) return suf;
        return null;
    }

    private static ItemStack swap(ItemStack it, String tier) {
        String suf = piece(it.getType());
        Material to = suf == null ? null : Material.matchMaterial(tier + suf);
        if (to == null || to == it.getType()) return it;
        ItemStack out = new ItemStack(to, it.getAmount());
        if (it.hasItemMeta()) {
            org.bukkit.inventory.meta.ItemMeta m = org.bukkit.Bukkit.getItemFactory().asMetaFor(it.getItemMeta(), to);
            if (m instanceof org.bukkit.inventory.meta.Damageable d && d.hasDamage() && to.getMaxDurability() > 0)
                d.setDamage(Math.min(d.getDamage(), to.getMaxDurability() - 1));
            if (m != null) out.setItemMeta(m);
        }
        return out;
    }

    /** Puts the kit into the live NPC inventory and mirrors armor/hands into Citizens' Equipment trait. */
    static void apply(NPC npc, Kit k) {
        if (!npc.isSpawned() || !(npc.getEntity() instanceof Player p)) return;
        PlayerInventory inv = p.getInventory();
        inv.clear();
        ItemStack[] armor = rollArmor(k);
        inv.setStorageContents(copy(k.storage));
        inv.setArmorContents(armor);
        inv.setItemInOffHand(k.offhand == null ? new ItemStack(Material.AIR) : k.offhand.clone());
        inv.setHeldItemSlot(0);
        Equipment eq = npc.getOrAddTrait(Equipment.class);
        slot(eq, "BOOTS", armor[0]);
        slot(eq, "LEGGINGS", armor[1]);
        slot(eq, "CHESTPLATE", armor[2]);
        slot(eq, "HELMET", armor[3]);
        slot(eq, "OFF_HAND", k.offhand);
        slot(eq, "HAND", k.storage[0]);
        if (npc.hasTrait(LifeTrait.class)) {
            LifeTrait t = npc.getOrAddTrait(LifeTrait.class);
            boolean up = t.brain().flight.gliding();
            if (t.flyer() || up) ElytraGear.ensure(p);                           // elytra soldiers always get their elytra + rockets
            if (up) ElytraGear.wearElytra(p);                                    // in the air right now: keeps its wings on
            Looks.dress(t);
        }
    }

    static void slot(Equipment eq, String name, ItemStack it) {
        try { eq.set(Equipment.EquipmentSlot.valueOf(name), it == null ? new ItemStack(Material.AIR) : it.clone()); }
        catch (IllegalArgumentException ex) { /* slot name not present on this Citizens build */ }
    }

    static ItemStack[] copy(ItemStack[] src) {
        ItemStack[] out = new ItemStack[src.length];
        for (int i = 0; i < src.length; i++) out[i] = src[i] == null ? null : src[i].clone();
        return out;
    }
}
