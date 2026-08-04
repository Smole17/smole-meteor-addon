package ru.smole.addon.feature.superminer;

import java.util.List;

/**
 * Picks the endpoint of one sweep pass — the block the head glides to, breaking whatever
 * the crosshair crosses on the way.
 *
 * <p>The original rule was "the candidate FARTHEST by angle from the current head, anywhere
 * in the forward sector". Two things made that spin: the endpoint is by construction the far
 * edge of the sector, so every pass is as wide as the sector allows; and arriving there
 * breaks that block, so the next pick — again the farthest from where the head now is — is
 * the opposite edge. The head whipped edge to edge at {@code sweep-speed} roughly three
 * times a second.
 *
 * <p>Bounding the stroke and committing to a direction stopped the whipping but left the
 * comparator itself unchanged, and the comparator is the real problem: distance to the
 * player is not in it at all. With one block 1.2 blocks away at 6 degrees off the head and
 * another 4.4 blocks away at 44 degrees, it takes the 4.4-block one, glides 44 degrees
 * across empty air because the two are not collinear, and — the direction being committed —
 * then has to turn back across the whole arc for the near one. That is both halves of the
 * field report: "picks blocks in a very strange order, and goes for the far one" and "turns
 * a strange way round when the short way was right there".
 *
 * <p>The intent behind aiming far is sound, but it was expressed as a proxy. What actually
 * earns the ~20 BPS on a solid wall is not distance — it is that the glide line CROSSES
 * other blocks on the way, breaking each as the crosshair passes. So score that directly:
 *
 * <pre>  value = blocks the pass harvests / (degrees it costs + a fixed re-aim overhead)  </pre>
 *
 * <p>On a solid face the far endpoint still wins, because the line to it crosses everything
 * between — five collinear blocks over 50 degrees score {@code 5/65}, the nearest of them
 * alone scores {@code 1/25}. On a scatter the near block wins, because a lone far block
 * harvests exactly as much as a lone near one for three times the travel. The re-aim
 * overhead is what stops the metric degenerating into "always take the nearest": stopping
 * and re-picking is not free, so a pass has to be worth starting.
 *
 * <p>Direction commitment survives as a bonus rather than a filter. A committed pass should
 * carry on while there is anything left on that side, but refusing a 5-degree turn to the
 * other side in favour of a 45-degree turn to the committed one is the spin all over again.
 *
 * <p>Turn cost is measured on SCREEN ({@link AimConditioningPolicy#screenAngle}), so a
 * near-vertical candidate is not scored as a huge turn on the strength of a yaw that carries
 * no information — see {@code AimConditioningPolicy}.
 *
 * <p>The caller supplies the pool already filtered (forward sector, and body-level-first when
 * passage-first is on) and carries the committed direction across ticks. Pure, so it is
 * unit-testable without Minecraft classes.
 */
public final class SweepPassPolicy {

    private SweepPassPolicy() {}

    /** The chosen pass endpoint, and the direction the sweep is travelling after
     *  it (+1 = increasing yaw, -1 = decreasing). Feed it back on the next pick. */
    public record Pass(long id, int direction) {}

    /**
     * How far off the glide line a candidate may sit and still be counted as harvested.
     * The crosshair is a point but a block is a whole degree or two wide at mining range,
     * and the wobble/jitter humanisers widen the swept ribbon further, so a strict
     * on-the-line test would under-count every real pass.
     */
    public static final float CORRIDOR_DEG = 8f;

    /**
     * The fixed cost of starting a pass at all, in degrees of equivalent travel.
     *
     * <p>Without it the metric is scale-free — a uniform line of blocks scores the same
     * whether the endpoint is the first or the last of them — and the tie would fall to
     * whatever the loop saw first. With it, a long productive pass beats a short one that
     * would need re-picking immediately afterwards, which is also just true: every re-aim
     * spends ticks the crosshair is not breaking anything.
     */
    public static final float REAIM_COST_DEG = 15f;

    /**
     * How much a candidate on the committed side is favoured. Enough to keep a sweep
     * flowing the way it was going through near-ties, not enough to send the head the long
     * way round when the other side is plainly better.
     */
    public static final float DIRECTION_BONUS = 1.25f;

    /**
     * How much a block the caller marks as preferred counts for, against 1 for any other.
     *
     * <p>This is how passage-first is expressed. It used to be a hard pool filter: while
     * ANY body-level block remained in the sector, nothing else was even a candidate. That
     * makes a block one level up and two degrees away invisible while a body-level block
     * across the sector is chosen, which is half of "picks blocks in a very strange order".
     * As a weight it keeps the intent — a pass that mows through the walkable slot is worth
     * roughly twice one that shaves the ceiling, so a corridor still opens first — without
     * ever making a block unselectable.
     */
    public static final float PREFERRED_WEIGHT = 2f;

