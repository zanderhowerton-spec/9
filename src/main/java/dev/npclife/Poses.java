package dev.npclife;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.Consumable;
import io.papermc.paper.datacomponent.item.consumable.ItemUseAnimation;
import net.citizensnpcs.trait.SitTrait;
import net.citizensnpcs.trait.SleepTrait;
import net.kyori.adventure.key.Key;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.entity.Pose;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Gestures and poses, all drawn by the normal game: an item can carry the arm movement of a spyglass, a horn, a trident ... and look
 * like something else, or like nothing at all. So an empty hand can salute, point, or go up in the air.
 */
final class Poses {
    static final List<String> NAMES = List.of("salute", "point", "raise", "present", "block", "aim", "horn", "sit", "lie", "crawl", "kneel", "none");

    private static final Map<Integer, String> now = new HashMap<>();
    static String of(LifeTrait t) { return now.get(t.getNPC().getId()); }

    static String parse(String s) {
        return switch (s.toLowerCase(Locale.ROOT)) {
            case "salute" -> "salute";
            case "point", "pointing" -> "point";
            case "raise", "hand", "up", "fist", "wave" -> "raise";
            case "present", "weapon", "sword" -> "present";
            case "block", "guard", "parry" -> "block";
            case "aim", "bow" -> "aim";
            case "horn", "blow" -> "horn";
            case "sit", "sitting", "chair" -> "sit";
            case "lie", "lay", "sleep", "lying", "dead" -> "lie";
            case "crawl", "swim", "prone" -> "crawl";
            case "kneel", "sneak", "crouch" -> "kneel";
            case "none", "stop", "off", "stand", "normal", "clear" -> "none";
            default -> null;
        };
    }

    static boolean gesture(String pose) { return List.of("salute", "point", "raise", "present", "block", "aim", "horn").contains(pose); }

    /** An item that only makes the arm do something. like = what it looks like in the hand (null = an empty hand). */
    private static ItemStack arm(ItemUseAnimation move, ItemStack like) {
        ItemStack it = new ItemStack(Material.PAPER);
        it.setData(DataComponentTypes.CONSUMABLE, Consumable.consumable().consumeSeconds(90000f).animation(move).hasConsumeParticles(false).sound(Key.key("minecraft:intentionally_empty")).build());
        if (Gear.isAir(like)) it.unsetData(DataComponentTypes.ITEM_MODEL);             // no model: nothing to see
        else {
            Key model = like.getData(DataComponentTypes.ITEM_MODEL);
            it.setData(DataComponentTypes.ITEM_MODEL, model != null ? model : like.getType().getKey());
            if (!like.getEnchantments().isEmpty()) it.setData(DataComponentTypes.ENCHANTMENT_GLINT_OVERRIDE, true);
        }
        return it;
    }

    /** False = it can't do that right now. */
    static boolean set(LifeTrait t, String pose) {
        if (!t.getNPC().isSpawned() || !(t.getNPC().getEntity() instanceof Player p)) return false;
        end(t);
        if (pose.equals("none")) return true;
        Brain b = t.brain();
        if (b.combat().engaged() || b.flight.active()) return false;
        if (gesture(pose)) {
            ItemStack real = Props.real(t);
            ItemStack it = switch (pose) {
                case "salute" -> arm(ItemUseAnimation.SPYGLASS, null);
                case "point" -> arm(ItemUseAnimation.TOOT_HORN, null);
                case "raise" -> arm(ItemUseAnimation.TRIDENT, null);
                case "present" -> arm(ItemUseAnimation.TOOT_HORN, real);
                case "block" -> arm(ItemUseAnimation.BLOCK, real);
                case "aim" -> arm(ItemUseAnimation.BOW, new ItemStack(Material.BOW));
                default -> arm(ItemUseAnimation.TOOT_HORN, new ItemStack(Material.GOAT_HORN));
            };
            if (!Props.give(t, it)) return false;
            NPCLifePlugin.later(3, () -> { if (pose.equals(now.get(t.getNPC().getId())) && Props.has(t) && t.getNPC().getEntity() instanceof Player q) q.startUsingItem(EquipmentSlot.HAND); });   // only when everybody has seen what's in his hand: otherwise the arm stays down
        } else {
            if (b.mount.riding()) return false;
            if (!b.scripted) { b.scriptBegin(); held.put(t.getNPC().getId(), true); }   // stays where it is
            Location at = p.getLocation();
            switch (pose) {
                case "sit" -> t.getNPC().getOrAddTrait(SitTrait.class).setSitting(at);
                case "lie" -> { p.setVelocity(new org.bukkit.util.Vector()); p.setGravity(false); t.getNPC().getOrAddTrait(SleepTrait.class).setSleeping(at); final Location up = at.clone().add(0, 0.13, 0); for (int k : new int[]{1, 5}) NPCLifePlugin.later(k, () -> { if ("lie".equals(now.get(t.getNPC().getId())) && t.getNPC().getEntity() instanceof Player q) { q.setVelocity(new org.bukkit.util.Vector()); q.teleport(up); } }); }   // (on the ground, not half in it)
                case "crawl" -> p.setPose(Pose.SWIMMING, true);
                default -> b.setManualSneak(true);
            }
        }
        now.put(t.getNPC().getId(), pose);
        return true;
    }
    private static final Map<Integer, Boolean> held = new HashMap<>();

    /** Back to normal. Also called when a fight or another order begins. */
    static void end(LifeTrait t) {
        int id = t.getNPC().getId();
        String was = now.remove(id);
        if (was == null) return;
        if (gesture(was)) { Props.take(t); return; }
        switch (was) {
            case "sit" -> t.getNPC().getOrAddTrait(SitTrait.class).setSitting(null);
            case "lie" -> { t.getNPC().getOrAddTrait(SleepTrait.class).setSleeping(null); if (t.getNPC().isSpawned()) t.getNPC().getEntity().setGravity(true); }
            case "crawl" -> { if (t.getNPC().isSpawned() && t.getNPC().getEntity() instanceof Player p) p.setPose(Pose.STANDING, false); }
            default -> t.brain().setManualSneak(false);
        }
        if (held.remove(id) != null) t.brain().scriptEnd();
    }

    /** He was killed in it. */
    static void dead(LifeTrait t) {
        String was = now.remove(t.getNPC().getId());
        held.remove(t.getNPC().getId());
        if ("sit".equals(was)) t.getNPC().getOrAddTrait(SitTrait.class).setSitting(null);
        if ("lie".equals(was)) t.getNPC().getOrAddTrait(SleepTrait.class).setSleeping(null);
        if ("kneel".equals(was)) t.brain().setManualSneak(false);
    }

    /** It has a new body (its skin has loaded): the same pose again. */
    static void again(LifeTrait t) {
        String was = now.get(t.getNPC().getId());
        if (was == null || was.equals("sit") || was.equals("lie")) return;            // (Citizens looks after those two)
        NPCLifePlugin.later(12, () -> { if (was.equals(now.get(t.getNPC().getId()))) { boolean h = held.containsKey(t.getNPC().getId()); set(t, was); if (h) held.put(t.getNPC().getId(), true); } });
    }

    static void endAll() { for (LifeTrait t : NPCLifePlugin.get().brains().all()) end(t); now.clear(); held.clear(); Props.takeAll(); }
}
