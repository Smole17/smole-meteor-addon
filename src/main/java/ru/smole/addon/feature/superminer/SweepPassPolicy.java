package ru.smole.addon.feature.superminer;

import java.util.List;

public final class SweepPassPolicy {

    private SweepPassPolicy() {}

    public record Pass(long id, int direction) {}

    public static final float CORRIDOR_DEG = 8f;

    public static final float REAIM_COST_DEG = 15f;

    public static final float DIRECTION_BONUS = 1.25f;

    public static final float PREFERRED_WEIGHT = 2f;

    public static final float TURN_COST_SCALE = 50f;

    public static final float MIN_TURN_VALUE = 0.038f;

    public static float turnWorth(float harvest, float turnDeg) {
        return harvest / (turnDeg * turnDeg / TURN_COST_SCALE + REAIM_COST_DEG);
    }

    private static final float VALUE_EPS = 2e-3f;

    @FunctionalInterface
    public interface Weigher {
        float weigh(long id);
    }

    public static final Weigher UNIFORM = id -> 1f;

    public static Pass pick(List<SweepAimController.Candidate> pool,
                            float headYaw, float headPitch,
                            int direction, float maxStrokeDeg) {
        return pick(pool, headYaw, headPitch, direction, maxStrokeDeg, UNIFORM);
    }

    public static Pass pick(List<SweepAimController.Candidate> pool,
                            float headYaw, float headPitch,
                            int direction, float maxStrokeDeg,
                            Weigher weigher) {
        return pick(pool, headYaw, headPitch, direction, maxStrokeDeg, weigher, 0f);
    }

    public static Pass pick(List<SweepAimController.Candidate> pool,
                            float headYaw, float headPitch,
                            int direction, float maxStrokeDeg,
                            Weigher weigher, float minValue) {
        return pick(pool, headYaw, headPitch, direction, maxStrokeDeg, weigher, minValue, 0f);
    }

    public static Pass pick(List<SweepAimController.Candidate> pool,
                            float headYaw, float headPitch,
                            int direction, float maxStrokeDeg,
                            Weigher weigher, float minValue, float latchDegPerTick) {
        int dir = direction < 0 ? -1 : 1;

        SweepAimController.Candidate best = null;
        float bestValue = -1f;
        float bestHarvest = -1f;
        float bestTurn = -1f;
        for (SweepAimController.Candidate c : pool) {
            float off = SweepAimController.wrapDegrees(c.yaw() - headYaw);
            float turn = AimConditioningPolicy.screenAngle(headYaw, headPitch, c.yaw(), c.pitch());
            if (turn > maxStrokeDeg) continue;

            float h = harvest(pool, headYaw, headPitch, c, weigher);
            float latch = LatchCostPolicy.extraDeg(c.breakTicks(), latchDegPerTick);
            float value = h / (turn + REAIM_COST_DEG + latch);
            if (off * dir > 0f) value *= DIRECTION_BONUS;
            float eps = VALUE_EPS * Math.max(value, bestValue);
            boolean better = value > bestValue + eps
                || (Math.abs(value - bestValue) <= eps
                    && (h > bestHarvest || (h == bestHarvest && turn > bestTurn)));
            if (better) {
                bestValue = value;
                bestHarvest = h;
                bestTurn = turn;
                best = c;
            }
        }

        if (best == null) return reAim(pool, headYaw, headPitch, dir, minValue, latchDegPerTick);

        if (minValue > 0f
                && turnWorth(crossed(pool, headYaw, headPitch, best), bestTurn) < minValue) {
            return latchDegPerTick > 0f
                ? pick(pool, headYaw, headPitch, direction, maxStrokeDeg, weigher, minValue, 0f)
                : null;
        }

        float off = SweepAimController.wrapDegrees(best.yaw() - headYaw);
        return new Pass(best.id(), off == 0f ? dir : (off < 0f ? -1 : 1));
    }

