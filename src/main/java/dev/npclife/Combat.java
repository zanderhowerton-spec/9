package dev.npclife;

import net.citizensnpcs.api.CitizensAPI;
import net.citizensnpcs.api.ai.Navigator;
import net.citizensnpcs.api.npc.NPC;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.Objects;
import java.util.Random;

/**
 * One NPC's fighting brain: target choice, state machine (engage / retreat / heal / pursue / hold), human-like aim,
 * strafing and spacing, attack timing with misses, shield use, weapon choice. Utility items (healing, webs, pearls,
 * wind charges, water clutch, bridging) live in CombatUtil.
 */
final class Combat {
    enum State { IDLE, ENGAGE, RETREAT, HEAL, PURSUE, HOLD }

    final Brain brain;
    final LifeTrait t;
    final Random rng = new Random();
    final CombatUtil util;

    CombatProfile prof;
    private double profSkill = -1;
    private String profStyle;

    State state = State.IDLE;
    long now;
    Player me;
    Entity target, revenge, avoid;
    long revengeUntil, avoidUntil, nextThink, nextScan, lastSeenTarget, visAt, decisionUntil, retreatUntil, rerollAt;
    boolean visible = true;
    Location lastKnown;
    double confidence = 0.5;

    // aim
    float yaw, pitch, vyaw, vpitch;
    private boolean aimInit;
    private double noiseYaw, noisePitch;
    long aimOvUntil;
    float ovYaw, ovPitch;
    private final Vector[] ring = new Vector[32];
    private int ringHead, ringCount;

    // movement
    private final Vector vel = new Vector(0, 0, 0);
    int strafeDir = 1;
    private double strafeStrength = 0.8, prefNoise;
    private long strafeUntil, pauseUntil, backoffUntil, wtapUntil, navAt, prefUntil;
    long lastHurtTick = -1000, lastHitTick = -1000;
    long lastPop = -100000;

    // attack
    long nextAttack, lastSwing, itemSwapUntil, lastSwitch, reactionUntil;
    int combo;
    private boolean wasInRange;
    boolean tokenHeld;
    private long tokenUntil;
    private boolean spearPref;
    boolean shoreHold, navFallback;
    private boolean shoreTired;
    private long shoreSince, moveCheckAt;
    private int velFails;
    private Vector moveCheckPos;
    private long hazardAt, lastPathTick = -100, hopPrevAt;
    // high-tier play: punish crits, crit deflection, no-KB crits, aggro windows, shield reading
    private long pcritUntil, deflectUntil, noKbUntil, aggroUntil, lastHitTaken, targetShieldBackAt;
    private int hitsTaken;
    private boolean sprintResetFirst, hsPlan;
    private long noSwapUntil, pendingSwingAt = -1;
    // chasing: one decision per chase - pearl (exactly one) or run sprint-jumping
    boolean chaseDecided, chasePearl, chasePearlUsed;
    private double chaseDecidedAt;
    long chargeUntil;
    private long nextGlanceBack, glanceBackUntil, hsFor = -1;
    private long sprintGroundSince = -1;
    private boolean chargeJump, movedFast;
    private Vector hopPrev;
    private final java.util.EnumMap<Weapons.Kind, Long> readyAt = new java.util.EnumMap<>(Weapons.Kind.class);
    private double pathFlip;
    private long rolledFor = -1, critPlanFor = -1, hopFor = -1;
    private boolean critPlan, airEpisode, airGuard;
    long alertUntil, gapUntil, critBoostUntil;

    // shield
    boolean shieldUp;
    long shieldUntil, shieldNextAllowed, shieldDisabledUntil, shieldReactAt;
    private int shieldReactHold;
    private boolean prevTargetAir;

    Combat(Brain brain, LifeTrait t) {
        this.brain = brain;
        this.t = t;
        this.util = new CombatUtil(this);
    }

    // ------------------------------------------------------------------ small helpers
    static double cfg(String k, double d) { return NPCLifePlugin.get().getConfig().getDouble("combat." + k, d); }
    static boolean cfgB(String k, boolean d) { return NPCLifePlugin.get().getConfig().getBoolean("combat." + k, d); }
    static String cfgS(String k, String d) { return NPCLifePlugin.get().getConfig().getString("combat." + k, d); }
    private static double clamp(double v, double lo, double hi) { return Math.max(lo, Math.min(hi, v)); }
    private static double clamp01(double v) { return clamp(v, 0, 1); }
    private static float wrap(float a) { return HeadUtil.wrap(a); }

    static double dist(Entity a, Entity b) {
        return a.getWorld() == b.getWorld() ? a.getLocation().distance(b.getLocation()) : Double.MAX_VALUE;
    }

    static boolean isNpc(Entity e) { return CitizensAPI.getNPCRegistry().isNPC(e); }

    static Combat of(Entity e) {
        if (e == null) return null;
        NPC n = CitizensAPI.getNPCRegistry().getNPC(e);
        if (n == null || !n.hasTrait(LifeTrait.class)) return null;
        return n.getOrAddTrait(LifeTrait.class).brain().combat();
    }

    /** Is its crosshair on the entity (its look ray hits the hitbox, a hair of leeway), within range? */
    boolean lookingAt(Entity e, double range) {
        return lookRayHits(me.getEyeLocation().toVector(), dirOf(yaw, pitch), e, range)
                || lookRayHits(me.getEyeLocation().toVector(), me.getEyeLocation().getDirection(), e, range);
    }

    static boolean lookRayHits(Vector eye, Vector dir, Entity e, double range) {
        BoundingBox bb = e.getBoundingBox().clone().expand(cfg("look-leeway", 0.1));
        if (bb.contains(eye)) return true;
        org.bukkit.util.RayTraceResult hit = bb.rayTrace(eye, dir.clone().normalize(), range);
        if (hit == null) return false;
        return !CombatUtil.inWeb(e) || Los.clearLine(e.getWorld(), eye, hit.getHitPosition());   // in a web: the crosshair must be on the part that sticks out
    }

    /** Backing off / turning its back: a shield doesn't go up then. */
    boolean fleeing() {
        return state == State.RETREAT || (state == State.HEAL && !t.noDeaggro()) || faceAwaySince >= 0;
    }

    static Vector dirOf(float yaw, float pitch) {
        double yr = Math.toRadians(yaw), pr = Math.toRadians(pitch);
        return new Vector(-Math.sin(yr) * Math.cos(pr), -Math.sin(pr), Math.cos(yr) * Math.cos(pr));
    }

    static boolean blocking(Entity x) {
        if (x instanceof org.bukkit.entity.HumanEntity he && he.isBlocking()) return true;
        Combat c = of(x);
        return c != null && c.shieldUp;
    }

    static boolean shieldDisabled(Entity x) {
        if (x instanceof Player p && p.getCooldown(Material.SHIELD) > 0) return true;
        Combat c = of(x);
        return c != null && c.now < c.shieldDisabledUntil;
    }

    static boolean airborne(Entity x) {
        if (x.getVehicle() instanceof LivingEntity v) x = v;                      // on horseback: it's the horse's feet that count
        if (x.isOnGround() || x.isInWater()) return false;
        return !(x instanceof LivingEntity le && le.isClimbing());
    }

    boolean engaged() { return target != null; }
    boolean grounded() { return brain.grounded(); }
    Brain brainRef() { return brain; }
    void hop() { brain.hop(); }
    void forceAim(float y, float p, int ticks) { ovYaw = y; ovPitch = p; aimOvUntil = now + ticks; ovSoft = false; }
    /** The quick, exact move of the crosshair onto a block it's about to click. */
    void flick(float y, float p, int ticks) { forceAim(y, p, ticks); flickUntil = now + ticks; }
    private long flickUntil;
    private boolean ovSoft;
    private long faceAwaySince = -1;
    private float awayPitch;

    // ------------------------------------------------------------------ main tick (called by Brain every tick)
    /** Returns true while this NPC is fighting (or doing a combat emergency action) and Brain should stand aside. */
    boolean tick(long nowTick, Entity ent) {
        if (!(ent instanceof Player pl)) return false;
        now = nowTick;
        me = pl;
        if (prof == null || t.skill() != profSkill || !Objects.equals(t.style(), profStyle)) {
            profSkill = t.skill();
            profStyle = t.style();
            prof = CombatProfile.of(profSkill, profStyle, rng);
        }
        if (suppressed) { if (target != null) dropTarget(); return false; }   // surrounding / following / retreating: never attacks anyone
        if (!t.combatOn()) { if (target != null) dropTarget(); return false; }
        if (!aimInit) { Location l = pl.getLocation(); yaw = l.getYaw(); pitch = l.getPitch(); aimInit = true; }
        util.passive();
        if (now >= nextThink) { nextThink = now + prof.thinkTicks + rng.nextInt(3); think(); }
        if (target == null) { if (now < aimOvUntil) aim(); return util.busy(); }       // still turns its head for throws / clutches
        record();
        util.tick();
        aim();
        shieldTick();
        attackTick();
        move();
        return true;
    }

    void reset() {
        target = null; state = State.IDLE; shieldUp = false; tokenHeld = false; ringCount = 0;
        util.reset();
    }

