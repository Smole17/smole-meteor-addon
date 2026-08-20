package ru.smole.addon.feature.superminer;

/**
 * The ceiling the SERVER puts on breaking — lower than the client's, and binding only once
 * more than one block a tick is possible.
 *
 * <p>This is not an inference about an anticheat. The plugin is Smole's own and the check is
 * {@code org.kolbasa3.anticheat.AntiNuker} in the sibling {@code prison-normal} repo:
 *
 * <pre>
 *   new BukkitRunnable() { run() { nuker.clear(); } }.runTaskTimer(plugin, 0L, 40L);
 *   ...
 *   int breaks = nuker.getOrDefault(uuid, 0) + 1;
 *   if (breaks &gt; BREAK_LIMIT) { nuker.remove(uuid); report(p); }   // BREAK_LIMIT = 55
 * </pre>
 *
 * <p>55 blocks per 40 ticks is 27.5 BPS. One break a tick tops out at 20 and could never
 * reach it, which is why nothing in this module has had to care until now; two a tick is 40
 * BPS and would trip it inside the first bucket.
 *
 * <p><b>A trailing window bounds a tumbling one.</b> The plugin's bucket is fixed to its own
 * scheduler and the client cannot know the phase. It does not need to: every 40-tick bucket
 * lies inside some trailing 40-tick window, so holding the trailing maximum under the limit
 * holds every bucket under it too, at any alignment. {@link #BUDGET} sits below
 * {@link #SERVER_LIMIT} because a budget equal to the limit reports on the first tie — and
 * because the server counts what it ACTUALLY breaks, which can exceed what this counts if
 * anything else on the account breaks a block.
 *
 * <p>Plain Java, no Minecraft types, so the whole thing is unit-tested.
 */
public final class BreakRateLimiter {

    /** {@code AntiNuker}'s {@code runTaskTimer} period. */
    public static final int WINDOW_TICKS = 40;

    /** {@code AntiNuker.BREAK_LIMIT}. */
    public static final int SERVER_LIMIT = 55;

    /** What this module will actually spend — 25 BPS, above the 20 the ceiling allows. */
    public static final int BUDGET = 50;

    /** Breaks per tick, one slot per tick of the window, addressed by tick modulo its length. */
    private final int[] counts = new int[WINDOW_TICKS];

    /** Which tick each slot currently holds, so a stale slot is recognised rather than trusted. */
    private final long[] slotTick = new long[WINDOW_TICKS];

    /**
     * A tick index from the miner's monotonic clock.
     *
     * <p>Derived from wall-clock milliseconds rather than counted, so it keeps running while
     * this module is not ticking and cannot be compressed by a frame the module skipped. The
     * assumption it carries: the server's 40-tick bucket is 2 seconds, which holds while the
     * server holds 20 TPS and stretches when it does not. {@link #BUDGET}'s margin under
     * {@link #SERVER_LIMIT} is what covers that, and it is why the margin exists at all.
     */
    public static long tickOf(long nowMs) {
        return nowMs / 50L;
    }

    /** Whether another break may be sent on this tick. */
    public boolean allowed(long tick) {
        return live(tick) < BUDGET;
    }

    /** Count a break that went out. */
    public void record(long tick) {
        int i = slot(tick);
        if (slotTick[i] != tick) {
            slotTick[i] = tick;
            counts[i] = 0;
        }
        counts[i]++;
    }

    /** Forget everything — a fresh activation is not answerable for the last one's window. */
    public void reset() {
        java.util.Arrays.fill(counts, 0);
        java.util.Arrays.fill(slotTick, 0L);
    }

    /**
     * Breaks in the trailing window ending at {@code tick}, i.e. ticks in
     * {@code (tick - WINDOW_TICKS, tick]}. A slot outside that range is a leftover from a
     * previous lap of the ring and contributes nothing, which is what makes a long idle gap
     * clear the history without anyone having to sweep it.
     */
    private int live(long tick) {
        long oldest = tick - WINDOW_TICKS;
        int sum = 0;
        for (int i = 0; i < WINDOW_TICKS; i++) {
            if (slotTick[i] > oldest && slotTick[i] <= tick) sum += counts[i];
        }
        return sum;
    }

    private static int slot(long tick) {
        return (int) Math.floorMod(tick, WINDOW_TICKS);
    }
}
