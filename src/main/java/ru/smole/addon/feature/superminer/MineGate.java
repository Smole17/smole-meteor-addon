package ru.smole.addon.feature.superminer;

/**
 * Why a walking or idle tick did not hand back to MINING.
 *
 * <p>{@link WalkBranch} says what a WALKING tick <em>did</em>; this says why it
 * was walking at all. The two are not the same question, and the gap between
 * them is what made the 2026-08-03 log unreadable: twenty seconds of
 * {@code state M0 W20 I0}, {@code wlk dir 20}, {@code wpr 0} and a
 * {@code giv} every three seconds. The miner was nominating a walk target,
 * arriving at its stand spot, standing there mining nothing until the 3s
 * no-progress clock abandoned the cluster, then nominating another — the
 * "picks random blocks instead of the near ones" report. What the line could
 * not say is which of two very different faults produced it:
 *
 * <ul>
 *   <li>{@link #NO_REACHABLE} — the body genuinely never got in range, i.e. a
 *       movement/approach fault; or
 *   <li>{@link #NO_CANDIDATE} — it did get there, the mine-vs-walk decision
 *       said "mine here", and MINING was refused anyway.
 * </ul>
 *
 * <p>That second one is a selector disagreement, and only this census can name
 * it. {@code findWalkTarget} nominates on cluster density, exposure and the two
 * exclusion sets alone, while {@code hasMineableCandidate} additionally vetoes
 * on mining range, the dig-down floor permission, tool break-delta, geometric
 * accessibility and a visible aim point. Nothing reconciles the two, so the walk
 * scan can nominate a mass the sweep will refuse on arrival — and the approach
 * has no arrival handling to notice, so each round trip burns a full
 * {@code WALKING_STUCK_THRESHOLD} of ticks.
 *
 * <p>{@code wpr} (walk-past-reachable) already counted {@link #WALK_WINS}, and
 * counting only that is exactly why the log read {@code wpr 0}: it is the one
 * refusal that was <em>not</em> happening.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public enum MineGate {

    /** Not a refusal: the tick handed over to MINING. */
    ENTERED("mining", false),

    /** No block was reachable from where the body stands. */
    NO_REACHABLE("nr", true),

    /** A block was reachable, but mine-vs-walk preferred a denser mass (== {@code wpr}). */
    WALK_WINS("walk", true),

    /** Mine-vs-walk said "mine here" and the aim-candidate pool was still empty. */
    NO_CANDIDATE("nocand", true),

    /** A wedge escape was in flight and barred the hand-back. */
    WEDGE("wedge", true);

    private final String label;
    private final boolean refused;

    MineGate(String label, boolean refused) {
        this.label = label;
        this.refused = refused;
    }

    /** Short token for the one-line diagnostics readout. */
    public String label() {
        return label;
    }

    /** Whether this outcome kept the miner out of MINING (i.e. belongs in the census). */
    public boolean refused() {
        return refused;
    }

    /**
     * Names why a decision point did not enter MINING.
     *
     * <p>Argument order follows the call site's own evaluation order, and the
     * wedge is tested before the pool because {@code mayEnterMining} short-circuits
     * on it — reporting an empty pool there would blame a scan that never ran.
     *
     * @param hasReachable  {@code findBestReachableBlock() != null}
     * @param mineWins      {@code mineBeatsWalk(reachable, walkTarget)}
     * @param wedgeBarred   {@code !wedgeEscape.mayResumeMining()}
     * @param hasCandidate  {@code hasMineableCandidate()}
     */
    public static MineGate classify(boolean hasReachable, boolean mineWins,
                                    boolean wedgeBarred, boolean hasCandidate) {
        if (!hasReachable) return NO_REACHABLE;
        if (!mineWins) return WALK_WINS;
        if (wedgeBarred) return WEDGE;
        return hasCandidate ? ENTERED : NO_CANDIDATE;
    }

    /**
     * Renders a per-reason tick census as {@code "nocand 17 nr 4"} — the biggest
     * first, so the dominant reason is the first thing read. {@link #ENTERED} and
     * zero counts are omitted; an all-clear census renders as {@code "-"}.
     *
     * <p>Sorted by count descending, ties broken by declaration order so the same
     * census always renders the same way.
     *
     * @param counts tick counts indexed by {@link #ordinal()}
     */
    public static String census(int[] counts) {
        MineGate[] all = values();
        if (counts == null || counts.length < all.length) return "-";

        Integer[] order = new Integer[all.length];
        for (int i = 0; i < all.length; i++) order[i] = i;
        java.util.Arrays.sort(order, (a, b) -> {
            int byCount = Integer.compare(counts[b], counts[a]);
            return byCount != 0 ? byCount : Integer.compare(a, b);
        });

        StringBuilder sb = new StringBuilder();
        for (int i : order) {
            if (!all[i].refused() || counts[i] <= 0) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(all[i].label()).append(' ').append(counts[i]);
        }
        return sb.length() == 0 ? "-" : sb.toString();
    }
}