    // ------------------------------------------------------------------ deciding
    private void think() {
        validateTarget();
        if (target == null || now >= nextScan) { nextScan = now + 12 + rng.nextInt(14); pickTarget(); }
        if (target == null) { if (state != State.IDLE) endFight(); return; }
        if (state == State.IDLE) beginFight();
        double frac = me.getHealth() / Math.max(1.0, me.getMaxHealth());
        double dist = dist(me, target);
        boolean trapped = CombatUtil.inWeb(target);
        boolean disabled = shieldDisabled(target);
        double tFrac = target instanceof LivingEntity le ? le.getHealth() / Math.max(1.0, le.getMaxHealth()) : 1.0;
        confidence = clamp01(confidence + (frac - tFrac) * 0.03 + (prof.confidenceBase - confidence) * 0.01);
        if (prof.unpredictable && now >= rerollAt) { rerollAt = now + 80 + rng.nextInt(160); prof.reroll(rng); }
        tokenThink();
        if (rng.nextDouble() < prof.mistake * 0.03) pauseUntil = now + 10 + rng.nextInt(20);   // brain-freeze: beginners hesitate more

        // Opponent up in the air: most of the team does NOT stand right under it - they keep their distance, shielded.
        boolean tHigh = airborne(target) && target.getLocation().getY() - me.getLocation().getY() > 2.5;
        boolean hasShield = Gear.offhandIs(me.getInventory(), Material.SHIELD);
        if (tHigh) {
            if (!airEpisode) { airEpisode = true; airGuard = rng.nextDouble() < clamp(0.78 - prof.aggression * 0.35 + (hasShield ? 0.08 : 0), 0.2, 0.92); }
        } else if (!airborne(target)) { airEpisode = false; airGuard = false; }

        boolean healingNow = util.healing();
        boolean tHealing = targetHealing();
        // AGGRO: an opponent who is eating / drinking / potting can't fight back - pros punish it immediately
        if (tHealing && prof.has(0.5) && frac > 0.35 && !healingNow && dist < 14) aggroUntil = now + 25 + (prof.elite ? 10 : 0);
        boolean tWater = target.isInWater();
        if (!tWater || me.isInWater()) { shoreHold = false; shoreTired = false; }
        else if (prof.has(0.6) && !healingNow && !shoreTired) {         // target in the water, we are on land: no crits, hard-to-hit swimmer, slow water - pros stay on the shore
            if (!shoreHold) { shoreHold = true; shoreSince = now; }
            if (now - shoreSince > 160) { shoreHold = false; shoreTired = true; }
        }
        boolean losing = !prof.has(0.6) && (confidence < 0.22 || (frac < 0.35 && tFrac > frac + 0.3));
        if (now >= fearAt) { fearAt = now + (fear ? 50 + rng.nextInt(120) : 24 + rng.nextInt(50)); fear = losing && !fear && rng.nextDouble() > prof.aggression; }   // loses its nerve for a while, then pulls itself together - it doesn't change its mind every moment
        State next;
        if (healingNow && util.healSafe(dist)) next = State.HEAL;
        else if (frac <= prof.healAt && util.hasHealing() && !healingNow && !(now < aggroUntil && frac > 0.3)) {
            // High tiers only heal when the opponent can't hit them back: far enough away, busy healing, stuck, or shield-disabled.
            // A splash potion is instant, so a smaller gap is enough for it. Close and the weapon is ready: one sprint hit to knock them away first.
            double safe = prof.has(0.7) && util.nextHealIsSplash() ? 4.2 : cfg("heal-safe-distance", 6.5);
            boolean safeNow = dist >= safe || disabled || trapped || tHealing;
            if (!safeNow && prof.has(0.7) && !util.canGap() && now >= nextAttack && dist < 3.4 && frac > 0.2) { sprintResetFirst = true; next = State.ENGAGE; }
            else if (t.noDeaggro()) next = safeNow || util.nextHealIsSplash() || frac < 0.2 ? State.HEAL : State.ENGAGE;   // no backing off: heals right there, or keeps fighting
            else next = (safeNow || rng.nextDouble() < prof.mistake * 0.5) ? State.HEAL : State.RETREAT;   // beginners sometimes panic-eat in melee
        }   // beginners sometimes panic-eat in melee   // create space first
        else if (!t.noDeaggro() && now >= aggroUntil && ((frac <= prof.retreatAt && prof.aggression < 0.85) || (losing && fear) || now < retreatUntil))
            next = State.RETREAT;
        else if (shoreHold && dist < 30) next = State.HOLD;
        else if (airGuard && tHigh) next = State.HOLD;
        else if (dist > 9) next = farDecision(dist, frac);
        else next = State.ENGAGE;
        if (target == null) return;                          // gave up inside farDecision
        if (next == State.PURSUE) {
            double runDist = cfg("pursuit-run-distance", 30);
            if (!chaseDecided || (!chasePearl && !chasePearlUsed && chaseDecidedAt <= runDist && dist > runDist + 8)) decideChase(dist);
        } else if (dist < 6) { chaseDecided = false; chasePearlUsed = false; }
        if (next != state) {
            log("STATE " + state + " -> " + next + " hp=" + fmt(frac * 20) + " target-hp=" + fmt(tFrac * 20) + " dist=" + fmt(dist)
                    + (next == State.HEAL ? " (heal)" : next == State.RETREAT ? " (retreat: healAt=" + fmt(prof.healAt) + " aggro=" + (now < aggroUntil) + ")" : ""));
            if (next == State.ENGAGE) prefUntil = 0;
            state = next;
        }
        if (now % 20 < prof.thinkTicks) log("TICK hp=" + fmt(me.getHealth()) + "+" + fmt(me.getAbsorptionAmount()) + " food=" + me.getFoodLevel()
                + " sat=" + fmt(me.getSaturation()) + " target-hp=" + fmt(tFrac * 20) + " dist=" + fmt(dist) + " state=" + state + " combo=" + combo
                + " shield=" + shieldUp + (tHealing ? " TARGET-HEALING" : ""));
        if (airGuard && tHigh && hasShield && !shieldUp && shieldReactAt == 0 && now >= shieldNextAllowed && dist < 14 && rng.nextDouble() < 0.3) {
            shieldReactAt = now + 2 + rng.nextInt(6);        // guards the spot with the shield instead of standing under the flyer
            shieldReactHold = 14 + rng.nextInt(22);
        }
        util.think(dist, frac, tFrac, trapped);
        chooseWeapon(dist);
    }

    /** The target is away from melee range: chase, hold position, or give up - differently for every NPC. */
    private State farDecision(double dist, double frac) {
        if (now < alertUntil || t.noDeaggro()) return State.PURSUE;        // called to arms / never de-aggros: nobody gives up
        if (now < decisionUntil && (state == State.PURSUE || state == State.HOLD)) return state;
        if (stayWithTeam()) { decisionUntil = now + 20; return State.PURSUE; }   // a teammate is still on someone: nobody turns back
        if (dist > prof.chaseLimit * 1.15 || (!visible && now - lastSeenTarget > prof.patienceTicks)) { giveUp(); return State.IDLE; }
        double chase = prof.aggression * 0.5 + confidence * 0.3 + (frac > 0.6 ? 0.1 : 0) + util.alliesNear() * 0.05
                - (dist / prof.chaseLimit) * 0.45 - (frac < 0.35 ? 0.3 : 0) + (rng.nextDouble() - 0.5) * 0.25;
        decisionUntil = now + 50 + rng.nextInt(110);
        if (rng.nextDouble() < Math.max(0.05, chase)) return State.PURSUE;
        if (rng.nextDouble() < 0.35) { giveUp(); return State.IDLE; }     // loses interest and walks back to the group
        return State.HOLD;
    }

    private void tokenThink() {
        if (tokenHeld && now < tokenUntil) return;
        tokenHeld = false;
        int held = NPCLifePlugin.get().brains().tokensOn(target, this);
        boolean bold = prof.aggression > 0.8 && rng.nextDouble() < 0.5;
        if (held < cfg("max-attackers", 3) * (0.8 + rng.nextDouble() * 0.8) || bold) { tokenHeld = true; tokenUntil = now + 40 + rng.nextInt(80); }
        else if (rng.nextDouble() < 0.12 + prof.aggression * 0.12) { tokenHeld = true; tokenUntil = now + 14 + rng.nextInt(30); }   // sees a chance and darts in
    }

    private double hang = 5, swing;             // how close it stays while others are on them; how far round it goes in
    private long hangUntil, lineUntil, setOffAt;
    private double line;                        // blocks to the side of the straight way there

    /** Which way it goes at them. Most go more or less straight, some come round the side - and nobody sticks to it for ever. */
    private double line(double dist) {
        if (now >= lineUntil) {
            lineUntil = now + 70 + rng.nextInt(180);
            double r = rng.nextDouble(), s = rng.nextBoolean() ? 1 : -1;
            line = s * (r < 0.55 ? rng.nextDouble() * 1.2 : r < 0.86 ? 1.5 + rng.nextDouble() * 3.5 : 6 + rng.nextDouble() * 9);
        }
        return line * clamp((dist - 6) / 22, 0, 1);
    }

    private void validateTarget() {
        if (target == null) return;
        if (!target.isValid() || target.isDead() || target.getWorld() != me.getWorld()) { dropTarget(); return; }
        if (target instanceof Player pl && !isNpc(pl) && !pl.isOnline()) { dropTarget(); return; }
        String myTeam = t.team();                                                // it joined our team meanwhile (e.g. /teams join): stop fighting it
        if (myTeam != null && myTeam.equalsIgnoreCase(NPCLifePlugin.get().teams().teamOf(target))) { dropTarget(); return; }
        if (now - visAt >= 6) { visAt = now; visible = Los.sees(me, target) || (dist(me, target) < 6 && Los.attackPoint(me, target) != null); }   // eye to eye, or enough of them in view to hit
        if (visible) { lastSeenTarget = now; lastKnown = target.getLocation().clone(); }
        if (!t.noDeaggro() && (dist(me, target) > prof.chaseLimit * 1.4 || (!visible && now - lastSeenTarget > prof.patienceTicks)) && now >= alertUntil
                && state != State.HEAL && state != State.RETREAT && now - lastHurtTick > 100 && now - lastHitTick > 100 && !stayWithTeam()) giveUp();   // never drop a fight it just disengaged from
    }

    /**
     * Still really on its target - by itself, not just because a teammate is. Only these soldiers keep the rest of the team in the
     * fight; if everyone could keep everyone else going, no chase would ever end.
     */
    boolean holdsAggro(long tick) {
        if (target == null || prof == null || me == null || suppressed || state == State.IDLE || !me.isValid() || me.isDead()) return false;
        if (!target.isValid() || target.isDead() || target.getWorld() != me.getWorld()) return false;
        if (t.noDeaggro() || tick < alertUntil) return true;
        if (tick - lastHitTick < 100 || tick - lastHurtTick < 100) return true;
        return dist(me, target) <= prof.chaseLimit * 1.15 && (visible || tick - lastSeenTarget <= prof.patienceTicks);
    }

    boolean sameTeamAs(Entity e) {
        return t.team() != null && t.team().equalsIgnoreCase(NPCLifePlugin.get().teams().teamOf(e));
    }

    private long teamCheckAt;
    private boolean teamStays;

    /** Too far away / lost sight: stays in the fight as long as at least one teammate is still on someone (combat.team-keeps-aggro). */
    private boolean stayWithTeam() {
        if (!cfgB("team-keeps-aggro", true) || now < calmUntil) return false;
        if (now < teamCheckAt) return teamStays;
        teamCheckAt = now + 10;
        Combat mate = NPCLifePlugin.get().brains().teammateOnTarget(this, cfg("team-aggro-range", 300));
        boolean was = teamStays;
        teamStays = mate != null;
        if (mate == null) return false;
        if (mate.target != target) switchTo(mate.target);                         // its own enemy got away: help with the one a teammate is on
        if (mate.visible) lastKnown = target.getLocation().clone();               // the teammate can see them and calls it out
        if (!was) log("STAYS IN THE FIGHT: a teammate is still on " + target.getName());
        return true;
    }

