package dev.npclife;

import net.citizensnpcs.api.ai.Navigator;
import org.bukkit.Bukkit;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.EnderPearl;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.ThrownPotion;
import org.bukkit.entity.ThrownExpBottle;
import org.bukkit.entity.WindCharge;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.potion.PotionType;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Utility behaviour for fights: healing, totem/offhand management, cobwebs (place + escape), ender pearls, wind charges,
 * water-bucket clutches, bow shooting and bridging. Every action has a reaction delay, a cooldown, and checks whether it
 * actually makes sense before it happens.
 */
final class CombatUtil {
    private static final class GroundInfo {
        final Block ground; final double dist; final boolean liquid, lava;
        GroundInfo(Block ground, double dist, boolean liquid, boolean lava) { this.ground = ground; this.dist = dist; this.liquid = liquid; this.lava = lava; }
    }

    private final Combat c;
    final Trapper trap;                    // webs, head webs, chambers

    // healing
    private boolean healing, healUseOn, healMeta;
    private long healStart, healEnd, healCd;
    private int healHeldSlot, healBefore;
    private ItemStack healItem;
    // clutch / falling
    private boolean falling, clutchIntent, clutchDecided, windCushion, placedWater;
    private double fallStartY;
    private Block waterBlock;
    private long pickupAt, clutchReadyAt;
    // web
    private long webReact, webBusyUntil, webCd;
    // throwing
    private long pearlCd, windCd, throwUntil;
    // offhand
    private long offhandNext, lastOffhandSwap;
    // bow
    private boolean drawing;
    private long drawStart, nextShot;
    private int drawTicks;
    // bridging
    boolean bridging;
    private Vector bridgeDir;
    private Location bridgeGoal;
    private long bridgeNext, bridgeStartAt, reachCheckAt, bridgeReachAt;
    private int bridgePlaced;
    private final Set<Block> placed = new HashSet<>();
    private boolean reachable = true;
    // gaps, consuming, ice, water, traps
    private long gapCd, consumeCd, trapCd, iceNext, iceBoostUntil;
    private boolean iceDecided, iceRun, swimUp, swimIgnore, splashing;
    private long potCueAt, lungeCd, regenAt, regenWatchSince = -1;
    private double lastHp = -1;
    private int regenMode;                 // 0 = not known yet, 1 = vanilla regenerates this NPC, 2 = the plugin simulates it
    private boolean selfHealed;
    private Entity potEngage;
    private Vector drinkFloor = new Vector(0, 0, 0);

    CombatUtil(Combat c) { this.c = c; this.trap = new Trapper(c, this); }

    private static NPCLifePlugin plugin() { return NPCLifePlugin.get(); }
    private PlayerInventory inv() { return c.me.getInventory(); }
    private void later(long ticks, Runnable r) { NPCLifePlugin.later(ticks, r); }
    private double hpFrac() { return c.me.getHealth() / Math.max(1.0, c.me.getMaxHealth()); }
    private static float yawOf(Vector d) { return (float) Math.toDegrees(Math.atan2(-d.getX(), d.getZ())); }
    private static float pitchOf(Vector d) { return (float) Math.toDegrees(-Math.asin(Math.max(-1, Math.min(1, d.getY())))); }

    /** Exactly how vanilla plays a throw: volume 0.5, pitch 0.4 / (random * 0.4 + 0.8). */
    private void throwSound(String key) { throwSound(key, 0.5f); }

    private void throwSound(String key, float volume) {
        c.me.getWorld().playSound(c.me.getLocation(), key, SoundCategory.PLAYERS, volume, 0.4f / (c.rng.nextFloat() * 0.4f + 0.8f));
    }

    static void sound(Block b) {
        b.getWorld().playSound(b.getLocation().add(0.5, 0.5, 0.5), b.getBlockData().getSoundGroup().getPlaceSound(), 1f, 0.9f);
    }

    // ------------------------------------------------------------------ top-level hooks used by Combat
    void passive() { fallTick(); swimTick(); webTick(); offhandTick(); healTick(); regenTick(); topUp(); }

    boolean busy() {
        return (falling && (clutchIntent || windCushion)) || pickupAt > 0 || webReact > 0 || webBusyUntil > c.now || healing || bridging || trap.busy();
    }

    boolean usingItem() { return healing || drawing || c.brain.mount.lancing(); }
    boolean healing() { return healing; }
    boolean throwing() { return c.now < throwUntil; }

    void tick() { trap.tick(); }

    void think(double dist, double frac, double tFrac, boolean targetTrapped) {
        long now = c.now;
        if (c.state == Combat.State.HEAL && !healing && now >= healCd && !throwing()) { trap.stop("heals first"); startHeal(); }
        if (healing || throwing() || c.shieldUp) return;                 // shielding: movement only, nothing else
        if (c.brain.mount.riding()) return;                              // on horseback the horse makes the gap and does the chasing
        if (c.state == Combat.State.RETREAT && dist < 9) createGap(dist, frac);
        if (trap.consider(dist)) return;
        if (targetTrapped && c.state != Combat.State.RETREAT && c.state != Combat.State.HEAL) unwebTarget(dist);
        tryWeb(dist, frac);
        tryWind(dist, frac);
        tryPearl(dist, frac);
    }

    void reset() {
        healing = false; drawing = false; bridging = false; falling = false; clutchIntent = false; windCushion = false;
        webReact = 0; placed.clear();
        trap.stop(null);
        try { AnimUtil.setUsingHeldItem(c.brain.npc(), false); } catch (Throwable ignored) { /* npc may be gone */ }
    }

    void stopUse() {
        if (healing) healing = false;
        trap.stop(null);
        cancelDraw();
        if (bridging) { bridging = false; c.brain.setManualSneak(false); }
        AnimUtil.setUsingHeldItem(c.brain.npc(), false);
    }

    int alliesNear() { return plugin().brains().alliesNear(c, 15).size(); }
    List<Entity> nearbyAllies(double r) { return plugin().brains().alliesNear(c, r); }

    // ------------------------------------------------------------------ healing
    private static double healValue(ItemStack it) {
        if (it == null) return 0;
        switch (it.getType()) {
            case GOLDEN_APPLE: return 4;
            case ENCHANTED_GOLDEN_APPLE: return 8;
            case POTION:
            case SPLASH_POTION: {
                if (!(it.getItemMeta() instanceof PotionMeta pm)) return 0;
                PotionType pt = pm.getBasePotionType();
                if (pt == null) return 0;
                String n = pt.name();
                return n.equals("STRONG_HEALING") ? 8 : n.equals("HEALING") ? 4 : 0;
            }
            default: return 0;
        }
    }

    /**
     * Which healing item, by skill. Facts (Java 1.21): golden apple = Regeneration II 5 s (~4 HP) + Absorption I 2 min (+4 HP);
     * enchanted = Regeneration II 20 s (~16 HP) + Absorption IV (+16 HP) + Resistance + Fire Resistance; eating takes 1.6 s;
     * healing potions are instant (4 / 8 HP). Skilled players keep enchanted apples for emergencies, take the instant potion when
     * they need a quick 4 HP, and don't waste anything; beginners just grab the strongest thing they have.
     */
    private int healSlot() {
        if (BossManager.is(c.t)) return -1;                                      // a boss doesn't stop to eat
        PlayerInventory inv = inv();
        int pot = Gear.findSlot(inv, it -> it.getType() == Material.SPLASH_POTION && healValue(it) > 0);       // splash potions first,
        if (pot < 0) pot = Gear.findSlot(inv, it -> it.getType() == Material.POTION && healValue(it) > 0);       // drinkable ones when they run out
        int gap = Gear.findSlot(inv, Material.GOLDEN_APPLE);
        int egap = Gear.findSlot(inv, Material.ENCHANTED_GOLDEN_APPLE);
        double frac = hpFrac(), missing = c.me.getMaxHealth() - c.me.getHealth();
        if (c.prof.has(0.6)) {
            if (egap >= 0 && (frac < 0.3 || alliesNear() == 0 && frac < 0.4)) return egap;
            if (pot >= 0 && missing >= Math.max(4, healValue(inv.getItem(pot)) * 0.75)) return pot;   // pot conservation: never waste an Instant Health II on a scratch
            if (gap >= 0) return gap;
            if (egap >= 0 && frac < 0.4) return egap;
            return pot;
        }
        for (int s : new int[]{egap, gap, pot}) if (s >= 0) return s;
        return -1;
    }

    boolean hasHealing() { return healSlot() >= 0; }

    boolean nextHealIsSplash() {
        int s = healSlot();
        return s >= 0 && inv().getItem(s) != null && inv().getItem(s).getType() == Material.SPLASH_POTION;
    }

    boolean healSafe(double dist) { return !(dist < 3.2 && c.now - c.lastHurtTick < 8); }

    private void startHeal() { startConsume(healSlot()); }

    /** Eating/drinking/throwing: it can't block and use an item at once, and once started it is always finished - even while being hit. Works while walking. */
    private void startConsume(int s) {
        PlayerInventory inv = inv();
        if (s < 0 || healing || throwing()) return;
        if (Gear.isAir(inv.getItem(s))) return;
        c.brain.mount.lance(false);
        c.log("USE " + inv.getItem(s).getType() + " hp=" + Combat.fmt(c.me.getHealth()) + " food=" + c.me.getFoodLevel() + " sat=" + Combat.fmt(c.me.getSaturation())
                + " enemy-dist=" + (c.target == null ? "-" : Combat.fmt(Combat.dist(c.me, c.target))));
        c.lowerShield();
        Gear.hold(inv, s);
        healHeldSlot = inv.getHeldItemSlot();
        healItem = inv.getItemInMainHand().clone();
        healBefore = inv.getItemInMainHand().getAmount();
        healing = true;
        healUseOn = false;
        splashing = false;
        healStart = c.now + (c.prof.has(0.7) ? 1 + c.rng.nextInt(2) : c.prof.has(0.4) ? 2 + c.rng.nextInt(3) : 4 + c.rng.nextInt(6));
        healEnd = healStart + 32;                      // eating a golden apple takes 1.6 s = 32 ticks
        c.itemSwapUntil = healEnd + 30;
        Material m = healItem.getType();
        if (m == Material.SPLASH_POTION) { throwSplash(); return; }
        if (m == Material.POTION) {                    // drinking: look down at the ground first
            drinkFloor = c.me.getLocation().toVector().add(new Vector(0, -0.8, 0));
            Vector d = drinkFloor.clone().subtract(c.me.getEyeLocation().toVector());
            if (d.lengthSquared() > 0.01) { d.normalize(); c.forceAim(yawOf(d), pitchOf(d), 60); }
        }
    }

    /** Splash potion: look down at the ground at its feet, THEN throw it there (so it hits the NPC itself), with sound and arm swing. */
    private void throwSplash() {
        final Player p = c.me;
        splashing = true;
        healUseOn = true;
        healEnd = c.now + 40;
        final int heldSlot = healHeldSlot;
        final ItemStack potion = healItem.clone();
        final Vector floor = p.getLocation().toVector().add(new Vector(0, -0.8, 0)).add(p.getVelocity().clone().setY(0).multiply(c.prof.has(0.6) ? 6 : 2));   // pros throw where they will be while moving
        later(Math.max(1, healStart - c.now), () -> aimThen(floor, 18, () -> {
            if (!p.isValid()) return;
            double j = 0.06;
            ThrownPotion tp = p.launchProjectile(ThrownPotion.class, new Vector((c.rng.nextDouble() - 0.5) * j, -0.9, (c.rng.nextDouble() - 0.5) * j));
            tp.setItem(potion);
            Gear.consume(p.getInventory(), heldSlot, 1);
            p.swingMainHand();
            throwSound("entity.splash_potion.throw", (float) Combat.cfg("potion-throw-volume", 0.2));   // quieter than vanilla
            splashing = false;
            healing = false;
            healCd = c.now + 40 + c.rng.nextInt(40);
            consumeCd = c.now + 30 + c.rng.nextInt(60);
            c.restoreWeaponLater(c.prof.has(0.7) ? 3 + c.rng.nextInt(3) : 8 + c.rng.nextInt(8));
            later(12, () -> {                                                       // safety net if the splash didn't reach a server-side NPC
                if (!p.isValid() || !(potion.getItemMeta() instanceof PotionMeta pm) || pm.getBasePotionType() == null) return;
                for (PotionEffect fx : pm.getBasePotionType().getPotionEffects())
                    if (!fx.getType().isInstant() && !p.hasPotionEffect(fx.getType())) p.addPotionEffect(fx);
            });
        }));
    }

