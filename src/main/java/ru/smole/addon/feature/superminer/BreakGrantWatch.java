package ru.smole.addon.feature.superminer;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * How long a block really takes to break here, learned from the breaks themselves, against
 * what the tool in hand predicts.
 *
 * <p><b>Why the tool's answer is not the answer.</b> {@code BlockState.getDestroyProgress}
 * describes vanilla: the client grinds a block down a fraction at a time and tells the
 * server when it is done. A server is free to ignore all of that and take the block the
 * moment the START_DESTROY_BLOCK packet lands, and a mine plugin usually does. Then the
 * client's figure describes nothing that happens.
 *
 * <p>Measured 2026-08-31 over 1785 diag windows of a red/yellow wool mine worked with
 * shears: {@code getDestroyProgress} put every block at 24 ticks — {@code 1/(0.8*30)},
 * shears' default mining speed with the wool rule not applying — and the blocks broke in
 * 3.05 mining ticks flat. At the moment each one vanished the client had paid 13% of the
 * progress it believed it owed. The packet broke them, not the grind.
 *
 * <p><b>What that costs.</b> Every policy that decides how the head behaves is keyed on
 * {@code breakTicks}. {@link AimCommitPolicy} parks the head on anything it cannot cross
 * in one tick; {@link SweepChainPolicy} refuses to run a chain through such blocks;
 * {@link LatchCostPolicy} prices leaving one at 23 ticks of turn. Hand them a 24 and the
 * module waits out a grind that finished two ticks ago — over that session the head moved
 * 9.2 degrees per mining tick out of the 45 the speed setting allows, and 3.05 ticks a
 * block is 6.5 BPS where one tick a block is 20.
 *
 * <p><b>The statistic is the fastest tenth, not the median.</b> The dwell being measured
 * is partly the module's own hesitation, so the middle of the distribution says how long
 * the module sat there rather than how long the block needed. A block that ever breaks in
 * one tick can always break in one tick. Refusals — a block held and not taken — go into
 * the same window at the tool's figure, so a mine that stops granting is un-learned within
 * a window and the head goes back to waiting.
 *
 * <p>Pure — no Minecraft types. The key is whatever integer the caller uses for a block
 * type; nothing here interprets it.
 */
public final class BreakGrantWatch {

    /** Breaks remembered per block type. One window is a few seconds of mining. */
    public static final int WINDOW = 64;

    /** Below this the tool's answer stands: one lucky break is not a rule. */
    public static final int MIN_SAMPLES = 16;

    /** The share of breaks that has to be this fast for "this fast" to be the plan. */
    public static final double FAST_QUANTILE = 0.10;

    private final Map<Integer, int[]> rings = new HashMap<>();
    private final Map<Integer, int[]> cursors = new HashMap<>();

    /**
     * A block held under the crosshair broke.
     *
     * @param observedTicks  ticks the crosshair was on it, the last one included
     * @param predictedTicks what the tool said it would take; a dwell longer than that is
     *                       the module sitting still, not the block resisting, so it is
     *                       recorded as the prediction and no worse
     */
    public void onBreak(int key, int observedTicks, int predictedTicks) {
        add(key, Math.clamp(observedTicks, 0, Math.max(1, predictedTicks)));
    }

    /**
     * A block was held under the crosshair long enough to break several times over and was
     * NOT taken. That is direct evidence against a grant, not one more sample of it, so it
     * WIPES the window: whatever was learned describes a rule that no longer applies, and
     * the tool's answer stands again until a fresh window of breaks undercuts it.
     */
    public void onRefusal(int key, int predictedTicks) {
        rings.remove(key);
        cursors.remove(key);
        add(key, Math.max(1, predictedTicks));
    }

    /** Ticks to plan for on this block: the tool's answer, or what the breaks undercut it to. */
    public int effective(int key, int predictedTicks) {
        int tool = Math.max(1, predictedTicks);
        int[] ring = rings.get(key);
        if (ring == null) return tool;
        int n = cursors.get(key)[1];
        if (n < MIN_SAMPLES) return tool;

        int[] sorted = Arrays.copyOf(ring, n);
        Arrays.sort(sorted);
        return Math.clamp(sorted[(int) (FAST_QUANTILE * (n - 1))], 1, tool);
    }

    /** Whether the breaks have undercut the tool for this block. */
    public boolean granted(int key, int predictedTicks) {
        return effective(key, predictedTicks) < Math.max(1, predictedTicks);
    }

    /** How much evidence there is for this block type, capped at {@link #WINDOW}. */
    public int samples(int key) {
        int[] c = cursors.get(key);
        return c == null ? 0 : c[1];
    }

    /** Forget the mine — a world change makes every rule learned here someone else's. */
    public void reset() {
        rings.clear();
        cursors.clear();
    }

    private void add(int key, int ticks) {
        int[] ring = rings.computeIfAbsent(key, k -> new int[WINDOW]);
        int[] cursor = cursors.computeIfAbsent(key, k -> new int[2]);
        ring[cursor[0]] = ticks;
        cursor[0] = (cursor[0] + 1) % WINDOW;
        if (cursor[1] < WINDOW) cursor[1]++;
    }
}
