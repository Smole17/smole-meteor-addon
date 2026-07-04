package ru.smole.addon.feature.superminer;

import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Pure sweep-aim controller: selects which block to aim at next as the
 * crosshair sweeps a field of aim candidates, and guards against getting
 * stuck on a target that never breaks. Cost-based target selection (angle
 * from current look + caller-supplied bias) and a break-time-aware stuck
 * exclusion are unchanged from the interpolating predecessor; the actual
 * motion (glide/rest/jitter) now lives in RotationController. Deliberately
 * free of Minecraft classes so it is unit-testable.
 */
public final class SweepAimController {

    /**
     * An aimable block: id is BlockPos.asLong(), yaw/pitch aim at its target
     * point. costBias (degrees) raises the selection score of slow or far
     * blocks so quick nearby ones win; breakTicks is the expected number of
     * ticks the current tool needs to break the block and extends the
     * anti-stuck budget accordingly.
     */
    public record Candidate(long id, float yaw, float pitch, float costBias, int breakTicks) {
        public Candidate(long id, float yaw, float pitch) {
            this(id, yaw, pitch, 0f, 1);
        }
    }

    /** One tick's outcome: which block to aim at and where its aim point is.
     *  retargeted = a fresh glide must be scheduled this tick (new selection,
     *  or a rested target drifted back out of the dead zone). onTarget = the
     *  crosshair currently rests within the dead zone of the target. */
    public record TargetDecision(long targetId, float yaw, float pitch,
                                 boolean retargeted, boolean onTarget) {}

    public static final long NO_TARGET = Long.MIN_VALUE;

    /** Below this angular distance the crosshair rests on the aim point:
     *  jitter is fully suppressed so the block actually breaks. */
    private static final float DEAD_ZONE_DEG = 2.5f;
    /** A glide that never lands (occluded aim point, absurd rotation speed)
     *  is abandoned eventually, independent of the dwell budget. */
    private static final int TRAVEL_CAP_TICKS = 100;

    private final int failsafeTicks;
    private final int exclusionTtl;
    private final Random random;

    private long targetId = NO_TARGET;
    private int dwellTicks = 0;
    private int travelTicks = 0;
    private final Map<Long, Integer> excluded = new HashMap<>();

    private boolean resting = false;

    public SweepAimController(int failsafeTicks, int exclusionTtl, Random random) {
        this.failsafeTicks = failsafeTicks;
        this.exclusionTtl = exclusionTtl;
        this.random = random;
    }

    public long targetId() {
        return targetId;
    }

    public void reset() {
        targetId = NO_TARGET;
        dwellTicks = 0;
        travelTicks = 0;
        resting = false;
        excluded.clear();
    }

    /**
     * One tick of selection + anti-stuck. Returns which block to aim at (the
     * caller drives the actual rotation via RotationController). Candidates are
     * the currently reachable filtered blocks; a candidate disappearing means it
     * broke and the sweep flows on to the best remaining one.
     */
    public TargetDecision tick(float curYaw, float curPitch, List<Candidate> candidates) {
        return tick(curYaw, curPitch, candidates, true);
    }

    /**
     * As {@link #tick(float, float, List)}, but when {@code accrueStuck} is false
     * the dwell/travel budgets do not advance and no target is excluded — used
     * while breaking is paused (pause-mining-while-moving) so the head can keep
     * resting on a target during the walk without the sweep burning it as
     * "stuck". Selection, onTarget, and the returned decision are unchanged.
     */
    public TargetDecision tick(float curYaw, float curPitch, List<Candidate> candidates,
                               boolean accrueStuck) {
        return tick(curYaw, curPitch, curYaw, curPitch, candidates, accrueStuck);
    }