    private void healTick() {
        if (!healing) return;
        long now = c.now;
        if (splashing) {
            if (now >= healEnd + 20) { splashing = false; healing = false; healCd = now + 40; c.restoreWeaponLater(4); }   // never lined up: gave up
            return;
        }
        boolean potion = healItem != null && healItem.getType() == Material.POTION;
        if (!healUseOn && now >= healStart) {
            if (!(potion && !aimedAt(drinkFloor, 28) && now < healStart + 20)) {      // potions: only after it looks at the ground
                healUseOn = true;
                healMeta = AnimUtil.setUsingHeldItem(c.brain.npc(), true);
                if (potion) c.me.swingMainHand();
                healEnd = now + 32;
            }
        }
        if (healUseOn && !healMeta && now % 12 == 0) AnimUtil.play(c.me, "START_USE_MAINHAND_ITEM");
        if (healUseOn && potion && now % 5 == 0)
            c.me.getWorld().playSound(c.me.getLocation(), "entity.generic.drink", SoundCategory.PLAYERS, 0.5f, 0.9f + c.rng.nextFloat() * 0.1f);
        if (healUseOn && now >= healEnd) finishHeal();
    }

    void onHurtWhileHealing(double dmg) { /* it keeps eating: an interrupted apple is a wasted apple */ }

    private void abortHeal() {
        AnimUtil.setUsingHeldItem(c.brain.npc(), false);
        AnimUtil.play(c.me, "STOP_USE_ITEM");
        healing = false;
        healCd = c.now + 40;
        c.restoreWeaponLater(6);
    }

    private void finishHeal() {
        AnimUtil.setUsingHeldItem(c.brain.npc(), false);
        AnimUtil.play(c.me, "STOP_USE_ITEM");
        PlayerInventory inv = inv();
        ItemStack cur = inv.getItem(healHeldSlot);
        boolean consumed = Gear.isAir(cur) || cur.getType() != healItem.getType() || cur.getAmount() < healBefore;   // vanilla already ate it?
        if (!consumed) { applyHeal(healItem); addFood(healItem.getType()); Gear.consume(inv, healHeldSlot, 1); }
        Material hm = healItem.getType();
        if (hm == Material.GOLDEN_APPLE || hm == Material.ENCHANTED_GOLDEN_APPLE) c.brain.feed(6);
        healing = false;
        healCd = c.now + 60 + c.rng.nextInt(40);
        c.restoreWeaponLater(c.prof.has(0.7) ? 3 + c.rng.nextInt(3) : c.prof.has(0.4) ? 6 + c.rng.nextInt(5) : 10 + c.rng.nextInt(9));   // back to fighting: fast for pros
    }

    /** Vanilla food values: hunger and saturation (saturation can never exceed the hunger level). */
    void addFood(Material m) { addFood(c.me, m); }

    static void addFood(Player p, Material m) {
        int food; float sat;
        switch (m) {
            case GOLDEN_APPLE, ENCHANTED_GOLDEN_APPLE -> { food = 4; sat = 9.6f; }
            case COOKED_BEEF, COOKED_PORKCHOP -> { food = 8; sat = 12.8f; }
            case GOLDEN_CARROT -> { food = 6; sat = 14.4f; }
            case COOKED_MUTTON, COOKED_SALMON -> { food = 6; sat = 9.6f; }
            case BREAD, BAKED_POTATO, COOKED_COD, COOKED_RABBIT -> { food = 5; sat = 6.0f; }
            case COOKED_CHICKEN -> { food = 6; sat = 7.2f; }
            default -> { return; }
        }
        if (p == null) return;
        int nf = Math.min(20, p.getFoodLevel() + food);
        p.setFoodLevel(nf);
        p.setSaturation(Math.min(nf, p.getSaturation() + sat));
    }

    static boolean ordinaryFood(ItemStack it) {
        if (Gear.isAir(it)) return false;
        return switch (it.getType()) {
            case COOKED_BEEF, COOKED_PORKCHOP, GOLDEN_CARROT, COOKED_MUTTON, COOKED_SALMON, BREAD, BAKED_POTATO, COOKED_COD, COOKED_RABBIT, COOKED_CHICKEN -> true;
            default -> false;
        };
    }

    /**
     * Natural regeneration. Vanilla: at 20 hunger with saturation left, 1 HP every 0.5 s (paid with saturation); at 18+ hunger, 1 HP every 4 s.
     * Some servers don't run this for NPCs. The plugin watches: if the NPC never heals naturally, it applies the same rules itself.
     */
    private void regenTick() {
        Player p = c.me;
        long now = c.now;
        if (!Combat.cfgB("simulate-natural-regen", true)) return;
        double hp = p.getHealth(), max = p.getMaxHealth();
        int food = p.getFoodLevel();
        float sat = p.getSaturation();
        PotionEffectType regenType = PotionEffectType.getByKey(NamespacedKey.minecraft("regeneration"));
        boolean regenEffect = regenType != null && p.hasPotionEffect(regenType);
        if (lastHp >= 0 && hp > lastHp + 0.01 && hp - lastHp <= 1.01 && !selfHealed && !regenEffect && !healing) regenMode = 1;   // vanilla does it
        selfHealed = false;
        lastHp = hp;
        if (regenMode == 1 || hp >= max || food < 18 || regenEffect) { regenWatchSince = -1; return; }
        if (regenMode == 0) {
            if (regenWatchSince < 0) regenWatchSince = now;
            if (now - regenWatchSince < 200) return;                           // 10 s at 18+ hunger without a natural heal: vanilla isn't doing it
            regenMode = 2;
        }
        boolean fast = food >= 20 && sat > 0;
        if (now < regenAt) return;
        regenAt = now + (fast ? 10 : 80);
        p.setHealth(Math.min(max, hp + 1));
        selfHealed = true;
        lastHp = p.getHealth();
        if (sat >= 1.5f) p.setSaturation(sat - 1.5f);                          // each heal costs 6 exhaustion = 1.5 saturation, then hunger
        else { p.setSaturation(0f); p.setFoodLevel(Math.max(0, food - 1)); }
    }

    private void applyHeal(ItemStack it) {
        Player p = c.me;
        switch (it.getType()) {
            case GOLDEN_APPLE -> { eff(p, "regeneration", 100, 1); eff(p, "absorption", 2400, 0); }
            case ENCHANTED_GOLDEN_APPLE -> { eff(p, "regeneration", 400, 1); eff(p, "absorption", 2400, 3); eff(p, "resistance", 6000, 0); eff(p, "fire_resistance", 6000, 0); }
            case POTION -> {
                if (it.getItemMeta() instanceof PotionMeta pm && pm.getBasePotionType() != null)
                    for (PotionEffect pe : pm.getBasePotionType().getPotionEffects()) p.addPotionEffect(pe);
            }
            default -> { }
        }
    }

    private static void eff(Player p, String key, int ticks, int amp) {
        PotionEffectType t = PotionEffectType.getByKey(NamespacedKey.minecraft(key));
        if (t != null) p.addPotionEffect(new PotionEffect(t, ticks, amp));
    }

    // ------------------------------------------------------------------ totem / offhand
    /** After a pop: nobody has the next totem up instantly. It takes a moment (longer for weaker players), then a visible swap. */
    void afterPop() {
        double lo = Combat.cfg("retotem-min", 0.6), hi = Math.max(lo, Combat.cfg("retotem-max", 1.4));
        double sec = lo + c.rng.nextDouble() * (hi - lo) + (1 - c.prof.skill) * Combat.cfg("retotem-low-skill-extra", 1.0);
        offhandNext = plugin().brains().now() + Math.round(sec * 20);
        lastOffhandSwap = offhandNext - 100;
        offSwapId++;                                                              // cancels a swap that was already under way
        c.log("RETOTEM in " + Combat.fmt(sec) + "s");
    }

    private int offSwapId;

    private void offhandTick() {
        long now = c.now;
        if (now < offhandNext || usingItem()) return;
        offhandNext = now + 10 + c.rng.nextInt(6);
        PlayerInventory inv = inv();
        ItemStack off = inv.getItemInOffHand();
        if (Props.is(off)) return;                                               // a torch: TorchManager puts it away
        boolean haveTotem = off.getType() == Material.TOTEM_OF_UNDYING || Gear.findSlot(inv, Material.TOTEM_OF_UNDYING) >= 0;
        boolean haveShield = off.getType() == Material.SHIELD || Gear.findSlot(inv, Material.SHIELD) >= 0;
        if (!haveTotem && !haveShield) return;
        double frac = hpFrac();
        double below = Combat.cfg("totem-below", 0.4);
        // the shield lives in the offhand; the totem only takes its place when health is low (with some margin so it doesn't flip-flop)
        boolean wantTotem = haveTotem && (!haveShield || frac <= below || (off.getType() == Material.TOTEM_OF_UNDYING && frac < below + 0.15));
        final Material want = wantTotem ? Material.TOTEM_OF_UNDYING : Material.SHIELD;
        if (off.getType() == want || now < lastOffhandSwap + 40) return;
        final int slot = Gear.findSlot(inv, want);
        if (slot < 0) return;
        lastOffhandSwap = now;
        if (c.rng.nextDouble() < c.prof.mistake * 0.5) return;                    // forgot / got it wrong this time, tries again later
        // Like a player: scroll to the item so it's in the main hand, press F (swap hands), scroll back to the weapon.
        final int id = ++offSwapId;
        int think = c.prof.elite ? 1 + c.rng.nextInt(3) : c.prof.has(0.75) ? 2 + c.rng.nextInt(4) : c.prof.reactionTicks + c.rng.nextInt(8);
        if (slot > 8) think += 5 + c.rng.nextInt(6);                              // not on the hotbar: has to open the inventory first
        later(think, () -> {
            if (id != offSwapId || !c.me.isValid()) return;
            if (usingItem() || throwing() || trap.busy() || webBusyUntil > c.now || pickupAt > 0) { retryOffhand(); return; }   // hands are busy
            final PlayerInventory i2 = c.me.getInventory();
            int s2 = Gear.findSlot(i2, want);
            if (s2 < 0) return;
            final int before = i2.getHeldItemSlot();
            c.lowerShield();
            Gear.hold(i2, s2);                                                    // now everyone can see it in the main hand
            int show = c.prof.elite ? 2 + c.rng.nextInt(2) : c.prof.has(0.75) ? 3 + c.rng.nextInt(2) : 4 + c.rng.nextInt(5);
            c.itemSwapUntil = c.now + show + 4;
            webBusyUntil = Math.max(webBusyUntil, c.now + show + 1);
            later(show, () -> {
                if (id != offSwapId || !c.me.isValid()) return;
                ItemStack main = i2.getItemInMainHand(), old = i2.getItemInOffHand();
                if (main.getType() != want) { retryOffhand(); return; }           // switched to something else meanwhile
                i2.setItemInMainHand(Gear.isAir(old) ? new ItemStack(Material.AIR) : old);
                i2.setItemInOffHand(main);
                c.log("OFFHAND " + want);
                if (c.target != null) c.restoreWeaponLater(1 + c.rng.nextInt(2));
                else later(2, () -> { if (c.me.isValid() && !usingItem()) i2.setHeldItemSlot(before); });
            });
        });
    }

