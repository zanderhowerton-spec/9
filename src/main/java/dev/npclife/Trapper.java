package dev.npclife;

import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Trapping people the way good PvP players do it. Every web and every block goes down with a real click: the item is in its hand, and
 * its crosshair has to be on the block it clicks (see {@link Crosshair}) - otherwise nothing gets placed.
 * <ul>
 * <li>Web: at the feet, where they're about to step.</li>
 * <li>Head web: whoever is hit against a wall goes up instead of back. The web goes into the block their head is in, clicked onto the
 *     wall right beside their head. They hang there and can't aim out of it, while the rest of their body stays open.</li>
 * <li>Death chamber: closes the box round that head web - top, sides, front, everything but the bottom - so water can't wash it away.</li>
 * <li>Torture chamber: someone in a 1x1 hole gets a block right over their head. No jumping out, no crits, no knockback - and the sides
 *     stay open for hitting them.</li>
 * </ul>
 */
final class Trapper {
    private enum Job { WEB, HEADWEB, BOX, LID }

    private static final BlockFace[] SIDES = {BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST};
    /** Who is being webbed / walled in at the moment, and until when: one soldier does it, not five at once. */
    private static final Map<UUID, Long> webbing = new HashMap<>(), building = new HashMap<>();

    private final Combat c;
    private final CombatUtil u;

    private Job job;
    private LivingEntity who;
    private Block cell, web, rolledWeb;
    private Crosshair.Click click;
    private final List<Block> todo = new ArrayList<>(), mine = new ArrayList<>();
    private long from, act, until, armed, searchAt, nextAt, hopAt, lineAt, headCd, lidAt, boxAt = -1, rolledHit = -1000, holeSince = -1;
    private int moved, lost, placed, hops;
    private boolean pre;
    private long checkAt = -1;

    Trapper(Combat c, CombatUtil u) { this.c = c; this.u = u; }

    boolean busy() { return job != null || boxAt > 0; }

    /** Standing (more or less) still for it. Webbing someone's feet is done on the run. */
    boolean still() { return job != null && job != Job.WEB; }

    private Vector eye() { return c.me.getEyeLocation().toVector(); }
    private static String at(Block b) { return b.getX() + "," + b.getY() + "," + b.getZ(); }
    private static boolean taken(Map<UUID, Long> m, Entity e, long now) { return m.getOrDefault(e.getUniqueId(), 0L) > now; }

    private static void claim(Map<UUID, Long> m, Entity e, long until, long now) {
        if (m.size() > 300) m.values().removeIf(t -> t < now);
        m.put(e.getUniqueId(), until);
    }

    // ------------------------------------------------------------------ deciding
    /** Its hit just landed. */
    void hit() {
        rolledHit = c.now;
        if (job == null && boxAt < 0) headweb();
    }

    /** Asked a few times a second during a fight. True: its hands are busy with a trap. */
    boolean consider(double dist) {
        if (busy()) return true;
        long now = c.now;
        if (!(c.target instanceof LivingEntity v) || dist > 4.8 || !c.visible || c.brain.mount.riding() || v.isInsideVehicle()
                || c.state == Combat.State.HEAL || c.state == Combat.State.RETREAT) { holeSince = -1; return false; }
        Block w = Los.webOn(v);
        if (w != null) return joinIn(v, w);
        if (lid(v)) return true;
        if (now > rolledHit + 10 && v.getNoDamageTicks() >= v.getMaximumNoDamageTicks() - 6) { rolledHit = now; return headweb(); }   // a teammate just hit them
        return false;
    }

    /** Are they up against a wall where the next hit could end with a web in their head? */
    boolean atWall() {
        if (!(c.target instanceof LivingEntity v) || !knows("headweb", "headweb-min-skill", 0.3) || v.isInsideVehicle()) return false;
        double floor = floor(v);
        return !Double.isNaN(floor) && column(v, v.getBoundingBox(), (int) Math.floor(floor + Math.min(1.62, v.getHeight() - 0.2))) != null;
    }

