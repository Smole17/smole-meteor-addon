package ru.smole.addon.feature.superminer;

/**
 * Which of the two breakers owns this tick.
 *
 * <p>Vanilla breaks {@code mc.hitResult} while the attack key is down; the named path breaks
 * a position the sweep chose. Both used to run, and {@code PositionBreakPolicy} carried three
 * facts — {@code vanillaBreaksThisTick}, {@code sameAsVanillaTarget}, {@code multiBreak} —
 * whose whole job was standing the named path down so the pair never landed two blocks in one
 * movement tick. That stand-down was the largest single refusal in the census.
 *
 * <p>One breaker per tick removes the refusal without allowing the second break. The named
 * path is asked first because it is the one with the aperture worth protecting; whatever it
 * declines still reaches the crosshair, so no tick is spent on the arbitration.
 *
 * <p>Pure; no Minecraft types.
 */
public final class BreakerArbiterPolicy {

    private BreakerArbiterPolicy() {}

    public enum Breaker { NAMED, VANILLA, NEITHER }

    public static Breaker arbitrate(boolean namedQueued, boolean vanillaWouldBreak) {
        if (namedQueued) return Breaker.NAMED;
        return vanillaWouldBreak ? Breaker.VANILLA : Breaker.NEITHER;
    }

    /** Whether the attack key may be held this tick. */
    public static boolean vanillaKeyDown(boolean namedQueued, boolean vanillaWouldBreak) {
        return arbitrate(namedQueued, vanillaWouldBreak) == Breaker.VANILLA;
    }
}
