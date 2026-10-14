package ru.smole.addon.feature.superminer;

/**
 * What keeps the two breakers out of one movement window.
 *
 * <p>Vanilla breaks {@code mc.hitResult} while the attack key is down; the named path breaks a
 * position the sweep chose. The constraint they share is Grim's {@code MultiBreak}: never two
 * block-breaks inside one window. A window is closed by the FLYING packet, and the two digs
 * sit on either side of it:
 *
 * <pre>
 *   TickEvent.Pre / handleKeybinds   vanilla's dig for tick N   -- window N-1
 *   LocalPlayer.tick                 &gt;&gt;&gt; FLYING PACKET N
 *   SendMovementPacketsEvent.Post    the NAMED dig for tick N   -- window N
 * </pre>
 *
 * <p>So {@code vanilla(N)} and {@code named(N)} are in DIFFERENT windows, and the only pair
 * that shares one is {@code named(N)} with {@code vanilla(N+1)}. {@link #vanillaMayBreak} is
 * the whole guard, and one breaker per TICK was never what the constraint asked for.
 *
 * <h2>What this class used to do, and what it cost</h2>
 *
 * <p>It used to release vanilla's attack key whenever a named break was QUEUED, on the
 * reasoning that "anything the named path declines still falls through to the crosshair, so
 * the arbitration costs no ticks". That sentence is false, and it is false by an ordering the
 * diagram above makes plain: the queue is decided BEFORE the flying packet and the aim gates
 * in {@code PositionBreaker.drain()} refuse AFTER it. A refused break therefore wrote no
 * packet on a tick whose key had already been released — nobody broke anything.
 *
 * <p>It was not a rare corner. Measured over 328 diagnostic windows: 8674 of 12933 queued
 * breaks refused at the aim gates, {@code vsd 11.5} stand-downs a second against 4.6 fires,
 * close to seven dead mining ticks a second. Throughput sat at 4.5 BPS against the mine's own
 * computed ceiling of 11.3.
 *
 * <p>The per-tick arbiter was written against the per-tick window model, and that model was
 * corrected — in {@link #vanillaMayBreak} and nowhere else — without revisiting the arbiter
 * built on top of it.
 *
 * <p>Pure; no Minecraft types.
 */
public final class BreakerArbiterPolicy {

    private BreakerArbiterPolicy() {}

    /**
     * Whether the attack key may be held this tick.
     *
     * <p>It does not depend on the named path. Vanilla's dig for this tick lands in the
     * window BEHIND the flying packet and the named one lands in the window ahead of it, so a
     * named break queued this tick can take nothing from vanilla by firing — and must take
     * nothing from it by being refused.
     */
    public static boolean vanillaKeyDown(boolean vanillaWouldBreak) {
        return vanillaWouldBreak;
    }

    /**
     * Whether vanilla may break at all this tick, given that a named break just fired.
     *
     * <p>This is the pair the ordering above puts in one window: {@code named(N)} then
     * {@code vanilla(N+1)}. A one-tick latch is the correct shape for it, and the only one —
     * a same-tick test cannot see the pair, which is what the arbiter this class used to hold
     * got wrong.
     *
     * <p>It costs no ceiling. {@code named(N)} then {@code named(N+1)} are separated by FLYING
     * N+1, and {@code vanilla(N)} then {@code vanilla(N+1)} by FLYING N; both stay allowed, so
     * a mine that names every tick still reaches one block per window. The only pair this
     * withholds is the one that was wrong.
     *
     * @param eligible           everything except this latch says vanilla may hold the attack
     *                           key
     * @param namedFiredLastTick the named path actually put a dig on the wire last tick
     */
    public static boolean vanillaMayBreak(boolean eligible, boolean namedFiredLastTick) {
        return eligible && !namedFiredLastTick;
    }
}
