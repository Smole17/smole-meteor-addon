package ru.smole.addon.feature.superminer;

/**
 * Which heights the forward creep's probe is allowed to see mass at.
 *
 * <p><b>The bug this exists for.</b> {@code MinerStateMachine#wallInFront} probed exactly two
 * cells per step — the feet cell and the eye cell — so the creep only ever pressed forward
 * at a face standing in the body's own 1x2 slot. That is the right rule for a wall and the
 * wrong rule for everything else, and at the bottom of a worked-out mine everything else is
 * all there is.
 *
 * <p>Read off the 2026-08-05 session, eighteen consecutive diagnostics windows: every break
 * and every aim at {@code feet+2} or {@code feet+3} ({@code shape dy 0/0/0/N}, {@code aim
 * <… @ +4,+2,+1>}), mean break distance {@code 4.1..5.0} against a mining range of 4.5, and
 * {@code fwd 0%} in every single window. The body slot was clear, so the probe found nothing,
 * so the creep — the ONLY thing that closes the stand-off during MINING — never fired once.
 * The miner worked the overhead shelf from the far edge of its own reach for the whole
 * session.
 *
 * <p>What that costs is not a few percent. At that stand-off only the thin visible cap of the
 * mass is in range, so {@code cand} sat at {@code 0.8..2.9} — permanently under
 * {@link ru.smole.addon.feature.superminer.runtime.TargetSelector#LOCAL_MASS_MIN}, the
 * threshold the dense-pass branch is gated on. Every pick therefore fell through to
 * {@link SweepPassPolicy#reAim}, which by its own contract "almost always harvests exactly
 * one block": one full head-turn per block, {@code aim off} of 20-88 degrees, the crosshair
 * on air for half the mining ticks ({@code xtgt 7..12} out of {@code M~17}) and dead-aim runs
 * up to nine ticks. That is the reported «стоит, думает 1-2 секунды, вскапывает пару блоков,
 * снова стоит» — a head economy standing in for a body that never moved.
 *
 * <p><b>Why the overhead band left again (2026-08-06).</b> It was here, stopping at
 * {@link CeilingReachPolicy#OVERHEAD_HORIZ_MAX}, on the reasoning that nothing collides with
 * a ceiling so the press needs an explicit stop. The stop was right and the bound was not:
 * 2.0 is the AIM rule's, sized so the 3x3 ring of columns overhead stays aimable, and using
 * it here answered "may I look at it" where the question was "am I under it" — parking the
 * body two blocks short of every overhang and reproducing this class's own bug one layer up
 * («стоит и копает медленно»). Closing on overhead mass now belongs entirely to
 * {@link CeilingStancePolicy}, which walks the body under the column and stops on a column
 * test that needs no constant. One question, one rule, one place.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class CreepProbePolicy {

    private CreepProbePolicy() {}

    /**
     * Highest layer off the feet the probe may see mass at.
     *
     * <p>The scan band's own ceiling, and the single source both read from — the creep may
     * only close on mass the sweep is actually allowed to aim at. A probe reaching higher
     * than the band would walk the body toward blocks no pick can ever select.
     */
    public static final int PROBE_ABOVE = 3;

    /** First layer above the body's own 1x2 slot. */
    public static final int OVERHEAD_MIN = 2;

    /**
     * Whether mass this far off the feet is worth pressing the body toward.
     *
     * <p>The body slot and nothing else, now — collision is the stop condition there, so it
     * needs no distance rule, which is why this takes no distance. Above it is
     * {@link CeilingStancePolicy}'s and below it is {@code StepDownPolicy}'s.
     *
     * @param dyOffFeet layer relative to the feet cell; {@code 0} is the feet slot
     */
    public static boolean counts(int dyOffFeet) {
        // The floor belongs to StepDownPolicy and the dig-down stance. A creep driven by it
        // would trundle around the rim of the pit it just dug — the case the original
        // body-height-only probe was written to avoid, and which stays avoided.
        if (dyOffFeet < 0) return false;
        return dyOffFeet < OVERHEAD_MIN;
    }
}
