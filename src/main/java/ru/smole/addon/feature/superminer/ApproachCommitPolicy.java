package ru.smole.addon.feature.superminer;

/**
 * Whether an approach in progress may be cut short by a block that has merely
 * clipped the outer skin of the reach sphere.
 *
 * <p>{@link SweepAbandonPolicy} answers "is the mass over there worth leaving
 * this one for?" — a <em>relative</em> density question, and it answers it well.
 * This class exists because that test is also consulted at the moment the miner
 * is walking <em>into</em> a face, where "here" and "there" are the same mass:
 * two blocks of one wall have near-identical 5x5x5 neighbourhoods, the ratio
 * comes out at ~1, the abandonment correctly says "do not abandon", and the
 * approach terminates on the spot — at the far edge of reach.
 *
 * <p>The reach sphere intersects an approached face in a thin crescent, so that
 * costs exactly the reported cadence: mine the two or three blocks the arm just
 * reaches, run out of reachable mass, step a fraction, mine the next crescent.
 * The 2026-08-05 session read {@code dist 4.4} against {@code range 4.5},
 * {@code cand~1}, {@code shape dy 0/0/0/N} (not one break at the feet or head
 * slot, all of them overhead and out at arm's length) and three state flips a
 * second — until it finally arrived, when the same window read {@code cand~4.2}
 * and {@code W1}.
 *
 * <p>The rule is the one already written into {@code TargetSelector#hasLocalMass}
 * — <em>"a mass clipping the far edge of reach while walking forward must not
 * trip MINING"</em> — which that method enforces for itself by counting only
 * inside the working gate. Nothing enforced it on the abandonment branch, and
 * the nibble came back through it.
 *
 * <p>Deliberately <b>not</b> conditioned on the two blocks belonging to the same
 * mass. If they are, this is the crescent case. If they are not, Sweep is
 * speed-first and closing on a real face still beats scraping a distant crumb at
 * arm's length — so the simpler rule is the more correct one either way.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class ApproachCommitPolicy {

    private ApproachCommitPolicy() {}

    /**
     * @param targetCluster  5x5x5 wanted-block count around the walk target, the
     *                       same count {@code scanWalkTarget} scores by and
     *                       {@link SweepAbandonPolicy} compares — sharing the
     *                       measure is what keeps the two policies from
     *                       disagreeing about one mass and oscillating
     * @param reachableDist  eye-to-centre distance of the block already in reach
     * @param nearMassGate   the working distance ({@code MinerSettings#nearMassGate})
     *                       at which {@code hasLocalMass} takes over on its own
     * @return {@code true} to keep walking, {@code false} to leave the decision
     *         to the caller's nearest-first default
     */
    public static boolean keepClosing(int targetCluster, double reachableDist, double nearMassGate) {
        // Only a genuine face is worth the few ticks of closing. A straggler must
        // never hold off a block already in reach — that is the "fixates on a far
        // point and never mines what is in front of it" bug this must not reopen.
        if (targetCluster < SweepAbandonPolicy.DENSE_FACE_CLUSTER) return false;
        // Strictly greater: the gate is the arrival line. Inside it hasLocalMass
        // fires by itself, and holding the walk on would refuse a face the body is
        // already standing against.
        return reachableDist > nearMassGate;
    }
}
