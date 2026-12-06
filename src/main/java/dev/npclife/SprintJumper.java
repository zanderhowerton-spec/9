package dev.npclife;

import org.bukkit.entity.Player;
import org.bukkit.util.Vector;

import java.util.Random;

/**
 * Sprint-jumping while travelling (marching, charging, surrounding). Every single jump re-checks that the NPC is
 * sprinting, has been on the ground for a few ticks and is really moving at sprint speed.
 */
final class SprintJumper {
    private final Random rng = new Random();
    private long since = -1, nextHop, prevAt;
    private Vector prev;
    private boolean fast;

    void tick(Brain b, Player p, long now) {
        if (now >= prevAt + 5) {
            Vector cur = p.getLocation().toVector();
            fast = prev != null && Math.hypot(cur.getX() - prev.getX(), cur.getZ() - prev.getZ()) > 0.9;   // ~sprint speed over 5 ticks
            prev = cur;
            prevAt = now;
        }
        boolean ok = p.isSprinting() && b.grounded() && fast;
        if (ok) { if (since < 0) since = now; } else since = -1;
        if (!b.navigator().isNavigating()) return;
        if (since >= 0 && now - since >= 3 && now >= nextHop) {
            b.hop();
            nextHop = now + 5 + rng.nextInt(6);
            since = -1;                                                         // must be sprinting on the ground again before the next jump
        }
    }
}