    private boolean headweb() {
        long now = c.now;
        if (now < headCd || !(c.target instanceof LivingEntity v) || !c.visible || v.getHealth() <= 3 || v.isInsideVehicle()
                || c.brain.mount.riding() || u.healing() || u.throwing() || u.usingItem() || c.shieldUp || !knows("headweb", "headweb-min-skill", 0.3)) return false;
        if (Gear.findSlot(c.me.getInventory(), Material.COBWEB) < 0 || Los.webOn(v) != null || Los.webOn(c.me) != null || taken(webbing, v, now)) return false;
        pre = c.prof.has(0.8) && c.rng.nextDouble() < 0.3;
        double floor = floor(v);
        int react = Math.max(0, c.prof.reactionTicks / 4 - 1 + c.rng.nextInt(2));
        Block head = Double.isNaN(floor) ? null : headCell(v, path(v, floor, 14), floor, lag(v) + react + 4);
        if (head == null) return false;                                          // not against a wall
        double own = Combat.cfg("web-frequency", 1.0) * (0.35 + 0.65 * c.prof.skill) * Math.max(0.7, Math.min(1.25, 0.6 + 0.45 * c.prof.webAff)) * (0.7 + 0.3 * c.prof.utility);
        if (!wants("headweb", own)) return false;
        begin(Job.HEADWEB, v, react, 15);
        cell = head;
        claim(webbing, v, until + 5, now);
        c.log("HEADWEB try at " + at(head) + " dist=" + Combat.fmt(Combat.dist(c.me, v)));
        scroll(Material.COBWEB);
        return true;
    }

    /** They hang in a web by the head: does it build the box round it? */
    private boolean joinIn(LivingEntity v, Block w) {
        if (w.equals(rolledWeb)) return false;                                   // made up its mind about this one already
        rolledWeb = w;
        if (w.getY() <= v.getLocation().getBlockY() || !wantsBox(v)) return false;   // that's a web at their feet
        boxAt = c.now + 1 + c.rng.nextInt(4);
        return true;
    }

    private boolean wantsBox(LivingEntity v) {
        if (!knows("chamber", "chamber-min-skill", 0.7) || taken(building, v, c.now) || block() == null) return false;
        boolean mates = NPCLifePlugin.get().brains().attackersOf(v, c) > 0;      // somebody keeps hitting them meanwhile
        return wants("chamber", (mates ? 1.4 : 0.75) * (0.6 + 0.4 * c.prof.utility));
    }

    /** Is it good enough for that trap at all? (Told to do it every time - 100% - anyone does.) */
    private boolean knows(String trap, String minSkill, double def) {
        double chance = c.t.trap(trap);
        return chance > 0 && (chance > 0.995 || c.prof.has(Combat.cfg(minSkill, def)));
    }

    /** Rolls the dice: as often as it's set to, a bit more or less depending on the NPC (own: about 1). 0% is never and 100% every time, for everyone. */
    private boolean wants(String trap, double own) {
        double chance = c.t.trap(trap);
        return c.rng.nextDouble() < chance * (own + (1 - Math.min(1, own)) * Math.pow(chance, 4));
    }

    /** Web at their feet (see CombatUtil#tryWeb, which decides when and where). */
    void web(LivingEntity v, Block spot, int react) {
        begin(Job.WEB, v, react, 16);
        cell = spot;
        scroll(Material.COBWEB);
    }

    // ------------------------------------------------------------------ doing it
    private void begin(Job j, LivingEntity v, int react, int limit) {
        long now = c.now;
        c.lowerShield();
        job = j; who = v;
        from = now; act = now + react; until = act + limit;
        cell = null; click = null; armed = -1; searchAt = 0; nextAt = 0; hopAt = 0; lineAt = 0;
        moved = lost = placed = hops = 0;
        mine.clear();
        c.itemSwapUntil = Math.max(c.itemSwapUntil, now + 3);
    }

    /** Puts everything away and goes back to the weapon. */
    void stop(String why) {
        if (job != null && why != null) c.log(job + " given up: " + why);
        boolean had = job != null || boxAt > 0;
        job = null; who = null; cell = null; web = null; click = null; boxAt = -1;
        todo.clear();
        if (had) c.restoreWeaponLater(1 + c.rng.nextInt(2) + (int) ((1 - c.prof.skill) * 4));
    }

