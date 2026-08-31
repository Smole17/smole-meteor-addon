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

    /**
     * Whether vanilla may break at all this tick, given that a named break just fired.
     *
     * <p><b>The window is the FLYING packet, not the client tick.</b> {@code MultiBreak}
     * resets on one — Grim's {@code onPreViaPacketReceive} — and the two breakers now sit on
     * either side of it:
     *
     * <pre>
     *   TickEvent.Pre / handleKeybinds   vanilla's dig for tick N
     *   LocalPlayer.tick                 &gt;&gt;&gt; FLYING PACKET N
     *   SendMovementPacketsEvent.Post    the NAMED dig for tick N
     * </pre>
     *
     * <p>So one window holds {@code named(N)} and {@code vanilla(N+1)} — two ticks, one
     * window — and {@link #arbitrate} cannot see that pair at all, because it only ever
     * compares the two breakers inside a single tick. Everything above is why a same-tick
     * arbiter is not sufficient on its own, and why this term is not redundant with it.
     *
     * <p>It costs no ceiling. {@code named(N)} then {@code named(N+1)} are separated by FLYING
     * N+1, and {@code vanilla(N)} then {@code vanilla(N+1)} by FLYING N; both stay allowed, so
     * a mine that names every tick still reaches one block per window. The only pair this
     * withholds is the one that was wrong.
     *
     * @param eligible           everything except the arbitration says vanilla may hold the
     *                           attack key
     * @param namedFiredLastTick the named path actually put a dig on the wire last tick
     */
    public static boolean vanillaMayBreak(boolean eligible, boolean namedFiredLastTick) {
        return eligible && !namedFiredLastTick;
    }
}