    private void switchTo(Entity v) {
        target = v;
        chaseDecided = false; chasePearlUsed = false;
        ringCount = 0;
        lastSeenTarget = now;
        lastKnown = v.getLocation().clone();
        visible = Los.sees(me, v);
        visAt = now;
        tokenHeld = false;
        lastPathTick = -100;
    }

    private void pickTarget() {
        if (duel != null) {                                                       // just the two of them
            if (target != duel && duel.isValid() && !duel.isDead()) { target = duel; ringCount = 0; lastSeenTarget = now; lastKnown = duel.getLocation().clone(); visible = true; visAt = now; }
            return;
        }
        String myTeam = t.team();
        TeamManager tm = NPCLifePlugin.get().teams();
        double view = cfg("view-distance", 150);
        if (now < calmUntil) view = Math.min(view, cfg("retreat-calm-view", 8));   // just retreated: only fights what is right on top of it
        Location here = me.getLocation();
        Entity best = null;
        double bestScore = Double.MAX_VALUE;
        for (Entity c : NPCLifePlugin.get().brains().pool()) {
            if (c == me || !c.isValid() || c.isDead() || c.getWorld() != me.getWorld()) continue;
            if (c == avoid && now < avoidUntil && !(c == revenge && now < revengeUntil)) continue;
            String ct = tm.teamOf(c);
            boolean hostile = myTeam != null && ct != null && tm.areHostile(myTeam, ct);
            if (!hostile && c == revenge && now < revengeUntil && !(myTeam != null && myTeam.equalsIgnoreCase(ct))) hostile = true;
            if (!hostile) continue;
            if (c instanceof Player pl && !isNpc(pl)) {
                if (pl.getGameMode() == GameMode.SPECTATOR) continue;
                if (pl.getGameMode() == GameMode.CREATIVE && !cfgB("attack-creative", false)) continue;
            }
            double d = c.getLocation().distance(here);
            if (d > view) continue;
            double score = d;
            if (c == target) score -= 4;
            if (c == revenge && now < revengeUntil) score -= 5;
            if (c instanceof LivingEntity le && le.getHealth() < 8) score -= 2;
            score += 4.0 * NPCLifePlugin.get().brains().attackersOf(c, this);   // spread out: don't all pick the same victim
            score += rng.nextDouble() * 3 * (1 - prof.skill);                   // imperfect choices
            if (score < bestScore) { bestScore = score; best = c; }
        }
        if (best == null || best == target) return;
        if (target == null && !Los.sees(me, best) && best.getLocation().distance(here) > 14) return;
        target = best;
        chaseDecided = false; chasePearlUsed = false;
        ringCount = 0;
        lastSeenTarget = now;
        lastKnown = best.getLocation().clone();
        visible = true;
        visAt = now;
        tokenHeld = false;
        reactionUntil = now + prof.reactionTicks + rng.nextInt(6);
        setOffAt = now + (long) (rng.nextInt(18) * prof.sharp);
        lineUntil = 0;
    }

    private void beginFight() {
        brain.combatBegin();
        state = State.ENGAGE;
        lastSeenTarget = now;
        spearPref = rng.nextBoolean();
        prefUntil = 0;
        confidence = prof.confidenceBase;
        NPCLifePlugin.get().brains().alertAllies(this, target);      // the enemy is here: the whole team goes for it
    }

    void endFight() {
        state = State.IDLE;
        lowerShield();
        brain.setManualSprint(false);
        brain.setManualSneak(false);
        util.stopUse();
        target = null;
        tokenHeld = false;
        brain.combatEnd();
    }

    void giveUp() {
        if (target != null) log("GIVES UP on " + target.getName() + " dist=" + fmt(dist(me, target)) + " visible=" + visible + " last seen " + (now - lastSeenTarget) + " ticks ago");
        avoid = target;
        avoidUntil = now + 20 * 15;
        dropTarget();
        util.returnHome();
    }

    void dropTarget() {
        if (target != null) log("LETS GO of " + target.getName() + (suppressed ? " (orders)" : ""));
        target = null;
        ringCount = 0;
        if (state != State.IDLE) endFight();
    }

    // ------------------------------------------------------------------ aim (smooth, delayed, never perfect)
    private void record() {
        ring[ringHead] = target.getLocation().toVector();
        ringHead = (ringHead + 1) % ring.length;
        if (ringCount < ring.length) ringCount++;
    }

    private Vector lagged(int ticks) {
        if (ringCount == 0) return target.getLocation().toVector();
        int idx = Math.min(ticks, ringCount - 1);
        return ring[((ringHead - 1 - idx) % ring.length + ring.length) % ring.length];
    }

    double targetSpeed() {                      // blocks per second
        if (ringCount < 5) return 0;
        Vector a = lagged(0), b = lagged(4);
        return Math.hypot(a.getX() - b.getX(), a.getZ() - b.getZ()) / 4.0 * 20.0;
    }

    Vector targetVel() {                        // blocks per tick, horizontal
        if (ringCount < 5) return new Vector(0, 0, 0);
        Vector a = lagged(0), b = lagged(4);
        return new Vector((a.getX() - b.getX()) / 4.0, 0, (a.getZ() - b.getZ()) / 4.0);
    }

    /** How far the target really moved in the last tick, up and down included. */
    Vector targetStep() { return ringCount < 2 ? new Vector(0, 0, 0) : lagged(0).clone().subtract(lagged(1)); }

    boolean targetMovingAway() {
        if (ringCount < 20) return false;
        Vector p = me.getLocation().toVector();
        return lagged(0).distance(p) > lagged(19).distance(p) + 2.0;
    }

    private long lastAimTick = -100;

    private void aim() {
        if (now - lastAimTick > 3) {                                     // wasn't aiming: start from where the head really is
            Location hl = me.getLocation();
            yaw = hl.getYaw(); pitch = hl.getPitch(); vyaw = 0; vpitch = 0;
        }
        lastAimTick = now;
        float ty, tp;
        if (now < aimOvUntil) { ty = ovYaw; tp = ovPitch; }
        else {
            Vector at;
            if (visible || lastKnown == null) {
                double h = target.getHeight() * 0.62;
                if (dist(me, target) < 7) {                                          // web at their feet, or half behind a block: aim at the part that's in view
                    Vector open = Los.attackPoint(me, target);
                    if (open != null && Math.abs(open.getY() - target.getLocation().getY() - target.getHeight() * 0.6) > 0.02) h = open.getY() - target.getLocation().getY();
                }
                at = lagged(prof.reactionTicks + pingTicks()).clone().add(new Vector(0, h, 0));
                if (prof.elite) at.add(targetVel().multiply(prof.reactionTicks + 1));      // apex leads the target perfectly
            }
            else at = lastKnown.toVector().add(new Vector(0, 1.0, 0));
            Vector d = at.subtract(me.getEyeLocation().toVector());
            ty = (float) Math.toDegrees(Math.atan2(-d.getX(), d.getZ()));
            tp = (float) Math.toDegrees(-Math.atan2(d.getY(), Math.hypot(d.getX(), d.getZ())));
            noiseYaw = clamp(noiseYaw + (rng.nextDouble() - 0.5) * 0.2, -prof.aimNoise, prof.aimNoise);
            noisePitch = clamp(noisePitch + (rng.nextDouble() - 0.5) * 0.15, -prof.aimNoise * 0.6, prof.aimNoise * 0.6);
            ty += (float) noiseYaw;
            tp += (float) noisePitch;
        }
        double hs = NPCLifePlugin.get().getConfig().getDouble("head-turn-speed", 0.7);           // < 1 = calmer heads, fewer flicks
        float max = (float) (Math.min(prof.aimSpeed, cfg("max-head-turn", 30)) * hs * (now < aimOvUntil && !ovSoft ? 1.3f : 1f));   // a bit faster when it must look where it throws
        float dy = wrap(ty - yaw), dp = tp - pitch;
        boolean flick = now < flickUntil && now < aimOvUntil && !ovSoft;           // putting the crosshair on a block: quicker, and exact
        if (Math.abs(dy) < (flick ? 0.3f : 1.2f)) dy = 0;                        // tiny corrections aren't worth a twitch
        if (Math.abs(dp) < (flick ? 0.3f : 1.0f)) dp = 0;
        float k = flick ? 0.3f + 0.2f * (float) prof.skill : 0.3f, ease = flick ? 0.35f + 0.3f * (float) prof.skill : 0.35f;
        float desY = Math.max(-max, Math.min(max, dy * k));
        float desP = Math.max(-max * 0.7f, Math.min(max * 0.7f, dp * k));
        vyaw += (desY - vyaw) * ease;             // eased: no sudden head flicks, no instant 180s
        vpitch += (desP - vpitch) * ease;
        yaw = wrap(yaw + vyaw);
        pitch = (float) clamp(pitch + vpitch, -85, 85);
        HeadUtil.apply(me, yaw, pitch, brain.navigator().isNavigating() && !brain.mount.riding());
    }