    /**
     * How a degree of turn is charged when deciding WHETHER A PASS IS WORTH MAKING —
     * squared, and divided by this.
     *
     * <p>Not the same cost the ranking uses, and deliberately so. Ranking asks "which of
     * these passes is best", and there a linear cost is right: three blocks for sixty
     * degrees really is better value than one block for twenty, at twenty-five units per
     * block against thirty-five. The veto asks a different question — "should the head
     * make this swing at all" — and the answer to that is not only about throughput. A
     * wide swing costs more than proportionally: in ticks the crosshair spends over air
     * breaking nothing, and in that it is the single most machine-looking thing the
     * module does. Squaring the turn is that claim, expressed as arithmetic.
     *
     * <p>Sized against the reported case. With {@link #REAIM_COST_DEG} as the constant
     * term, a lone block is followed out to about 23 degrees and refused past it, while
     * a dense pass out to 45 keeps its full value. See the table in the design doc.
     */
    public static final float TURN_COST_SCALE = 50f;

    /**
     * The least a pass may be worth, in {@link #turnWorth} units, before the sweep
     * refuses it outright and the miner leaves those blocks behind.
     *
     * <p>The miner does not use this value directly — it jitters it per pick (see
     * {@code TurnWorthPolicy}) so the boundary cannot be measured from outside. This is
     * the centre of that spread.
     */
    public static final float MIN_TURN_VALUE = 0.038f;

    /**
     * What a pass is worth for the purpose of deciding whether to make it.
     *
     * <p>Deliberately NOT the value {@link #pick} ranks by. Ranking orders passes against
     * each other and must keep its linear cost, because that is what makes the far
     * endpoint of a solid face win and earns the ~20 BPS lawnmower. This decides
     * something else, and gets its own cost model; see {@link #TURN_COST_SCALE}.
     *
     * <p>{@code harvest} here is the UNWEIGHTED block count, never the weigher's — see
     * {@link #pick(List, float, float, int, float, Weigher, float)}.
     */
    public static float turnWorth(float harvest, float turnDeg) {
        return harvest / (turnDeg * turnDeg / TURN_COST_SCALE + REAIM_COST_DEG);
    }

    // A FLOOR_WEIGHT of 0.35 lived here briefly (2026-08-03) to express "mine the walls
    // before taking the ground out from under yourself". It is gone on purpose. Weighting
    // the floor down does not stop the miner descending — the permission gates do that —
    // it only makes it shave walls while standing on mass it has already been cleared to
    // break, which costs throughput and reads as indecision rather than as caution. The
    // vertical discipline it was reaching for now comes from the scan band, which keeps
    // far-above and far-below mass out of the candidate set entirely, exactly as area mode
    // has always done with its layer bounds. Permission decides WHETHER; the band decides
    // WHAT IS EVEN VISIBLE; the weights below only order what is left.

    /** Values this close together count as tied, and the tie-break below decides. */
    private static final float VALUE_EPS = 1e-4f;

    /**
     * What one block is worth to a pass that crosses it. The miner supplies this so the
     * vertical ordering (the walkable slot first) lives in ONE place instead of being
     * re-derived by each selector.
     *
     * @see #PREFERRED_WEIGHT
     */
    @FunctionalInterface
    public interface Weigher {
        float weigh(long id);
    }

    /** Every block worth the same — the pre-weighting behaviour. */
    public static final Weigher UNIFORM = id -> 1f;

    /**
     * @param pool         candidates already restricted to the working sector
     * @param headYaw      live head yaw (continuous — may be outside [-180,180))
     * @param headPitch    live head pitch
     * @param direction    the committed sweep direction; anything >= 0 reads as +1
     * @param maxStrokeDeg widest turn a single pass may command
     * @return the endpoint, or null when the pool is empty
     */
    public static Pass pick(List<SweepAimController.Candidate> pool,
                            float headYaw, float headPitch,
                            int direction, float maxStrokeDeg) {
        return pick(pool, headYaw, headPitch, direction, maxStrokeDeg, UNIFORM);
    }

    /**
     * As {@link #pick(List, float, float, int, float)}, but each block is worth what
     * {@code weigher} says: the miner favours the walkable slot
     * ({@link #PREFERRED_WEIGHT}), so a pass that opens a corridor outranks one that
     * shaves the ceiling.
     */
    public static Pass pick(List<SweepAimController.Candidate> pool,
                            float headYaw, float headPitch,
                            int direction, float maxStrokeDeg,
                            Weigher weigher) {
        return pick(pool, headYaw, headPitch, direction, maxStrokeDeg, weigher, 0f);
    }

