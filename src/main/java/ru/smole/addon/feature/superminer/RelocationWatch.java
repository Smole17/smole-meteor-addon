package ru.smole.addon.feature.superminer;

/**
 * "The server just moved me somewhere else."
 *
 * <p>Free-Sweep had no such event, and that is a whole class of bug rather than one
 * bug. Everything the miner believes — the scanned candidate set, the cached walk
 * target, the frozen sweep heading, the committed aim reference, the walk/stuck
 * exclusion sets, the layer dwell's clock — is scored against <em>where the body was
 * standing at the time</em>, and every one of them is aged out by a timer instead of
 * being invalidated by the move. So when the operator's mine resets and lifts the
 * player onto its roof, the module spends the next second and a half deciding with
 * beliefs formed tens of blocks below, and the reported symptom is the module
 * standing perfectly still and then starting to mine "after a couple of seconds".
 *
 * <p>Area mode has had this event all along — {@code LayerPlanner} re-picks the
 * layer, clears the walk exclusions and forces a rescan the moment the player is off
 * the current band, with "mine reset teleports, falls" written in the comment. This
 * is the same event for the mode that never got one.
 *
 * <h2>Why a packet AND a distance</h2>
 * The packet alone is too eager: {@code PlayerPositionLookS2CPacket} is also how an
 * anti-cheat setback and an ordinary lag rubber-band arrive, and neither invalidates
 * anything — throwing away the scan set and the exclusion sets on every correction
 * would cost more than it saves. The distance alone is too blunt: vanilla terminal
 * velocity is ~3.92 blocks per tick, and the miner falls into its own dig-down holes
 * all session, so any bar low enough to catch a short teleport also catches a fall.
 *
 * <p>Together they are unambiguous. A packet plus {@link #SERVER_MOVE_BLOCKS} says
 * the server moved us and it was not a correction. Past
 * {@link #UNEXPLAINED_BLOCKS} no vanilla tick can have produced the displacement at
 * all, so it counts on its own — that is the backstop for a world swap, a proxy hop,
 * or simply a packet shape this addon does not translate.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes. The flag is written on
 * the netty thread and read on the client thread, which is the whole reason
 * {@link #onServerPosition()} takes no arguments and touches nothing else: reading
 * the world or the player off the client thread is a data race, so the packet
 * handler only stamps, and {@link #poll} does the measuring where it is safe to.
 */
public final class RelocationWatch {

    /**
     * How far a server-imposed move must land from where we are before it counts.
     *
     * <p>Two blocks: above any setback worth ignoring, below the shortest teleport
     * worth reacting to. The mine reset that prompted this lifts the player 10-60.
     */
    public static final double SERVER_MOVE_BLOCKS = 2.0;

    /**
     * Displacement in a single tick that no vanilla movement can explain, counted
     * whether or not a packet was seen.
     *
     * <p>Terminal velocity is ~3.92 blocks/tick, so eight is comfortably clear of a
     * fall while still catching every teleport that matters.
     */
    public static final double UNEXPLAINED_BLOCKS = 8.0;

    /**
     * Downward travel a single tick can produce on its own: vanilla terminal
     * velocity, rounded up.
     *
     * <p>The packet bar alone is not quite enough, because the two events overlap:
     * servers do send position corrections at exactly the moment a player is falling
     * fast, and the miner falls into its own dig-down holes all session. Read
     * together with {@link #WALK_STEP_BLOCKS} this says "downward, at fall speed,
     * going nowhere sideways" — which is a fall whoever sent a packet about it.
     *
     * <p>The cost of the rule is that a server teleport straight DOWN by two to
     * eight blocks is not recognised. That is the right trade: a short drop leaves
     * almost nothing stale (the scan set's own move trigger still refreshes it),
     * whereas mistaking a fall for a teleport would hand the descent a dwell it did
     * not serve and let it drop a layer it should have worked.
     */
    private static final double FALL_MAX_BLOCKS = 4.0;

    /** Horizontal travel a single tick can produce, with room for sprint-jump. */
    private static final double WALK_STEP_BLOCKS = 1.0;

    /** Netty writes, the client tick reads. */
    private volatile boolean serverMoved;

    private double lastX, lastY, lastZ;
    private boolean anchored;

    /**
     * The server sent us a position. Netty thread: stamp a flag and nothing else.
     * A burst of packets between two ticks is one relocation, which is what a single
     * boolean says.
     */
    public void onServerPosition() {
        serverMoved = true;
    }

    /**
     * Client thread, once per tick, with the live player position.
     *
     * <p>Must be called on <em>every</em> tick a player exists — before any gate that
     * can return early — or the anchor goes stale and a walk taken while a screen was
     * open is read as a teleport once the module resumes.
     *
     * @return true when the body was relocated since the previous poll
     */
    public boolean poll(double x, double y, double z) {
        boolean flagged = serverMoved;
        serverMoved = false;

        if (!anchored) {          // nothing to compare against yet: this IS the anchor
            anchor(x, y, z);
            anchored = true;
            return false;
        }

        double dy = y - lastY;
        double horizontal = Math.hypot(x - lastX, z - lastZ);
        double moved = distance(x, y, z, lastX, lastY, lastZ);
        anchor(x, y, z);

        // Past the unexplained bar nothing needs corroborating: no vanilla tick,
        // falling included, covers that much ground.
        if (moved >= UNEXPLAINED_BLOCKS) return true;

        boolean fall = dy <= 0 && -dy <= FALL_MAX_BLOCKS && horizontal <= WALK_STEP_BLOCKS;
        return flagged && moved >= SERVER_MOVE_BLOCKS && !fall;
    }

    /** Fresh activation / world change: forget the anchor so the next poll re-arms it. */
    public void reset() {
        serverMoved = false;
        anchored = false;
    }

    private void anchor(double x, double y, double z) {
        lastX = x;
        lastY = y;
        lastZ = z;
    }

    private static double distance(double x1, double y1, double z1,
                                   double x2, double y2, double z2) {
        double dx = x1 - x2, dy = y1 - y2, dz = z1 - z2;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }
}