    // ------------------------------------------------------------------ attacking
    void chooseWeapon(double dist) {
        if (shieldUp || util.healing() || util.throwing() || now < itemSwapUntil || brain.mount.lancing()) return;
        PlayerInventory inv = me.getInventory();
        Weapons.Kind cur = Weapons.kind(inv.getItemInMainHand());
        boolean arrows = Gear.count(inv, Weapons::isArrow) > 0;
        int bow = Gear.findSlot(inv, Material.BOW);
        int axe = Weapons.bestSlot(inv, Weapons.Kind.AXE), sword = Weapons.bestSlot(inv, Weapons.Kind.SWORD), spear = Weapons.bestSlot(inv, Weapons.Kind.SPEAR);
        boolean tShield = target instanceof LivingEntity tle && tle.getEquipment() != null && tle.getEquipment().getItemInOffHand().getType() == Material.SHIELD;
        // high tiers read shields: most players block after taking a 2-hit combo, and many re-raise the shield the moment its disable runs out
        boolean expectShield = prof.has(0.7) && tShield && !shieldDisabled(target) && axe >= 0
                && (combo >= 2 || (targetShieldBackAt > 0 && Math.abs(now - targetShieldBackAt) < 12));
        boolean shieldBreak = axe >= 0 && ((prof.has(0.25) && blocking(target) && !shieldDisabled(target)
                && rng.nextDouble() < (prof.has(0.7) ? 0.97 : (0.35 + prof.skill * 0.5) * (1 - prof.mistake))));   // axe only for a RAISED shield
        Weapons.Kind want;
        if (bow >= 0 && arrows && dist > cfg("bow-min-distance", 9) && visible && state != State.RETREAT && (!brain.mount.riding() || brain.mount.fight.archer() || (sword < 0 && axe < 0 && spear < 0))) want = Weapons.Kind.BOW;
        else if (shieldBreak || (cur == Weapons.Kind.AXE && blocking(target) && !shieldDisabled(target))) want = Weapons.Kind.AXE;
        else if (spear >= 0 && (sword < 0 || spearPref)) want = Weapons.Kind.SPEAR;
        else if (sword >= 0) want = Weapons.Kind.SWORD;
        else if (axe >= 0) want = Weapons.Kind.AXE;
        else if (spear >= 0) want = Weapons.Kind.SPEAR;
        else if (Gear.findSlot(inv, Material.MACE) >= 0) want = Weapons.Kind.MACE;   // nothing else to fight with
        else return;
        if (want == cur) return;
        if (now < lastSwitch + 25 && want != Weapons.Kind.AXE) return;       // no constant swapping
        int slot = want == Weapons.Kind.BOW ? bow : Weapons.bestSlot(inv, want);
        if (slot < 0) return;
        Gear.hold(inv, slot);
        lastSwitch = now;
        nextAttack = Math.max(nextAttack, now + Weapons.cooldownTicks(inv.getItemInMainHand()));   // vanilla: switching items resets the attack cooldown
        itemSwapUntil = now + 3 + prof.reactionTicks / 3 + rng.nextInt(4);
    }

    void restoreWeaponLater(long delay) {
        Runnable back = () -> {
            if (me == null || !me.isValid() || util.trap.busy()) return;
            if (target != null) { itemSwapUntil = 0; lastSwitch = 0; chooseWeapon(dist(me, target)); return; }
            Material m = me.getInventory().getItemInMainHand().getType();             // nobody to fight: the web / apple / bucket goes away, the sword comes out
            if (util.healing() || brain.eatingNow()) return;
            if (m == Material.COBWEB || m == Material.WATER_BUCKET || m == Material.BUCKET || m.isEdible() || m == Material.SPLASH_POTION || m == Material.POTION || m == Material.EXPERIENCE_BOTTLE
                    || m == Material.ENDER_PEARL || m == Material.WIND_CHARGE || m == Material.GLASS_BOTTLE || (m.isBlock() && m.isSolid())) {
                for (Weapons.Kind w : new Weapons.Kind[]{Weapons.Kind.SWORD, Weapons.Kind.AXE, Weapons.Kind.SPEAR}) { int s = Weapons.bestSlot(me.getInventory(), w); if (s >= 0) { Gear.hold(me.getInventory(), s); return; } }
            }
        };
        if (!NPCLifePlugin.later(delay, back)) back.run();                           // (the server is stopping: right now)
    }

    private void attackTick() {
        boolean ride = brain.mount.riding();
        if (shieldUp || util.healing() || util.throwing() || util.bridging || brain.mount.lancing()) return;      // while the shield is up it can ONLY move (and a lowered lance does its own work)
        ItemStack held = me.getInventory().getItemInMainHand();
        Weapons.Kind k = Weapons.kind(held);
        if (k == Weapons.Kind.BOW) { util.ranged(); return; }
        if (k == Weapons.Kind.NONE || k == Weapons.Kind.OTHER || now < itemSwapUntil) return;
        double reach = Weapons.reach(k, cfg("reach", 3.0) * longArms);
        Location eye = me.getEyeLocation();
        BoundingBox bb = target.getBoundingBox();
        Vector near = new Vector(clamp(eye.getX(), bb.getMinX(), bb.getMaxX()), clamp(eye.getY(), bb.getMinY(), bb.getMaxY()), clamp(eye.getZ(), bb.getMinZ(), bb.getMaxZ()));
        double d = near.distance(eye.toVector());
        double lim = prof.elite ? reach - 0.05 : reach + 0.7;               // apex only swings when the hit is guaranteed to reach
        boolean inRange = d <= lim;
        boolean exchange = combo > 0 || now - lastHitTick < 30 || now - lastHurtTick < 20;
        if (inRange && !wasInRange && !(prof.has(0.75) && exchange))
            reactionUntil = Math.max(reactionUntil, now + prof.reactionTicks / 2 + rng.nextInt(4));   // takes a moment to react
        wasInRange = inRange;
        // The spear always has Lunge: a jab throws the user forward. Used to close a gap - but only once the weapon is charged.
        if (k == Weapons.Kind.SPEAR && now >= nextAttack && now >= reactionUntil && grounded() && visible && d > reach + 0.9 && d < 7.5) {
            me.swingMainHand();
            lastSwing = now;
            lunge(dirOf(yaw, 0f), 0.9);
            nextAttack = now + Weapons.cooldownTicks(held);
            readyAt.put(Weapons.Kind.SPEAR, nextAttack);
            return;
        }
        if (!inRange || d < Weapons.minReach(k)) return;
        if (!lookingAt(target, lim + 0.3)) return;                                  // it has to be looking at you to hit you

        // Crit chain: a sword recharges in about one jump, so skilled players jump every swing and hit on the way down.
        // Against someone stuck in a web (crit web) or after a wind-charge launch they do it every time.
        boolean webbed = CombatUtil.inWeb(target);
        if (critPlanFor != nextAttack) {
            critPlanFor = nextAttack;
            critPlan = prof.has(0.55) && k != Weapons.Kind.SPEAR
                    && !ride && !me.isInWater() && !target.isInWater()                         // no crits in water, or from the saddle
                    && (webbed || now < critBoostUntil || rng.nextDouble() < (prof.elite ? 1.0 : prof.has(0.75) ? 0.95 : prof.has(0.6) ? 0.6 : 0.35));
        }
        if (now < pcritUntil && !ride && !Brain.feetOnBlock(me) && k != Weapons.Kind.SPEAR && !me.isInWater()) { critPlan = true; critPlanFor = nextAttack; }   // punish crit: use their knockback
        if (now < deflectUntil) { critPlan = false; critPlanFor = nextAttack; }                 // crit deflection: answer with a sprint hit, no jump
        if (critPlan && webbed && grounded() && Los.attackPoint(me, target, 0.8) == null) critPlan = false;   // from up in a jump the web would be in the way: hits them from the ground
        boolean ready = now >= nextAttack;
        if (critPlan && grounded() && now >= nextAttack - 7 && now < nextAttack - 2 && hopFor != nextAttack) { hopFor = nextAttack; hop(); }
        boolean early = !prof.elite && !ready && now >= nextAttack - 4 && rng.nextDouble() < (1 - prof.skill) * 0.10;     // impatient swing: weak hit
        if (!ready && !early) {
            return;
        }
        // hit selecting: skilled players pounce right after the opponent swings (their weapon is recharging)
        if (now < reactionUntil && !(prof.has(0.65) && enemySwungRecently()) && now >= deflectUntil) return;
        // HIT SELECT: at the edge of reach and the opponent's weapon is charged, the best players let them swing first -
        // the opponent's swing gives knockback/space, their weapon is then recharging and their crit chain is broken
        if (hsFor != nextAttack) { hsFor = nextAttack; hsPlan = rng.nextDouble() < 0.35 && !exchange; }
        if (ready && hsPlan && prof.has(0.85) && combo == 0 && now >= aggroUntil && now >= deflectUntil && !critPlan && d > reach - 0.6
                && now < nextAttack + 8 && enemyWeaponReady() && !enemySwungRecently()) return;
        if (critPlan && ready) {
            boolean falling = !Brain.feetOnBlock(me) && (me.getFallDistance() > 0f || me.getVelocity().getY() < -0.03);
            if (!falling && now < nextAttack + (prof.has(0.75) ? 6 : 10)) return;          // wait a moment for the descent
        }
        if (blocking(target) && k != Weapons.Kind.AXE && inShieldArc(target) && rng.nextDouble() > 0.12) return;   // don't waste hits on a shield
        if (rolledFor != nextAttack) {                                                    // one roll per swing: mistimed?
            rolledFor = nextAttack;
            if (rng.nextDouble() < prof.mistake * 0.6) { nextAttack = now + 4 + rng.nextInt(9); rolledFor = nextAttack; return; }
        }
        if (!Los.clearForAttack(me, target)) { pendingSwingAt = -1; return; }   // a web / block in the way: don't even swing
        if (pendingSwingAt >= 0 && now > pendingSwingAt + 2) pendingSwingAt = -1;     // stale (target left reach meanwhile)
        int lag = pingTicks();
        if (lag <= 0) { swing(held, d, reach); return; }
        if (pendingSwingAt < 0) { pendingSwingAt = now + lag; return; }        // the click reaches the server a moment later
        if (now >= pendingSwingAt) { pendingSwingAt = -1; swing(held, d, reach); }
    }

    boolean logOn;
    boolean suppressed;
    double longArms = 1;                        // a giant reaches further
    Entity duel;                                // in a duel: nobody else exists
    boolean onWatch;                            // on guard duty: its duty decides who goes for an enemy further off
    long calmUntil;

    void log(String line) { if (logOn && me != null) CombatLog.write(brain.npc(), now, line); }

    static String fmt(double v) { return String.format(java.util.Locale.ROOT, "%.1f", v); }

    /** Simulated ping (combat.ping-ms, default 20): delay in whole ticks, rounded randomly so the average matches the ms value. */
    int pingTicks() {
        double ms = cfg("ping-ms", 20);
        if (ms <= 0) return 0;
        int base = (int) (ms / 50.0);
        return base + (rng.nextDouble() < (ms - base * 50.0) / 50.0 ? 1 : 0);
    }

    /** The jab's Lunge: a burst of forward speed. */
    void lunge(Vector dir, double power) {
        Vector v = me.getVelocity();
        v.setX(dir.getX() * power);
        v.setZ(dir.getZ() * power);
        v.setY(Math.max(v.getY(), 0.15));
        me.setVelocity(v);
    }

