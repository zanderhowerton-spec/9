package dev.npclife;

import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.util.Vector;

import java.util.Random;

/**
 * How a soldier fights from the saddle, like cavalry: rides at its enemy, hits in passing, rides on through, wheels round and comes
 * again; now and then it reins in and hacks away from close by. With a spear it lowers it for the charge, with a bow it may stay out
 * of reach for a while and shoot as it rides round them.
 */
final class MountedFight {
    private enum Pass { CHARGE, THROUGH, CLOSE }

    private final Mount m;
    private final Brain b;
    private final Random rng = new Random();
    private Pass pass = Pass.CHARGE;
    private long until, chargeSince, archerUntil, fleeSince = -1;
    private int side = 1;
    private double run;
    private boolean archer;
    private Entity last;

    MountedFight(Mount m, Brain b) { this.m = m; this.b = b; }

    /** Keeping its distance and shooting for now? (Only asked if it has a bow.) */
    boolean archer() {
        long now = NPCLifePlugin.get().brains().now();
        if (now >= archerUntil) { archerUntil = now + 20 * (10 + rng.nextInt(15)); archer = rng.nextDouble() < 0.45; }
        return archer;
    }

    /** One tick of movement in a fight. */
    void move(Combat c) {
        Location me = m.horse().getLocation(), at = c.visible || c.lastKnown == null ? c.target.getLocation() : c.lastKnown;
        if (at.getWorld() != me.getWorld()) return;
        if (c.target != last) { last = c.target; pass = Pass.CHARGE; chargeSince = c.now; side = rng.nextBoolean() ? 1 : -1; }
        Vector off = me.toVector().subtract(at.toVector()).setY(0);                      // from the enemy to the horse
        if (off.lengthSquared() < 0.01) off = new Vector(rng.nextDouble() - 0.5, 0, rng.nextDouble() - 0.5);
        double d = off.length();
        off.normalize();
        switch (c.state) {
            case RETREAT, HEAL -> {                                                       // away at a gallop; once it's clear of them it takes its time
                m.lance(false);
                pass = Pass.CHARGE; chargeSince = c.now;
                if (c.t.noDeaggro() && c.state == Combat.State.HEAL) { round(me, at, off, 6, 0.24); return; }
                if (d > 26) { fleeSince = -1; m.steer(null, 0); return; }
                if (fleeSince < 0) fleeSince = c.now;
                else if (c.now - fleeSince > 130) { fleeSince = -1; c.turnAndFight(); }     // can't shake them off: turns round and fights
                Vector out = off.clone().rotateAroundY(side * 0.35).multiply(24);
                m.steer(me.clone().add(out), c.util.healing() && d > 13 ? 0.24 : m.gallop());
                return;
            }
            case HOLD -> { m.lance(false); round(me, at, off, 11, 0.24); return; }
            default -> { }
        }
        fleeSince = -1;
        Weapons.Kind k = Weapons.kind(c.me.getInventory().getItemInMainHand());
        if (k == Weapons.Kind.BOW && d < 40) { m.lance(false); round(me, at, off, 15, 0.3); return; }   // horse archer
        boolean spear = k == Weapons.Kind.SPEAR;
        switch (pass) {
            case CHARGE -> {
                double eta = Math.min(25, d / Math.max(0.25, m.speed()));
                Vector tv = c.targetVel();
                Location to = at.clone().add(tv.getX() * eta, 0, tv.getZ() * eta);           // where they'll be
                Vector on = to.toVector().subtract(me.toVector()).setY(0);
                if (on.lengthSquared() > 0.01) {
                    on.normalize();
                    double wide = spear ? 0.5 : 1.1;
                    to.add(-on.getZ() * side * wide, 0, on.getX() * side * wide);                 // passes right beside them, doesn't run into them
                    to.add(on.getX() * 4, 0, on.getZ() * 4);
                }
                m.steer(to, m.gallop());
                double facing = Math.abs(HeadUtil.wrap((float) (Mount.yawOf(-off.getX(), -off.getZ()) - m.yaw())));
                m.lance(spear && c.visible && !c.shieldUp && !c.util.healing() && !c.util.throwing() && d < 24 && d > 1.2 && facing < 60 && m.speed() > 0.18);
                if (d < 2.4 || (d < 7 && facing > 75)) {                                    // there, or past them
                    boolean fast = m.speed() > 0.26;
                    pass = rng.nextDouble() < (spear ? 0.95 : fast ? 0.7 : 0.35) ? Pass.THROUGH : Pass.CLOSE;
                    until = c.now + (pass == Pass.THROUGH ? 18 + rng.nextInt(18) : 24 + rng.nextInt(46));
                    run = m.yaw() + (rng.nextDouble() - 0.5) * 24;
                } else if (c.now - chargeSince > 20 * 12) { chargeSince = c.now; side = -side; }
            }
            case THROUGH -> {
                double r = Math.toRadians(run);
                m.steer(me.clone().add(-Math.sin(r) * 10, 0, Math.cos(r) * 10), m.gallop());
                if (d > 3.5) m.lance(false);
                if (c.now >= until || d > 18) { pass = Pass.CHARGE; chargeSince = c.now; if (rng.nextDouble() < 0.4) side = -side; }
            }
            case CLOSE -> {
                m.lance(false);
                round(me, at, off, spear ? 3.2 : 2.3, 0.2);
                if (c.now >= until || d > 7) { pass = d > 7 ? Pass.CHARGE : Pass.THROUGH; chargeSince = c.now; until = c.now + 22 + rng.nextInt(18); run = m.yaw() + (rng.nextDouble() - 0.5) * 60; }   // rides out of it for another run
            }
        }
    }

    /** Rides round them at that distance. */
    private void round(Location me, Location at, Vector off, double r, double v) {
        Vector next = off.clone().rotateAroundY(side * Math.min(1.1, 3.2 / Math.max(1.5, r))).multiply(r);
        m.steer(at.clone().add(next), v);
    }
}