    private void retryOffhand() { lastOffhandSwap = c.now - 100; offhandNext = c.now + 5; }

    // ------------------------------------------------------------------ falling: water bucket clutch / wind cushion
    private GroundInfo scanGround(Player p, int max) {
        Location l = p.getLocation();
        World w = l.getWorld();
        int x = l.getBlockX(), z = l.getBlockZ(), y0 = (int) Math.floor(l.getY());
        if (!w.isChunkLoaded(x >> 4, z >> 4)) return null;
        for (int i = 0; i <= max; i++) {
            int y = y0 - i;
            if (y < w.getMinHeight()) return null;
            Block b = w.getBlockAt(x, y, z);
            Material m = b.getType();
            double d = l.getY() - (y + 1);
            if (m == Material.LAVA) return new GroundInfo(b, d, false, true);
            if (b.isLiquid() || m == Material.COBWEB || m == Material.SLIME_BLOCK) return new GroundInfo(b, d, true, false);
            if (m.isSolid()) return new GroundInfo(b, d, false, false);
        }
        return null;
    }

    private void fallTick() {
        Player p = c.me;
        long now = c.now;
        if (pickupAt > 0 && now >= pickupAt) pickupWater();
        boolean ground = Brain.feetOnBlock(p) || p.isInWater() || p.isClimbing() || p.isInsideVehicle();
        if (ground) {
            if (falling) {
                falling = false; clutchIntent = false; windCushion = false; clutchDecided = false;
                if (placedWater && pickupAt == 0) pickupAt = now + (c.prof.has(0.4) ? 1 + c.rng.nextInt(3) : 6 + c.rng.nextInt(8));   // above beginner: picks the water up quickly
            }
            return;
        }
        Vector v = p.getVelocity();
        if (!falling) {
            if (v.getY() < -0.35) { falling = true; fallStartY = p.getLocation().getY(); clutchDecided = false; clutchIntent = false; }
            else return;
        }
        if (v.getY() > 0.05) { falling = false; return; }                        // launched upward again
        double fallen = fallStartY - p.getLocation().getY();
        GroundInfo g = scanGround(p, 70);
        if (!clutchDecided && fallen >= 4) {
            clutchDecided = true;
            double expected = fallen + (g == null ? 99 : g.dist);
            boolean dangerous = expected >= 10 || (expected - 3) >= p.getHealth() * 0.6;
            if (dangerous && g != null && !g.liquid && !g.lava) {
                double attempt = c.prof.elite ? 1.0 : Math.max(0.45, Math.min(0.97, Combat.cfg("clutch-chance", 0.8) + (c.prof.skill - 0.5) * 0.2));
                PlayerInventory inv = inv();
                if (Gear.findSlot(inv, Material.WATER_BUCKET) >= 0 && !p.getWorld().isUltraWarm() && c.rng.nextDouble() < attempt * (1 - c.prof.mistake * 0.5)) {   // (in the Nether water is gone at once)
                    clutchIntent = true;
                    Gear.holdMaterial(inv, Material.WATER_BUCKET);                // equip early: it takes a moment
                    clutchReadyAt = now + c.prof.reactionTicks / 2;
                } else if (Gear.findSlot(inv, Material.WIND_CHARGE) >= 0 && c.prof.skill > 0.35 && c.rng.nextDouble() < 0.5) windCushion = true;
            }
        }
        if (clutchIntent && !placedWater && g != null) {
            // it has to be LOOKING at the ground it will land on before it can place water there
            Vector at = new Vector(p.getLocation().getX(), g.ground.getY() + 1.0, p.getLocation().getZ());
            Vector look = at.clone().subtract(p.getEyeLocation().toVector());
            if (look.lengthSquared() > 0.01) { look.normalize(); c.forceAim(yawOf(look), pitchOf(look), 3); }
            if (now >= clutchReadyAt && g.dist <= 4.3 && aimedAt(at, 18) && (c.prof.elite || c.rng.nextDouble() < 0.30 + 0.65 * c.prof.skill)) placeWater(g);   // the less skilled may mistime it
            if (g.dist < 0.7 && !placedWater) clutchIntent = false;                              // too late
        }
        if (windCushion && g != null && g.dist <= 3.0 && now >= windCd) {
            windCushion = false;
            launchWind(new Vector(p.getLocation().getX(), g.ground.getY() + 1.0, p.getLocation().getZ()));
        }
        if (placedWater && waterBlock != null && (p.isInWater() || Math.abs(p.getLocation().getY() - waterBlock.getY()) < 1.2)) p.setFallDistance(0f);
    }

    private void placeWater(GroundInfo g) {
        Block above = g.ground.getRelative(BlockFace.UP);
        if (!(above.getType().isAir() || above.isPassable() && Cleanup.spare(above))) return;
        PlayerInventory inv = inv();
        int s = Gear.findSlot(inv, Material.WATER_BUCKET);
        if (s < 0) return;
        BlockData old = above.getBlockData();
        above.setType(Material.WATER);
        Cleanup.trackReplace(above, old, 20L * 15);                               // in case nobody gets to pick it up again
        inv.setItem(s, new ItemStack(Material.BUCKET));
        placedWater = true;
        waterBlock = above;
        c.me.swingMainHand();
        above.getWorld().playSound(above.getLocation().add(0.5, 0.5, 0.5), "item.bucket.empty", SoundCategory.BLOCKS, 1f, 1f);
    }

    private void pickupWater() {
        if (waterBlock != null && waterBlock.getType() == Material.WATER) {
            waterBlock.setType(Material.AIR);
            waterBlock.getWorld().playSound(waterBlock.getLocation().add(0.5, 0.5, 0.5), "item.bucket.fill", SoundCategory.BLOCKS, 1f, 1f);
        }
        PlayerInventory inv = inv();
        int s = Gear.findSlot(inv, Material.BUCKET);
        if (s >= 0) inv.setItem(s, new ItemStack(Material.WATER_BUCKET));
        placedWater = false;
        pickupAt = 0;
        waterBlock = null;
        if (c.target != null) c.restoreWeaponLater(3);
    }

    // ------------------------------------------------------------------ cobwebs
    static boolean inWeb(Entity e) { return Los.inWeb(e); }

    private static Block webBlock(Entity e) { return Los.webOn(e); }

    /** It just put a web down: the next ordinary one has to wait. */
    void webbed() {
        double lo = Combat.cfg("web-cooldown-min", 4), hi = Math.max(lo, Combat.cfg("web-cooldown-max", 9));
        webCd = c.now + (long) ((lo + c.rng.nextDouble() * (hi - lo)) * 20);
    }

    private boolean hasBlade(PlayerInventory inv) {
        return Weapons.bestSlot(inv, Weapons.Kind.SWORD) >= 0;                    // only a sword cuts a web quickly
    }

    private void webTick() {
        long now = c.now;
        if (!inWeb(c.me)) { webReact = 0; return; }
        if (now < webBusyUntil) return;
        if (onlyBrushes(webBlock(c.me))) { webReact = 0; return; }                // an enemy hangs in it and it only touches the edge: steps back instead of cutting them loose
        if (webReact == 0) { webReact = now + c.prof.reactionTicks + c.rng.nextInt(7); return; }      // takes a moment to notice
        if (now < webReact) return;
        webReact = 0;
        PlayerInventory inv = inv();
        boolean enemyNear = c.target != null && Combat.dist(c.me, c.target) < 9;
        boolean water = Gear.findSlot(inv, Material.WATER_BUCKET) >= 0 && !c.me.getWorld().isUltraWarm();
        webBusyUntil = now + 22;
        if (water && (enemyNear || c.prof.skill > 0.5) && c.rng.nextDouble() < 0.5 + c.prof.skill * 0.45
                && !enemyWebbedNear(c.me.getLocation(), 3)) escapeWithWater();         // water would free a webbed enemy too
        else if (hasBlade(inv)) cutWeb();
        // otherwise it just walks out of the web, slowly
    }

    private boolean onlyBrushes(Block web) {
        if (web == null || (web.getX() == c.me.getLocation().getBlockX() && web.getZ() == c.me.getLocation().getBlockZ())) return false;
        org.bukkit.util.BoundingBox box = org.bukkit.util.BoundingBox.of(web);
        for (Entity e : web.getWorld().getNearbyEntities(box)) if (e != c.me && e instanceof org.bukkit.entity.LivingEntity && c.isEnemy(e) && e.getBoundingBox().overlaps(box)) return true;
        return false;
    }

    private void escapeWithWater() { escapeWithWater(webBlock(c.me)); }

    /** True if an enemy (or its target) is caught in a web near this spot - water there would set them free. */
    private boolean enemyWebbedNear(Location at, double r) {
        for (Entity e : at.getWorld().getNearbyEntities(at, r + 1, r + 1, r + 1)) {
            if (e == c.me || !(e instanceof org.bukkit.entity.LivingEntity) || !c.isEnemy(e)) continue;
            if (inWeb(e)) return true;
        }
        return false;
    }

    /**
     * Clears a web with water the real way: the water goes in the free space ON TOP of or NEXT TO the web, flows into it and breaks it,
     * then the water is picked back up. Never when an enemy is stuck in a web there (that would free them) - then it uses the blade.
     */
    private void escapeWithWater(final Block web) {
        final Player p = c.me;
        final PlayerInventory inv = p.getInventory();
        if (web == null || web.getType() != Material.COBWEB) return;
        if (enemyWebbedNear(web.getLocation().add(0.5, 0.5, 0.5), 3)) { c.log("WATER skipped: an enemy is stuck in a web there - cutting instead"); cutWeb(web, true); return; }
        Block spot = null;                                                        // where the water goes: above first (it flows down into the web), then beside
        Block up = web.getRelative(BlockFace.UP);
        if (up.getType().isAir() && !occupied(up)) spot = up;
        if (spot == null)
            for (BlockFace f : new BlockFace[]{BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST}) {
                Block n = web.getRelative(f);
                if (n.getType().isAir() && n.getRelative(BlockFace.DOWN).getType().isSolid() && !occupied(n)) { spot = n; break; }
            }
        if (spot == null && up.getType() == Material.COBWEB && up.getRelative(BlockFace.UP).getType().isAir()) spot = up.getRelative(BlockFace.UP);   // two webs: above both
        if (spot == null) { cutWeb(web, true); return; }
        if (c.me.getEyeLocation().distance(spot.getLocation().add(0.5, 0.5, 0.5)) > 4.6) { cutWeb(web, true); return; }
        if (!Gear.holdMaterial(inv, Material.WATER_BUCKET)) return;
        final Block water = spot;
        final Vector center = new Vector(water.getX() + 0.5, water.getY() + 0.1, water.getZ() + 0.5);
        later(2 + c.rng.nextInt(3), () -> aimThen(center, 16, () -> {            // look at the spot, THEN empty the bucket there
            if (!p.isValid() || !water.getType().isAir() || inv.getItemInMainHand().getType() != Material.WATER_BUCKET) { c.restoreWeaponLater(2); return; }
            if (enemyWebbedNear(web.getLocation().add(0.5, 0.5, 0.5), 3)) { c.restoreWeaponLater(2); return; }   // someone got caught meanwhile
            water.setType(Material.WATER);
            inv.setItemInMainHand(new ItemStack(Material.BUCKET));
            p.swingMainHand();
            water.getWorld().playSound(water.getLocation().add(0.5, 0.5, 0.5), "item.bucket.empty", SoundCategory.BLOCKS, 1f, 1f);
            Cleanup.track(water, 20L * 20);
            // the water flows into the web and breaks it (vanilla does this; if the server doesn't, the same thing happens here)
            later(7, () -> {
                for (Block w : new Block[]{web, web.getRelative(BlockFace.UP), web.getRelative(BlockFace.DOWN)}) {
                    if (w.getType() != Material.COBWEB || !touchesWater(w)) continue;
                    breakWeb(w, false);
                }
            });
            later(c.prof.has(0.4) ? 12 : 20, () -> {                             // picks the water back up once the web is gone
                if (!p.isValid()) return;
                if (water.getType() == Material.WATER) {
                    Vector cc = new Vector(water.getX() + 0.5, water.getY() + 0.5, water.getZ() + 0.5).subtract(p.getEyeLocation().toVector());
                    if (cc.lengthSquared() > 0.01) { cc.normalize(); c.forceAim(yawOf(cc), pitchOf(cc), 4); }
                    water.setType(Material.AIR);
                    p.swingMainHand();
                    water.getWorld().playSound(water.getLocation().add(0.5, 0.5, 0.5), "item.bucket.fill", SoundCategory.BLOCKS, 1f, 1f);
                }
                int b = Gear.findSlot(inv, Material.BUCKET);
                if (b >= 0) inv.setItem(b, new ItemStack(Material.WATER_BUCKET));
                c.restoreWeaponLater(2);
            });
        }));
    }