    /**
     * Attribute / cooldown swap (skill 70+): while the current weapon is still recharging, swap to another weapon that is already
     * charged and hit with that instead. Beginners (and anyone below 70) don't do this: they wait for the cooldown.
     */
    private void cooldownSwap(Weapons.Kind cur) {
        if (now < lastSwitch + 3) return;
        PlayerInventory inv = me.getInventory();
        for (Weapons.Kind alt : new Weapons.Kind[]{Weapons.Kind.SWORD, Weapons.Kind.SPEAR, Weapons.Kind.AXE}) {
            if (alt == cur) continue;
            int slot = Weapons.bestSlot(inv, alt);
            if (slot < 0 || readyAt.getOrDefault(alt, 0L) > now) continue;
            Gear.hold(inv, slot);
            lastSwitch = now;
            nextAttack = readyAt.getOrDefault(alt, 0L);
            itemSwapUntil = now + 1;
            critPlanFor = -1;
            return;
        }
    }

    /** Nearest member of an enemy team within range (null if none, or this NPC has no team). */
    /** Its current target, whoever it's taking revenge on, or anyone on a team hostile to its own. */
    boolean isEnemy(Entity e) {
        if (e == null || e == me) return false;
        if (e == target || (e == revenge && now < revengeUntil)) return true;
        String my = t.team(), ct = NPCLifePlugin.get().teams().teamOf(e);
        return my != null && ct != null && NPCLifePlugin.get().teams().areHostile(my, ct);
    }

    /** Back on the ground after flying to an enemy (or anywhere else): picks the fight up from here. */
    void landed(Entity foe) {
        long n = NPCLifePlugin.get().brains().now();
        now = n;
        lastSeenTarget = n;
        decisionUntil = 0;
        if (foe != null && foe.isValid() && !foe.isDead() && t.combatOn()) { if (target == foe) lastKnown = foe.getLocation().clone(); else alertTarget(foe); }
        if (target != null) restoreWeaponLater(1);
    }

    /** Who an NPC that is flying (so its fight AI isn't running) should go for: whoever is hitting it, else the nearest enemy in range. */
    Entity foeFor(Player self, double range) {
        me = self;
        long n = NPCLifePlugin.get().brains().now();
        if (revenge != null && n < revengeUntil && revenge.isValid() && !revenge.isDead() && revenge.getWorld() == self.getWorld() && dist(self, revenge) < range * 2) return revenge;
        return nearestHostile(range);
    }

    Entity nearestHostile(double range) {
        String myTeam = t.team();
        if (myTeam == null || me == null) return null;
        TeamManager tm = NPCLifePlugin.get().teams();
        Entity best = null;
        double bd = range;
        for (Entity c : NPCLifePlugin.get().brains().pool()) {
            if (c == me || !c.isValid() || c.isDead() || c.getWorld() != me.getWorld()) continue;
            String ct = tm.teamOf(c);
            if (ct == null || !tm.areHostile(myTeam, ct)) continue;
            if (c instanceof Player pl && !isNpc(pl) && (pl.getGameMode() == GameMode.SPECTATOR || (pl.getGameMode() == GameMode.CREATIVE && !cfgB("attack-creative", false)))) continue;
            double d = c.getLocation().distance(me.getLocation());
            if (d < bd) { bd = d; best = c; }
        }
        return best;
    }

    private boolean inShieldArc(Entity def) {
        Vector face = def.getLocation().getDirection().setY(0);
        Vector toMe = me.getLocation().toVector().subtract(def.getLocation().toVector()).setY(0);
        if (face.lengthSquared() < 1e-4 || toMe.lengthSquared() < 1e-4) return true;
        return Math.toDegrees(face.angle(toMe)) <= 55;
    }

    private void swing(ItemStack held, double d, double reach) {
        me.swingMainHand();
        lastSwing = now;
        nextAttack = now + Weapons.cooldownTicks(held) + rng.nextInt(1 + (int) ((1 - prof.skill) * 5));
        readyAt.put(Weapons.kind(held), nextAttack);
        if (Weapons.kind(held) == Weapons.Kind.SPEAR) lunge(dirOf(yaw, 0f), 0.45);      // Lunge pushes the user forward on every jab
        // does the swing actually connect? based on where the head REALLY points, and nothing solid or webbed in between
        Location eye = me.getEyeLocation();
        RayTraceResult r = target.getBoundingBox().expand(0.12).rayTrace(eye.toVector(), dirOf(yaw, pitch), reach + 0.3);
        boolean geometric = r != null && r.getHitPosition().distance(eye.toVector()) <= reach + 0.05 && Los.clearForAttack(me, target);
        double hard = 1 - prof.skill * 0.85;                                        // good players barely lose accuracy to movement/spacing
        double miss = prof.mistake + hard * (Math.min(0.18, targetSpeed() * 0.04) + (d > reach - 0.4 ? 0.10 : 0)
                + (airborne(target) ? 0.06 : 0) + (airborne(me) ? 0.05 : 0) + (target.isInWater() ? 0.08 : 0));   // a swimmer has a smaller hitbox
        miss = Math.min(0.6, miss * cfg("miss-scale", 1.0));
        boolean eliteHit = prof.elite && d <= reach + 0.05 && Los.clearForAttack(me, target);   // apex: perfect aim - a swing in reach always connects
        if (d > reach + 0.02) tooShort = Math.min(0.8, tooShort + 0.25); else tooShort = Math.max(0, tooShort - 0.1);
        if (!eliteHit && (prof.elite || !geometric || rng.nextDouble() < miss)) { combo = 0; log("SWING miss d=" + fmt(d) + (geometric ? " (rolled miss)" : " (aim/reach/blocked)")); return; }
        boolean crit = critPlan && !Brain.feetOnBlock(me) && me.getFallDistance() > 0f;
        if (crit) brain.setManualSprint(false);                                     // sprinting cancels a crit
        else if (prof.has(0.3) && !me.isSprinting() && rng.nextDouble() < 0.6 + prof.skill * 0.3) brain.setManualSprint(true);   // sprint hit: extra knockback
        util.nativeAttack(me, target);
        log("HIT " + Weapons.kind(held) + (crit ? " CRIT" : "") + (me.isSprinting() ? " sprint" : "") + " d=" + fmt(d) + " combo=" + (combo + 1)
                + (blocking(target) ? " (into shield)" : ""));
        lastHitTick = now;
        util.trap.hit();                                                            // up against a wall? then a web goes in their head
        combo++;
        confidence = clamp01(confidence + 0.025);
        if (crit && prof.has(0.75)) noKbUntil = now + 8;                            // no-KB crit: keep walking into them for the follow-up
        if (sprintResetFirst) { sprintResetFirst = false; retreatUntil = now + 30; gapUntil = now + 30; }   // knocked them away: now turn and run, then heal
        if (Weapons.kind(held) == Weapons.Kind.AXE && blocking(target)) {
            // axe on a raised shield: no "stun" double-click - the follow-up waits for a normal weapon cooldown
            noSwapUntil = now + 10;
            targetShieldBackAt = now + 100;
        }
        boolean holdCombo = (prof.has(0.6) && combo >= (prof.has(0.75) ? 1 : 2)) || now < noKbUntil || now < aggroUntil;   // in a combo / aggro: stay on them, keep the pressure
        if (prof.has(0.6) && rng.nextDouble() < 0.5) strafeDir = -strafeDir;       // left-right strafing after the hit
        if (prof.has(0.3) && !crit) wtapUntil = now + 2;                           // W-tap: release sprint for a moment to reset it
    }

    // ------------------------------------------------------------------ shield
    private void shieldTick() {
        int cooldown = me.getCooldown(Material.SHIELD);
        if (cooldown > 0) shieldDisabledUntil = Math.max(shieldDisabledUntil, now + cooldown);      // a disabled shield stays down until the cooldown ends
        boolean has = Gear.offhandIs(me.getInventory(), Material.SHIELD) && now >= shieldDisabledUntil && !util.usingItem();
        if (shieldUp && (now >= shieldUntil || !has || fleeing())) lowerShield();
        if (!has) return;
        if (util.trap.busy() || headCaught()) { shieldReactAt = 0; prevTargetAir = airborne(target); return; }   // hands full of webs and blocks, or they can't hit back anyway
        if (fleeing()) { shieldReactAt = 0; return; }                                 // running away: arms swinging, no shield
        if (shieldReactAt > 0 && now >= shieldReactAt) {
            shieldReactAt = 0;
            if (!shieldUp && now >= shieldNextAllowed) raiseShield(shieldReactHold);
        }
        double dist = dist(me, target);
        boolean air = airborne(target);
        if (air && !prevTargetAir && dist < 8 && shieldReactAt == 0 && !shieldUp) {          // opponent jumped / was launched
            double chance = clamp(cfg("shield-airborne-chance", 0.8) + (prof.skill - 0.5) * 0.2
                    + ("defensive".equals(prof.style) ? 0.08 : "aggressive".equals(prof.style) ? -0.12 : 0), 0.3, 0.97) * (1 - prof.mistake * 0.3);
            if (prof.elite || rng.nextDouble() < chance) {
                shieldReactAt = now + prof.reactionTicks + rng.nextInt(7) + (int) ((1 - prof.skill) * 6);   // everybody reacts at a different moment
                shieldReactHold = 10 + rng.nextInt(18);
            }
        }
        prevTargetAir = air;
        if (!shieldUp && shieldReactAt == 0 && now >= shieldNextAllowed && dist < Weapons.reach(Weapons.Kind.SWORD, cfg("reach", 3.0) * longArms) + 1.5 && enemySwungRecently()
                && !(now >= nextAttack - 2 && dist < 3.2)) {
            if (rng.nextDouble() < prof.shieldUse * 0.55 * (0.5 + prof.skill)) {
                shieldReactAt = now + prof.reactionTicks / 2 + rng.nextInt(3);
                shieldReactHold = 8 + rng.nextInt(14);
            }
        }
    }

    /** Do they hang with their eyes in a web? Then they can't hit anybody. */
    private boolean headCaught() { return target instanceof LivingEntity le && le.getEyeLocation().getBlock().getType() == Material.COBWEB; }

    /** Is the opponent eating, drinking or potting right now? */
    boolean targetHealing() {
        if (target == null) return false;
        Combat c = of(target);
        if (c != null) return c.util.healing();
        if (target instanceof Player p) {
            if (now - CombatListener.lastPot.getOrDefault(p.getUniqueId(), -1000L) < 16) return true;
            if (p.isHandRaised() && !p.isBlocking()) {
                Material mm = p.getInventory().getItemInMainHand().getType(), om = p.getInventory().getItemInOffHand().getType();
                return mm.isEdible() || mm == Material.POTION || om.isEdible() || om == Material.POTION;
            }
        }
        return false;
    }

