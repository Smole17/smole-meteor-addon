package ru.smole.addon.feature.superminer;

/**
 * Audits an approach that has <em>arrived</em> and still cannot mine.
 *
 * <p>{@link ApproachCommitPolicy} decides whether a walk should keep closing. This
 * decides when a walk has nothing left to close — the body is standing on the stand
 * spot, so the walk layer is a no-op by construction, and MINING has refused anyway.
 *
 * <h2>The walk that isn't a walk</h2>
 *
 * <p>{@code Walker#moveToward} releases every travel key and returns the moment its
 * destination is within {@code ARRIVED_HORIZ_DIST} of the body, and
 * {@code PathPilot#tryDirectReposition} reports {@code true} — "I drove movement this
 * tick" — regardless. So an approach whose stand spot resolves to the column the body
 * already occupies censuses as {@code wlk dir}, one branch per tick, moving nothing.
 * Nothing in {@code tickWalking}'s pathfinder branch noticed: it had no arrival
 * handling at all, so the only thing that ever ended the episode was
 * {@code checkNoProgress}, sixty ticks — three full seconds — later.
 *
 * <p>Observed 2026-08-06 at 21:54:50-53, three consecutive windows of
 * {@code state M0 W21}, {@code wlk dir 21}, {@code froze 21}, {@code spd 0.0},
 * {@code head 0 deg/s} and {@code why nocand 21 <minecraft:tnt floor @ +0,-1,+0>}:
 * the surrounding mass had been cleared, the nearest thing left was the block under
 * the miner's own feet, {@code scanWalkTarget} nominated it (it applies no floor
 * permission — only a 1.5-per-layer score penalty), and the depth cap
 * ({@code depth 1/1 c100%}) forbade the sweep to touch it. The frozen head is the
 * decisive tell: {@code moveToward} steers the head on every tick it actually walks,
 * so a walking window with zero head travel took the early return. 117 of the
 * session's 177 walking ticks went that way.
 *
 * <p>The two selectors disagreeing is by design and documented ({@link MineGate}) —
 * {@code findWalkTarget} scores density and exposure, {@code hasMineableCandidate}
 * additionally applies the vertical brakes. What was missing is the handling for the
 * disagreement: arriving somewhere the sweep refuses must cost a decision, not a
 * no-progress timeout.
 *
 * <h2>Why a run and not a single tick</h2>
 *
 * <p>The verdict writes off a cluster for 30s, so it must not fire on a refusal that
 * would have cleared by itself: a wedge escape a few ticks from expiring, one tick of
 * layer dwell, a scan set mid-rescan. A short run proves the refusal is structural
 * without giving back the three seconds. Deliberately far below both
 * {@code WALKING_STUCK_THRESHOLD} (60) and {@code WEDGE_ESCAPE_TICKS} (20) — a wedge
 * escape whose walk provably cannot move the body has already lost its bet, and
 * cutting it early is what {@link WedgeEscapeLatch#failed()} documents wanting.
 *
 * <p>Keyed on the stand spot rather than trusting the caller to {@link #clear()}: the
 * walk target is re-nominated every 40 ticks and a run carried across two different
 * approaches would write off a cluster this one never stood on. And the run resets
 * when it fires, or a saturating counter would write off a cluster every tick
 * thereafter — a trigger, not a veto, so it must not saturate.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public class ApproachArrivalWatch {

    /**
     * Consecutive arrived-and-refused ticks before the cluster is written off.
     *
     * <p>A quarter of a second. Long enough that no single-tick transient trips it,
     * twelve times shorter than the no-progress clock it replaces for this case.
     */
    public static final int CONFIRM_TICKS = 5;

    /** The packed stand spot the current run is measured at. */
    private long spot = Long.MIN_VALUE;
    private int ticks;

    /**
     * Record one WALKING tick that arrived at {@code standSpot} and was still refused
     * MINING.
     *
     * @param standSpot the packed stand spot the body is standing on
     * @return {@code true} when the approach is exhausted and must be abandoned
     */
    public boolean arrived(long standSpot) {
        if (standSpot != spot) {
            spot = standSpot;
            ticks = 0;
        }
        if (++ticks < CONFIRM_TICKS) return false;
        ticks = 0;
        return true;
    }

    /** Ticks recorded in the current run — the diagnostics readout. */
    public int run() {
        return ticks;
    }

    /** The body moved, MINING was entered, or the walk ended: no run is in progress. */
    public void clear() {
        spot = Long.MIN_VALUE;
        ticks = 0;
    }
}
