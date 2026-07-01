package ru.smole.addon.feature.superminer;

import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Pure sweep-aim controller: leads the crosshair across a field of aim
 * candidates with a bounded per-tick turn that eases out near the target,
 * cost-based target selection (angle from current look + caller-supplied
 * bias), a break-time-aware stuck exclusion, and distance-attenuated jitter
 * that dies completely in a dead zone around the aim point so break progress
 * can accumulate. Deliberately free of Minecraft classes so it is
 * unit-testable.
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

    public record Aim(float yaw, float pitch) {}

    public static final long NO_TARGET = Long.MIN_VALUE;

    /** Below this angular distance the crosshair rests on the aim point:
     *  jitter is fully suppressed so the block actually breaks. */
    private static final float DEAD_ZONE_DEG = 2.5f;
    /** Ease-out: inside this distance the per-tick step shrinks with distance. */
    private static final float SLOWDOWN_RADIUS_DEG = 40f;
    private static final float MIN_STEP_FACTOR = 0.25f;
    /** A glide that never lands (occluded aim point, absurd rotation speed)
     *  is abandoned eventually, independent of the dwell budget. */
    private static final int TRAVEL_CAP_TICKS = 100;

    private final int failsafeTicks;
    private final int exclusionTtl;
    private final float jitterFalloffDeg;

    private long targetId = NO_TARGET;
    private int dwellTicks = 0;
    private int travelTicks = 0;
    private final Map<Long, Integer> excluded = new HashMap<>();

    public SweepAimController(int failsafeTicks, int exclusionTtl, float jitterFalloffDeg) {
        this.failsafeTicks = failsafeTicks;
        this.exclusionTtl = exclusionTtl;
        this.jitterFalloffDeg = Math.max(jitterFalloffDeg, DEAD_ZONE_DEG + 0.001f);
    }

    public long targetId() {
        return targetId;
    }

    public void reset() {
        targetId = NO_TARGET;
        dwellTicks = 0;
        travelTicks = 0;
        excluded.clear();
    }

    /**
     * One tick of the sweep. Candidates are the currently reachable filtered
     * blocks; a candidate disappearing from the list means it broke (or became
     * unreachable) and the sweep flows on to the best remaining one.
     */
    public Aim tick(float curYaw, float curPitch, float maxStepDeg,
                    float jitterYaw, float jitterPitch, List<Candidate> candidates) {
        tickExclusions();
        pruneStaleExclusions(candidates);

        Candidate target = find(candidates, targetId);

        // Anti-stuck: the dwell budget scales with the block's expected break
        // time and only counts while the crosshair rests on the target — a
        // long glide at a low rotation speed is not "stuck". The travel cap
        // abandons targets the crosshair never manages to land on.
        if (target != null) {
            boolean onTarget = angularDistance(curYaw, curPitch, target.yaw(), target.pitch()) <= DEAD_ZONE_DEG;
            if (onTarget ? ++dwellTicks > targetBudget(target) : ++travelTicks > TRAVEL_CAP_TICKS) {
                excluded.put(targetId, exclusionTtl);
                target = null;
            }
        }

        if (target == null) {
            target = selectBest(curYaw, curPitch, candidates);
            targetId = target == null ? NO_TARGET : target.id();
            dwellTicks = 0;
            travelTicks = 0;
        }

        if (target == null) return new Aim(curYaw, curPitch);

        float distance = angularDistance(curYaw, curPitch, target.yaw(), target.pitch());

        // Ease-out landing: full speed far away, decelerating close in, so
        // the crosshair settles on the block instead of ticking past it.
        float ease = Math.max(MIN_STEP_FACTOR, Math.min(1f, distance / SLOWDOWN_RADIUS_DEG));
        float step = maxStepDeg * ease;
        float yaw = stepAngle(curYaw, target.yaw(), step);
        float pitch = stepAngle(curPitch, target.pitch(), step);

        // Jitter fades toward the target and dies inside the dead zone; the
        // returned aim feeds back as next tick's position, so any residual
        // jitter on target would wobble the crosshair off the block forever.
        float attenuation = distance <= DEAD_ZONE_DEG
            ? 0f
            : Math.min(1f, (distance - DEAD_ZONE_DEG) / (jitterFalloffDeg - DEAD_ZONE_DEG));
        return new Aim(yaw + jitterYaw * attenuation, pitch + jitterPitch * attenuation);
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