    /** Has the opponent's weapon recharged (it hasn't swung for a full sword cooldown)? */
    private boolean enemyWeaponReady() {
        long swung = -1000;
        Combat c = of(target);
        if (c != null) swung = c.lastSwing;
        else if (target instanceof Player p) swung = CombatListener.lastSwing.getOrDefault(p.getUniqueId(), -1000L);
        return now - swung >= 13;
    }

    private boolean enemySwungRecently() {
        long swung = -1000;
        Combat c = of(target);
        if (c != null) swung = c.lastSwing;
        else if (target instanceof Player p) swung = CombatListener.lastSwing.getOrDefault(p.getUniqueId(), -1000L);
        return now - swung <= 8;
    }

    void raiseShield(int hold) {
        if (now < shieldDisabledUntil || me.getCooldown(Material.SHIELD) > 0) return;     // simulated shield cooldown: can't be raised
        if (fleeing() || brain.water.active()) return;                                 // never while running off or swimming out
        log("SHIELD up for " + hold + " ticks");
        shieldUp = true;
        shieldUntil = now + hold;
        MetaUtil.set(brain.npc(), "USING_OFFHAND_ITEM", true);     // raises the shield visibly (and really, if Citizens makes it block)
        brain.setManualSprint(false);
    }

    void lowerShield() {
        if (!shieldUp) return;
        shieldUp = false;
        MetaUtil.set(brain.npc(), "USING_OFFHAND_ITEM", false);
        shieldNextAllowed = now + 8 + rng.nextInt(18);              // never holds it up constantly
    }

    /** Called by the damage listener: simulated blocking for when Citizens' shield doesn't block for real. */
    boolean shieldAbsorbs(Entity damager, EntityDamageByEntityEvent ev) {
        if (me == null || !shieldUp || now < shieldDisabledUntil || damager == null || me.isBlocking()) return false;
        Vector face = me.getLocation().getDirection().setY(0);
        Vector to = damager.getLocation().toVector().subtract(me.getLocation().toVector()).setY(0);
        if (face.lengthSquared() < 1e-4 || to.lengthSquared() < 1e-4 || Math.toDegrees(face.angle(to)) > 50) return false;
        me.getWorld().playSound(me.getLocation(), "item.shield.block", SoundCategory.PLAYERS, 1f, 0.9f + rng.nextFloat() * 0.2f);
        boolean axe = ev.getDamager() == damager && damager instanceof LivingEntity le && le.getEquipment() != null
                && Weapons.kind(le.getEquipment().getItemInMainHand()) == Weapons.Kind.AXE;
        if (axe) {                                                   // axes disable a shield for 5 seconds
            shieldDisabledUntil = now + 100;
            lowerShield();
            me.setCooldown(Material.SHIELD, 100);
            confidence = clamp01(confidence - 0.06);
            me.getWorld().playSound(me.getLocation(), "item.shield.break", SoundCategory.PLAYERS, 1f, 1f);
        }
        me.setVelocity(me.getVelocity().add(to.normalize().multiply(-0.22)));
        return true;
    }

    /** A teammate met the enemy: drop what we're doing and go there. */
    void alertTarget(Entity v) {
        if (prof == null || me == null || v == null || !v.isValid() || suppressed || (onWatch && target == null)) return;
        long n = NPCLifePlugin.get().brains().now();
        if (n < calmUntil && (v.getWorld() != me.getWorld() || dist(me, v) > cfg("retreat-calm-view", 8))) return;   // retreating / just retreated
        if (brain.flight.circling()) brain.flight.callDown(v, false);            // on patrol up there: comes down to help
        if (target == v) { alertUntil = Math.max(alertUntil, n + 20 * 40); return; }
        if (target != null && dist(me, target) < dist(me, v) * 0.7) return;     // already busy with something much closer
        alertUntil = n + 20 * 40;
        target = v;
        chaseDecided = false; chasePearlUsed = false;
        ringCount = 0;
        lastSeenTarget = n;
        lastKnown = v.getLocation().clone();
        visible = true;
        visAt = n;
        tokenHeld = false;
        decisionUntil = 0;
        lastPathTick = -100;                                                   // a new charge: it re-decides whether to sprint-jump
        setOffAt = n + (long) (rng.nextInt(34) * prof.sharp);
        lineUntil = 0;
        reactionUntil = n + prof.reactionTicks + rng.nextInt(25);               // everybody reacts at their own speed
    }

    /** Command: go after this entity regardless of teams. */
    void forceTarget(Entity e) {
        long n = NPCLifePlugin.get().brains().now();
        revenge = e;
        revengeUntil = n + 20 * 120;
        avoid = null;
        if (target != e) { target = e; ringCount = 0; lastSeenTarget = n; lastKnown = e.getLocation().clone(); visible = true; visAt = n; }
    }

    // ------------------------------------------------------------------ events
    void onHurt(Entity damager, double dmg, boolean critHit) {
        long n = NPCLifePlugin.get().brains().now();
        if (me != null) log("HURT " + fmt(dmg) + (critHit ? " CRIT" : "") + " hp-after=" + fmt(Math.max(0, me.getHealth() - dmg)) + " by=" + (damager == null ? "?" : damager.getName()));
        hitsTaken = n - lastHitTaken < 25 ? hitsTaken + 1 : 1;
        lastHitTaken = n;
        lastHurtTick = n;
        brain.flight.hitInAir();
        combo = 0;
        confidence = clamp01(confidence - Math.min(0.12, dmg * 0.015) * (prof != null && prof.has(0.75) ? 0.5 : 1.0));
        if (damager == null || me == null) return;
        if (util.healing() && dist(me, damager) < 3.5) util.onHurtWhileHealing(dmg);
        boolean deflect = prof != null && critHit && damager == target && prof.has(0.8) && rng.nextDouble() < (prof.elite ? 0.7 : 0.5);
        if (deflect) {                                                          // crit deflection: sprint-hit right back instead of eating the next crit
            deflectUntil = n + 7;
            reactionUntil = n;
            brain.setManualSprint(true);
        } else if (prof != null && prof.has(0.7) && Brain.feetOnBlock(me) && rng.nextDouble() < 0.5 + prof.skill * 0.4)       // jump reset
            NPCLifePlugin.later(1, () -> { if (me != null && me.isValid()) hop(); });
        if (prof != null && !deflect && damager == target && prof.has(0.75)) pcritUntil = n + 14;   // punish crit: the knockback lifts us - crit on the way down
        // most players block after taking a 2-hit combo - but not against an axe, which would just disable the shield
        boolean axeHit = damager instanceof LivingEntity dl && dl.getEquipment() != null && Weapons.kind(dl.getEquipment().getItemInMainHand()) == Weapons.Kind.AXE;
        if (prof != null && hitsTaken >= 2 && prof.has(0.5) && !axeHit && !shieldUp && shieldReactAt == 0 && n >= shieldNextAllowed && n < nextAttack - 4
                && Gear.offhandIs(me.getInventory(), Material.SHIELD) && !util.healing() && rng.nextDouble() < 0.4 + prof.shieldUse * 0.4) {
            shieldReactAt = n + Math.max(1, prof.reactionTicks / 2);
            shieldReactHold = 8 + rng.nextInt(10);
        }
        String mt0 = t.team(), dt0 = NPCLifePlugin.get().teams().teamOf(damager);
        if (mt0 != null && dt0 != null && NPCLifePlugin.get().teams().areHostile(mt0, dt0)) NPCLifePlugin.get().brains().alertAllies(this, damager);
        if (damager == avoid) { avoid = null; avoidUntil = 0; }
        if (cfgB("revenge", true) && damager != target) {
            String mt = t.team(), dt = NPCLifePlugin.get().teams().teamOf(damager);
            if (mt == null || !mt.equalsIgnoreCase(dt)) {
                revenge = damager;
                revengeUntil = n + 20 * 12;
                if (target == null && prof != null && damager.isValid()) {             // being hit with no target: fight back right away
                    target = damager; ringCount = 0; lastSeenTarget = n; lastKnown = damager.getLocation().clone();
                    visible = true; visAt = n; reactionUntil = n + prof.reactionTicks;
                }
            }
        }
    }

    /** Its horse was hit: that's an attack on it, too. */
    void horseHurt(Entity by) {
        if (me == null || prof == null || by == null || !by.isValid() || by == me || sameTeamAs(by) || !(by instanceof LivingEntity)) return;
        long n = NPCLifePlugin.get().brains().now();
        lastHurtTick = n;
        String mt = t.team(), dt = NPCLifePlugin.get().teams().teamOf(by);
        if (mt != null && dt != null && NPCLifePlugin.get().teams().areHostile(mt, dt)) NPCLifePlugin.get().brains().alertAllies(this, by);
        if (!cfgB("revenge", true) || by == target) return;
        revenge = by;
        revengeUntil = n + 20 * 12;
        if (target == null) { target = by; ringCount = 0; lastSeenTarget = n; lastKnown = by.getLocation().clone(); visible = true; visAt = n; reactionUntil = n + prof.reactionTicks; }
    }

    /** Anyone hostile that close to it? */
    boolean foeWithin(double r) {
        if (!(brain.body() instanceof Player p)) return false;
        me = p;
        return (target != null && target.isValid() && dist(me, target) < r) || nearestHostile(r) != null;
    }

    void onDealt(double dmg) { confidence = clamp01(confidence + Math.min(0.08, dmg * 0.01)); }

    void onTotem() {
        log("TOTEM POP");
        lastPop = NPCLifePlugin.get().brains().now();
        confidence = clamp01(confidence - 0.3);
        // a pop gives Regeneration II + Absorption: high tiers turn it into aggro, but only if they aren't low on food too
        boolean fed = me != null && (me.getFoodLevel() >= 17 || me.getSaturation() >= 4);
        if (prof != null && prof.has(0.75) && fed && target != null) { aggroUntil = lastPop + 45 + rng.nextInt(20); retreatUntil = 0; }
        else if (!"aggressive".equals(prof == null ? "" : prof.style)) retreatUntil = lastPop + 40 + rng.nextInt(80);   // cautious after a pop
        util.afterPop();
    }

    // ------------------------------------------------------------------ movement
    private boolean jumpIn;
    private long jumpInAt;

