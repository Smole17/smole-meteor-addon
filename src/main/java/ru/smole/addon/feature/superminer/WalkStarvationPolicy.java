package ru.smole.addon.feature.superminer;

/**
 * Decides when the walk-target search should wipe its exclusion set and retry.
 *
 * <p>Failed/stuck walk targets are parked in a TTL exclusion set so the miner
 * stops fixating on them. In the default (non-layer) config nothing clears that
 * set wholesale except a module toggle, so over a session the exclusions
 * accumulate until every workable mass is banned — {@code computeWalkTarget}
 * then finds no target and the miner idles until 30 s TTLs expire. That is the
 * "have to toggle it off/on to reposition again" symptom.
 *
 * <p>This safety valve reproduces the toggle automatically: when the scan finds
 * no target <em>and</em> the exclusion set is non-empty, clear it once and
 * re-scan. A cooldown rate-limits the clear so a genuinely dead area does not
 * spin in a tight clear → retry → fail loop.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class WalkStarvationPolicy {

    private WalkStarvationPolicy() {}

    /**
     * @param noTargetFound   the cluster scan returned no walk target
     * @param exclusionCount  number of entries currently in the exclusion set
     * @param clearCooldown   ticks left before another safety clear is allowed
     *                        ({@code <= 0} means ready)
     * @return true to clear the exclusion set and re-scan once
     */
    public static boolean shouldClearExclusions(boolean noTargetFound,
                                                int exclusionCount,
                                                int clearCooldown) {
        return noTargetFound && exclusionCount > 0 && clearCooldown <= 0;
    }
}
