package ru.smole.addon.feature.superminer;

/**
 * Is what is in reach a MASS, or a scatter?
 *
 * <p><b>The defect.</b> {@code TargetSelector#hasLocalMass} decides "sweep here" against "walk
 * to something denser" by counting reachable blocks against {@code LOCAL_MASS_MIN}. A count
 * says nothing about where those blocks are relative to each other, so eight candidates spread
 * all around the body pass the same threshold as eight in one face — and they are not the same
 * thing at all. The first is one continuous sweep; the second is eight separate targets with a
 * full head swing between each.
 *
 * <p>Measured live on 2026-08-20 at 17:08, with the miner wedged at its depth cap:
 * {@code cand~8.3} passed the threshold, the module stayed, and the aim census read
 * {@code off51}, {@code off75}, {@code off137}, {@code off147}, {@code off152} while
 * {@code deg/blk} ran <b>265, 195 and 216 degrees of head travel per block</b>. There were
 * <b>580 viable walk targets</b> in the same window ({@code wtgt 1738 bur1109 wx46 sx0 via580}).
 * The module could see somewhere better and stayed because a plain count told it not to move.
 * Reported from the seat as digging one block, turning for seconds, digging one more — against
 * the stated principle that "обычный игрок бы просто копал массу блоков без перерывов".
 *
 * <p><b>Why the cone is measured between CANDIDATES and not from the head.</b> The head sweeps;
 * a block behind it now is in front of it a second later. Gating on the live head would make
 * "is there work here" flicker with the glide and would answer a different question every tick.
 * The angular SPREAD of the pool is a property of the world, so it holds still: what is being
 * asked is whether some group of blocks can be worked without leaving the group.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class LocalMassPolicy {

    private LocalMassPolicy() {}

    /**
     * The size of the largest group of candidates that all lie within {@code coneDeg} of one of
     * their number, counting that one.
     *
     * <p>{@code O(n^2)} on purpose: the pool this is asked about is what is in REACH, which is a
     * few dozen blocks at most, and the alternative — a real clustering — would answer a
     * question nobody asked. The arrays are the candidates' screen angles, the same yaw/pitch
     * pairs the sweep already carries.
     *
     * @param coneDeg the half-angle a group may span; {@code <= 0} switches the test off and
     *                returns the whole pool, which is the plain count this replaced
     */
    public static int densestCluster(float[] yaw, float[] pitch, double coneDeg) {
        int n = yaw.length;
        if (n == 0) return 0;
        if (coneDeg <= 0) return n;

        int best = 0;
        for (int i = 0; i < n; i++) {
            int count = 0;
            for (int j = 0; j < n; j++) {
                if (AimConditioningPolicy.screenAngle(yaw[i], pitch[i], yaw[j], pitch[j])
                        <= coneDeg) {
                    count++;
                }
            }
            if (count > best) best = count;
        }
        return best;
    }
}
