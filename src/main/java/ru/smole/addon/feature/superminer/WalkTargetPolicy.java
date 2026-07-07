package ru.smole.addon.feature.superminer;

/**
 * Scores a candidate walk target (a surface block of a remaining mass) so the
 * miner repositions to the <em>nearest sufficiently-dense</em> mass rather than
 * the densest one anywhere.
 *
 * <p>The old scorer was {@code cluster - dist * 0.5}: density dominated distance
 * by roughly 9-18x, so with nothing in mining range the miner trekked to a far
 * dense terrace straight past a nearer sparse cluster — the "goes to farther
 * blocks instead of the nearest" complaint — and, in sparse fields, inflated the
 * time spent walking between veins.
 *
 * <p>The fix keeps the "don't nibble lone stragglers / prefer a real mass" intent
 * while making distance decisive among comparable masses:
 * <ul>
 *   <li><b>Distance-dominant</b>: {@link #DIST_WEIGHT} penalises reach heavily so
 *       the nearer of two viable masses wins.</li>
 *   <li><b>Capped density</b>: block count is clamped to {@link #CLUSTER_CAP}, so
 *       a huge far mass cannot outrun a much nearer one on sheer size; density
 *       only breaks ties between similarly-distant masses.</li>
 *   <li><b>Straggler floor</b>: a candidate below {@link #MIN_VIABLE_CLUSTER} is
 *       only chosen when no denser mass exists at all (the caller falls back to
 *       the best of any), so the miner still eventually clears lone blocks
 *       without zig-zagging to them while a real mass remains.</li>
 * </ul>
 *
 * <p>Pure so it can be unit-tested without Minecraft classes; the caller adds the
 * top-down / too-high and no-jump adjustments on top of {@link #score}.
 */
public final class WalkTargetPolicy {

    private WalkTargetPolicy() {}

    /** A 5x5x5 block count at or above this is "a mass worth walking to"; below
     *  it the candidate is a straggler, chosen only if nothing better exists.
     *  (The block itself always counts, so 1-2 are true singles/pairs.) */
    public static final int MIN_VIABLE_CLUSTER = 3;

    /** Density credit is clamped here so masses of, say, 8 and 30 blocks are
     *  treated as equally "big enough" and distance decides between them. */
    public static final int CLUSTER_CAP = 8;

    /** Distance penalty per block of eye-reach. At 2.0 the nearest viable mass
     *  wins unless a farther one is denser AND barely farther (old value 0.5 let
     *  a 30-block mass beat a 3-block one from 3 extra blocks away). */
    public static final double DIST_WEIGHT = 2.0;

    /** Whether a candidate's cluster count clears the straggler floor. */
    public static boolean viable(int cluster) {
        return cluster >= MIN_VIABLE_CLUSTER;
    }

    /**
     * Base walk-target score before the caller's top-down / too-high / no-jump
     * adjustments. Higher is better.
     *
     * @param cluster block count in the candidate's 5x5x5 neighbourhood
     * @param dist    eye distance (blocks) to the candidate
     */
    public static double score(int cluster, double dist) {
        return Math.min(cluster, CLUSTER_CAP) - dist * DIST_WEIGHT;
    }
}
