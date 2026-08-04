package ru.smole.addon.feature.superminer;

/**
 * Whether Sweep may walk <em>past</em> blocks it can already reach in order to
 * trek to a denser mass.
 *
 * <p>Sweep is speed-first: sweeping a solid face runs ~20&nbsp;BPS while picking
 * off a scatter of leftovers runs a few, so abandoning stragglers for a real face
 * is a genuine win — the trek is repaid many times over once the face is reached.
 * That trade only holds when the destination <em>is</em> a real face.
 *
 * <p>It was originally gated on {@link WalkTargetPolicy#viable(int)}, i.e.
 * {@code cluster >= }{@value WalkTargetPolicy#MIN_VIABLE_CLUSTER} in a 5x5x5
 * (125-cell) neighbourhood. That threshold exists for a different job — a
 * straggler floor for <em>choosing between</em> walk targets ("don't zig-zag to a
 * lone block") — and as an abandonment test it is far too weak: in a partly-mined
 * mine almost every leftover block has two others within two blocks, so
 * "a denser mass exists" reads true continuously. The observed result was a miner
 * that refused every block in reach, trekked to a "mass" of three, mined two,
 * dropped back under the local-mass floor and trekked again: seconds of 0&nbsp;BPS
 * walking with mineable blocks in front of it the whole time (diagnostics showed
 * {@code wpr} equal to the WALKING tick count and {@code cand~2.4} at the
 * destination).
 *
 * <p>So the abandonment now asks the question it actually means: is the mass over
 * there a <b>dense face</b>, and is it <b>meaningfully denser than what is already
 * in reach</b>? Both sides are measured with the same 5x5x5 count
 * {@code scanWalkTarget} scores by, so the comparison is apples-to-apples and
 * self-calibrating: in a fresh mine a wall trivially beats a stray block and the
 * miner still walks; in a worked-out one nothing clears the bar, so it mines what
 * is in front of it instead of pacing between crumbs.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class SweepAbandonPolicy {

    private SweepAbandonPolicy() {}

    /**
     * A 5x5x5 count at or above this is "a face worth crossing the room for".
     * A one-block-thick wall plane through the box is ~25 and a corridor corner
     * ~25-50, while a 3x3 patch is 9 and a short vein ~5 — so this admits real
     * faces and rejects the crumb clusters that
     * {@link WalkTargetPolicy#MIN_VIABLE_CLUSTER} lets through.
     */
    public static final int DENSE_FACE_CLUSTER = 12;

    /**
     * ...and the destination must be at least this many times denser than the
     * neighbourhood of the block already in reach. Without the ratio the miner
     * would still abandon a good face for a marginally better one and spend the
     * difference walking.
     */
    public static final double DENSER_RATIO = 2.0;

    /**
     * @param hereCluster  5x5x5 wanted-block count around the reachable block
     *                     the miner would otherwise mine right now
     * @param thereCluster 5x5x5 wanted-block count around the walk target
     * @return {@code true} to walk past what is in reach, {@code false} to mine it
     */
    public static boolean abandon(int hereCluster, int thereCluster) {
        if (thereCluster < DENSE_FACE_CLUSTER) return false;
        return thereCluster >= hereCluster * DENSER_RATIO;
    }
}