    void tick() {
        long now = c.now;
        if (checkAt > 0 && now >= checkAt) {
            checkAt = -1;
            if (c.target instanceof LivingEntity v) { Block w = Los.webOn(v); c.log(w == null ? "HEADWEB missed them" : "HEADWEB caught them, feet " + Combat.fmt(v.getLocation().getY() - Math.floor(w.getY() - 1.0)) + " above the block below the web"); }
        }
        if (job == null) {
            if (boxAt > 0) { c.itemSwapUntil = Math.max(c.itemSwapUntil, now + 2); if (now >= boxAt) box(); }
            return;
        }
        if (who != c.target || !who.isValid() || who.isDead() || who.getWorld() != c.me.getWorld()) { stop("they're gone"); return; }
        if (now > until) { stop(cell != null && click == null ? "can't see a block to put it on" : "too slow"); return; }
        if (job != Job.WEB && (c.state == Combat.State.HEAL || c.state == Combat.State.RETREAT)) { stop("has to look after itself"); return; }
        c.itemSwapUntil = Math.max(c.itemSwapUntil, now + 3);                      // hands are busy: no hitting meanwhile
        if (now < act) { if (cell != null) lined(); return; }
        switch (job) {
            case WEB -> feet();
            case HEADWEB -> head();
            case BOX, LID -> build();
        }
    }

    private void feet() {
        long now = c.now;
        if (c.prof.skill >= 0.5 && moved < 3) {                                  // a good player corrects at the last moment if they change direction
            Block b = u.predictFeet(who.getLocation(), c.targetVel(), 1 + c.pingTicks());
            if (b != null && !b.equals(cell) && b.getLocation().distance(cell.getLocation()) <= 1.8 && !b.equals(c.me.getLocation().getBlock())) { cell = b; click = null; armed = -1; moved++; }
        }
        if (Los.webOn(who) != null) { stop("a teammate was faster"); return; }     // a second web on top would only protect them
        if (!Crosshair.free(cell) || c.me.getLocation().getBlock().equals(cell)) { stop("no room for it"); return; }
        if (!ready(Material.COBWEB)) return;
        put(Material.COBWEB, "cleanup-seconds", 60);
        c.log("WEB down at " + at(cell) + " after " + (now - from) + " ticks");
        if (c.rng.nextDouble() < 0.35) NPCLifePlugin.later(2 + c.rng.nextInt(2), () -> { if (c.me.isValid()) c.me.swingMainHand(); });   // a spammy double click, like players do
        job = null;
        c.restoreWeaponLater(2 + c.rng.nextInt(4));
    }

    private void head() {
        long now = c.now;
        if (Los.webOn(who) != null) { stop("a teammate was faster"); return; }
        if (Los.webOn(c.me) != null) { stop("caught in a web itself"); return; }
        double floor = floor(who);
        BoundingBox[] p = Double.isNaN(floor) ? null : path(who, floor, 14);
        int lag = lag(who);
        boolean good = p != null && cell != null && click != null && (catches(cell, p, lag, lag + 5) || (pre && catches(cell.getRelative(BlockFace.DOWN), p, lag, lag)));
        if (!good) {                                                             // aims at where their head will be once the crosshair gets there, not at where it is
            Block b = p == null ? null : headCell(who, p, floor, lag + 1 + turn());
            if (b == null) { if (++lost > 5) stop("they got away from the wall"); return; }
            lost = 0;
            if (!b.equals(cell)) {
                cell = b; click = null; armed = -1;
                if (++moved > 6) { stop("they move too much"); return; }
            }
        }
        if (!ready(Material.COBWEB)) return;
        Block on = click == null ? null : click.on;
        put(Material.COBWEB, "cleanup-seconds", 60);
        c.log("HEADWEB down at " + at(cell) + (Double.isNaN(floor) ? "" : " (block " + (cell.getY() - (int) Math.floor(floor + 0.01) + 1) + " up)") + " against " + (on == null ? "?" : on.getType()) + " after " + (now - from) + " ticks"
                + " rise=" + Combat.fmt(Double.isNaN(floor) ? 0 : who.getLocation().getY() - floor) + (pre ? " (hits them into it)" : ""));
        headCd = now + (long) ((45 + c.rng.nextInt(90)) * (1 - Math.max(0, c.t.trap("headweb") - 0.6) * 1.2));
        checkAt = now + 8;
        u.webbed();
        claim(webbing, who, now + 60, now);
        c.press(40);
        LivingEntity v = who;
        rolledWeb = cell;
        job = null;
        if (!pre && wantsBox(v)) boxAt = now + 2 + c.rng.nextInt(3);
        else { if (pre) rolledWeb = null; c.restoreWeaponLater(1 + c.rng.nextInt(2) + (int) ((1 - c.prof.skill) * 4)); }
    }

