package ru.smole.addon.feature.superminer;

import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Pure sweep-aim controller: leads the crosshair across a field of aim
 * candidates as one continuous mouse path. Each retarget schedules a
 * fixed-duration glide (MightyMiner-style cubic bezier with a random ease
 * function and arc direction) that lands exactly on the block; the crosshair
 * then rests there, jitter-free, until the block breaks and the next glide
 * flows on from the landing point. Cost-based target selection (angle from
 * current look + caller-supplied bias) and a break-time-aware stuck exclusion
 * are unchanged from the step-based predecessor. Deliberately free of
 * Minecraft classes so it is unit-testable.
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
    /** A glide that never lands (occluded aim point, absurd rotation speed)
     *  is abandoned eventually, independent of the dwell budget. */
    private static final int TRAVEL_CAP_TICKS = 100;
    /** Even a next-door block gets a few eased ticks — 1-tick glides between
     *  vein neighbours would read as the old robotic snapping. */
    private static final int MIN_GLIDE_TICKS = 3;
    /** Jitter is additionally scaled down once the remaining path is shorter
     *  than this, so it cannot fling the crosshair past a nearby block. */
    private static final float JITTER_FALLOFF_DEG = 15f;
    /** Hard per-tick output cap, as a multiple of maxStepDeg. The ease curves
     *  peak at 3x the average speed (ease-out-cubic's initial slope), so this
     *  never shapes a healthy glide — it only stops single-tick head snaps
     *  from anchor anomalies (stale anchor after a rotate toggle, a landing
     *  on a fast-drifting target). */
    private static final float TICK_SPEED_HEADROOM = 3f;

    /** MightyMiner's rotation eases (its random pick excludes ease-out-circ,
     *  whose infinite initial slope would read as a snap). */
    private enum Ease {
        OUT_SINE {
            float apply(float t) { return (float) Math.sin(t * Math.PI / 2.0); }
        },
        IN_OUT_SINE {
            float apply(float t) { return (float) (-(Math.cos(t * Math.PI) - 1.0) / 2.0); }
        },
        OUT_QUAD {
            float apply(float t) { return 1f - (1f - t) * (1f - t); }
        },
        OUT_CUBIC {
            float apply(float t) { return 1f - (1f - t) * (1f - t) * (1f - t); }
        };

        abstract float apply(float t);

        private static final Ease[] VALUES = values();
    }

    private final int failsafeTicks;
    private final int exclusionTtl;
    private final Random random;

    private long targetId = NO_TARGET;
    private int dwellTicks = 0;
    private int travelTicks = 0;
    private final Map<Long, Integer> excluded = new HashMap<>();

    // Current glide: an absolute path from the retarget point, re-anchored to
    // the target's live angles every tick. Absolute output means last tick's
    // jitter can never feed back into this tick's position.
    private float glideStartYaw;
    private float glideStartPitch;
    private float glideInitialDist;
    private int glideDuration;
    private int glideElapsed;
    private float prevDYaw;
    private float curveSign;
    private Ease ease = Ease.OUT_SINE;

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
        glideDuration = 0;
        glideElapsed = 0;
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
            if (target != null) startGlide(curYaw, curPitch, target, maxStepDeg);
        }

        if (target == null) return new Aim(curYaw, curPitch);

        // Rest: on (or nearly on) the block the crosshair tracks the live aim
        // point directly and jitter is dead, so break progress accumulates.
        if (angularDistance(curYaw, curPitch, target.yaw(), target.pitch()) <= DEAD_ZONE_DEG) {
            glideElapsed = glideDuration; // a grazed bezier is finished, not resumable
            return new Aim(stepAngle(curYaw, target.yaw(), maxStepDeg),
                stepAngle(curPitch, target.pitch(), maxStepDeg));
        }

        // A rested target that drifted back out of the dead zone (player
        // movement) gets a fresh eased re-glide — never a raw stepped chase.
        if (glideElapsed >= glideDuration) {
            startGlide(curYaw, curPitch, target, maxStepDeg);
        }

        // Glide: eased progress along a cubic bezier anchored at the retarget
        // point. The end delta tracks the target's live angles, so the landing
        // tick (t = 1) puts the crosshair exactly on the block; yaw continuity
        // is kept explicitly so a drift across ±180 bends the path instead of
        // flipping the wrapped delta into a full-circle snap.
        glideElapsed++;
        float t = (float) glideElapsed / glideDuration;
        float eased = ease.apply(t);
        float rawDYaw = wrapDegrees(target.yaw() - glideStartYaw);
        float dYaw = prevDYaw + wrapDegrees(rawDYaw - prevDYaw);
        prevDYaw = dYaw;
        float dPitch = target.pitch() - glideStartPitch;
        // MightyMiner's control points (c2 mirrors c1 around the endpoint):
        // the arc bends sideways proportionally to the horizontal swing,
        // direction chosen at random per glide.
        float c1Yaw = dYaw * 0.05f * curveSign;
        float c1Pitch = dYaw * 0.1f * curveSign;
        float yaw = glideStartYaw + bezier(eased, c1Yaw, dYaw);
        float pitch = glideStartPitch + bezier(eased, c1Pitch, dPitch);

        // Pattern jitter rides a bell: silent at takeoff (continuous with the
        // jitter-free rest it starts from), peaking mid-swing, gone at the
        // landing — and scaled down when little path remains so a jitter lobe
        // cannot graze the dead zone and finish the glide early.
        float remaining = (1f - eased) * glideInitialDist;
        float attenuation = (float) Math.sin(Math.PI * t)
            * Math.min(1f, Math.max(0f, remaining - DEAD_ZONE_DEG) / JITTER_FALLOFF_DEG);
        yaw += jitterYaw * attenuation;
        pitch += jitterPitch * attenuation;

        float cap = TICK_SPEED_HEADROOM * maxStepDeg;
        return new Aim(stepAngle(curYaw, yaw, cap), stepAngle(curPitch, pitch, cap));
    }

    private void startGlide(float curYaw, float curPitch, Candidate target, float maxStepDeg) {
        glideStartYaw = curYaw;
        glideStartPitch = curPitch;
        glideInitialDist = angularDistance(curYaw, curPitch, target.yaw(), target.pitch());
        // maxStepDeg keeps its degrees-per-tick meaning as the average speed.
        glideDuration = Math.max(MIN_GLIDE_TICKS,
            (int) Math.ceil(glideInitialDist / Math.max(0.001f, maxStepDeg)));
        glideElapsed = 0;
        prevDYaw = wrapDegrees(target.yaw() - curYaw);
        curveSign = random.nextBoolean() ? 1f : -1f;
        ease = Ease.VALUES[random.nextInt(Ease.VALUES.length)];
    }

    /** Cubic bezier from 0 to end; the far control point mirrors the near one
     *  (c2 = end - c1), which is what guarantees bezier(1) == end exactly. */
    private static float bezier(float t, float c1, float end) {
        float u = 1f - t;
        float c2 = end - c1;
        return 3f * u * u * t * c1 + 3f * u * t * t * c2 + t * t * t * end;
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