    /**
     * Breaks a web like vanilla: one string drops. Cut with a sword it's the real block-break effect (the game's own cobweb break
     * sound and particles, the same as when a player mines it). Washed away by water it's silent, as in vanilla.
     */
    private static void breakWeb(Block web, boolean sword) {
        if (web.getType() != Material.COBWEB) return;
        if (sword) web.getWorld().playEffect(web.getLocation(), org.bukkit.Effect.STEP_SOUND, Material.COBWEB);
        web.setType(Material.AIR);
        if (Combat.cfgB("web-drops-string", true)) SceneManager.mark(web.getWorld().dropItemNaturally(web.getLocation().add(0.5, 0.5, 0.5), new ItemStack(Material.STRING, 1)));
    }

    static boolean touchesWater(Block b) {
        for (BlockFace f : new BlockFace[]{BlockFace.UP, BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST})
            if (b.getRelative(f).getType() == Material.WATER) return true;
        return false;
    }

    private static boolean occupied(Block b) {
        org.bukkit.util.BoundingBox bb = org.bukkit.util.BoundingBox.of(b);
        for (Entity e : b.getWorld().getNearbyEntities(bb)) if (e instanceof org.bukkit.entity.LivingEntity) return true;
        return false;
    }

    private void cutWeb() { cutWeb(webBlock(c.me), true); }

    private void cutWeb(final Block web, final boolean alsoAbove) {
        if (web == null) return;
        PlayerInventory inv = inv();
        int blade = Weapons.bestSlot(inv, Weapons.Kind.SWORD);
        if (blade < 0) return;                                                    // no sword: can't cut it
        Gear.hold(inv, blade);
        final int total = !Brain.feetOnBlock(c.me) && inWeb(c.me) ? 38 + c.rng.nextInt(9) : 10 + c.rng.nextInt(7);   // hanging in the web with no ground under its feet it takes five times as long, as in vanilla
        c.itemSwapUntil = c.now + total + 6;
        webBusyUntil = Math.max(webBusyUntil, c.now + total + 6);
        Vector d = new Vector(web.getX() + 0.5, web.getY() + 0.5, web.getZ() + 0.5).subtract(c.me.getEyeLocation().toVector());
        if (web.equals(c.me.getEyeLocation().getBlock())) c.forceAim(c.yaw, c.pitch, total);              // its eyes are in it: it's all it can see anyway
        else if (d.lengthSquared() > 0.01) { d.normalize(); c.forceAim(yawOf(d), pitchOf(d), total); }    // looks at the web while cutting it
        for (int tick = 2; tick < total; tick += 4 + c.rng.nextInt(2))
            later(tick, () -> { if (c.me.isValid() && web.getType() == Material.COBWEB) c.me.swingMainHand(); });   // swings the blade at it
        later(total, () -> {
            if (!c.me.isValid()) return;
            if (Weapons.kind(c.me.getInventory().getItemInMainHand()) != Weapons.Kind.SWORD) { c.restoreWeaponLater(2); return; }   // switched away while cutting: the web stays
            if (web.getType() == Material.COBWEB) {
                breakWeb(web, true);
                c.me.swingMainHand();
            }
            Block up = web.getRelative(BlockFace.UP);
            if (alsoAbove && up.getType() == Material.COBWEB) breakWeb(up, true);
            c.restoreWeaponLater(2);
        });
    }

    // ------------------------------------------------------------------ the target is webbed / bubbled: nobody can hit through a web,
    // so clear it first - break the bottom web with the blade, or water it
    private long unwebCd;

    private static Block lowestWeb(Entity e, Location from) {
        org.bukkit.util.BoundingBox bb = e.getBoundingBox();
        World w = e.getWorld();
        Block best = null;
        for (int y = (int) Math.floor(bb.getMinY()); y <= (int) Math.floor(bb.getMaxY() - 1e-3); y++)
            for (int x = (int) Math.floor(bb.getMinX()); x <= (int) Math.floor(bb.getMaxX() - 1e-3); x++)
                for (int z = (int) Math.floor(bb.getMinZ()); z <= (int) Math.floor(bb.getMaxZ() - 1e-3); z++) {
                    Block bl = w.getBlockAt(x, y, z);
                    if (bl.getType() != Material.COBWEB) continue;
                    if (best == null || y < best.getY() || (y == best.getY() && bl.getLocation().add(0.5, 0.5, 0.5).distanceSquared(from) < best.getLocation().add(0.5, 0.5, 0.5).distanceSquared(from))) best = bl;
                }
        return best;
    }

    /** Called while the target is stuck in a web: get in reach and clear the web (bottom one first) so it can be hit again. */
    void unwebTarget(double dist) {
        long now = c.now;
        if (c.target == null || now < unwebCd || now < webBusyUntil || healing || throwing() || c.shieldUp) return;
        if (!Los.bubbled(c.target)) return;                                       // part of them sticks out: leave the web, they stay trapped, hit that part
        Block web = lowestWeb(c.target, c.me.getEyeLocation());
        if (web == null) return;
        Location center = web.getLocation().add(0.5, 0.5, 0.5);
        if (c.me.getEyeLocation().distance(center) > 4.5) return;                // walks closer first (block reach)
        if (inWeb(c.me)) return;                                                  // its own web comes first
        unwebCd = now + 6;
        PlayerInventory inv = inv();
        boolean water = Gear.findSlot(inv, Material.WATER_BUCKET) >= 0 && !c.me.getWorld().isUltraWarm();
        boolean blade = hasBlade(inv);
        if (!water && !blade) return;
        webBusyUntil = now + 24;
        boolean useWater = false;                                                 // never water a web with an enemy in it - the blade breaks it
        if (!blade) return;
        c.log("UNWEB target: break web at y=" + web.getY());
        if (useWater) escapeWithWater(web);
        else cutWeb(web, false);
    }

    private long webLookAt;

    /**
     * Webs the way real players use them - often, but never every second (combat.web-cooldown seconds between webs):
     * - running off to heal while they chase: a web in their path
     * - chasing someone who runs: a web at their feet so they can't get away
     * - they're healing / low and backing off: trap them before they can top up or pearl out
     * - about to heal itself with them close: web them first, then heal in peace
     * - now and then in a close exchange, to break their momentum
     * It switches to the web, looks at the spot, swings and places it (sometimes a quick double click), then goes back to its weapon.
     */
    private void tryWeb(double dist, double frac) {
        long now = c.now;
        if (now < webCd || now < webLookAt || webBusyUntil > now || !(c.target instanceof org.bukkit.entity.LivingEntity) || healing || throwing()) return;
        webLookAt = now + 8 + c.rng.nextInt(6);                                 // thinks about a web a couple of times a second, not every tick
        PlayerInventory inv = inv();
        int slot = Gear.findSlot(inv, Material.COBWEB);
        if (slot < 0 || dist < 2.4 || dist > 5.5 || inWeb(c.target) || inWeb(c.me) || !c.visible || Combat.airborne(c.target)) return;
        double tFrac = c.target instanceof org.bukkit.entity.LivingEntity tl ? tl.getHealth() / Math.max(1.0, tl.getMaxHealth()) : 1;
        Vector tv = c.targetVel();                                               // how it has really been moving (blocks/tick), players and NPCs alike
        Vector toMe = c.me.getLocation().toVector().subtract(c.target.getLocation().toVector()).setY(0);
        boolean theyCome = toMe.lengthSquared() > 0.01 && tv.dot(toMe.clone().normalize()) > 0.08;      // moving towards it
        boolean theyRun = toMe.lengthSquared() > 0.01 && tv.dot(toMe.clone().normalize()) < -0.08;      // moving away
        boolean retreating = c.state == Combat.State.RETREAT || c.state == Combat.State.HEAL;
        String why = null;
        double p = 0;
        if (retreating && theyCome) { p = 0.75; why = "in their path while it backs off"; }
        else if (c.state == Combat.State.PURSUE || (theyRun && dist > 3)) { p = 0.55; why = "they're running"; }
        else if (c.targetHealing() || (tFrac < 0.35 && theyRun)) { p = 0.65; why = "stop their heal/escape"; }
        else if (frac < c.prof.healAt + 0.1 && dist < 4.5) { p = 0.5; why = "web them, then heal"; }
        else if (dist < 4.2) { p = Combat.cfg("web-exchange-chance", 0.18) * (trap.atWall() ? 0.15 : 1); why = "break their momentum"; }   // against a wall: rather a web in their head
        p *= Combat.cfg("web-frequency", 1.0) * (0.55 + 0.45 * c.prof.skill) * Math.min(1.3, 0.6 + c.prof.webAff * 0.5) * (0.6 + c.prof.utility * 0.8);
        if (why == null || c.rng.nextDouble() >= p) return;
        // where: where their feet WILL be by the time the web is down (reaction + turning + ping), read from how they've been moving
        Location tl0 = c.target.getLocation();
        Block b = predictFeet(tl0, tv, 3 + c.prof.reactionTicks / 5 + c.pingTicks());
        if (b == null) b = tl0.getBlock();
        if (!Crosshair.free(b) || c.me.getLocation().getBlock().equals(b) || !hasSupport(b)) return;     // never itself, never in mid-air
        if (c.me.getEyeLocation().distance(b.getLocation().add(0.5, 0.3, 0.5)) > 4.6) return;          // block reach
        if (Crosshair.find(c.me, c.me.getEyeLocation().toVector(), b, c.yaw, c.pitch) == null) return;       // nothing there it could click: somebody is standing in the way
        webbed();
        c.log("WEB (" + why + ") at " + b.getX() + "," + b.getY() + "," + b.getZ() + " dist=" + Combat.fmt(dist));
        trap.web((org.bukkit.entity.LivingEntity) c.target, b, c.prof.reactionTicks / 5 + c.rng.nextInt(2));    // scrolls to the web, looks at the spot, clicks (see Trapper)
    }

    /**
     * The block their feet will be in after `ticks`, from their real movement - skilled NPCs read it well, others less so.
     * Follows steps up/down; null if there's nowhere a web could go.
     */
    Block predictFeet(Location from, Vector vel, int ticks) {
        double lead = ticks * (0.45 + 0.55 * c.prof.skill);
        double err = (1 - c.prof.skill) * 0.6;
        Location at = from.clone().add(vel.getX() * lead + (c.rng.nextDouble() - 0.5) * err, 0, vel.getZ() * lead + (c.rng.nextDouble() - 0.5) * err);
        for (int dy : new int[]{0, 1, -1}) {
            Block b = at.clone().add(0, dy, 0).getBlock();
            if (Crosshair.free(b) && hasSupport(b)) return b;
        }
        return null;
    }

    // ------------------------------------------------------------------ wind charges
    /** Wind charges are only used in the air, to open a gap (see createGap) - never on the ground, never offensively. */
    private void tryWind(double dist, double frac) { }