    private double pref() {
        if (now >= prefUntil) { prefUntil = now + 40 + rng.nextInt(80); prefNoise = (rng.nextDouble() - 0.5) * 1.4; }
        Weapons.Kind k = Weapons.kind(me.getInventory().getItemInMainHand());
        double d = Math.max(1.8, Weapons.preferredDistance(k) + (0.5 - prof.aggression) * 0.8 + prefNoise);
        if (k != Weapons.Kind.SWORD && k != Weapons.Kind.AXE && k != Weapons.Kind.SPEAR) return d;
        // never settles where it can't reach them: it hits from a jump, and somebody lower or higher is further away than it looks
        BoundingBox bb = target.getBoundingBox();
        double eye = me.getLocation().getY() + 1.9, up = Math.max(0, Math.max(eye - bb.getMaxY(), bb.getMinY() - eye)), r = Weapons.reach(k, cfg("reach", 3.0) * longArms) - 0.25;
        return Math.max(1.2, Math.min(d, Math.sqrt(Math.max(1, r * r - up * up)) - 0.1 - tooShort));
    }

    private double tooShort;                    // swung and didn't reach them: goes closer next time
    private long blockedSince = -1, flankUntil, flankNext;
    private int flankDir;

    /**
     * Something is in the way (a pillar, the wall beside them, a web): which way round them gets it to a spot it can hit them from?
     * -1 / 1, or 0 if there's none near.
     */
    private int wayRound(Location here, Location tl, double r) {
        World w = tl.getWorld();
        double at = Math.atan2(here.getZ() - tl.getZ(), here.getX() - tl.getX());
        for (int i = 1; i <= 6; i++)
            for (int s : strafeDir > 0 ? new int[]{1, -1} : new int[]{-1, 1}) {
                double a = at - s * i * Math.toRadians(28);                       // strafing right goes round them clockwise
                double x = tl.getX() + Math.cos(a) * r, z = tl.getZ() + Math.sin(a) * r;
                if (!w.isChunkLoaded((int) Math.floor(x) >> 4, (int) Math.floor(z) >> 4)) continue;
                for (int dy : new int[]{0, 1, -1}) {
                    org.bukkit.block.Block f = w.getBlockAt((int) Math.floor(x), here.getBlockY() + dy, (int) Math.floor(z));
                    if (!f.isPassable() || f.isLiquid() || !f.getRelative(0, 1, 0).isPassable() || f.getRelative(0, -1, 0).isPassable()) continue;
                    if (Los.attackPoint(new Vector(x, f.getY() + 1.62, z), target) != null) return s;
                    break;
                }
            }
        return 0;
    }

    private void pathTo(Location goal0, boolean sprint, boolean spread) {
        Navigator nav = brain.navigator();
        if ((state == State.PURSUE || state == State.ENGAGE) && brain.flight.after(target)) return;   // elytra soldier: flies there
        vel.zero();
        if (now < setOffAt && !nav.isNavigating()) return;                      // nobody starts running in the very same moment as everyone else
        if (now % 40 == 0) pathFlip *= 0.5;
        if (nav.isNavigating() && now >= hazardAt) {                          // lava, cliff or void ahead? don't walk into it - pick another line
            hazardAt = now + 5;
            if (util.hazardAhead()) { nav.cancelNavigation(); navAt = now + 15 + rng.nextInt(10); pathFlip = (rng.nextBoolean() ? 1 : -1) * (3 + rng.nextDouble() * 5); strafeDir = -strafeDir; return; }
        }
        if (now >= navAt || !nav.isNavigating()) {
            navAt = now + 8 + rng.nextInt(8);
            Location goal = goal0;
            double whole = me.getLocation().distance(goal0);
            if (whole > 90 && !Ground.underground(me.getLocation())) {           // very far: run there in stretches, one huge path often can't be found
                double f = 60 / whole, mx = me.getLocation().getX() + (goal0.getX() - me.getLocation().getX()) * f, mz = me.getLocation().getZ() + (goal0.getZ() - me.getLocation().getZ()) * f;
                Location leg = Ground.safe(goal0.getWorld(), mx, mz, me.getLocation().getBlockY(), false);
                if (leg != null) { goal0 = leg; goal = leg; }
            }
            double off = spread ? line(whole) + pathFlip : 0;
            if (Math.abs(off) > 0.8 && whole > 7) {                              // its own way there
                boolean cave = Ground.underground(me.getLocation()) || Ground.underground(goal0);
                double nx = -(goal0.getZ() - me.getLocation().getZ()) / whole, nz = (goal0.getX() - me.getLocation().getX()) / whole;
                Location g2 = Ground.safe(goal0.getWorld(), goal0.getX() + nx * off, goal0.getZ() + nz * off, goal0.getBlockY(), cave);
                if (g2 != null) goal = g2;
            }
            if (!util.tryBridgeOrPearl(goal)) {
                float mod = (sprint ? 1.3f : 1.0f) * (float) prof.moveScale * (util.iceBoost() ? 1.25f : 1f)
                        * (shieldUp ? (float) cfg("shield-speed", 0.45) : 1f);
                nav.getLocalParameters().speedModifier(mod);
                nav.getLocalParameters().distanceMargin(prof.navMargin);
                nav.getLocalParameters().range((float) Math.max(30.0, me.getLocation().distance(goal) * 1.5));
                nav.setTarget(goal);
            }
        }
        brain.setManualSprint(sprint && !shieldUp);
        if (state == State.PURSUE) util.iceTick();                              // chasing: ice (or any solid block) under the feet for speed
        sprintJumpTick(sprint, nav);
    }

    /**
     * Charging / chasing: most NPCs sprint-jump (each decides for itself). EVERY single jump re-checks that the NPC is
     * sprinting, standing on the ground for a few ticks, and really moving at sprint speed - so it never starts a
     * jump chain from a walk, and it re-checks after every landing.
     */
    private void sprintJumpTick(boolean sprintWanted, Navigator nav) {
        if (state == State.PURSUE && prof.has(0.3)) chargeJump = true;           // not pearling (or pearl used): sprint-jump the whole way
        else if (now - lastPathTick > 40) chargeJump = rng.nextDouble() < clamp(0.45 + prof.aggression * 0.4 + (prof.has(0.3) ? 0.1 : 0), 0.3, 0.92);
        lastPathTick = now;
        if (!chargeJump || !sprintWanted || shieldUp || !nav.isNavigating()) return;
        if (!me.isSprinting()) me.setSprinting(true);
        brain.walker.hopFor(3);                                                 // like holding jump: jumps again on landing
    }

    private boolean fear;
    private long fearAt;

    void turnAndFight() { aggroUntil = now + 90; retreatUntil = 0; }
    /** They're stuck: goes right at them for a moment. */
    void press(int ticks) { aggroUntil = Math.max(aggroUntil, now + ticks); }

    /** Hard aggro: punishing a heal, pressing after its own totem pop, or under a charge order. */
    boolean hardAggro() { return now < aggroUntil || now < chargeUntil; }

    /**
     * One decision per chase. Within pursuit-run-distance (~22 blocks) it just runs, sprint-jumping - unless it is hard-aggroing.
     * Further, or hard-aggroing: it decides (distance, its own pearl habit) whether to pearl; if it does, it throws exactly ONE pearl this chase.
     */
    private void decideChase(double dist) {
        chaseDecided = true;
        chaseDecidedAt = dist;
        boolean hard = hardAggro();
        double runDist = cfg("pursuit-run-distance", 30);
        boolean hasPearl = prof.has(0.35) && !wings() && Gear.count(me.getInventory(), Material.ENDER_PEARL) > 0;
        if (!hasPearl || (dist <= runDist && !hard)) chasePearl = false;
        else chasePearl = rng.nextDouble() < clamp(0.15 + prof.pearlAff * 0.25 + (hard ? 0.25 : 0) + (dist > 45 ? 0.2 : 0), 0.05, 0.85);   // conserves pearls: mostly runs
        log("CHASE dist=" + fmt(dist) + (hard ? " hard-aggro" : "") + " -> " + (chasePearl ? "pearl once" : "run (sprint-jump)"));
    }

    /** An elytra soldier in the open: the elytra does what others use pearls for. (Under a roof it can't, so there it still may pearl.) */
    boolean wings() { return me != null && wings(me); }
    boolean wings(Entity body) { return t.flyer() && !brain.mount.has() && !brain.flight.covered() && !ElytraFlight.roofed(body.getLocation()) && NPCLifePlugin.get().getConfig().getBoolean("elytra.instead-of-pearls", true); }

    /** May it throw the one chase pearl right now? */
    boolean chasePearlReady(double dist) {
        if (state != State.PURSUE || !chaseDecided || !chasePearl || chasePearlUsed) return false;
        return dist >= (hardAggro() ? 8 : cfg("pursuit-run-distance", 30));
    }

    /** Order: charge at this enemy (an army-wide /npcx army charge). Most NPCs sprint-jump on the way. */
    void chargeAt(Entity v) {
        if (prof == null || me == null || v == null || !v.isValid()) return;
        long n = NPCLifePlugin.get().brains().now();
        target = null;                                                          // the order wins over whatever it was doing
        calmUntil = 0;
        revenge = v;                                                            // keeps this target even if its team isn't marked hostile
        revengeUntil = n + 20 * 90;
        alertTarget(v);
        brain.flight.bigTakeOff();
        brain.flight.callDown(v, true);                                         // already in the air: goes for them from there
        alertUntil = n + 20 * 90;
        chargeJump = rng.nextDouble() < 0.7 + prof.aggression * 0.2;
        setOffAt = n + (long) (rng.nextInt(26) * prof.sharp);
        lineUntil = 0;
        chargeUntil = n + 20 * 30;                                              // a charge order counts as hard aggro
        lastPathTick = n;
    }