    /** Is the item in its hand and the crosshair where it has to be? Turns that way if not. */
    private boolean ready(Material m) {
        boolean lined = lined();
        PlayerInventory inv = c.me.getInventory();
        if (inv.getItemInMainHand().getType() != m) { if (!scroll(m)) stop("has none left"); return false; }
        if (!lined) { armed = -1; return false; }
        if (armed < 0) armed = c.now + c.pingTicks();                             // the click reaches the server a moment later
        return c.now >= armed;
    }

    private boolean scroll(Material m) {
        PlayerInventory inv = c.me.getInventory();
        int s = Gear.findSlot(inv, m);
        return s >= 0 && Gear.hold(inv, s);
    }

    /** Turns its head to the spot it has to click. True once the crosshair really is on it. */
    private boolean lined() {
        if (cell == null) return false;
        Vector eye = eye();
        if (click == null || !Crosshair.works(c.me, eye, click.at, cell)) {
            if (c.now < searchAt) return false;
            searchAt = c.now + 2;
            click = Crosshair.find(c.me, eye, cell, c.yaw, c.pitch);
            if (click == null) return false;
        }
        look(eye, click.at);
        Crosshair.Click k = Crosshair.now(c.me, c.yaw, c.pitch);
        return k != null && k.cell.equals(cell);
    }

    private void look(Vector eye, Vector at) {
        Vector d = at.clone().subtract(eye);
        if (d.lengthSquared() < 1e-4) return;
        d.normalize();
        c.flick((float) Math.toDegrees(Math.atan2(-d.getX(), d.getZ())), (float) Math.toDegrees(-Math.asin(Math.max(-1, Math.min(1, d.getY())))), 3);
    }

    private void put(Material m, String ttlKey, double ttlSeconds) {
        BlockData old = cell.getBlockData();
        c.me.swingMainHand();                                                    // right click: the arm swings as it goes down
        cell.setType(m);
        Gear.consumeMaterial(c.me.getInventory(), m);
        CombatUtil.sound(cell);
        long ttl = (long) (Combat.cfg(ttlKey, ttlSeconds) * 20);
        Cleanup.trackReplace(cell, old, ttl);
    }

    // ------------------------------------------------------------------ where the head web goes
    /**
     * The block their head will be in at that moment - as long as there's a wall right next to it to hang the web on. Knocked up against the
     * wall that's the third block up (the ground counts as the first); standing, it's the block at head height.
     */
    private Block headCell(LivingEntity v, BoundingBox[] path, double floor, int when) {
        BoundingBox b = path[Math.min(when, path.length - 1)];
        int stand = (int) Math.floor(floor + Math.min(1.62, v.getHeight() - 0.2)), top = (int) Math.floor(b.getMaxY() - 0.12);
        Block x = top > stand || pre ? column(v, b, stand + 1) : null;
        return x != null || b.getMinY() - floor > 0.9 ? x : column(v, b, stand);
    }

    /** Does their upper body get into that block some time in there, with their legs still sticking out below? */
    private static boolean catches(Block cell, BoundingBox[] path, int from, int to) {
        for (int i = from; i <= to && i < path.length; i++) {
            BoundingBox b = path[i];
            if (Math.min(b.getMaxX(), cell.getX() + 1) - Math.max(b.getMinX(), cell.getX()) < 0.15 || Math.min(b.getMaxZ(), cell.getZ() + 1) - Math.max(b.getMinZ(), cell.getZ()) < 0.15) continue;
            if (b.getMaxY() > cell.getY() + 0.08 && b.getMinY() < cell.getY() - 0.3) return true;
        }
        return false;
    }

    /** A player's game is a little ahead of what the server sees of it. */
    private static int lag(LivingEntity v) { return v instanceof org.bukkit.entity.Player p && !Combat.isNpc(p) ? Math.max(0, Math.min(4, p.getPing() / 50)) : 0; }

    /** About how many ticks its crosshair needs to get to where it has to click. */
    private int turn() {
        if (cell == null) return 3;
        Vector to = click != null ? click.at.clone() : cell.getLocation().add(0.5, 0.5, 0.5).toVector();
        return 1 + (int) Math.min(5, Math.toDegrees(to.subtract(eye()).angle(Combat.dirOf(c.yaw, c.pitch))) / 9);
    }

