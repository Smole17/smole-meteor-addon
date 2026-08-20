package ru.smole.addon.feature.superminer;

/**
 * Whether a walk target is somewhere the body can actually work from, asked BEFORE the walk.
 *
 * <h2>The defect</h2>
 *
 * <p>A walk target was chosen on two things: how dense the mass around it is, and how far away
 * it is ({@link WalkTargetPolicy#score}). Nothing asked whether there was anywhere to stand
 * when it got there. So the module walked, arrived, found the block out of reach or with no
 * footing — {@code why nr N nr[range 6 access 2]} — added the position to the walk-exclusion
 * set, and picked the next one. The exclusions expire, so the loop repeats.
 *
 * <p>That loop is what the seat reported as "когда у модуля нет блоков для копания то он
 * начинает бегать и искать... он должен без хождения знать объём вскопки". The census shows its
 * size directly: {@code wtgt 510 bur52 wx414 sx0 via44} — <b>81% of walk targets already in the
 * exclusion set</b>, and the count oscillating rather than growing, because entries time out
 * and the same unreachable masses are tried again.
 *
 * <p>The module already knows the answer: the scan holds every block, and standing room is four
 * neighbour lookups. It was simply learning it by walking instead of by looking.
 *
 * <h2>Why the penalty is soft</h2>
 *
 * <p>A hard refusal — no stand spot, not a viable target — was the other option and was
 * declined at the seat's direction. It has a precedent in this codebase: the 2026-07-09
 * {@code descend-nearby-radius} change made a reachability-adjacent count into a hard gate and
 * had to be reverted, because in a solid area box the gate never opened and the module ground
 * the top of it forever. An over-strict reach test here fails the same way, with {@code via}
 * collapsing to zero and a body that stands still instead of wandering — which is the worse
 * tell of the two.
 *
 * <p>So {@link #UNREACHED_PENALTY} is exactly {@link WalkTargetPolicy#CLUSTER_CAP}: an
 * unreachable mass is worth no more than an empty patch of ground. Distance still ranks it, a
 * reachable target of equal quality always wins, and when nothing reachable is on offer the
 * module still goes somewhere rather than freezing.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class WalkReachPolicy {

    private WalkReachPolicy() {}

    /**
     * Points docked from a target with nowhere to stand.
     *
     * <p>Tied to {@link WalkTargetPolicy#CLUSTER_CAP} rather than picked, because that is the
     * whole of the density term: docking exactly that much says "this mass counts for nothing"
     * without saying "this place does not exist".
     */
    public static final double UNREACHED_PENALTY = WalkTargetPolicy.CLUSTER_CAP;

    /** The walk-target score, docked when the body would have nowhere to stand on arrival. */
    public static double adjust(double score, boolean standableBeside) {
        return standableBeside ? score : score - UNREACHED_PENALTY;
    }

    /**
     * Whether one candidate cell is somewhere the body can stand.
     *
     * <p>The three conditions vanilla imposes and nothing more: room for the feet, room for the
     * head, and something solid underneath. Deliberately not a walkability or path test — this
     * runs on a handful of candidates per walk decision and only has to separate "a face with a
     * floor in front of it" from "a wall with no approach".
     */
    public static boolean standable(boolean feetPassable, boolean headPassable,
                                    boolean floorSolid) {
        return feetPassable && headPassable && floorSolid;
    }
}