    /**
     * As {@link #tick(float, float, List, boolean)}, but the SELECTION reference
     * ({@code selYaw}/{@code selPitch}) is decoupled from the actual head
     * ({@code lookYaw}/{@code lookPitch}). selectBest scores candidates against the
     * selection reference; on-target/dwell/travel/resting all use the live look.
     *
     * <p>The caller uses this to keep selecting against the heading it is committed
     * to mining even when a brief WALKING turn has physically dragged the head
     * elsewhere (toward a walk target that may sit behind the mining face). Without
     * it, a walk-turned head as the selection reference lets a block <em>behind</em>
     * the player win the next selection and the crosshair snaps to it — the "digs a
     * block behind, then turns back" oscillation. When {@code selYaw == lookYaw} and
     * {@code selPitch == lookPitch} this is identical to the shorter overloads.
     */
    public TargetDecision tick(float selYaw, float selPitch, float lookYaw, float lookPitch,
                               List<Candidate> candidates, boolean accrueStuck) {
        tickExclusions();
        pruneStaleExclusions(candidates);

        Candidate target = find(candidates, targetId);
        boolean retargeted = false;

        // Anti-stuck: dwell (rest) budget scales with break time and counts only
        // while resting on the target; the travel cap abandons targets never
        // landed on. Suppressed while breaking is paused (accrueStuck == false).
        // Measured against the LIVE look — whether the crosshair actually rests on
        // the block, not against the (possibly stale) selection reference.
        if (accrueStuck && target != null) {
            boolean onTarget = angularDistance(lookYaw, lookPitch, target.yaw(), target.pitch()) <= DEAD_ZONE_DEG;
            if (onTarget ? ++dwellTicks > targetBudget(target) : ++travelTicks > TRAVEL_CAP_TICKS) {
                excluded.put(targetId, exclusionTtl);
                target = null;
            }
        }

        if (target == null) {
            target = selectBest(selYaw, selPitch, candidates);
            targetId = target == null ? NO_TARGET : target.id();
            dwellTicks = 0;
            travelTicks = 0;
            resting = false;
            retargeted = target != null;
        }

        if (target == null) {
            return new TargetDecision(NO_TARGET, lookYaw, lookPitch, false, false);
        }

        boolean onTarget = angularDistance(lookYaw, lookPitch, target.yaw(), target.pitch()) <= DEAD_ZONE_DEG;
        if (onTarget) {
            resting = true;
        } else if (resting) {
            // Rested target drifted back out of the dead zone -> fresh glide.
            resting = false;
            retargeted = true;
        }

        return new TargetDecision(target.id(), target.yaw(), target.pitch(), retargeted, onTarget);
    }

    private int targetBudget(Candidate target) {
        return failsafeTicks + Math.max(0, target.breakTicks() - 1);
    }

    private void tickExclusions() {
        Iterator<Map.Entry<Long, Integer>> it = excluded.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Long, Integer> e = it.next();
            if (e.getValue() <= 1) it.remove();
            else e.setValue(e.getValue() - 1);
        }
    }

    /** A broken/vanished block's exclusion must not outlive it — the spec
     *  clears exclusions when the block leaves the candidate set. */
    private void pruneStaleExclusions(List<Candidate> candidates) {
        if (excluded.isEmpty()) return;
        excluded.keySet().removeIf(id -> find(candidates, id) == null);
    }

    private static Candidate find(List<Candidate> candidates, long id) {
        if (id == NO_TARGET) return null;
        for (Candidate c : candidates) {
            if (c.id() == id) return c;
        }
        return null;
    }

    private Candidate selectBest(float yaw, float pitch, List<Candidate> candidates) {
        Candidate best = null;
        float bestScore = Float.MAX_VALUE;
        for (Candidate c : candidates) {
            if (excluded.containsKey(c.id())) continue;
            float score = angularDistance(yaw, pitch, c.yaw(), c.pitch()) + c.costBias();
            if (score < bestScore) {
                bestScore = score;
                best = c;
            }
        }
        return best;
    }

    public static float wrapDegrees(float degrees) {
        float wrapped = degrees % 360f;
        if (wrapped >= 180f) wrapped -= 360f;
        if (wrapped < -180f) wrapped += 360f;
        return wrapped;
    }

    public static float angularDistance(float yaw1, float pitch1, float yaw2, float pitch2) {
        float dYaw = wrapDegrees(yaw2 - yaw1);
        float dPitch = pitch2 - pitch1;
        return (float) Math.sqrt(dYaw * dYaw + dPitch * dPitch);
    }

    /** Move current toward target by at most maxStep degrees (wrap-aware for yaw). */
    public static float stepAngle(float current, float target, float maxStep) {
        float diff = wrapDegrees(target - current);
        if (Math.abs(diff) <= maxStep) return current + diff;
        return current + Math.signum(diff) * maxStep;
    }
}
