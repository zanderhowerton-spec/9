package dev.npclife;

import org.bukkit.Location;
import org.bukkit.entity.Player;

/**
 * Sprint-jumping while travelling (marching, surrounding, following, retreating): like a player holding sprint + jump.
 * It jumps the very tick it lands, and every jump gets the vanilla sprint-jump boost.
 */
final class SprintJumper {
    private long nextHop;

    void tick(Brain b, Player p, long now) {
        if (!b.navigator().isNavigating()) return;
        if (!p.isSprinting()) p.setSprinting(true);                             // holding sprint
        Location goal = b.navigator().getTargetAsLocation();
        if (goal != null && goal.getWorld() == p.getWorld()
                && Math.hypot(goal.getX() - p.getLocation().getX(), goal.getZ() - p.getLocation().getZ()) < 3.0) return;   // arriving: let go of jump
        if (now >= nextHop && b.grounded() && !b.lavaJump() && b.sprintHop()) nextHop = now + 1;   // no wait: jumps the tick it touches the ground
    }
}