    private boolean edgeNear(Entity t, Vector away) {
        Location l = t.getLocation();
        World w = l.getWorld();
        for (int i = 1; i <= 2; i++) {
            int x = (int) Math.floor(l.getX() + away.getX() * i * 1.2), z = (int) Math.floor(l.getZ() + away.getZ() * i * 1.2);
            if (!w.isChunkLoaded(x >> 4, z >> 4)) return false;
            boolean ground = false;
            for (int dy = 1; dy <= 4 && !ground; dy++) ground = w.getBlockAt(x, l.getBlockY() - dy, z).getType().isSolid();
            if (!ground) return true;
        }
        return false;
    }

    private void launchWind(Vector point) {
        c.brainRef().launched(60);
        if (healing) return;
        c.lowerShield();
        PlayerInventory inv = inv();
        int slot = Gear.findSlot(inv, Material.WIND_CHARGE);
        if (slot < 0) return;
        windCd = c.now + 30 + c.rng.nextInt(20);
        long delay = 6 + c.prof.reactionTicks / 4 + c.rng.nextInt(3);          // long enough to turn the head towards the blast
        throwUntil = c.now + delay + 10;
        Gear.hold(inv, slot);
        Vector d0 = point.clone().subtract(c.me.getEyeLocation().toVector());
        if (d0.lengthSquared() > 0.01) { d0.normalize(); c.forceAim(yawOf(d0), pitchOf(d0), (int) delay + 3); }
        later(delay, () -> {
            if (!c.me.isValid()) return;
            Vector dir = point.clone().subtract(c.me.getEyeLocation().toVector());
            if (dir.lengthSquared() < 0.01) return;
            dir.normalize();
            c.forceAim(yawOf(dir), pitchOf(dir), 3);
            c.me.launchProjectile(WindCharge.class, dir.clone().multiply(1.5));
            c.log("WIND CHARGE (airborne=" + !c.grounded() + ")");
            throwSound("entity.wind_charge.throw");
            Gear.consume(c.me.getInventory(), c.me.getInventory().getHeldItemSlot(), 1);
            c.me.setCooldown(Material.WIND_CHARGE, 10);
            c.me.swingMainHand();
            c.restoreWeaponLater(8);
        });
    }

    /** Fallback when explosion knockback doesn't move a server-side NPC: give the launch ourselves. */
    void windHit(Location at) {
        final Player p = c.me;
        if (p == null) return;
        c.brainRef().launched(60);
        if (falling) p.setFallDistance(0f);
        later(2, () -> {
            if (!p.isValid() || p.getWorld() != at.getWorld() || p.getLocation().distance(at) > 3.0) return;
            Vector v = p.getVelocity();
            if (v.length() > 0.45) return;                                         // vanilla already launched us
            Vector away = p.getLocation().toVector().subtract(at.toVector()).setY(0);
            if (away.lengthSquared() < 0.01) away = new Vector(0, 0, 0); else away.normalize().multiply(0.7);
            away.setY(0.75);
            p.setVelocity(v.add(away));
            if (falling) p.setFallDistance(0f);
        });
    }

    // ------------------------------------------------------------------ ender pearls
    private Location safeSpot(World w, double x, double z, int y0) {
        int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
        if (!w.isChunkLoaded(bx >> 4, bz >> 4)) return null;
        for (int dy = 3; dy >= -8; dy--) {
            int y = y0 + dy;
            Block floor = w.getBlockAt(bx, y - 1, bz), feet = floor.getRelative(BlockFace.UP), head = feet.getRelative(BlockFace.UP);
            Material fm = floor.getType();
            if (!fm.isSolid() || fm == Material.MAGMA_BLOCK || fm == Material.CACTUS || lavaNear(floor)) continue;
            if (!feet.isPassable() || feet.isLiquid() || !head.isPassable() || head.isLiquid()) continue;
            return new Location(w, bx + 0.5, y, bz + 0.5);
        }
        return null;
    }

    private Location landingNear(Location goal) {
        Vector back = c.me.getLocation().toVector().subtract(goal.toVector()).setY(0);
        if (back.lengthSquared() < 0.01) return null;
        back.normalize().multiply(2.0);
        return safeSpot(goal.getWorld(), goal.getX() + back.getX(), goal.getZ() + back.getZ(), goal.getBlockY());
    }

    private Location escapeSpot() {
        Location here = c.me.getLocation();
        Vector away = here.toVector().subtract(c.target.getLocation().toVector()).setY(0);
        if (away.lengthSquared() < 0.01) return null;
        away.normalize();
        for (int k = 0; k < 6; k++) {
            Vector d = away.clone().rotateAroundY((k - 2.5) * 0.35);
            double dist = 14 + c.rng.nextInt(9);
            Location spot = safeSpot(here.getWorld(), here.getX() + d.getX() * dist, here.getZ() + d.getZ() * dist, here.getBlockY());
            if (spot == null) continue;
            Vector dir = spot.toVector().add(new Vector(0, 1, 0)).subtract(c.me.getEyeLocation().toVector());
            if (here.getWorld().rayTraceBlocks(c.me.getEyeLocation(), dir.clone().normalize(), dir.length(), FluidCollisionMode.NEVER, true) == null) return spot;
        }
        return null;
    }

    /** Chase pearl: only if this chase decided to pearl, only ONE per chase, never at short range unless hard-aggroing. */
    private void tryPearl(double dist, double frac) {
        long now = c.now;
        PlayerInventory inv = inv();
        if (now < pearlCd || c.target == null || c.me.getCooldown(Material.ENDER_PEARL) > 0 || Gear.findSlot(inv, Material.ENDER_PEARL) < 0) return;
        if (c.wings() || !c.chasePearlReady(dist) || dist > 90 || c.me.getHealth() <= Combat.cfg("pearl-damage", 5) + 3) return;
        Location spot = landingNear(c.target.getLocation());
        if (spot == null) return;
        c.chasePearlUsed = true;
        throwPearl(spot);
    }

    /** Unreachable target while chasing: the same single chase pearl (if this chase decided to pearl), otherwise it bridges / walks. */
    private boolean tryPearlTo(Location goal) {
        long now = c.now;
        PlayerInventory inv = inv();
        if (now < pearlCd || Gear.findSlot(inv, Material.ENDER_PEARL) < 0 || c.me.getHealth() <= Combat.cfg("pearl-damage", 5) + 3) return false;
        if (c.wings() || c.state != Combat.State.PURSUE || !c.chaseDecided || !c.chasePearl || c.chasePearlUsed) return false;
        Location spot = landingNear(goal);
        if (spot == null) return false;
        c.chasePearlUsed = true;
        throwPearl(spot);
        return true;
    }

    private void throwPearl(Location spot) {
        if (healing) return;
        c.lowerShield();
        PlayerInventory inv = inv();
        int slot = Gear.findSlot(inv, Material.ENDER_PEARL);
        if (slot < 0) return;
        final Vector target = spot.toVector().add(new Vector(0, 0.3, 0));
        Vector dir0 = Ballistics.solve(c.me.getEyeLocation().toVector(), target, 1.5, 0.03, 0.99);
        if (dir0 == null) return;
        pearlCd = c.now + 120 + c.rng.nextInt(60);
        long delay = 8 + c.prof.reactionTicks / 3 + c.rng.nextInt(4);            // long enough to actually turn the head that way
        throwUntil = c.now + delay + 10;
        Gear.hold(inv, slot);
        c.forceAim(yawOf(dir0), pitchOf(dir0), (int) delay + 3);                 // looks in the direction it is about to throw
        later(delay, () -> {
            if (!c.me.isValid()) return;
            Vector dir = Ballistics.solve(c.me.getEyeLocation().toVector(), target, 1.5, 0.03, 0.99);
            if (dir == null) { c.restoreWeaponLater(2); return; }
            double err = c.prof.elite ? 0 : (1 - c.prof.skill) * 0.035 + (c.rng.nextDouble() < c.prof.mistake ? 0.12 : 0);   // now and then a bad throw
            dir.add(new Vector((c.rng.nextDouble() - 0.5) * err, (c.rng.nextDouble() - 0.5) * err, (c.rng.nextDouble() - 0.5) * err)).normalize();
            c.forceAim(yawOf(dir), pitchOf(dir), 3);
            c.me.launchProjectile(EnderPearl.class, dir.clone().multiply(1.5));
            c.log("PEARL thrown (state=" + c.state + ")");
            throwSound("entity.ender_pearl.throw");
            Gear.consume(c.me.getInventory(), c.me.getInventory().getHeldItemSlot(), 1);
            c.me.setCooldown(Material.ENDER_PEARL, 20);
            c.me.swingMainHand();
            c.restoreWeaponLater(12);
        });
    }

    /** Fallback: a server-side NPC may not get teleported by vanilla pearl code, so do it (with the 5 damage) if needed. */
    void pearlLanded(Location at, Projectile pearl) {
        final Player p = c.me;
        if (p == null) return;
        final Location dest = at.clone().add(0, 0.1, 0);
        later(1, () -> {
            if (!p.isValid()) return;
            if (p.getWorld() == dest.getWorld() && p.getLocation().distance(dest) < 4.5) return;     // vanilla already teleported us
            Location safe = dest.clone();
            for (int i = 0; i < 3 && !safe.getBlock().isPassable(); i++) safe.add(0, 1, 0);
            safe.setYaw(p.getLocation().getYaw());
            safe.setPitch(p.getLocation().getPitch());
            c.brain.npc().teleport(safe, PlayerTeleportEvent.TeleportCause.ENDER_PEARL);
            p.damage(Combat.cfg("pearl-damage", 5));
            p.getWorld().playSound(safe, "entity.player.teleport", SoundCategory.PLAYERS, 1f, 1f);
            if (pearl.isValid()) pearl.remove();
        });
    }

    // ------------------------------------------------------------------ bow
    void ranged() {
        Player p = c.me;
        long now = c.now;
        PlayerInventory inv = p.getInventory();
        if (c.target == null || Gear.count(inv, Weapons::isArrow) == 0) { cancelDraw(); return; }
        double dist = Combat.dist(p, c.target);
        if (dist < 5.0 || !c.visible) { cancelDraw(); return; }                     // too close: weapon choice goes back to melee
        if (!drawing) {
            if (now < nextShot) return;
            drawing = true;
            drawStart = now;
            drawTicks = 16 + c.rng.nextInt(7);
            if (!AnimUtil.setUsingHeldItem(c.brain.npc(), true)) AnimUtil.play(p, "START_USE_MAINHAND_ITEM");
            return;
        }
        if (now - drawStart >= drawTicks) shoot();
    }

    private void cancelDraw() {
        if (!drawing) return;
        drawing = false;
        AnimUtil.setUsingHeldItem(c.brain.npc(), false);
        AnimUtil.play(c.me, "STOP_USE_ITEM");
    }

    private void shoot() {
        Player p = c.me;
        long now = c.now;
        double power = Math.min(1.0, (now - drawStart) / 20.0), speed = 3.0 * power;
        drawing = false;
        AnimUtil.setUsingHeldItem(c.brain.npc(), false);
        AnimUtil.play(p, "STOP_USE_ITEM");
        Vector eye = p.getEyeLocation().toVector();
        double flight = Combat.dist(p, c.target) / Math.max(0.5, speed * 0.85);
        Vector lead = c.targetVel().multiply(flight * (0.4 + 0.6 * c.prof.skill));
        Vector aim = c.target.getLocation().toVector().add(new Vector(0, c.target.getHeight() * 0.65, 0)).add(lead);
        Vector dir = Ballistics.solve(eye, aim, speed, 0.05, 0.99);
        nextShot = now + 14 + c.rng.nextInt(16) + (int) ((1 - c.prof.skill) * 14);
        if (dir == null) return;
        double spread = c.prof.elite ? 0.0 : (1 - c.prof.skill) * 0.05 + 0.008;
        dir.add(new Vector((c.rng.nextDouble() - 0.5) * spread, (c.rng.nextDouble() - 0.5) * spread, (c.rng.nextDouble() - 0.5) * spread)).normalize();
        Arrow a = p.launchProjectile(Arrow.class, dir.multiply(speed));
        p.getWorld().playSound(p.getLocation(), "entity.arrow.shoot", SoundCategory.PLAYERS, 1.0f,
                (float) (1.0 / (c.rng.nextFloat() * 0.4 + 1.2) + power * 0.5));          // vanilla bow release sound
        a.setCritical(power >= 0.99);
        a.setPickupStatus(AbstractArrow.PickupStatus.DISALLOWED);
        int s = Gear.findSlot(p.getInventory(), Weapons::isArrow);
        if (s >= 0) Gear.consume(p.getInventory(), s, 1);
    }

