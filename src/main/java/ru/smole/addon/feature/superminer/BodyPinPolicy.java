package ru.smole.addon.feature.superminer;

/**
 * "We are pushing forward — is the body actually going anywhere?"
 *
 * <p>The creep holds W into the mining face for the whole of a Sweep episode. That
 * is the intended behaviour: collision pins the body at the face and it slides in
 * one block each time the front column breaks, which is what keeps flat mining fed
 * at ~20 BPS. It becomes a wedge the moment the front column <em>stops</em>
 * breaking — an un-whitelisted block, a server-protected one, a body caught on a
 * corner — because the sweep goes right on mining the mass beside it. Throughput
 * stays healthy, so nothing looks wrong from the inside, and the miner leans on
 * the same block for the rest of the session.
 *
 * <p>Neither existing watchdog can see that:
 * <ul>
 *   <li>{@code mineStallTicks} and {@code noBreakMiningTicks} are both zeroed by
 *       {@code onBlockBroke()}, and a pinned miner is still breaking 13-18 blocks a
 *       second — they never count past 1.</li>
 *   <li>{@code mineStallTicks} additionally measures the eye in 3-D, so a layer
 *       descent (pure Y motion) reads as forward progress even when it is not.</li>
 * </ul>
 *
 * <p>So this detector is deliberately <b>not</b> break-gated and deliberately
 * <b>horizontal-only</b>. It answers one question and nothing else; what to do
 * about a pin — drill the block in the way, or stop leaning on it and walk — is
 * the caller's decision.
 *
 * <p>The window re-anchors on real progress rather than accumulating, so a face
 * that is being eaten through normally never trips it, and it re-arms rather than
 * latching after a fire, so a caller that resolves the pin badly gets told again a
 * window later instead of silently.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public class BodyPinPolicy {

    private final int windowTicks;
    private final double progressEpsSq;

    private double anchorX, anchorZ;
    private boolean anchored;
    private int ticks;

    /**
     * @param windowTicks   consecutive forward-pressed ticks without progress before a pin is called
     * @param progressEpsSq squared horizontal distance from the anchor that counts as having got somewhere
     */
    public BodyPinPolicy(int windowTicks, double progressEpsSq) {
        this.windowTicks = windowTicks;
        this.progressEpsSq = progressEpsSq;
    }

    /**
     * Record one tick.
     *
     * @param pressedForward whether the creep is pushing the body forward this tick
     * @param x              body X
     * @param z              body Z
     * @return true on the tick the window closes with the body still where it started
     */
    public boolean advance(boolean pressedForward, double x, double z) {
        if (!pressedForward) {
            // Not pushing: whatever the body is or is not doing, it is not wedged
            // against something we are leaning on. Start again on the next push.
            reset();
            return false;
        }
        if (!anchored) {
            anchorX = x;
            anchorZ = z;
            anchored = true;
            ticks = 0;
        } else {
            double dx = x - anchorX;
            double dz = z - anchorZ;
            if (dx * dx + dz * dz > progressEpsSq) {
                // Got somewhere: re-anchor and measure the next stretch from here.
                anchorX = x;
                anchorZ = z;
                ticks = 0;
                return false;
            }
        }
        // The anchoring tick counts as one: the window is "this many ticks of
        // pushing", so an off-by-one here would move the whole detector a tick.
        if (++ticks < windowTicks) return false;
        // Pinned. Re-arm from here rather than latching, so an unresolved pin is
        // reported again one window later instead of once and never again.
        ticks = 0;
        anchorX = x;
        anchorZ = z;
        return true;
    }

    /** Forget the window — the caller stopped creeping, or the episode ended. */
    public void reset() {
        anchored = false;
        ticks = 0;
    }
}
