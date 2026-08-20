package ru.smole.addon.feature.superminer;

/**
 * Where the sweep's working sector points, and how far it may move at a time.
 *
 * <p>The sector is a forward heading plus {@code sweep-arc} either side, and freezing that
 * heading is what stops the head spinning: "farthest from the LIVE head", over a mass that
 * rings the player once the creep has buried the body in it, is always the block ~180
 * degrees behind, and re-picking chains those into full turns. So the heading is seeded
 * once per MINING episode from the candidate centroid and held.
 *
 * <p><b>Held for the whole episode is too long.</b> The head sweeps to one edge of the
 * sector, finds nothing further that way — the mass beyond is outside the cone, not absent
 * — reverses, sweeps to the other edge, and reverses again, lawnmowering inside a fixed
 * cone over ground it has already cleared while the face it should be eating sits just
 * past the edge. That is the reported "ходит туда-сюда по сектору", and nothing downstream
 * can see it: the direction commitment and the pass metric both only ever range over the
 * pool the cone already admits, so from inside there is no evidence anything is wrong.
 *
 * <p>So the heading drifts, on two conditions that keep the original guarantee intact.
 * Only at the END OF A PASS — the one moment the sweep is between strokes anyway, so the
 * cone never moves under a glide in flight. And never by more than a cap in one go, which
 * is what separates following the work from whipping onto whatever is behind: with the cap
 * at zero this is exactly the behaviour that shipped.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class SweepFacePolicy {

    private SweepFacePolicy() {}

    /**
     * Below this resultant length the candidate bearings have cancelled out and their
     * mean is not an answer. Mass dead ahead and dead behind is the case, and it does not
     * reach zero exactly — {@code sin(PI)} is 1.2e-16, not 0 — so the test has to be on
     * magnitude rather than on equality.
     */
    private static final double DEGENERATE = 1e-6;

    /**
     * The circular mean of the candidate bearings — where the mass is, as one heading.
     *
     * <p>Circular, not arithmetic: 170 and -170 average to 0 the naive way, which points
     * dead away from blocks that are in fact all behind the player.
     *
     * @param fallback returned when the pool is empty or its bearings cancel out
     */
    public static float centroidYaw(float[] yaws, float fallback) {
        double sx = 0, sz = 0;
        for (float yaw : yaws) {
            double r = Math.toRadians(yaw);
            sx += Math.sin(r);
            sz += Math.cos(r);
        }
        if (sx * sx + sz * sz < DEGENERATE) return fallback;
        return (float) Math.toDegrees(Math.atan2(sx, sz));
    }

    /**
     * The heading to sweep the next pass around: the current one, moved toward the mass by
     * at most {@code maxShiftDeg}.
     *
     * <p>The shift is a WRAPPED DELTA added to the current heading, never an assignment.
     * Yaw is unreduced everywhere in this package — the drivers accumulate it, which is
     * the invariant {@code AimModulo360Test} exists to hold — so a heading handed back on
     * the wrapped branch would show up downstream as a ~720 degree command.
     */
    public static float drift(float currentFaceYaw, float centroidYaw, float maxShiftDeg) {
        float cap = Math.abs(maxShiftDeg);
        float delta = SweepAimController.wrapDegrees(centroidYaw - currentFaceYaw);
        if (delta > cap) delta = cap;
        else if (delta < -cap) delta = -cap;
        return currentFaceYaw + delta;
    }
}
