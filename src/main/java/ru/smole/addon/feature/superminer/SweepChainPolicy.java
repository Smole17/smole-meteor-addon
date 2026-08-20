package ru.smole.addon.feature.superminer;

import java.util.Arrays;

/**
 * The direction the sweep travels, and the run of blocks that lie along it.
 *
 * <p>Sweep picks one endpoint and glides the crosshair to it. That is a target, not a
 * direction. {@link SweepPassPolicy#pick} scores every fresh pick by harvest-per-degree
 * across the whole frozen sector, so whichever side still holds mass wins; once the near
 * edge is eaten the winner is always back the way the head came, and the head lawnmowers
 * inside a fixed cone re-crossing air it has already cleared. That is the reported
 * "ходит туда-сюда по сектору".
 *
 * <p>Two things fix it, and this class supplies both.
 *
 * <p><b>A step in blocks.</b> A mine is a lattice and a chain has to name actual blocks,
 * so the step is cardinal rather than free-angle. {@code Linear} takes the cardinal the
 * head faces — away from the player, into the mass, driving a corridor. {@code Horizontal}
 * takes the perpendicular, running the row at the same level and shaving a face; which of
 * the two perpendiculars is the sweep's committed side. The yaw-to-cardinal arithmetic
 * mirrors vanilla's {@code Direction.fromYRot} — {@code floor(yaw / 90 + 0.5) & 3} over
 * the order south, west, north, east — without importing it, so this stays testable
 * without Minecraft on the classpath.
 *
 * <p>Yaw arrives here unreduced: the drivers never take it mod 360 (that invariant is
 * {@link AimModulo360Test}'s), so 179, -179 and 541 are all the same heading and all three
 * must produce north. {@code Math.floorMod} on the quadrant index is what makes that hold.
 *
 * <p><b>A chain, not a target.</b> From an origin the chain walks link by link along the
 * step, taking at each hop the unused block nearest to where the step points, provided it
 * does not go BACKWARD and is no further from the previous link than {@code maxGap}. Not
 * going backward is the whole point — the block behind is one the sweep has already
 * crossed, and taking it is the reversal this class exists to stop. {@code maxGap} is the
 * reach of ONE link, not the length of the run: at 1.5 a link may rise or drop a level as
 * it goes (the diagonal is 1.41) but a hole in the face ends the chain, because past a hole
 * the next block is a fresh pick rather than something the glide would cross anyway.
 *
 * <p><b>Backward is measured from the ORIGIN, and a vertical link is free.</b> Until
 * 2026-08-19 the rule was per-link and strict — a candidate had to make positive progress
 * along the cardinal — so a block directly above the previous one read as "abreast" and
 * ended the chain. Measured on the live mine: the chain was asked 1078 times over 1972
 * mining ticks and answered 194, and <b>623 of the 884 refusals (70%) were exactly this</b>.
 * The face is stacked rather than flat — the break census sits at {@code dy 0/5/12/0}, most
 * of the mass one block up — so a purely horizontal run frequently does not exist, and the
 * pass fell back to the metric pick, which is the term that correlates NEGATIVELY with
 * throughput ({@code corr(BPS, chain) = +0.40} against {@code corr(BPS, pass) = -0.31}).
 *
 * <p>So the advance is now carried from the origin and required not to DECREASE. A climb
 * holds it level and is admitted; everything already passed sits at a lower advance and
 * stays refused, including a block that is behind AND above.
 *
 * <p><b>And since 2026-08-20 a sideways link is admitted too.</b> It used to be refused on the
 * grounds that it buys no ground and costs a turn — the wander this vector exists to stop. The
 * measurement says the cure was worse: over 143 windows the chain was asked 1721 times and
 * answered only <b>510 (30%)</b>, mean length 2.63 links, refusals running
 * {@code reach 503 / progress 410 / side 298}. Seven picks in ten were therefore not a chain at
 * all but a free flight to a distant block, and <b>52% of windows spent 97.7 degrees of head
 * travel PER BLOCK at 0.297 breaks a mining tick</b>, against 0.897 in the windows that actually
 * swept. Reported from the seat as digging one block, turning for a couple of seconds, and
 * digging one more — "обычный игрок бы просто копал массу блоков без перерывов".
 *
 * <p>A player working a face moves ACROSS it, and the wander the old rule feared is the choice
 * of PASS, not a link inside a run already committed to: {@code used} forbids revisiting within
 * a chain, and {@code adv < prevAdv} still forbids going back the way the head came. The
 * tie-break is unchanged, so a block on the step outranks both a sideways one and one straight
 * up — sideways is admitted, never preferred.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class SweepChainPolicy {

    private SweepChainPolicy() {}

    /** A cardinal step in the horizontal plane. */
    public record Step(int dx, int dz) {}

    /** Vanilla's 2D direction order: south, west, north, east. */
    private static final Step[] CARDINALS = {
        new Step(0, 1), new Step(-1, 0), new Step(0, -1), new Step(1, 0)
    };

    /**
     * How many links one chain may hold. Not a tuning knob — the pool is bounded by
     * {@code range}, so a chain cannot get long — but an unbounded walk over a pool that
     * somehow loops would not terminate, and this is cheaper than proving it cannot.
     */
    private static final int MAX_LINKS = 16;

    /**
     * The step the sweep travels this pass.
     *
     * @param headYaw  the live head yaw, unreduced
     * @param sweepDir the committed side; anything >= 0 reads as +1. Ignored for
     *                 {@link SweepPattern#Linear}, which has only one forward.
     */
    public static Step step(SweepPattern pattern, float headYaw, int sweepDir) {
        int idx = Math.floorMod(Math.round(headYaw / 90f), 4);
        if (pattern == SweepPattern.Horizontal) {
            idx = Math.floorMod(idx + (sweepDir < 0 ? -1 : 1), 4);
        }
        return CARDINALS[idx];
    }

    /**
     * The run of blocks along {@code step} starting at {@code origin}.
     *
     * <p>The three coordinate arrays are parallel and describe the candidate pool; the
     * result is indices into them, {@code origin} first. A chain of one means nothing in
     * the pool lies forward of the origin within reach.
     *
     * @param maxGap the furthest one link may be from the previous, in blocks
     */
    public static int[] chain(int[] xs, int[] ys, int[] zs, int origin, Step step, double maxGap) {
        int n = xs.length;
        int[] out = new int[Math.min(n, MAX_LINKS)];
        boolean[] used = new boolean[n];
        double gapSq = maxGap * maxGap;

        int len = 0;
        out[len++] = origin;
        used[origin] = true;

        // Ground covered, measured along the step from the ORIGIN — not from the previous
        // link. That is what lets a link climb without giving up the no-reversal rule: a
        // vertical hop leaves the advance where it was, and everything already passed stays
        // refused because it sits at a lower advance. See the class doc.
        final int ox = xs[origin], oz = zs[origin];
        int prevAdv = 0;

        int prev = origin;
        while (len < out.length) {
            int px = xs[prev], py = ys[prev], pz = zs[prev];
            // Where the step points. The nearest block to THIS, not the nearest block
            // full stop: a neighbour off to the side is just as close and costs a turn.
            int idealX = px + step.dx(), idealZ = pz + step.dz();

            int best = -1;
            double bestOffset = Double.MAX_VALUE;
            for (int i = 0; i < n; i++) {
                if (used[i]) continue;
                int dx = xs[i] - px, dy = ys[i] - py, dz = zs[i] - pz;
                int adv = (xs[i] - ox) * step.dx() + (zs[i] - oz) * step.dz();
                if (adv < prevAdv) continue;                          // ground already crossed
                if (sq(dx) + sq(dy) + sq(dz) > gapSq) continue;       // past this link's reach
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

    /**
     * A route from {@code origin} to {@code target} that rests on blocks the whole way.
     *
     * <p><b>Why this exists.</b> Measured over 870 seconds and 12336 MINING ticks on
     * 2026-08-19: 0.471 breaks per mining tick, with <b>53% of mining ticks producing no
     * break</b> — and all of it accounted for. The crosshair sat on AIR for 2191 ticks (18% of
     * mining ticks) and on geometry it may never break for 2042 more ({@code wl} 1024,
     * {@code jungle_planks} 832, {@code ladder} 186). Together that is 4233 of the 6523 barren
     * ticks, <b>65%</b>, and it is one fault in two coats: the head flies over what it cannot
     * break, and every tick of the flight is a tick vanilla could have spent breaking.
     *
     * <p>{@link #chain} already keeps the head on blocks while it has a run to walk, and a
     * {@code maxGap} of 1.5 makes consecutive links adjacent, so nothing is flown over inside
     * a chain. The air is in the other leg: a chain averages 2.2 links and a third of picks
     * are the metric fallback rather than a chain at all, so the head keeps finishing a short
     * run and then making one long free flight to a distant pick, over whatever lies between —
     * which is mostly nothing.
     *
     * <p>So: a route to a NAMED destination, where {@link #chain} walks a DIRECTION. Each hop
     * takes whichever unused candidate gets nearest the target while staying within
     * {@code maxGap} of the previous link, so the flight becomes a sequence of blocks the
     * crosshair comes to rest on — and vanilla breaks what it rests on.
     *
     * <p>Greedy, and allowed to fail. This is a crosshair path over a candidate pool, not
     * pathfinding: when there are no stepping stones the route comes back short, the caller
     * makes the direct flight it would have made anyway, and nothing is worse than before.
     * Strict improvement is what keeps it from looping — a hop must get {@em closer}, so the
     * distance to the target decreases every step and the walk terminates on its own.
     *
     * @param target index into the arrays; out of range yields a route of one
     */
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

            // The target itself the moment it is within one hop: no point stepping around it.
            if (remaining <= gapSq) {
                out[len++] = target;
                break;
            }

            int best = -1;
            double bestRem = remaining;   // strictly better, or nothing — see the javadoc
            for (int i = 0; i < n; i++) {
                if (used[i]) continue;
                if (sq(xs[i] - px) + sq(ys[i] - py) + sq(zs[i] - pz) > gapSq) continue;
                double rem = sq(xs[target] - xs[i]) + sq(ys[target] - ys[i]) + sq(zs[target] - zs[i]);
                if (rem < bestRem) {
                    bestRem = rem;
                    best = i;
                }
            }
            if (best < 0) break;          // no stepping stone: the caller flies it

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