    private void move() {
        if (brain.mount.riding()) { faceAwaySince = -1; brain.mount.fight.move(this); return; }   // on horseback
        if (util.bridging) { util.bridgeTick(); return; }
        Navigator nav = brain.navigator();
        Location here = me.getLocation(), tl = target.getLocation();
        Vector toT = new Vector(tl.getX() - here.getX(), 0, tl.getZ() - here.getZ());
        double dist = toT.length();
        if (dist < 0.05) return;
        if (state == State.ENGAGE && t.flyer() && grounded() && !util.healing() && !util.trap.busy() && !CombatUtil.inWeb(me) && brain.flight.again(target)) return;   // elytra soldier: up, and down on them again
        if (state == State.ENGAGE || state == State.PURSUE) {                     // a pillar, a web, the edge of their hole in between? goes round them to where it can get at them
            boolean blocked = dist < 4.5 && Math.abs(tl.getY() - here.getY()) < 3 && Los.attackPoint(me, target) == null;
            if (!blocked) { blockedSince = -1; flankUntil = Math.min(flankUntil, now + 4); }
            else if (blockedSince < 0) blockedSince = now;
            if (blocked && now - blockedSince >= 6 && now >= flankUntil && now >= flankNext) {
                flankDir = wayRound(here, tl, clamp(dist, 1.7, 2.6));
                flankUntil = now + (flankDir == 0 ? 0 : 40);
                flankNext = now + 8;
            }
        }
        boolean far = dist > 8 || (!visible && now >= flankUntil);
        boolean guard = airGuard && state == State.HOLD;
        String mode = cfgS("move-mode", "hybrid");
        if (!guard && ((state == State.PURSUE && now >= flankUntil) || (state == State.ENGAGE && far))) {
            pathTo(visible || lastKnown == null ? tl : lastKnown, dist > 10 || (state == State.PURSUE && dist > 4), true);
            return;
        }
        if (state == State.RETREAT && dist > 7) {
            Location g = util.retreatGoal();
            if (g != null) { pathTo(g, true, false); return; }
        }
        if (("navigator".equals(mode) || navFallback) && state == State.ENGAGE) {            // fallback: strafe by re-targeting the pathfinder
            if (now >= navAt) {
                navAt = now + 6 + rng.nextInt(4);
                Vector away = here.toVector().subtract(tl.toVector()).setY(0).normalize().rotateAroundY(Math.toRadians(25 * strafeDir));
                Location goal = tl.clone().add(away.multiply(pref()));
                nav.getLocalParameters().distanceMargin(0.8);
                nav.setTarget(goal);
            }
            if (now >= strafeUntil) { strafeUntil = now + 15 + rng.nextInt(40); if (rng.nextBoolean()) strafeDir = -strafeDir; }
            return;
        }
        if (nav.isNavigating()) { nav.cancelNavigation(); Vector cur = me.getVelocity(); vel.setX(cur.getX()); vel.setZ(cur.getZ()); }   // keeps its speed from running up

        Vector dir = toT.clone().multiply(1.0 / dist);
        Vector right = new Vector(-dir.getZ(), 0, dir.getX());
        double fwd = 0, side = 0;
        boolean sprint = false;
        if (now >= strafeUntil) {                                           // new strafe segment: varied, never a fixed loop
            strafeUntil = now + (long) ((8 + rng.nextInt(36)) * prof.tempo);
            swing = rng.nextGaussian() * 16;
            jumpIn = prof.has(0.35) && rng.nextDouble() < prof.rush * 0.5;
            if (rng.nextDouble() < 0.55) strafeDir = -strafeDir;
            strafeStrength = 0.55 + rng.nextDouble() * 0.45;
            if (rng.nextDouble() < 0.10 + (1 - prof.skill) * 0.12) pauseUntil = now + 3 + rng.nextInt(9);   // hesitation
        }
        side = now < pauseUntil ? 0 : strafeDir * strafeStrength;
        Vector forwardDir = dir;
        boolean faceAway = false;
        switch (state) {
            case RETREAT -> {
                boolean cornered = dist < 2.8 && now >= gapUntil && now >= nextAttack - 2 && !util.healing();
                if (cornered) { fwd = 0.25; side = strafeDir * 0.8; }                       // right on top of us: trade, don't hand out free hits
                else { fwd = -1; side = strafeDir * 0.25; sprint = !shieldUp; faceAway = true; }   // turn and RUN to make space (backpedalling is slow)
            }
            case HEAL -> {
                if (t.noDeaggro()) { fwd = 0; side = strafeDir * 0.35; }          // heals on the spot, still facing the enemy
                else { fwd = dist < 7 ? -0.6 : 0; side = strafeDir * 0.2; faceAway = dist < 7; }   // eating: walks away facing away
            }
            case HOLD -> {
                if (guard) { fwd = dist < 5.5 ? -0.9 : dist > 9.5 ? 0.5 : 0; side = strafeDir * 0.25; faceAway = dist < 5.5; }   // keeps clear of the spot under the flyer
                else if (shoreHold) { fwd = dist > 2.8 ? 0.6 : 0; side = strafeDir * 0.4; }      // fights from the shore
                else { fwd = 0; side = strafeDir * 0.25; }
            }
            default -> {
                double pref = pref();
                boolean ready = now >= nextAttack - 4;
                if (tokenHeld || dist < 4.2) {
                    if (dist > pref + 0.55) {
                        fwd = 1;
                        sprint = dist > pref + (prof.has(0.75) ? 0.8 : 2.2);              // high tiers sprint straight back in to re-hit (combos)
                        if (dist > pref + 1.5) forwardDir = dir.clone().rotateAroundY(Math.toRadians(swing));   // goes in at a bit of an angle, a different one every time
                    } else if (dist < pref - 0.55) { fwd = 0; side = strafeDir; }      // too close: strafe out of it, never walk backwards
                    else fwd = ready && prof.skill > 0.35 ? 0.35 : 0;
                    if (now < noKbUntil || now < aggroUntil) {   // no-KB crit / aggro: keep walking into them
                        if (dist > 1.4) fwd = 1;
                        if (now < aggroUntil && dist > pref + 0.8) sprint = true;
                    }
                } else {                                                      // others are on them already: stays close, looking for an opening
                    if (now >= hangUntil) { hangUntil = now + 24 + rng.nextInt(70); hang = 3.3 + Math.pow(rng.nextDouble(), 1.6) * 4.5; }
                    if (dist > hang + 0.8) { fwd = 0.9; sprint = dist > hang + 2.5; }
                    else if (dist < hang - 0.8) { fwd = 0; side = strafeDir; }
                }
                if (dist < 1.6) side = strafeDir;
                if (now < flankUntil) {                                           // on its way round them
                    side = flankDir;
                    fwd = clamp((dist - 2.3) * 0.8, -0.4, 0.7);
                    sprint = false;
                } else if (CombatUtil.inWeb(target) && dist < 5) {                      // caught: they aren't going anywhere. Close enough to hit what sticks out of the web, far enough to see it under it
                    double keep = 2.0 + prefNoise * 0.25;
                    fwd = dist > keep + 0.35 ? 1 : dist < Math.min(1.7, keep) ? -0.5 : 0;
                    side = strafeDir * (dist < 1.4 ? 0.7 : 0.3 * strafeStrength);
                    sprint = false;
                }
            }
        }
        if (util.trap.still()) {                                                    // busy placing: keeps its feet still, or walks to where it can see the next spot
            Vector to = util.trap.spot();
            if (to != null) to = to.subtract(here.toVector()).setY(0);
            boolean go = to != null && to.length() > 0.35;
            fwd = go ? to.clone().normalize().dot(dir) : dist > 3.3 ? 0.7 : 0;
            side = go ? to.normalize().dot(right) : 0;
            sprint = false; faceAway = false;
        }
        if (shieldUp) side *= 0.5;
        if (now < wtapUntil) sprint = false;
        if (faceAway && faceAwaySince < 0) { faceAwaySince = now; awayPitch = 4f + rng.nextFloat() * 6f; }
        if (!faceAway) faceAwaySince = -1;
        if (faceAway && now - faceAwaySince >= 6) {                             // moving away for real (not a 1-tick flicker): face where it is going
            Vector away = dir.clone().multiply(-1).add(right.clone().multiply(side * 0.25));
            forceAim((float) Math.toDegrees(Math.atan2(-away.getX(), away.getZ())), awayPitch, 3);
            ovSoft = true;                                                      // turning round is a normal-speed turn, not a throw flick
        }

        Vector wish = forwardDir.clone().multiply(fwd).add(right.clone().multiply(side));
        if (wish.lengthSquared() > 1) wish.normalize();
        for (Entity a : util.nearbyAllies(0.7)) {                              // shoulder to shoulder is fine, only not inside each other
            Vector away = here.toVector().subtract(a.getLocation().toVector()).setY(0);
            if (away.lengthSquared() > 0.0004) wish.add(away.normalize().multiply(0.4));
        }
        wish = util.safeMove(wish);

        double base = sprint ? 0.2806 : 0.2158;
        if (util.healing()) base *= 0.35;
        else if (shieldUp) base *= cfg("shield-speed", 0.45);                   // the shield slows movement down
        if (me.isInWater()) base *= (sprint ? 0.16 / 0.2806 : 0.11 / 0.2158) * (1 + 0.3 * util.depthStrider());   // water drag; depth strider boots cut it
        base *= prof.moveScale;
        vel.add(wish.multiply(base).subtract(vel).multiply(0.4));               // momentum: speed ramps up and down
        brain.setManualSprint(sprint && !shieldUp && !util.healing());
        boolean swimPose = me.isInWater() && sprint && !shieldUp;                   // sprint-swimming pose
        if (me.isSwimming() != swimPose) me.setSwimming(swimPose);
        long kb = (long) (8 - 3 * prof.skill);
        if (now - lastHurtTick < kb) return;                                    // let knockback play out, don't cancel it
        Vector v = me.getVelocity();
        if (grounded()) {
            v.setX(vel.getX()); v.setZ(vel.getZ());
            if (jumpIn && sprint && !shieldUp && dist > 4.2 && fwd > 0.8 && now >= jumpInAt && !util.healing()) {   // some jump at them, some just run in
                jumpInAt = now + 11;
                brain.launched(8);
                v.setY(0.42);
                v.add(forwardDir.clone().multiply(0.2));
            }
        } else if (wish.lengthSquared() > 0.01) {                               // steers in mid-air as much as a player can, no more and no less
            Vector push = wish.clone().multiply((me.isSprinting() ? 0.0255 : 0.0196) / Math.max(1, wish.length()));
            v.setX(v.getX() + push.getX()); v.setZ(v.getZ() + push.getZ());
        }
        me.setVelocity(v);
        if (now >= moveCheckAt) {                                               // self-check: does direct movement actually move this NPC?
            Vector cur = here.toVector();
            if (moveCheckPos != null && grounded() && vel.length() > 0.12 && !util.healing() && cur.distance(moveCheckPos) < 0.35) velFails++;
            else velFails = Math.max(0, velFails - 1);
            moveCheckPos = cur;
            moveCheckAt = now + 15;
            if (velFails >= 3) navFallback = true;                              // no: use the pathfinder for close-range movement from now on
        }
    }
}
