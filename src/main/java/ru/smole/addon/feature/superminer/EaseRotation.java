package ru.smole.addon.feature.superminer;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Pure, time-driven eased rotation, ported from MightyMiner's RotationHandler
 * (getBezierAngle / bezier / getTime) and AngleUtil.getNeededChange. Drives one
 * or more queued eased "hops" from a start angle to an absolute (yaw,pitch),
 * sampled per render frame by monotonic milliseconds. No Minecraft types; time
 * is passed in as nowMs.
 */
public final class EaseRotation {

    public record Aim(float yaw, float pitch) {}

    /** One eased hop to an absolute (yaw,pitch) over durationMs, with a chosen
     *  easing curve and a signed Bezier bow magnitude (curveMult; 0 = straight). */
    public record Step(float targetYaw, float targetPitch, long durationMs,
                       Ease ease, float curveMult) {}

    private final Deque<Step> queue = new ArrayDeque<>();

    private boolean active = false;
    private float startYaw, startPitch;
    private float deltaYaw, deltaPitch;
    private float c1Yaw, c2Yaw, c1Pitch, c2Pitch;
    private long startMs, endMs;
    private Ease ease = Ease.EASE_OUT_QUAD;
    private float curYaw, curPitch;

    /** Append a hop. The first queued hop starts from the angle passed to
     *  {@link #start}; each later hop starts from the previous hop's target. */
    public void queue(Step step) {
        queue.addLast(step);
    }

    /** Begin the queued hops from (curYaw,curPitch) at nowMs. With nothing
     *  queued it just records the anchor and stays inactive (sample() holds it). */
    public void start(float curYawIn, float curPitchIn, long nowMs) {
        this.curYaw = curYawIn;
        this.curPitch = curPitchIn;
        if (queue.isEmpty()) {
            active = false;
            return;
        }
        beginStep(queue.pollFirst(), curYawIn, curPitchIn, nowMs);
    }

    private void beginStep(Step s, float fromYaw, float fromPitch, long beginMs) {
        startYaw = fromYaw;
        startPitch = fromPitch;
        deltaYaw = SweepAimController.wrapDegrees(s.targetYaw() - fromYaw);
        deltaPitch = s.targetPitch() - fromPitch;
        ease = s.ease();
        float m = s.curveMult();
        c1Yaw = deltaYaw * 0.05f * m;
        c2Yaw = deltaYaw - deltaYaw * 0.05f * m;
        c1Pitch = deltaPitch * 0.10f * m;   // fixed: MightyMiner uses deltaYaw here
        c2Pitch = deltaPitch - deltaPitch * 0.10f * m;
        startMs = beginMs;
        endMs = beginMs + Math.max(1L, s.durationMs());
        active = true;
    }

    /** Advance to nowMs and return the current absolute angle. When a step's
     *  window elapses, roll to the next queued step (anchored at this step's
     *  target and endMs). When none remain, hold the final target and
     *  {@link #active} becomes false. */
    public Aim sample(long nowMs) {
        if (!active) {
            return new Aim(curYaw, curPitch);
        }
        while (nowMs >= endMs) {
            curYaw = startYaw + deltaYaw;
            curPitch = startPitch + deltaPitch;
            if (queue.isEmpty()) {
                active = false;
                return new Aim(curYaw, curPitch);
            }
            beginStep(queue.pollFirst(), curYaw, curPitch, endMs);
        }
        float total = endMs - startMs;
        float t = total <= 0f ? 1f : (nowMs - startMs) / total;
        if (t < 0f) t = 0f;
        float p = ease.invoke(t);
        curYaw = startYaw + bezier(p, c1Yaw, c2Yaw, deltaYaw);
        curPitch = startPitch + bezier(p, c1Pitch, c2Pitch, deltaPitch);
        return new Aim(curYaw, curPitch);
    }

    public boolean active() {
        return active;
    }

    public void clear() {
        queue.clear();
        active = false;
    }

