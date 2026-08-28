package ru.smole.addon.feature.superminer;

import java.util.Arrays;

/**
 * The direction the sweep travels, and the run of blocks that lie along it.
 *
 * <p><b>A link has to be a block the glide can actually take in passing.</b> The run is
 * handed to the head as a polyline and flown at {@code sweep-speed}; flying over a block the
 * tool does not one-shot pays a tick of {@code destroyProgress} and throws it away. See
 * {@link #chain(int[], int[], int[], int[], int, Step, double)} for what that cost on a
 * grind face and where such a block is mined instead.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class SweepChainPolicy {

    private SweepChainPolicy() {}

    public record Step(int dx, int dz) {}

    private static final Step[] CARDINALS = {
        new Step(0, 1), new Step(-1, 0), new Step(0, -1), new Step(1, 0)
    };

    private static final int MAX_LINKS = 16;

    public static Step step(SweepPattern pattern, float headYaw, int sweepDir) {
        int idx = Math.floorMod(Math.round(headYaw / 90f), 4);
        if (pattern == SweepPattern.Horizontal) {
            idx = Math.floorMod(idx + (sweepDir < 0 ? -1 : 1), 4);
        }
        return CARDINALS[idx];
    }

    /**
     * The run of blocks along {@code step} starting at {@code origin}, with no opinion
     * about how long any of them takes to break.
     *
     * <p>For callers that have no break estimate. Absence of an estimate is not evidence of
     * slowness — the same rule {@link AimCommitPolicy#crossable} states for a zero, applied
     * to a whole pool of them. Production Sweep always supplies the times; the overload
     * below says why it must.
     *
     * <p>The three coordinate arrays are parallel and describe the candidate pool; the
     * result is indices into them, {@code origin} first. A chain of one means nothing in
     * the pool lies forward of the origin within reach.
     *
     * @param maxGap the furthest one link may be from the previous, in blocks
     */
    public static int[] chain(int[] xs, int[] ys, int[] zs, int origin, Step step, double maxGap) {
        return chain(xs, ys, zs, null, origin, step, maxGap);
    }

    /**
     * As above, but a block the glide cannot take <em>in passing</em> is not a link.
     *
     * <p><b>The chain is the glide-and-cross model made explicit, and it never asked the
     * model's own precondition.</b> It names a run of blocks and the head is handed the
     * whole polyline ({@link SweepPathGlide}), on the premise that vanilla takes each one
     * down in the tick the crosshair is on it. That premise has a name —
     * {@link AimCommitPolicy#crossable} — and until 2026-08-22 the run was pure geometry.
     * So the one selector that DOES price a slow face correctly
     * ({@link SweepPassPolicy#pick}, whose harvest counts only crossable corridor blocks
     * and therefore takes the NEAREST block when nothing can be crossed) was bypassed on
     * every tick a run existed — and on a solid face a run always exists. The chain is
     * asked before the metric and answered ~41% of picks when it was measured.
     *
     * <p><b>On a face the tool does not one-shot the cost is not a missed block, it is
     * every block.</b> Vanilla accumulates {@code destroyProgress} only while the crosshair
     * stays on the SAME block, so a polyline across four grind blocks pays one tick into
     * each and throws all four away — and does it again next tick, because nothing broke
     * and the same run is rebuilt from the same origin. Reported from the seat with
     * {@code no-grind} off as the sweep «делает вид что их ваншотает и активно двигает
     * мышкой», worked around by switching to {@code Hold} — which aims at one block and
     * rests on it, which is precisely what a multi-tick break needs.
     *
     * <p>A slow block is still mined, and by the path built for it: with no run to fly, the
     * endpoint goes back to {@link SweepPassPolicy#pick}, and {@code MinerStateMachine}'s
     * aim commit holds the winner until it breaks. Nothing here special-cases "slow" —
     * {@link AimCommitPolicy#crossable} is asked and the threshold is never re-stated.
     *
     * <p>Note that a slow block does not END a run, it is simply not a place for the
     * crosshair to rest: it leaves a hole, and a {@code maxGap} that spans the hole carries
     * the chain over it, exactly as a hole in the face is already carried.
     *
     * <p>Nothing changes on a mine the tool one-shots — every block is crossable there, so
     * this is the pre-existing run to the last index. The switch is {@code chain-one-shot}.
     *
     * @param breakTicks break time per pool entry, parallel to the coordinate arrays, as
     *                   {@link BreakTiming#classify} estimates it; {@code null} leaves
     *                   every block crossable
     */
    public static int[] chain(int[] xs, int[] ys, int[] zs, int[] breakTicks,
                              int origin, Step step, double maxGap) {
        int n = xs.length;
        int[] out = new int[Math.min(n, MAX_LINKS)];
        boolean[] used = new boolean[n];
        double gapSq = maxGap * maxGap;

        int len = 0;
        out[len++] = origin;
        used[origin] = true;

        final int ox = xs[origin], oz = zs[origin];
        int prevAdv = 0;

        int prev = origin;
        while (len < out.length) {
            int px = xs[prev], py = ys[prev], pz = zs[prev];
            int idealX = px + step.dx(), idealZ = pz + step.dz();

            int best = -1;
            double bestOffset = Double.MAX_VALUE;
            for (int i = 0; i < n; i++) {
                if (used[i]) continue;
                if (breakTicks != null && !AimCommitPolicy.crossable(breakTicks[i])) continue;
                int dx = xs[i] - px, dy = ys[i] - py, dz = zs[i] - pz;
                int adv = (xs[i] - ox) * step.dx() + (zs[i] - oz) * step.dz();
                if (adv < prevAdv) continue;
                if (sq(dx) + sq(dy) + sq(dz) > gapSq) continue;
                double offset = sq(xs[i] - idealX) + sq(ys[i] - py) + sq(zs[i] - idealZ);
                if (offset < bestOffset) {
                    bestOffset = offset;
                    best = i;
                }
            }
            if (best < 0) break;

            used[best] = true;
            out[len++] = best;
            prevAdv = (xs[best] - ox) * step.dx() + (zs[best] - oz) * step.dz();
            prev = best;
        }
        return Arrays.copyOf(out, len);
    }

    public static int[] chainTo(int[] xs, int[] ys, int[] zs, int origin, int target, double maxGap) {
        int n = xs.length;
        if (target < 0 || target >= n || origin < 0 || origin >= n || maxGap <= 0) {
            return new int[]{origin};
        }
        int[] out = new int[Math.min(n, MAX_LINKS)];
        boolean[] used = new boolean[n];
        double gapSq = maxGap * maxGap;

        int len = 0;
        out[len++] = origin;
        used[origin] = true;
        if (target == origin) return Arrays.copyOf(out, len);

        int prev = origin;
        while (len < out.length) {
            int px = xs[prev], py = ys[prev], pz = zs[prev];
            double remaining = sq(xs[target] - px) + sq(ys[target] - py) + sq(zs[target] - pz);

            if (remaining <= gapSq) {
                out[len++] = target;
                break;
            }

            int best = -1;
            double bestRem = remaining;
            for (int i = 0; i < n; i++) {
                if (used[i]) continue;
                if (sq(xs[i] - px) + sq(ys[i] - py) + sq(zs[i] - pz) > gapSq) continue;
                double rem = sq(xs[target] - xs[i]) + sq(ys[target] - ys[i]) + sq(zs[target] - zs[i]);
                if (rem < bestRem) {
                    bestRem = rem;
                    best = i;
                }
            }
            if (best < 0) break;

            used[best] = true;
            out[len++] = best;
            prev = best;
        }
        return Arrays.copyOf(out, len);
    }

    private static double sq(double v) {
        return v * v;
    }
}