    // ------------------------------------------------------------------ bridging
    boolean tryBridgeOrPearl(Location goal) {
        long now = c.now;
        if (bridging) { bridgeTick(); return true; }
        if (now >= reachCheckAt) { reachCheckAt = now + 30 + c.rng.nextInt(20); reachable = c.brain.canReach(goal); }
        if (reachable) return false;
        if (tryEscapeTrap()) return true;                                      // stuck in a hole / cave pocket: wind charge or pearl out
        PlayerInventory inv = inv();
        double dist = c.me.getLocation().distance(goal);
        boolean riskOk = hpFrac() > c.prof.retreatAt + 0.15 && now - c.lastHurtTick > 40;
        if (c.prof.has(0.3) && Gear.count(inv, Gear::placeable) >= 6 && riskOk && dist < 40 && c.rng.nextDouble() < 0.35 + 0.5 * c.prof.skill) {
            Location edge = findGapEdge(c.me.getLocation(), goal);
            if (edge != null) {
                if (c.me.getLocation().distance(edge) > 1.8) {
                    Navigator nav = c.brain.navigator();
                    nav.getLocalParameters().distanceMargin(0.8);
                    nav.setTarget(edge);
                    return true;
                }
                startBridge(goal);
                return true;
            }
        }
        return tryPearlTo(goal);
    }

    private Location groundNear(World w, int bx, int bz, int y0) {
        int[] order = {0, -1, -2, -3, 1};
        for (int dy : order) {
            int y = y0 + dy;
            Block floor = w.getBlockAt(bx, y - 1, bz), feet = floor.getRelative(BlockFace.UP), head = feet.getRelative(BlockFace.UP);
            if (floor.getType().isSolid() && feet.isPassable() && head.isPassable()) return new Location(w, bx + 0.5, y, bz + 0.5);
        }
        return null;
    }

    /** Walks the straight line to the goal: where does ground stop, and does it resume on the other side? */
    private Location findGapEdge(Location from, Location goal) {
        World w = from.getWorld();
        Vector d = goal.toVector().subtract(from.toVector()).setY(0);
        double len = d.length();
        if (len < 3) return null;
        d.normalize();
        Location lastGround = null, edge = null;
        for (double s = 0; s <= Math.min(len, 40); s += 1.0) {
            int bx = (int) Math.floor(from.getX() + d.getX() * s), bz = (int) Math.floor(from.getZ() + d.getZ() * s);
            if (!w.isChunkLoaded(bx >> 4, bz >> 4)) return null;
            Location g = groundNear(w, bx, bz, from.getBlockY());
            if (g != null) {
                if (edge != null) return edge;                                          // ground resumes after the gap: bridgeable
                lastGround = g;
            } else if (edge == null && lastGround != null) edge = lastGround;
        }
        return null;
    }

    private void startBridge(Location goal) {
        Vector d = goal.toVector().subtract(c.me.getLocation().toVector()).setY(0);
        bridgeDir = Math.abs(d.getX()) > Math.abs(d.getZ()) ? new Vector(Math.signum(d.getX()), 0, 0) : new Vector(0, 0, Math.signum(d.getZ()));
        bridgeGoal = goal.clone();
        bridging = true;
        bridgePlaced = 0;
        placed.clear();
        bridgeStartAt = c.now;
        bridgeNext = c.now + 4;
        bridgeReachAt = c.now + 25;
        c.brain.setManualSneak(true);
    }

    private void stopBridge() {
        bridging = false;
        c.brain.setManualSneak(false);
        c.restoreWeaponLater(4);
    }

    void bridgeTick() {
        Player p = c.me;
        long now = c.now;
        PlayerInventory inv = p.getInventory();
        if (c.target == null || now - c.lastHurtTick < 12 || hpFrac() < 0.35 || bridgePlaced >= 48 || Gear.placeableSlot(inv) < 0 || now - bridgeStartAt > 20 * 45) { stopBridge(); return; }
        if (now >= bridgeReachAt) {
            bridgeReachAt = now + 25;
            if (c.brain.canReach(c.target.getLocation())) { stopBridge(); return; }          // a path exists now: stop building
        }
        int dx = (int) Math.signum(bridgeDir.getX()), dz = (int) Math.signum(bridgeDir.getZ());
        Block below = p.getLocation().getBlock().getRelative(BlockFace.DOWN);
        Block ahead = below.getRelative(dx, 0, dz);
        c.forceAim(yawOf(bridgeDir), 78f, 2);                                                  // looks down the bridge like a real bridger
        if (!ahead.getType().isSolid()) {
            if (!Cleanup.spare(ahead)) { stopBridge(); return; }
            if (now >= bridgeNext) {
                int slot = Gear.placeableSlot(inv);
                Gear.hold(inv, slot);
                ItemStack held = inv.getItemInMainHand();
                if (Gear.isAir(held)) return;
                BlockData old = ahead.getBlockData();
                ahead.setType(held.getType());
                Gear.consume(inv, inv.getHeldItemSlot(), 1);
                p.swingMainHand();
                sound(ahead);
                placed.add(ahead);
                Cleanup.trackReplace(ahead, old, (long) (Combat.cfg("cleanup-seconds", 60) * 20));
                bridgePlaced++;
                bridgeNext = now + 5 + c.rng.nextInt(4) + (int) ((1 - c.prof.skill) * 5);
            }
        } else {
            if (bridgePlaced > 0 && !placed.contains(ahead)) { stopBridge(); return; }          // reached natural ground on the other side
            Vector v = p.getVelocity();
            v.setX(dx * 0.1);
            v.setZ(dz * 0.1);
            p.setVelocity(v);
        }
    }

    // ------------------------------------------------------------------ aiming helpers
    private boolean aimedAt(Vector point, double tolDeg) {
        Vector d = point.clone().subtract(c.me.getEyeLocation().toVector());
        if (d.lengthSquared() < 0.01) return true;
        d.normalize();
        float wantPitch = pitchOf(d);
        float dy = Math.abs(HeadUtil.wrap(yawOf(d) - c.yaw)), dp = Math.abs(wantPitch - c.pitch);
        if (Math.abs(wantPitch) > 70) dy = 0;                                  // looking (almost) straight down/up: yaw doesn't matter
        return dy <= tolDeg && dp <= tolDeg;
    }

    /** Turn towards a point; the action only happens once the head really points there (gives up if it never lines up). */
    private void aimThen(Vector point, int ticksLeft, Runnable action) {
        if (!c.me.isValid()) return;
        Vector d = point.clone().subtract(c.me.getEyeLocation().toVector());
        if (d.lengthSquared() > 0.01) { d.normalize(); c.forceAim(yawOf(d), pitchOf(d), 4); }
        if (aimedAt(point, 14)) { action.run(); return; }
        if (ticksLeft <= 0) return;
        later(2, () -> aimThen(point, ticksLeft - 2, action));
    }

    private static boolean hasSupport(Block b) {
        for (BlockFace f : new BlockFace[]{BlockFace.DOWN, BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST, BlockFace.UP})
            if (b.getRelative(f).getType().isSolid()) return true;
        return false;
    }