    /** Where their body will be over the next ticks if nothing stops it: their own pace, the knockback they just got, gravity, walls. 0 is now. */
    private BoundingBox[] path(LivingEntity v, double floor, int ticks) {
        World w = v.getWorld();
        BoundingBox b = v.getBoundingBox();
        BoundingBox[] out = new BoundingBox[ticks + 1];
        out[0] = b.clone();
        boolean air = b.getMinY() > floor + 0.02, pushed = air;
        Vector m;
        if (Combat.isNpc(v)) m = v.getVelocity();
        else {
            Vector step = c.targetStep(), hit = CombatListener.knock(v, c.now, 3 + lag(v));
            if (hit != null && !air && step.getY() < 0.15) { m = hit; pushed = true; }                     // the hit has only just landed: up they go
            else if (air) m = new Vector(step.getX() * 0.91, (step.getY() - 0.08) * 0.98, step.getZ() * 0.91);
            else m = new Vector(step.getX(), 0, step.getZ());
        }
        for (int i = 1; i <= ticks; i++) {
            BoundingBox to = b.clone().shift(m.getX(), 0, 0);
            if (blocked(w, to)) m.setX(0); else b = to;
            to = b.clone().shift(0, 0, m.getZ());
            if (blocked(w, to)) m.setZ(0); else b = to;
            to = b.clone().shift(0, m.getY(), 0);
            if (to.getMinY() <= floor) { b.shift(0, floor - b.getMinY(), 0); m.setY(0); air = false; }
            else if (m.getY() > 0 && blocked(w, to)) m.setY(0);
            else { b = to; air = true; }
            if (air) { m.setX(m.getX() * 0.91); m.setZ(m.getZ() * 0.91); m.setY((m.getY() - 0.08) * 0.98); }
            else if (pushed) { m.setX(m.getX() * 0.546); m.setZ(m.getZ() * 0.546); }
            out[i] = b.clone();
        }
        return out;
    }

    private static boolean blocked(World w, BoundingBox b) {
        for (int x = (int) Math.floor(b.getMinX() + 1e-3); x <= (int) Math.floor(b.getMaxX() - 1e-3); x++)
            for (int y = (int) Math.floor(b.getMinY() + 1e-3); y <= (int) Math.floor(b.getMaxY() - 1e-3); y++)
                for (int z = (int) Math.floor(b.getMinZ() + 1e-3); z <= (int) Math.floor(b.getMaxZ() - 1e-3); z++)
                    if (!w.getBlockAt(x, y, z).isPassable()) return true;
        return false;
    }

    /** Out of the blocks their body is in at that height: the one they're in the most that has a wall next to it. */
    private Block column(LivingEntity v, BoundingBox bb, int y) {
        World w = v.getWorld();
        Block best = null;
        double most = 0;
        for (int x = (int) Math.floor(bb.getMinX() + 1e-3); x <= (int) Math.floor(bb.getMaxX() - 1e-3); x++)
            for (int z = (int) Math.floor(bb.getMinZ() + 1e-3); z <= (int) Math.floor(bb.getMaxZ() - 1e-3); z++) {
                double share = (Math.min(bb.getMaxX(), x + 1) - Math.max(bb.getMinX(), x)) * (Math.min(bb.getMaxZ(), z + 1) - Math.max(bb.getMinZ(), z)) / (bb.getWidthX() * bb.getWidthZ());
                if (share < 0.3) continue;
                Block b = w.getBlockAt(x, y, z);
                if (b.equals(cell)) share += 0.2;                                // doesn't jump back and forth between two
                if (share <= most || !Crosshair.free(b) || CombatUtil.touchesWater(b) || !walled(b, v) || ours(b) || !legsOpen(b, v)) continue;
                most = share; best = b;
            }
        return best;
    }

