package ru.smole.addon.feature.superminer;

/**
 * Forces a wedge escape to actually happen — and ends it the moment it has.
 *
 * <p>The sweep's stall watchdogs ({@code mineStallTicks} / {@code noBreakMiningTicks})
 * escape a wedge by excluding the offending cluster and switching to WALKING. That
 * escape was unconditionally reversible: {@code excludeWalkCluster} writes only to
 * the walk-target exclusion list, and the very next decision in {@code tickWalking}
 * — {@code mineBeatsWalk(...) && hasMineableCandidate()} — is evaluated against the
 * aim/reachability pools, which the exclusion never touches. So the answer was
 * always "there is still mass here, mine it", the machine re-entered MINING inside
 * the same tick, and {@code enterState(MINING)} zeroed the very counters that had
 * just fired.
 *
 * <p>Observed 2026-08-03 at a worked-out mine bottom: the crosshair pinned on a
 * block outside the pool, so the whitelist gate held LMB up <em>and</em> suppressed
 * the creep — the body could not move, so the crosshair could not change, so the
 * gate stayed shut. 0 BPS for the rest of the session with ~40 candidates in range.
 * The log shows the loop directly: {@code blk wl 21} every tick, {@code fwd 0%},
 * {@code wlk mine 1} (the escape being taken) and {@code flips 0} (both halves
 * inside one tick, so the state sample never saw WALKING).
 *
 * <p>The latch is the missing commitment: once a watchdog fires, MINING is barred
 * so the walk gets ticks to move the body with.
 *
 * <h2>...and it ends when the body has moved</h2>
 *
 * <p>The window used to be a plain timer, and that is the reported one-second
 * stutter of 2026-08-04. Its only early exits were a real break — which a miner
 * barred from MINING cannot produce, so the escape can never end itself that way —
 * and {@link TurnVetoFuse}, which <em>disarms</em> the instant the body moves a
 * block. The two together get it exactly backwards: an escape whose walk FAILED was
 * cut at six ticks, while one whose walk WORKED ran the full twenty at zero
 * throughput. The field log separates cleanly on that line — every window carrying
 * the fuse's {@code off} token mines at 11-20 BPS, every window without one sits at
 * {@code W14}-{@code W20} and 0.0-1.0 BPS, and the barred ticks are censused as
 * {@code why wedge}, which {@code MineGate.classify} only ever emits when a block
 * was reachable AND mine-vs-walk had said "mine here".
 *
 * <p>So the window ends on its success condition instead. Moving the body is the
 * entire point of the escape and the only thing that actually breaks a wedge: once
 * the body is a block away from where the watchdog fired, the crosshair, the
 * reachable set and the angles are all different, and there is nothing left to
 * stand out. The timer stays as the backstop for an escape that never gets going.
 *
 * <p>Deliberately short and self-expiring either way — the wedge is usually broken
 * within a few steps, and an open-ended ban would strand a miner standing in
 * genuinely good mass. A real break {@linkplain #clear() clears} it early too,
 * since progress proves the wedge is gone.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public class WedgeEscapeLatch {

    /**
     * How far the body must get from where the escape was armed before the escape
     * counts as having worked. A block, squared.
     *
     * <p>Deliberately the same bar {@link TurnVetoFuse#MOVED_SQ} sets, and it must
     * never be set above it: the fuse disarms itself at that distance, so a latch
     * still barring MINING past that point would be back to having no exit at all —
     * the hole the two of them close between them. Sub-block wobble is the same
     * stand spot and does not count, or the latch would be the no-op the first half
     * of this class exists to stop it being.
     */
    public static final double RELOCATED_SQ = 1.0;

    private int ticksLeft;
    private double anchorX;
    private double anchorZ;
    /** Whether the escape that just ended ran its window out without going anywhere.
     *  @see #failed() */
    private boolean lastEscapeFailed;

    /**
     * Bar MINING for the next {@code ticks} ticks, or until the body gets a block
     * away from ({@code x}, {@code z}) — wherever the watchdog fired. Re-arming
     * restarts the window and re-anchors it; a second watchdog firing means the
     * first escape did not take, and it fired from somewhere new. A non-positive
     * window is a no-op rather than a permanent latch.
     */
    public void arm(int ticks, double x, double z) {
        if (ticks <= 0) return;
        ticksLeft = ticks;
        anchorX = x;
        anchorZ = z;
        lastEscapeFailed = false;
    }

    /**
     * Counts the window down, and ends it early once the body has relocated. Call
     * once per game tick with the body's live horizontal position. Never underflows.
     *
     * <p>Displacement is measured from the ARMING spot, never tick to tick: a walk
     * covers a block over several ticks, and a per-tick delta would score every one
     * of them as standing still.
     */
    public void tick(double x, double z) {
        if (ticksLeft <= 0) return;
        double dx = x - anchorX;
        double dz = z - anchorZ;
        if (dx * dx + dz * dz >= RELOCATED_SQ) {
            ticksLeft = 0;
            return;
        }
        if (--ticksLeft == 0) lastEscapeFailed = true;
    }

    /**
     * Whether the escape that just ended spent its whole window at the arming spot.
     *
     * <p>The escape bars MINING on one premise — that the ticks buy the body a better
     * face somewhere else — and until now nothing ever audited it. The 2026-08-04
     * freeze is what that costs: {@code wlk dir 20}, {@code froze 20}, {@code why
     * wedge 20} in every single window, twenty walking ticks that moved the body
     * nowhere at all, followed by twenty-five mining ticks that broke nothing,
     * repeating for the whole session. The walk could not move, and could never have:
     * the escape's walk target resolves through {@code miningSpotFor} to a stand spot
     * the body is ALREADY standing on, and {@code Walker.moveToward} releases every
     * key and returns the moment it is within half a block of its destination. So the
     * bet lost the same way every time and was re-made every time.
     *
     * <p>The caller reads this at the NEXT stall, before arming again, and takes a
     * different action instead of the same losing bet — the same shape as
     * {@link TurnVetoFuse}, which holds the turn-worth veto to its own bargain for the
     * same reason. Cleared by {@link #arm} and by {@link #clear()}: a fresh escape has
     * not lost yet, and a real break is proof there is nothing to escape.
     */
    public boolean failed() {
        return lastEscapeFailed;
    }

    /** Whether an escape window is still running. */
    public boolean active() {
        return ticksLeft > 0;
    }

    /** Whether a walk/idle tick may hand back to MINING. */
    public boolean mayResumeMining() {
        return ticksLeft <= 0;
    }

    /** End the window early — break progress means there is no wedge to escape. */
    public void clear() {
        ticksLeft = 0;
        lastEscapeFailed = false;
    }
}