    /** Cubic Bezier with P0 fixed at 0 (that term drops): maps t in [0,1] to the
     *  fraction of the total delta covered; bezier(1,...) == end exactly. */
    public static float bezier(float t, float c1, float c2, float end) {
        float u = 1f - t;
        return 3f * u * u * t * c1 + 3f * u * t * t * c2 + t * t * t * end;
    }

    /** Euclidean (yaw,pitch) angular distance in degrees. */
    public static double pythagoras(float dYaw, float dPitch) {
        return Math.sqrt((double) dYaw * dYaw + (double) dPitch * dPitch);
    }

    /** Port of MightyMiner getTime: scale a base duration by the angular
     *  distance so small turns finish quicker and large ones take longer. */
    public static long scaleDurationByDistance(double pythDeg, long baseMs) {
        if (baseMs <= 0) return 1L;
        if (pythDeg < 25) return (long) (baseMs * 0.65);
        if (pythDeg < 45) return (long) (baseMs * 0.77);
        if (pythDeg < 80) return (long) (baseMs * 0.90);
        if (pythDeg > 100) return (long) (baseMs * 1.10);
        return baseMs;
    }

    /** Floor the distance-scaled duration so the average angular speed never
     *  exceeds maxDegPerSec. maxDegPerSec &lt;= 0 disables the cap (returns
     *  scaledMs unchanged). Pure; no Minecraft types. */
    public static long capDuration(long scaledMs, double pythDeg, double maxDegPerSec) {
        if (maxDegPerSec <= 0) return scaledMs;
        long floor = (long) Math.ceil(pythDeg / maxDegPerSec * 1000.0);
        return Math.max(scaledMs, Math.max(1L, floor));
    }

    /**
     * Build one rest-starting eased hop from (fromYaw,fromPitch) to
     * (toYaw,toPitch). The duration is {@code baseMs} scaled by the turn
     * distance and then floored by the angular-speed cap. The ease is always
     * {@link Ease#EASE_IN_OUT_SINE} so the head accelerates from rest instead of
     * commanding peak angular velocity on the very first frame — the latter is a
     * velocity discontinuity (the head is parked on the previous block) and reads
     * as a robotic "snap straight to the target". {@code curveMult} is the signed
     * Bezier bow, passed straight through (bow does not reintroduce the opening
     * jerk: a rest-start ease has zero velocity at t=0 regardless of the bow).
     */
    public static Step buildHop(float fromYaw, float fromPitch, float toYaw, float toPitch,
                                long baseMs, double capDegPerSec, float curveMult) {
        float dYaw = SweepAimController.wrapDegrees(toYaw - fromYaw);
        float dPitch = toPitch - fromPitch;
        double angle = pythagoras(dYaw, dPitch);
        long dur = capDuration(scaleDurationByDistance(angle, baseMs), angle, capDegPerSec);
        return new Step(toYaw, toPitch, dur, Ease.EASE_IN_OUT_SINE, curveMult);
    }

    /**
     * Build a fast "snap-through" micro-hop for a small block-to-block re-aim.
     * Unlike {@link #buildHop} the duration is a fixed {@code snapMs} and is
     * <em>not</em> floored by an angular-speed cap: the whole point is to cross
     * the tiny gap to an adjacent (or straight-down) block within ~one tick so
     * the break gate does not stall — capping it to {@code max-turn-speed} would
     * stretch the hop back out and defeat the fix. Still a rest-starting
     * {@link Ease#EASE_IN_OUT_SINE} (no opening jerk) and straight (no bow),
     * which is exactly how a human flicks between neighbouring blocks in a vein.
     * The caller gates which turns are "small" (see RotationSnapPolicy), so this
     * only ever runs for sub-threshold angles.
     */
    public static Step buildSnap(float toYaw, float toPitch, long snapMs) {
        return new Step(toYaw, toPitch, Math.max(1L, snapMs), Ease.EASE_IN_OUT_SINE, 0f);
    }
}