    /** With a web in there, could it still hit what hangs out below? (Not if they stand in a hole: then the web would only protect them.) */
    private boolean legsOpen(Block web, LivingEntity v) {
        BoundingBox bb = v.getBoundingBox();
        double ground = floor(c.me);
        Vector eye = eye();
        if (!Double.isNaN(ground)) eye.setY(ground + 1.62);
        double x = Math.max(bb.getMinX(), Math.min(bb.getMaxX(), eye.getX())), z = Math.max(bb.getMinZ(), Math.min(bb.getMaxZ(), eye.getZ()));
        BoundingBox box = BoundingBox.of(web);
        int seen = 0;
        for (double down : new double[]{0.2, 0.4, 0.6, 0.8}) {
            Vector leg = new Vector(x, web.getY() - down, z), d = leg.clone().subtract(eye);
            double len = d.length();
            if (len > 0.1 && box.rayTrace(eye, d.multiply(1 / len), len) == null && Los.clearLine(v.getWorld(), eye, leg)) seen++;
        }
        return seen >= 2;
    }

    /** A wall right beside it - and not on its own side of them. */
    private boolean walled(Block b, LivingEntity v) {
        Vector to = v.getLocation().toVector().subtract(c.me.getLocation().toVector()).setY(0);
        if (to.lengthSquared() > 1e-4) to.normalize();
        for (BlockFace f : SIDES) if (wall(b.getRelative(f)) && to.getX() * f.getModX() + to.getZ() * f.getModZ() > -0.45) return true;
        return false;
    }

    private static boolean wall(Block b) { return b.getType().isSolid() && !b.isPassable() && b.getType() != Material.COBWEB; }

    /** Would the web catch itself or a teammate? */
    private boolean ours(Block b) {
        BoundingBox box = BoundingBox.of(b);
        if (c.me.getBoundingBox().expand(0.1).overlaps(box)) return true;
        for (Entity e : u.nearbyAllies(6)) if (e.getBoundingBox().overlaps(box)) return true;
        return false;
    }

    /** The height of the ground under them (NaN: more than a jump up in the air). */
    private static double floor(LivingEntity v) {
        BoundingBox bb = v.getBoundingBox();
        World w = v.getWorld();
        double best = Double.NaN;
        for (double[] o : new double[][]{{0, 0}, {-0.28, -0.28}, {0.28, 0.28}, {-0.28, 0.28}, {0.28, -0.28}}) {
            RayTraceResult r = w.rayTraceBlocks(new Location(w, bb.getCenterX() + o[0], bb.getMinY() + 0.1, bb.getCenterZ() + o[1]), new Vector(0, -1, 0), 2.6, FluidCollisionMode.NEVER, true);
            if (r != null && (Double.isNaN(best) || r.getHitPosition().getY() > best)) best = r.getHitPosition().getY();
        }
        return best;
    }

    // ------------------------------------------------------------------ death chamber: the box round a head web
    private void box() {
        boxAt = -1;
        LivingEntity v = c.target instanceof LivingEntity l ? l : null;
        Block w = v == null ? null : Los.webOn(v);
        List<Block> cells = w == null || block() == null || taken(building, v, c.now) ? List.of() : around(w, v);
        if (cells.isEmpty()) { c.restoreWeaponLater(1 + c.rng.nextInt(2)); return; }
        begin(Job.BOX, v, 1 + c.rng.nextInt(3), 90);
        web = w;
        todo.addAll(cells);
        claim(building, v, until, c.now);
        c.log("CHAMBER round the web at " + at(w) + ": " + cells.size() + " blocks to go");
        scroll(block());
    }

    /** Everything round that web that's still open - except below it, and wherever a block would only protect them. */
    private List<Block> around(Block w, LivingEntity v) {
        List<Block> out = new ArrayList<>();
        Vector me = c.me.getLocation().toVector().subtract(w.getLocation().add(0.5, 0, 0.5).toVector()).setY(0);
        for (BlockFace f : SIDES) if (Crosshair.free(w.getRelative(f)) && !hides(w.getRelative(f), w, v)) out.add(w.getRelative(f));
        out.sort((a, b) -> Double.compare(me.getX() * (a.getX() - w.getX()) + me.getZ() * (a.getZ() - w.getZ()), me.getX() * (b.getX() - w.getX()) + me.getZ() * (b.getZ() - w.getZ())));   // its own side last
        if (Crosshair.free(w.getRelative(BlockFace.UP))) out.add(0, w.getRelative(BlockFace.UP));       // water runs down: the top matters most
        return out;
    }