    public static Pass reAim(List<SweepAimController.Candidate> pool,
                             float headYaw, float headPitch, int direction) {
        return reAim(pool, headYaw, headPitch, direction, 0f);
    }

    public static Pass reAim(List<SweepAimController.Candidate> pool,
                             float headYaw, float headPitch, int direction, float minValue) {
        return reAim(pool, headYaw, headPitch, direction, minValue, 0f);
    }

    public static Pass reAim(List<SweepAimController.Candidate> pool,
                             float headYaw, float headPitch, int direction, float minValue,
                             float latchDegPerTick) {
        int dir = direction < 0 ? -1 : 1;
        SweepAimController.Candidate best = null;
        float bestCost = Float.MAX_VALUE;
        float bestAng = Float.MAX_VALUE;
        for (SweepAimController.Candidate c : pool) {
            float ang = AimConditioningPolicy.screenAngle(headYaw, headPitch, c.yaw(), c.pitch());
            float cost = ang + LatchCostPolicy.extraDeg(c.breakTicks(), latchDegPerTick);
            if (cost < bestCost) { bestCost = cost; bestAng = ang; best = c; }
        }
        if (best == null) return null;
        if (minValue > 0f
                && turnWorth(crossed(pool, headYaw, headPitch, best), bestAng) < minValue) {
            return latchDegPerTick > 0f
                ? reAim(pool, headYaw, headPitch, direction, minValue, 0f)
                : null;
        }
        float off = SweepAimController.wrapDegrees(best.yaw() - headYaw);
        return new Pass(best.id(), off == 0f ? dir : (off < 0f ? -1 : 1));
    }

    public static float harvest(List<SweepAimController.Candidate> pool,
                                float headYaw, float headPitch,
                                SweepAimController.Candidate end) {
        return harvest(pool, headYaw, headPitch, end, UNIFORM);
    }

    public static float harvest(List<SweepAimController.Candidate> pool,
                                float headYaw, float headPitch,
                                SweepAimController.Candidate end,
                                Weigher weigher) {
        return corridor(pool, headYaw, headPitch, end, weigher, true);
    }

    public static float crossed(List<SweepAimController.Candidate> pool,
                                float headYaw, float headPitch,
                                SweepAimController.Candidate end) {
        return corridor(pool, headYaw, headPitch, end, UNIFORM, false);
    }

    private static float corridor(List<SweepAimController.Candidate> pool,
                                  float headYaw, float headPitch,
                                  SweepAimController.Candidate end,
                                  Weigher weigher, boolean breakableOnly) {
        float endWeight = weigher.weigh(end.id());
        float scale = yawScale(headPitch, end.pitch());
        float ex = SweepAimController.wrapDegrees(end.yaw() - headYaw) * scale;
        float ey = end.pitch() - headPitch;
        float lenSq = ex * ex + ey * ey;
        if (lenSq <= 1e-6f) return endWeight;

        float n = endWeight;
        for (SweepAimController.Candidate c : pool) {
            if (c.id() == end.id()) continue;
            if (breakableOnly && !AimCommitPolicy.crossable(c.breakTicks())) continue;
            float cx = SweepAimController.wrapDegrees(c.yaw() - headYaw) * scale;
            float cy = c.pitch() - headPitch;
            float t = (cx * ex + cy * ey) / lenSq;
            if (t <= 0f || t > 1f) continue;
            float px = cx - t * ex;
            float py = cy - t * ey;
            if (px * px + py * py <= CORRIDOR_DEG * CORRIDOR_DEG) {
                n += weigher.weigh(c.id());
            }
        }
        return n;
    }

    private static float yawScale(float pitch1, float pitch2) {
        float mean = (pitch1 + pitch2) / 2f;
        if (mean > 89.5f) mean = 89.5f;
        if (mean < -89.5f) mean = -89.5f;
        return (float) Math.cos(Math.toRadians(mean));
    }
}
