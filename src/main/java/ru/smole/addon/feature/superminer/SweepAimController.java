package ru.smole.addon.feature.superminer;

import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Pure sweep-aim controller: leads the crosshair across a field of aim
 * candidates with a bounded per-tick turn, greedy nearest-angle target
 * selection, stuck-target exclusion, and distance-attenuated jitter.
 * Deliberately free of Minecraft classes so it is unit-testable.
 */
public final class SweepAimController {

    /** An aimable block: id is BlockPos.asLong(), yaw/pitch aim at its target point. */
    public record Candidate(long id, float yaw, float pitch) {}

    public record Aim(float yaw, float pitch) {}

    public static final long NO_TARGET = Long.MIN_VALUE;

    private final int maxTargetTicks;
    private final int exclusionTtl;
    private final float jitterFalloffDeg;

    private long targetId = NO_TARGET;
    private int targetTicks = 0;
    private final Map<Long, Integer> excluded = new HashMap<>();

    public SweepAimController(int maxTargetTicks, int exclusionTtl, float jitterFalloffDeg) {
        this.maxTargetTicks = maxTargetTicks;
        this.exclusionTtl = exclusionTtl;
        this.jitterFalloffDeg = jitterFalloffDeg;
    }

    public long targetId() {
        return targetId;
    }

    public void reset() {
        targetId = NO_TARGET;
        targetTicks = 0;
        excluded.clear();
    }

    /**
     * One tick of the sweep. Candidates are the currently reachable filtered
     * blocks; a candidate disappearing from the list means it broke (or became
     * unreachable) and the sweep flows on to the nearest remaining one.
     */
    public Aim tick(float curYaw, float curPitch, float maxStepDeg,
                    float jitterYaw, float jitterPitch, List<Candidate> candidates) {
        tickExclusions();
        pruneStaleExclusions(candidates);

        Candidate target = find(candidates, targetId);

        // Anti-stuck: a target that survives too long under the crosshair is
        // temporarily excluded (unbreakable, or raycast keeps missing it).
        if (target != null && ++targetTicks > maxTargetTicks) {
            excluded.put(targetId, exclusionTtl);
            target = null;
        }

        if (target == null) {
            target = selectNearest(curYaw, curPitch, candidates);
            targetId = target == null ? NO_TARGET : target.id();
            targetTicks = 0;
        }

        if (target == null) return new Aim(curYaw, curPitch);

        float distance = angularDistance(curYaw, curPitch, target.yaw(), target.pitch());
        float yaw = stepAngle(curYaw, target.yaw(), maxStepDeg);
        float pitch = stepAngle(curPitch, target.pitch(), maxStepDeg);

        // Jitter fades out near the target so the crosshair actually lands.
        float attenuation = Math.min(1f, distance / jitterFalloffDeg);
        return new Aim(yaw + jitterYaw * attenuation, pitch + jitterPitch * attenuation);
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

    private Candidate selectNearest(float yaw, float pitch, List<Candidate> candidates) {
        Candidate best = null;
        float bestDist = Float.MAX_VALUE;
        for (Candidate c : candidates) {
            if (excluded.containsKey(c.id())) continue;
            float dist = angularDistance(yaw, pitch, c.yaw(), c.pitch());
            if (dist < bestDist) {
                bestDist = dist;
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