    /** Would a block there be in the way of somebody of us who's hitting them? Up above eye height nothing is: everyone hits them from below it. */
    private boolean hides(Block b, Block w, LivingEntity v) {
        if (inFront(c.me, b, w)) return true;
        for (Entity e : u.nearbyAllies(6)) if (e instanceof LivingEntity l && Combat.of(e) != null && Combat.of(e).target == v && inFront(l, b, w)) return true;
        return false;
    }

    private static boolean inFront(LivingEntity a, Block b, Block w) {
        Location eye = a.getEyeLocation();
        double ground = floor(a);
        if ((Double.isNaN(ground) ? eye.getY() : ground + 1.62) < b.getY() - 0.05) return false;
        Vector to = eye.toVector().subtract(w.getLocation().add(0.5, 0, 0.5).toVector()).setY(0);
        return to.lengthSquared() < 0.01 || to.normalize().dot(new Vector(b.getX() - w.getX(), 0, b.getZ() - w.getZ())) > 0.4;
    }

    /** Where it stands while it builds: in front of the web, a few steps back, so that it can see the wall on both sides of it. Null: right where it is. */
    Vector spot() {
        if (job != Job.BOX || web == null || cell != null || todo.isEmpty()) return null;
        Vector out = new Vector(0, 0, 0);
        for (BlockFace f : SIDES) if (wall(web.getRelative(f)) && !todo.contains(web.getRelative(f)) && !mine.contains(web.getRelative(f))) out.subtract(new Vector(f.getModX(), 0, f.getModZ()));
        if (out.lengthSquared() < 0.01) return null;
        return web.getLocation().add(0.5, 0, 0.5).toVector().add(out.normalize().multiply(2.7));
    }

    // ------------------------------------------------------------------ torture chamber: a lid for someone in a hole
    private boolean lid(LivingEntity v) {
        long now = c.now;
        Block f = hole(v);
        if (f == null) { holeSince = -1; return false; }
        if (holeSince < 0) holeSince = now;
        if (now < lidAt || now - holeSince < 15 || !knows("torture-chamber", "chamber-min-skill", 0.7) || c.shieldUp
                || taken(building, v, now) || block() == null) return false;
        lidAt = now + 30 + c.rng.nextInt(50);
        if (!wants("torture-chamber", 0.6 + 0.4 * c.prof.utility)) return false;
        List<Block> cells = overHead(f);
        if (cells.isEmpty() || Gear.count(c.me.getInventory(), Trapper::good) < cells.size()) return false;
        begin(Job.LID, v, 2 + c.rng.nextInt(4), 100);
        web = f;
        todo.addAll(cells);
        claim(building, v, until, now);
        c.log("LID over the hole at " + at(f) + ": " + cells.size() + " blocks to go");
        scroll(block());
        return true;
    }

    /** The feet block of someone standing in a 1x1 hole that's one deep: walls all round at their feet, open at head height. */
    private static Block hole(LivingEntity v) {
        double ground = floor(v);                                                 // the ground under them: a hit lifts them half out of it for a moment
        if (Double.isNaN(ground) || v.getLocation().getY() > ground + 1.4) return null;
        Block f = v.getWorld().getBlockAt(v.getLocation().getBlockX(), (int) Math.floor(ground + 0.1), v.getLocation().getBlockZ());
        int open = 0;
        for (BlockFace s : SIDES) {
            if (f.getRelative(s).isPassable()) return null;
            if (f.getRelative(s).getRelative(BlockFace.UP).isPassable()) open++;
        }
        return open >= 2 && !f.getRelative(BlockFace.DOWN).isPassable() && Crosshair.free(f.getRelative(0, 2, 0)) ? f : null;
    }