    private static boolean lavaNear(Block b) {
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) for (int dy = -1; dy <= 1; dy++)
            if (b.getRelative(dx, dy, dz).getType() == Material.LAVA) return true;
        return false;
    }

    /** Lava, fire, a cliff or the void within the next few blocks in the direction the NPC is walking? */
    boolean hazardAhead() {
        Location l = c.me.getLocation();
        World w = l.getWorld();
        Vector d = Combat.dirOf(l.getYaw(), 0).setY(0);
        if (d.lengthSquared() < 1e-4) return false;
        d.normalize();
        for (int s = 1; s <= 4; s++) {
            int x = (int) Math.floor(l.getX() + d.getX() * s), z = (int) Math.floor(l.getZ() + d.getZ() * s), y = l.getBlockY();
            if (!w.isChunkLoaded(x >> 4, z >> 4)) return true;
            Material feet = w.getBlockAt(x, y, z).getType(), below = w.getBlockAt(x, y - 1, z).getType();
            if (feet == Material.LAVA || feet == Material.FIRE || feet == Material.SOUL_FIRE || below == Material.LAVA || below == Material.MAGMA_BLOCK
                    || Ground.portal(feet) || Ground.portal(below) || Ground.portal(w.getBlockAt(x, y + 1, z).getType())) return true;
            if (s >= 2) {
                boolean ground = false;
                for (int i = 1; i <= 5 && !ground; i++) {
                    Block g = w.getBlockAt(x, y - i, z);
                    ground = g.getType().isSolid() || (g.isLiquid() && g.getType() != Material.LAVA);
                }
                if (!ground) return true;                                      // cliff or void
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ opening a gap (instead of backing up forever)
    void createGap(double dist, double frac) {
        long now = c.now;
        if (now < gapCd || throwing() || healing || trap.busy()) return;
        gapCd = now + 25 + c.rng.nextInt(25);
        PlayerInventory inv = inv();
        if (c.wings() && c.target != null && c.brain.flight.getAway(c.target)) { c.gapUntil = now + 60; return; }   // elytra soldier: up and away
        boolean pearl = !c.wings() && c.prof.has(0.35) && now >= pearlCd && c.me.getCooldown(Material.ENDER_PEARL) <= 0
                && Gear.findSlot(inv, Material.ENDER_PEARL) >= 0 && c.me.getHealth() > Combat.cfg("pearl-damage", 5) + 1.5;
        boolean wind = c.prof.has(0.4) && now >= windCd && c.me.getCooldown(Material.WIND_CHARGE) <= 0 && Gear.findSlot(inv, Material.WIND_CHARGE) >= 0;
        boolean lunge = c.prof.has(0.7) && now >= lungeCd && Weapons.bestSlot(inv, Weapons.Kind.SPEAR) >= 0;   // pros: lunge swap out of trouble
        if (!pearl && !wind && !lunge) return;                                 // nothing to open a gap with: Combat fights on defensively instead
        boolean low = frac <= c.prof.healAt + 0.1;
        if (!c.prof.has(0.75) && c.rng.nextDouble() >= Math.min(0.95, (0.25 + (1 - frac) * 0.6) * Math.min(1.5, c.prof.utility * 1.6))) return;   // high tiers always make the gap when they de-aggro
        double pw = pearl ? c.prof.pearlAff * (low ? 1.4 : 1.0) : 0, ww = wind ? c.prof.windAff * 0.5 : 0, lw = lunge ? 0.9 : 0;   // every NPC weighs it differently
        double r = c.rng.nextDouble() * (pw + ww + lw);
        if (r < pw) {
            Location spot = escapeSpot();
            if (spot != null) { throwPearl(spot); c.gapUntil = now + 60; return; }
            if (!wind && !lunge) return;
        }
        Vector me = c.me.getLocation().toVector();
        Vector toE = c.target.getLocation().toVector().subtract(me).setY(0);
        if (toE.lengthSquared() < 0.01) return;
        toE.normalize();
        if (r >= pw + ww && lunge) { lungeAway(toE); c.gapUntil = now + 40; return; }
        if (!wind) return;
        windGap(toE);
        c.gapUntil = now + 50;
    }

    /** Spear Lunge swap: turn away from the enemy, lunge out of reach, then swap back to the normal weapon. */
    private void lungeAway(Vector toEnemy) {
        c.brainRef().launched(60);
        c.lowerShield();
        PlayerInventory inv = inv();
        int spear = Weapons.bestSlot(inv, Weapons.Kind.SPEAR);
        if (spear < 0) return;
        lungeCd = c.now + 100;
        final Vector away = toEnemy.clone().multiply(-1);
        long delay = 3 + c.prof.reactionTicks / 4;
        throwUntil = c.now + delay + 8;
        Gear.hold(inv, spear);
        c.forceAim(yawOf(away), -3f, (int) delay + 2);                           // faces the way it is about to lunge
        later(delay, () -> {
            if (!c.me.isValid()) return;
            c.me.swingMainHand();
            c.lunge(away, 1.0);
            c.restoreWeaponLater(3);                                             // the swap back
        });
    }

    void cuePotions(long at) { potCueAt = at; }

    /** Can it open a gap right now (pearl, wind charge in the air, or a spear lunge)? */
    boolean canGap() {
        long now = c.now;
        PlayerInventory inv = inv();
        if (c.brain.mount.riding() || (c.wings() && c.brain.flight.canGo())) return true;
        boolean pearl = !c.wings() && c.prof.has(0.35) && now >= pearlCd && c.me.getCooldown(Material.ENDER_PEARL) <= 0
                && Gear.findSlot(inv, Material.ENDER_PEARL) >= 0 && c.me.getHealth() > Combat.cfg("pearl-damage", 5) + 1.5;
        boolean wind = c.prof.has(0.4) && now >= windCd && c.me.getCooldown(Material.WIND_CHARGE) <= 0 && Gear.findSlot(inv, Material.WIND_CHARGE) >= 0;
        boolean lunge = c.prof.has(0.7) && now >= lungeCd && Weapons.bestSlot(inv, Weapons.Kind.SPEAR) >= 0;
        return pearl || wind || lunge;
    }

    /** Wind-charge gap: in the air (jumping first if needed), blast just below and toward the enemy - it throws us away and up. */
    private void windGap(Vector toEnemy) {
        final double ex = toEnemy.getX(), ez = toEnemy.getZ();
        Runnable fire = () -> {
            if (!c.me.isValid()) return;
            Location l = c.me.getLocation();
            launchWind(new Vector(l.getX() + ex * 0.8, l.getY() - 0.4, l.getZ() + ez * 0.8));
        };
        if (c.grounded()) { c.hop(); later(1, fire); } else fire.run();
    }

    // ------------------------------------------------------------------ potions and golden apples when it is safe
    private int buffSlot() {
        int sp = buffSlotOf(Material.SPLASH_POTION);                             // splash potions until they run out,
        return sp >= 0 ? sp : buffSlotOf(Material.POTION);                       // then drinkable ones
    }

    private int buffSlotOf(Material mat) {
        return Gear.findSlot(inv(), it -> {
            if (it.getType() != mat || !(it.getItemMeta() instanceof PotionMeta pm) || pm.getBasePotionType() == null) return false;
            PotionType pt = pm.getBasePotionType();
            String n = pt.name();
            if (n.contains("HEALING")) return false;
            boolean buff = n.contains("STRENGTH") || n.contains("SWIFTNESS") || n.contains("FIRE_RESISTANCE") || n.contains("REGENERATION")
                    || n.contains("LEAPING") || n.contains("WATER_BREATHING") || n.contains("SLOW_FALLING");
            if (!buff) return false;
            List<PotionEffect> fx = pt.getPotionEffects();
            return !fx.isEmpty() && !c.me.hasPotionEffect(fx.get(0).getType());            // only if it doesn't have that effect yet
        });
    }

    private void topUp() {
        long now = c.now;
        Player p = c.me;
        PlayerInventory inv = inv();
        // potted up because an enemy came near? then go for it right after the last potion
        if (potEngage != null && !healing && !throwing() && (buffSlot() < 0 || now > consumeCd + 200)) {
            Entity e = potEngage;
            potEngage = null;
            if (e.isValid() && !e.isDead()) c.alertTarget(e);
        }
        boolean cued = potCueAt > 0 && now >= potCueAt;
        if (!cued && now % 10 != c.brain.npc().getId() % 10) return;              // staggered: cheap with 100 NPCs
        if (healing || throwing() || bridging || falling || c.shieldUp || drawing || trap.busy()) return;
        if (c.state == Combat.State.HEAL || c.state == Combat.State.RETREAT) return;

        // 1) potions: ONLY in combat or when an enemy is near. Splash first, drinkable once those are gone. Works while walking.
        Entity hostile = c.target != null ? c.target : c.nearestHostile(Combat.cfg("pot-range", 120));
        if (hostile != null && (cued || now >= consumeCd) && Combat.dist(p, hostile) > 8) {
            int pot = buffSlot();
            if (pot >= 0) {
                if (c.target == null && !cued && plugin().brains().potCue(c, hostile)) return;   // the whole team pots up at (almost) the same time
                if (cued || c.rng.nextDouble() < 0.5 * c.prof.potAff) {
                    potCueAt = 0;
                    if (c.target == null) potEngage = hostile;
                    startConsume(pot);
                    consumeCd = healEnd + 20 + c.rng.nextInt(40);                    // slowly: one potion at a time
                    return;
                }
                consumeCd = now + 15;
                return;
            }
        }
        // 2) XP bottles to mend damaged armor while nobody is on it (high tiers refill between engagements)
        Entity threat = c.target != null ? c.target : c.nearestHostile(14);
        double threatDist = threat == null ? 999 : Combat.dist(p, threat);
        if (now >= consumeCd && now - c.lastHurtTick >= 80 && threatDist >= 12 && mend()) return;
        // 3) staying healthy between exchanges (not hit for 3 s, enemy not right on top of it)
        //    - absorption gone while a fight is on: gapple it back - absorption never regenerates by itself
        //    - hurt with hunger/saturation low: gapple (4 hunger, 9.6 saturation) switches on fast regen (1 HP every 0.5 s at 20 hunger)
        //    - hunger under 18: natural regen has stopped - eat something
        //    - already full hunger + saturation and only a bit hurt: fast regen is doing the work, don't waste an apple
        if (now < consumeCd || now - c.lastHurtTick < 60) return;
        if (threatDist < 8) return;
        int gap = Gear.findSlot(inv, Material.GOLDEN_APPLE);
        int food = p.getFoodLevel();
        float sat = p.getSaturation();
        double hp = p.getHealth(), max = p.getMaxHealth();
        boolean hurt = hp < max * 0.98;
        boolean fightOn = c.target != null || c.nearestHostile(60) != null;
        boolean absorbGone = p.getAbsorptionAmount() <= 0.1;
        boolean wantAbsorb = c.prof.has(0.6) && fightOn && absorbGone && Gear.count(inv, Material.GOLDEN_APPLE) >= 2;
        boolean fastRegenOn = food >= 20 && sat >= 2;
        boolean wantSat = hurt && (!fastRegenOn || hp < max * 0.6);
        boolean beginnerEat = hurt && !c.prof.has(0.5);                          // beginners just eat an apple whenever they are hurt
        boolean waste = !hurt && !absorbGone && c.rng.nextDouble() < c.prof.mistake * 0.01;   // and occasionally waste one
        int meal0 = Gear.findSlot(inv, CombatUtil::ordinaryFood);
        if (meal0 >= 0 && food < 20 && !wantAbsorb && hp >= max * 0.6 && (food < 18 || wantSat || hurt)) {   // food it already carries comes first:
            startConsume(meal0);                                                // gapples are saved for absorption and real danger
            consumeCd = healEnd + 30 + c.rng.nextInt(30);
            return;
        }
        if (gap >= 0 && (wantAbsorb || wantSat || beginnerEat || waste || (food < 18 && meal0 < 0))) {
            startConsume(gap);
            consumeCd = healEnd + 30 + c.rng.nextInt(30);
            return;
        }
        if (food < 18 || (food < 20 && hurt)) {                                 // ordinary food keeps hunger up (can't be eaten at full hunger)
            int meal = Gear.findSlot(inv, CombatUtil::ordinaryFood);
            if (meal >= 0) { startConsume(meal); consumeCd = healEnd + 30 + c.rng.nextInt(30); }
        }
    }

    // ------------------------------------------------------------------ XP bottles (mending)
    private static Enchantment mendingEnch() { return Enchantment.getByKey(NamespacedKey.minecraft("mending")); }

    private int armorDamage() {
        Enchantment m = mendingEnch();
        int total = 0;
        for (ItemStack it : c.me.getInventory().getArmorContents())
            if (!Gear.isAir(it) && m != null && it.getEnchantmentLevel(m) > 0 && it.getItemMeta() instanceof org.bukkit.inventory.meta.Damageable dm) total += dm.getDamage();
        return total;
    }

    private boolean armorNeedsMending() {
        Enchantment m = mendingEnch();
        for (ItemStack it : c.me.getInventory().getArmorContents()) {
            if (Gear.isAir(it) || m == null || it.getEnchantmentLevel(m) <= 0 || !(it.getItemMeta() instanceof org.bukkit.inventory.meta.Damageable dm)) continue;
            int max = it.getType().getMaxDurability();
            if (max > 0 && dm.getDamage() > max * 0.25) return true;
        }
        return false;
    }

    /** Throws one bottle o' enchanting at its feet (looks down, swings, sound). If the XP doesn't reach the NPC, repairs the armor directly. */
    private boolean mend() {
        if (!c.prof.has(0.4) || !armorNeedsMending()) return false;
        PlayerInventory inv = inv();
        int slot = Gear.findSlot(inv, Material.EXPERIENCE_BOTTLE);
        if (slot < 0) return false;
        Gear.hold(inv, slot);
        c.itemSwapUntil = c.now + 10;
        final Player p = c.me;
        final int before = armorDamage();
        final Vector floor = p.getLocation().toVector().add(new Vector(0, -0.8, 0));
        consumeCd = c.now + (c.prof.has(0.75) ? 3 : 6) + c.rng.nextInt(3);     // bottle after bottle, faster for pros
        aimThen(floor, 10, () -> {
            if (!p.isValid()) return;
            p.launchProjectile(ThrownExpBottle.class, new Vector((c.rng.nextDouble() - 0.5) * 0.05, -0.7, (c.rng.nextDouble() - 0.5) * 0.05));
            Gear.consumeMaterial(p.getInventory(), Material.EXPERIENCE_BOTTLE);
            p.swingMainHand();
            throwSound("entity.experience_bottle.throw");
            later(15, () -> {
                if (!p.isValid() || armorDamage() < before) return;            // vanilla mending already repaired it
                int points = 14;                                               // ~7 XP per bottle, 2 durability per XP point
                Enchantment m = mendingEnch();
                for (ItemStack it : p.getInventory().getArmorContents()) {
                    if (points <= 0 || Gear.isAir(it) || m == null || it.getEnchantmentLevel(m) <= 0 || !(it.getItemMeta() instanceof org.bukkit.inventory.meta.Damageable dm)) continue;
                    int fix = Math.min(points, dm.getDamage());
                    dm.setDamage(dm.getDamage() - fix);
                    it.setItemMeta(dm);
                    points -= fix;
                }
                p.getInventory().setArmorContents(p.getInventory().getArmorContents());
            });
        });
        if (c.target == null || !armorNeedsMending()) c.restoreWeaponLater(12);
        return true;
    }

    // ------------------------------------------------------------------ swimming: breath meter, respiration, when to surface
    /** Depth strider level on the boots: cuts the water drag (swimming speed). */
    int depthStrider() {
        ItemStack boots = c.me.getInventory().getBoots();
        Enchantment e = Enchantment.getByKey(NamespacedKey.minecraft("depth_strider"));
        return boots == null || e == null ? 0 : boots.getEnchantmentLevel(e);
    }

    private int respiration(Player p) {
        ItemStack helmet = p.getInventory().getHelmet();
        Enchantment e = Enchantment.getByKey(NamespacedKey.minecraft("respiration"));
        return helmet == null || e == null ? 0 : helmet.getEnchantmentLevel(e);
    }

    private void swimTick() {
        Player p = c.me;
        if (!p.isInWater() || p.isInsideVehicle()) { swimUp = false; swimIgnore = false; return; }
        boolean submerged = p.getEyeLocation().getBlock().getType() == Material.WATER;
        Vector v = p.getVelocity();
        PotionEffectType wb = PotionEffectType.getByKey(NamespacedKey.minecraft("water_breathing"));
        PotionEffectType conduit = PotionEffectType.getByKey(NamespacedKey.minecraft("conduit_power"));
        boolean breathes = (wb != null && p.hasPotionEffect(wb)) || (conduit != null && p.hasPotionEffect(conduit));
        double air = breathes ? 9999 : p.getRemainingAir() * (1 + respiration(p));       // respiration: the air lasts (level+1) times longer
        int depth = 0;
        for (Block b = p.getEyeLocation().getBlock(); depth < 24 && b.getType() == Material.WATER; b = b.getRelative(BlockFace.UP)) depth++;
        double margin = c.prof.has(0.7) ? 25 : c.prof.has(0.4) ? 50 : 90;
        double need = depth * 4.5 + margin;                                              // time to swim up + a safety margin
        boolean fighting = c.target != null && Combat.dist(p, c.target) < 6 && hpFrac() > 0.5;
        boolean surface = !breathes && submerged && air <= need * (fighting ? 0.8 : 1.0);   // breath first - unless a kill is right there
        if (surface && !swimUp) { swimUp = true; swimIgnore = c.rng.nextDouble() < c.prof.mistake * 0.5 && air > 90; }   // beginners sometimes leave it too late
        if (!surface) { swimUp = false; swimIgnore = false; }
        if (swimIgnore && air > 40) surface = false;
        if (surface) v.setY(Math.max(v.getY(), 0.2));                                    // swim up for air
        else if (!submerged && v.getY() < 0.0) v.setY(0.03);                             // float at the surface
        else if (submerged && c.target != null && c.target.getLocation().getY() > p.getLocation().getY() + 1) v.setY(Math.max(v.getY(), 0.12));
        else if (submerged && fighting && c.prof.has(0.6) && c.target.getLocation().getY() >= p.getLocation().getY() - 0.5) v.setY(Math.max(v.getY(), 0.15));   // pros fight at the surface (air, and it is where the fight is)
        if (c.target != null && !c.prof.has(0.4) && c.rng.nextDouble() < 0.5) v.setY(v.getY() + (c.rng.nextDouble() - 0.5) * 0.14);   // beginners flail around in the water
        p.setVelocity(v);
    }

    // ------------------------------------------------------------------ chasing: ice (or any solid block) under the feet
    boolean iceBoost() { return c.now < iceBoostUntil; }

    void iceTick() {
        Player p = c.me;
        long now = c.now;
        if (c.state != Combat.State.PURSUE) { iceDecided = false; return; }
        PlayerInventory inv = inv();
        if (!iceDecided) {
            iceDecided = true;
            iceRun = c.rng.nextDouble() < Math.min(0.95, Combat.cfg("ice-chance", 0.6) * c.prof.iceAff)
                    && Gear.count(inv, Gear::ice) + Gear.count(inv, Gear::solidBlock) > 0;
        }
        if (!iceRun || now < iceNext || !c.grounded() || !c.brain.navigator().isNavigating()) return;
        int slot = Gear.findSlot(inv, Gear::ice);
        if (slot < 0) slot = Gear.findSlot(inv, Gear::solidBlock);                       // out of ice: any other solid block
        if (slot < 0) { iceRun = false; return; }
        Block under = p.getLocation().getBlock().getRelative(BlockFace.DOWN);
        Material um = under.getType();
        if (um == Material.ICE || um == Material.PACKED_ICE || um == Material.BLUE_ICE) { iceBoostUntil = now + 10; iceNext = now + 2; return; }
        if (!um.isAir() && !(um.isOccluding() && um.getHardness() >= 0 && Cleanup.spare(under))) return;   // only ordinary full blocks: no chests, no bedrock
        Material m = inv.getItem(slot).getType();
        BlockData old = under.getBlockData();
        under.setType(m);
        Gear.consume(inv, slot, 1);
        long ttl = (long) (Combat.cfg("cleanup-seconds", 60) * 20);
        Cleanup.trackReplace(under, old, ttl);
        sound(under);
        iceBoostUntil = now + 12;
        iceNext = now + 3 + c.rng.nextInt(3);                                            // spams a block every few ticks
    }

    // ------------------------------------------------------------------ trapped in a hole / cave: wind charge or pearl out
    private boolean inPit() {
        Location l = c.me.getLocation();
        World w = l.getWorld();
        int sides = 0;
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        for (int[] d : dirs) {
            boolean wall = true;
            for (int h = 0; h <= 2 && wall; h++) if (w.getBlockAt(l.getBlockX() + d[0], l.getBlockY() + h, l.getBlockZ() + d[1]).isPassable()) wall = false;
            if (wall) sides++;
        }
        return sides >= 3;
    }

    private Location pearlOutSpot() {
        Location here = c.me.getLocation();
        Vector toward = c.target == null ? new Vector(c.rng.nextDouble() - 0.5, 0, c.rng.nextDouble() - 0.5)
                : c.target.getLocation().toVector().subtract(here.toVector()).setY(0);
        if (toward.lengthSquared() < 0.01) toward = new Vector(1, 0, 0);
        toward.normalize();
        for (int k = 0; k < 8; k++) {
            Vector d = toward.clone().rotateAroundY((k % 2 == 0 ? 1 : -1) * (k / 2) * 0.5);
            double dist = 7 + c.rng.nextInt(8);
            Location spot = safeSpot(here.getWorld(), here.getX() + d.getX() * dist, here.getZ() + d.getZ() * dist, here.getBlockY() + 5);
            if (spot != null && Ballistics.solve(c.me.getEyeLocation().toVector(), spot.toVector().add(new Vector(0, 0.3, 0)), 1.5, 0.03, 0.99) != null) return spot;
        }
        return null;
    }

    boolean tryEscapeTrap() {
        long now = c.now;
        if (now < trapCd || throwing() || !inPit()) return false;
        trapCd = now + 80;
        PlayerInventory inv = inv();
        boolean wind = c.prof.has(0.4) && now >= windCd && Gear.findSlot(inv, Material.WIND_CHARGE) >= 0;
        boolean pearl = c.prof.has(0.35) && now >= pearlCd && Gear.findSlot(inv, Material.ENDER_PEARL) >= 0 && c.me.getHealth() > Combat.cfg("pearl-damage", 5) + 1.5;
        if (wind && (!pearl || c.rng.nextDouble() < 0.6)) {
            if (c.grounded()) c.hop();                                                     // in the air first, then straight up and out
            later(2, () -> { if (!c.me.isValid()) return; Location l = c.me.getLocation(); launchWind(new Vector(l.getX(), l.getY() - 0.3, l.getZ())); });
            return true;
        }
        if (pearl) {
            Location spot = pearlOutSpot();
            if (spot != null) { throwPearl(spot); return true; }
        }
        return false;
    }

    // ------------------------------------------------------------------ movement helpers
    /** Stops fighting movement from walking into lava, off cliffs, or into walls (jumping 1-block steps). */
    Vector safeMove(Vector wish) {
        if (wish.lengthSquared() < 1e-4) return wish;
        Location here = c.me.getLocation();
        World w = here.getWorld();
        Vector n = wish.clone().normalize();
        int nx = (int) Math.floor(here.getX() + n.getX() * 1.0), nz = (int) Math.floor(here.getZ() + n.getZ() * 1.0), y = here.getBlockY();
        if (!w.isChunkLoaded(nx >> 4, nz >> 4)) return new Vector(0, 0, 0);
        if (!Ground.underground(here) && Ground.underground(new Location(w, nx + 0.5, y, nz + 0.5)) && c.target != null && !Ground.underground(c.target.getLocation())) {
            c.strafeDir = -c.strafeDir;                                         // won't wander down into a cave while the fight is up here
            return new Vector(0, 0, 0);
        }
        Block feet = w.getBlockAt(nx, y, nz);
        Material fm = feet.getType();
        if (fm == Material.LAVA || fm == Material.FIRE || fm == Material.CACTUS || fm == Material.MAGMA_BLOCK || fm == Material.COBWEB || (c.shoreHold && fm == Material.WATER)
                || Ground.portal(fm) || Ground.portal(feet.getRelative(BlockFace.UP).getType()) || Ground.portal(feet.getRelative(BlockFace.DOWN).getType())) { c.strafeDir = -c.strafeDir; return new Vector(0, 0, 0); }
        if (!feet.isPassable()) {
            Block up = feet.getRelative(BlockFace.UP);
            if (up.isPassable() && up.getRelative(BlockFace.UP).isPassable() && c.grounded()) c.hop();
            else { c.strafeDir = -c.strafeDir; return new Vector(0, 0, 0); }
        }
        boolean ground = false;
        for (int i = 1; i <= 4 && !ground; i++) {
            Block g = w.getBlockAt(nx, y - i, nz);
            ground = g.getType().isSolid() || g.isLiquid();
        }
        if (!ground && c.rng.nextDouble() > c.prof.mistake * 0.03) { c.strafeDir = -c.strafeDir; return new Vector(0, 0, 0); }   // won't step off a cliff (except by mistake)
        return wish;
    }

    Location retreatGoal() {
        List<Entity> al = plugin().brains().alliesNear(c, 25);
        if (!al.isEmpty()) {
            double x = 0, z = 0;
            for (Entity e : al) { x += e.getLocation().getX(); z += e.getLocation().getZ(); }
            Location any = al.get(0).getLocation();
            return new Location(any.getWorld(), x / al.size(), any.getY(), z / al.size());
        }
        Location home = c.t.center();
        return home != null && home.getWorld() == c.me.getWorld() && home.distance(c.me.getLocation()) < 60 ? home : null;
    }

    void returnHome() {
        Location home = c.t.center();
        if (home == null || c.me == null || home.getWorld() != c.me.getWorld() || home.distance(c.me.getLocation()) > 80) return;
        Navigator nav = c.brain.navigator();
        nav.getLocalParameters().speedModifier(1.0f);
        nav.getLocalParameters().distanceMargin(2.0);
        nav.getLocalParameters().range((float) Math.max(30.0, home.distance(c.me.getLocation()) * 1.5));
        nav.setTarget(home);
    }

    // ------------------------------------------------------------------ attacking
    private static java.lang.reflect.Method attackM;
    private static boolean attackLooked;

    /** Paper's Player#attack does the real thing (weapon damage, enchants, crits, sprint knockback). Reflection keeps compiling if it moves. */
    boolean nativeAttack(Player p, Entity t) {
        if (!attackLooked) {
            attackLooked = true;
            try { attackM = Player.class.getMethod("attack", Entity.class); } catch (Throwable ex) { attackM = null; }
        }
        try {
            if (attackM != null) { attackM.invoke(p, t); return true; }
        } catch (Throwable ex) { attackM = null; }
        if (t instanceof org.bukkit.entity.Damageable d) { d.damage(Weapons.fallbackDamage(p.getInventory().getItemInMainHand()), p); return true; }
        return false;
    }

    static boolean attackAvailable() {
        try { Player.class.getMethod("attack", Entity.class); return true; } catch (Throwable ex) { return false; }
    }
}