    /**
     * As above, but a pass whose {@link #turnWorth} falls short of {@code minValue} is
     * refused outright rather than flown: the head does not make a swing that does not
     * pay for itself, and the caller moves the body instead. {@code minValue <= 0}
     * disables the veto and reproduces the previous behaviour exactly.
     *
     * <p>The veto measures the winner's UNWEIGHTED harvest, while the ranking keeps the
     * weights. The two answer different questions. "Which of these passes is better" is
     * where the weight belongs — a pass through the walkable slot really is worth more
     * than one that shaves the ceiling, and a corridor still opens first. "Is this swing
     * worth making at all" is not about which block: a swing for one block is a swing for
     * one block whatever level it sits at. Letting {@link #PREFERRED_WEIGHT} into the
     * veto followed the head out to 43 degrees for a single body-level block instead of
     * the 23 the floor is sized for, and flew a 50-degree stroke for two of them every
     * time — which is the exact behaviour the veto exists to refuse.
     */
    public static Pass pick(List<SweepAimController.Candidate> pool,
                            float headYaw, float headPitch,
                            int direction, float maxStrokeDeg,
                            Weigher weigher, float minValue) {
        int dir = direction < 0 ? -1 : 1;

        SweepAimController.Candidate best = null;
        float bestValue = -1f;
        float bestHarvest = -1f;
        float bestTurn = -1f;
        for (SweepAimController.Candidate c : pool) {
            float off = SweepAimController.wrapDegrees(c.yaw() - headYaw);
            float turn = AimConditioningPolicy.screenAngle(headYaw, headPitch, c.yaw(), c.pitch());
            if (turn > maxStrokeDeg) continue;   // past the pass cap

            float h = harvest(pool, headYaw, headPitch, c, weigher);
            float value = h / (turn + REAIM_COST_DEG);
            if (off * dir > 0f) value *= DIRECTION_BONUS;
            // Evenly spaced blocks along a line make the value nearly flat across the
            // whole run, so the tie-break is what actually decides a solid face: take the
            // pass that harvests more, and among equals the longer one — a longer pass is
            // fewer re-aims later, and re-aiming is the thing this metric charges for.
            boolean better = value > bestValue + VALUE_EPS
                || (Math.abs(value - bestValue) <= VALUE_EPS
                    && (h > bestHarvest || (h == bestHarvest && turn > bestTurn)));
            if (better) {
                bestValue = value;
                bestHarvest = h;
                bestTurn = turn;
                best = c;
            }
        }

        // Nothing inside a pass at all — the front is cleared and only side mass is left.
        // A forced re-aim, and then the smallest turn wins.
        if (best == null) return reAim(pool, headYaw, headPitch, dir, minValue);

        // The veto is tested on the winner's own harvest and turn, NOT on the ranking
        // value: the direction bonus is a tie-break between passes, not evidence that a
        // pass is worth flying, and letting it inflate the worth by a quarter would pass
        // marginal swings purely for being on the committed side.
        //
        // And on the UNWEIGHTED harvest, which is why this is recomputed rather than
        // read off bestHarvest: the weigher decides which pass wins, the veto decides
        // whether any swing happens, and one body-level block is still one block. See
        // the javadoc. The `minValue > 0` guard buys the recount back — harvest() walks
        // the pool, and a zero floor can never refuse — so a caller that does not want
        // the veto pays nothing for it, exactly as in reAim.
        if (minValue > 0f
                && turnWorth(harvest(pool, headYaw, headPitch, best), bestTurn) < minValue) {
            return null;
        }

        float off = SweepAimController.wrapDegrees(best.yaw() - headYaw);
        return new Pass(best.id(), off == 0f ? dir : (off < 0f ? -1 : 1));
    }

    /**
     * The forced re-aim: the SMALLEST turn available in the pool, and the sweep committed
     * to the side it turned to so the pass that follows carries on from there instead of
     * turning straight back.
     *
     * <p>The miner also uses this directly for the thin-face / empty-sector case, where the
     * sweep has run out of workable face and any turn it makes is one it had no choice
     * about. Never the farthest — that is the whip.
     *
     * @return the pick, or null when the pool is empty
     */
    public static Pass reAim(List<SweepAimController.Candidate> pool,
                             float headYaw, float headPitch, int direction) {
        return reAim(pool, headYaw, headPitch, direction, 0f);
    }