    /** What it takes to get a block over their head: something at that height to click it onto, then the block itself. */
    private List<Block> overHead(Block f) {
        Block lid = f.getRelative(0, 2, 0);
        List<Block> out = new ArrayList<>();
        for (BlockFace s : SIDES) if (wall(lid.getRelative(s))) { out.add(lid); return out; }
        if (wall(lid.getRelative(BlockFace.UP))) { out.add(lid); return out; }
        Vector eye = eye();
        BlockFace best = null;
        double top = 0.25;
        for (BlockFace s : SIDES) {
            Block low = f.getRelative(s).getRelative(BlockFace.UP), up = lid.getRelative(s);
            if (!(Crosshair.free(low) || wall(low)) || !Crosshair.free(up) || Crosshair.taken(low) || Crosshair.taken(up)) continue;
            double seen = -(s.getModX() * (eye.getX() - lid.getX() - 0.5) + s.getModZ() * (eye.getZ() - lid.getZ() - 0.5));   // from here it sees the side towards the hole
            if (seen + 0.5 - 0.1 * up.getLocation().add(0.5, 0.5, 0.5).toVector().distance(eye) > top) { top = seen + 0.5 - 0.1 * up.getLocation().add(0.5, 0.5, 0.5).toVector().distance(eye); best = s; }
        }
        if (best == null) return out;
        if (Crosshair.free(f.getRelative(best).getRelative(BlockFace.UP))) out.add(f.getRelative(best).getRelative(BlockFace.UP));
        out.add(lid.getRelative(best));
        out.add(lid);
        return out;
    }

    // ------------------------------------------------------------------ building either of them, block by block
    private void build() {
        long now = c.now;
        boolean lid = job == Job.LID;
        if (lid ? hole(who) == null && !(placed > 0 && todo.size() == 1) : Los.webOn(who) == null) { if (++lost > (lid ? 12 : 3)) { stop("they got out"); return; } }
        else lost = 0;
        todo.removeIf(b -> !Crosshair.free(b));                                  // somebody else was faster
        if (todo.isEmpty()) {
            c.log((lid ? "LID on, " : "CHAMBER closed, ") + placed + " blocks in " + (now - from) + " ticks");
            c.press(60);
            stop(null);
            return;
        }
        Material m = block();
        if (m == null) { stop("out of blocks"); return; }
        if (cell == null || !todo.contains(cell) || click == null) pick(lid);
        if (cell == null) { fromAbove(lid); return; }
        if (now < nextAt) { lined(); return; }
        if (!ready(m)) return;
        if (Crosshair.taken(cell)) { if (lid) return; todo.remove(cell); cell = null; return; }          // somebody's head is in there
        put(m, "chamber-seconds", 45);
        mine.add(cell);
        placed++;
        todo.remove(cell);
        cell = null; click = null; armed = -1;
        nextAt = now + 4 + c.rng.nextInt(2) + (int) ((1 - c.prof.skill) * 5);
    }

    private void pick(boolean lid) {
        cell = null; click = null; armed = -1;
        if (c.now < searchAt) return;
        searchAt = c.now + (c.grounded() ? 3 : 1);
        Vector eye = eye();
        for (Block b : lid ? todo.subList(0, 1) : todo) {
            if (Crosshair.taken(b)) continue;
            Crosshair.Click k = Crosshair.find(c.me, eye, b, c.yaw, c.pitch);
            if (k != null) { cell = b; click = k; return; }
        }
    }

    /** Can't see a spot for the next block from down here: looks up to where it'll be, jumps, and places it in the air. */
    private void fromAbove(boolean lid) {
        long now = c.now;
        if (!c.grounded() || now < hopAt || now < nextAt) return;
        Vector up = eye().add(new Vector(0, 1.0, 0));
        Crosshair.Click k = null;
        for (Block b : lid ? todo.subList(0, 1) : todo) { k = Crosshair.taken(b) ? null : Crosshair.find(c.me, up, b, c.yaw, c.pitch); if (k != null) break; }
        if (k == null || hops >= 3) { if (k == null && ++moved < 6) { hopAt = now + 5; return; } stop("can't get at the rest"); return; }   // (it's walking round to the front meanwhile, see spot)
        look(up, k.at);
        if (lineAt == 0) lineAt = now;
        Vector d = k.at.clone().subtract(up).normalize();
        if (Math.toDegrees(d.angle(Combat.dirOf(c.yaw, c.pitch))) > 6 && now < lineAt + 8) return;
        lineAt = 0; searchAt = 0;
        hops++;
        hopAt = now + 13;
        c.hop();
    }

    /** The hardest full block it carries (obsidian if it has some). */
    private Material block() {
        Material best = null;
        for (ItemStack it : c.me.getInventory().getStorageContents())
            if (good(it) && (best == null || it.getType().getHardness() > best.getHardness())) best = it.getType();
        return best;
    }

    private static boolean good(ItemStack it) { return Gear.solidBlock(it) && it.getType().isOccluding() && !Gear.ice(it); }
}
