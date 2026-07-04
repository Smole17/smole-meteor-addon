package ru.smole.addon.feature.superminer;

/**
 * Whether a reposition is trivial enough to walk straight to this tick instead
 * of running the off-thread stand-spot search + A*: the stand spot is at most a
 * single block up or down from the feet and within the horizontal fast-path
 * gate. A 2+ block climb/drop or a far spot is a real navigation decision and is
 * left to the pathfinder.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes (mirrors
 * {@link MineVsWalkPolicy} / {@link DigDownPolicy}). The straight-corridor
 * walkability check that complements this gate needs the world and stays in
 * {@code SuperMiner}.
 */
public final class DirectRepositionPolicy {

    private DirectRepositionPolicy() {}

    /**
     * @param playerY         feet Y of the player
     * @param spotY           feet Y of the resolved stand spot
     * @param horizontalDistSq squared horizontal distance player->spot (block
     *                         centres)
     * @param maxHorizontalSq  squared horizontal fast-path gate
     * @return true to take the instant straight-walk fast-path
     */
    public static boolean isTrivial(int playerY, int spotY,
                                    double horizontalDistSq, double maxHorizontalSq) {
        if (Math.abs(spotY - playerY) > 1) return false;
        return horizontalDistSq <= maxHorizontalSq;
    }
}