    /**
     * As above, with the worth veto. This is the entry point the reported behaviour comes
     * through: {@link #pick} is bounded by the caller's stroke cap (50 degrees), so a
     * sixty-degree swing can only ever be a forced re-aim, and this method had no notion
     * of worth at all — it took the nearest block however far that was.
     *
     * <p>Note that a re-aim almost always harvests exactly one block: the endpoint is the
     * SMALLEST turn in the pool, so nothing can lie straight between it and the head. Not
     * quite always, though — a block a shade farther off but a little to the SIDE of the
     * endpoint is a larger turn (so it cannot be the endpoint) while still projecting
     * inside the segment and within {@link #CORRIDOR_DEG} of it, and the glide really
     * would clip it. The veto therefore reduces here, in all but that case, to a distance
     * rule — follow a straggler out to about 23 degrees, leave it past that — which is
     * precisely the intent.
     */
    public static Pass reAim(List<SweepAimController.Candidate> pool,
                             float headYaw, float headPitch, int direction, float minValue) {
        int dir = direction < 0 ? -1 : 1;
        SweepAimController.Candidate best = null;
        float bestAng = Float.MAX_VALUE;
        for (SweepAimController.Candidate c : pool) {
            float ang = AimConditioningPolicy.screenAngle(headYaw, headPitch, c.yaw(), c.pitch());
            if (ang < bestAng) { bestAng = ang; best = c; }
        }
        if (best == null) return null;
        // The guard is worth its line HERE and not in pick(): harvest() walks the pool,
        // and a zero floor can never refuse, so this skips an O(n) scan per re-aim on
        // every caller that does not want the veto.
        if (minValue > 0f
                && turnWorth(harvest(pool, headYaw, headPitch, best), bestAng) < minValue) {
            return null;
        }
        float off = SweepAimController.wrapDegrees(best.yaw() - headYaw);
        return new Pass(best.id(), off == 0f ? dir : (off < 0f ? -1 : 1));
    }

    /**
     * How many blocks a glide from the head to {@code end} would break: the endpoint plus
     * every other candidate whose aim direction lies within {@link #CORRIDOR_DEG} of the
     * segment, and between the two ends of it rather than off either end.
     *
     * <p>Worked in a flat (yaw-scaled-by-pitch, pitch) plane — the same screen-distance
     * space {@link AimConditioningPolicy#screenAngle} measures in — so a steep pass is not
     * credited with blocks it would only cross if yaw degrees were worth their face value.
     */
    public static float harvest(List<SweepAimController.Candidate> pool,
                                float headYaw, float headPitch,
                                SweepAimController.Candidate end) {
        return harvest(pool, headYaw, headPitch, end, UNIFORM);
    }

    /** As {@link #harvest(List, float, float, SweepAimController.Candidate)}, but each
     *  block counts for whatever {@code weigher} says it is worth. */
    public static float harvest(List<SweepAimController.Candidate> pool,
                                float headYaw, float headPitch,
                                SweepAimController.Candidate end,
                                Weigher weigher) {
        float endWeight = weigher.weigh(end.id());
        float scale = yawScale(headPitch, end.pitch());
        float ex = SweepAimController.wrapDegrees(end.yaw() - headYaw) * scale;
        float ey = end.pitch() - headPitch;
        float lenSq = ex * ex + ey * ey;
        // The head is already on it; nothing else is "on the way".
        if (lenSq <= 1e-6f) return endWeight;

        float n = endWeight;
        for (SweepAimController.Candidate c : pool) {
            if (c.id() == end.id()) continue;
            float cx = SweepAimController.wrapDegrees(c.yaw() - headYaw) * scale;
            float cy = c.pitch() - headPitch;
            float t = (cx * ex + cy * ey) / lenSq;
            if (t <= 0f || t > 1f) continue;              // behind the head, or past the endpoint
            float px = cx - t * ex;
            float py = cy - t * ey;
            if (px * px + py * py <= CORRIDOR_DEG * CORRIDOR_DEG) {
                n += weigher.weigh(c.id());
            }
        }
        return n;
    }

    /** How much a degree of yaw is worth on screen over this pitch range. Mirrors
     *  {@link AimConditioningPolicy#screenAngle} so the two agree. */
    private static float yawScale(float pitch1, float pitch2) {
        float mean = (pitch1 + pitch2) / 2f;
        if (mean > 89.5f) mean = 89.5f;
        if (mean < -89.5f) mean = -89.5f;
        return (float) Math.cos(Math.toRadians(mean));
    }
}
