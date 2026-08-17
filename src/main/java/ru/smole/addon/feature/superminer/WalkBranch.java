package ru.smole.addon.feature.superminer;

/**
 * What a WALKING tick actually did.
 *
 * <p>The diagnostics line already discriminates every MINING failure (see
 * {@link BreakGatePolicy}), but WALKING was a single opaque counter: a window of
 * {@code W20} at {@code 0.0 BPS} could equally be a legitimate trek across the
 * room, a walk cancelled every tick by the "still mining" hold, or a body wedged
 * against a wall — three different bugs with identical readouts. Naming the
 * branch makes the next session's log decide instead of the next session's guess.
 *
 * <p>Exactly one branch is recorded per WALKING tick, at the point the tick
 * commits to it.
 */
public enum WalkBranch {

    /** The tick handed straight back to MINING (something came into reach). */
    TO_MINING("mine"),

    /** No walk target at all — nothing left to approach. */
    NO_TARGET("notgt"),

    // A MINE_HOLD ("hold") branch sat here until 2026-08-04, for the pathfinder's
    // min-blocks-to-move hold. That hold is gone — it cancelled walks its own caller
    // had already decided on, and froze every wedge escape into a 0 BPS livelock —
    // so the branch that reported it is gone with it. See PathPilot#handlePathfinding.

    /** The trivial-terrain direct reposition drove this tick. */
    DIRECT("dir"),

    /** Inside the path-recompute cooldown (executor tick or creep). */
    COOLDOWN("cd"),

    /** An A* path was being followed. */
    PATH("path"),

    /** No path yet — creeping straight at the target. */
    CREEP("creep"),

    /** The cluster was written off (no progress / unclimbable / no stand spot). */
    GIVE_UP("giv"),

    /** The cluster was written off because the approach had ARRIVED and MINING still
     *  refused — the body was standing on the stand spot, so the walk could not move
     *  it and no number of further ticks would change that. Told apart from
     *  {@link #GIVE_UP} on purpose: {@code giv} means the approach failed to get
     *  there, {@code arr} means it got there and the mass was unworkable, and those
     *  are opposite faults. See ApproachArrivalWatch. */
    ARRIVED("arr"),

    /** Non-pathfinder walk: the target has no legal stand spot. */
    NO_SPOT("spot0"),

    /** Non-pathfinder walk: stepping toward the stand spot. */
    STEP("step");

    private final String label;

    WalkBranch(String label) {
        this.label = label;
    }

    /** Short token for the one-line diagnostics readout. */
    public String label() {
        return label;
    }

    /**
     * Renders a per-branch tick census as {@code "hold 12 creep 8"} — the biggest
     * first, so the dominant branch is the first thing read. Zero counts are
     * omitted; an empty census renders as {@code "-"}.
     *
     * <p>Sorted by count descending, ties broken by declaration order so the same
     * census always renders the same way.
     *
     * @param counts tick counts indexed by {@link #ordinal()}
     */
    public static String census(int[] counts) {
        WalkBranch[] all = values();
        if (counts == null || counts.length < all.length) return "-";

        Integer[] order = new Integer[all.length];
        for (int i = 0; i < all.length; i++) order[i] = i;
        java.util.Arrays.sort(order, (a, b) -> {
            int byCount = Integer.compare(counts[b], counts[a]);
            return byCount != 0 ? byCount : Integer.compare(a, b);
        });

        StringBuilder sb = new StringBuilder();
        for (int i : order) {
            if (counts[i] <= 0) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(all[i].label()).append(' ').append(counts[i]);
        }
        return sb.length() == 0 ? "-" : sb.toString();
    }
}
