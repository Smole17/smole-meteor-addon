package ru.smole.addon.feature.superminer;

public final class FloorScopePolicy {

    private FloorScopePolicy() {}

    public static final int STEP_DOWN_MAX = ClimbPolicy.MAX_CLIMB;

    /**
     * @param upperClear nothing mineable is left at the feet's own layer or above it, within
     *                   reach. Reported 2026-08-22: «SuperMiner модуль не должен копать на 7
     *                   ниже себя. он может так сделать только если на том же y или выше
     *                   больше нет блоков в радиусе от него.» A granted descent used to
     *                   return true on the first line for any depth and for the player's own
     *                   column, so the only thing between the miner and a shaft was
     *                   {@code range} — and a shaft is not one deep decision, it is seven
     *                   shallow own-column ones. With work still in reach above, the floor
     *                   narrows to exactly what a refused descent allows: one step down,
     *                   beside the body, never under it.
     */
    public static boolean mineable(boolean descentAllowed, boolean ownColumn, int depthBelowFeet,
                                   boolean upperClear) {
        if (descentAllowed && upperClear) return true;
        if (ownColumn) return false;
        return depthBelowFeet <= STEP_DOWN_MAX;
    }
}
