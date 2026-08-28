package ru.smole.addon.feature.superminer;

import java.util.*;

public final class SweepAimController {

    public record Candidate(long id, float yaw, float pitch, float costBias, int breakTicks) {
        public Candidate(long id, float yaw, float pitch) {
            this(id, yaw, pitch, 0f, 1);
        }
    }

    public record TargetDecision(long targetId, float yaw, float pitch,
                                 boolean retargeted, boolean onTarget) {}

    public record Aim(float yaw, float pitch) {}

    public static final long NO_TARGET = Long.MIN_VALUE;

    private static final float DEAD_ZONE_DEG = 2.5f;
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

    public TargetDecision tick(float curYaw, float curPitch, List<Candidate> candidates) {
        return tick(curYaw, curPitch, candidates, true);
    }

    public TargetDecision tick(float curYaw, float curPitch, List<Candidate> candidates,
                               boolean accrueStuck) {
        return tick(curYaw, curPitch, curYaw, curPitch, candidates, accrueStuck);
    }

    public TargetDecision tick(float selYaw, float selPitch, float lookYaw, float lookPitch,
                               List<Candidate> candidates, boolean accrueStuck) {
        tickExclusions();
        pruneStaleExclusions(candidates);

        Candidate target = find(candidates, targetId);
        boolean retargeted = false;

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

    public static float continuousYaw(float current, float target) {
        return current + wrapDegrees(target - current);
    }

    public static Aim glide(float curYaw, float curPitch, float targetYaw, float targetPitch,
                            float stepDeg) {
        float remYaw = wrapDegrees(targetYaw - curYaw);
        float remPitch = targetPitch - curPitch;
        float remaining = (float) Math.hypot(remYaw, remPitch);
        if (remaining <= 1e-4f || stepDeg >= remaining) {
            return new Aim(curYaw + remYaw, targetPitch);
        }
        float k = stepDeg / remaining;
        return new Aim(curYaw + remYaw * k, curPitch + remPitch * k);
    }

    public static float angularDistance(float yaw1, float pitch1, float yaw2, float pitch2) {
        float dYaw = wrapDegrees(yaw2 - yaw1);
        float dPitch = pitch2 - pitch1;
        return (float) Math.sqrt(dYaw * dYaw + dPitch * dPitch);
    }

    public static float stepAngle(float current, float target, float maxStep) {
        float diff = wrapDegrees(target - current);
        if (Math.abs(diff) <= maxStep) return current + diff;
        return current + Math.signum(diff) * maxStep;
    }
}
