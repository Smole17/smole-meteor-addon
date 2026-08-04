package ru.smole.addon.feature.superminer;

/**
 * Two corrections to the module's look-angle math, both rooted in the same fact:
 * near the vertical, yaw stops meaning anything.
 *
 * <p><b>Ill-conditioned bearings.</b> {@code SuperMiner.getYaw(Vec3d)} derives the
 * yaw of an aim point from {@code atan2(dz, dx)} over the <em>horizontal</em>
 * eye-to-point offset. For a block directly underfoot — the normal case in
 * dig-down and layer mining — that offset is a fraction of a block, so the bearing
 * it produces is numerical noise about the player's own position. A player at
 * (100.62, 200.44) aiming at (100.5, 63.95, 200.5) is told to face +63.4&deg;;
 * creeping a quarter of a block to (100.38, 200.56) — the width of a single walk
 * tick — flips the same aim point to -116.6&deg;. Nothing about the target moved,
 * yet the head is commanded through a 180&deg; swing at pitch 85, where the
 * crosshair does not visibly travel at all. That is the reported
 * "turns 270&deg; the wrong way, looks suspicious": a spin with no cause, taken at
 * full speed, in plain view of anyone watching. A near-vertical aim is fully
 * specified by its pitch, so the fix is to leave yaw exactly where it is and let
 * the pitch do the work.
 *
 * <p><b>Mis-scored turns.</b> The other half is the metric. The existing
 * {@link SweepAimController#angularDistance} treats a degree of yaw at pitch 85 as
 * worth a degree of yaw at pitch 0, but on screen it is worth only
 * {@code cos(85&deg;)} of it — about one eleventh. Every "is this a big turn?"
 * decision in the module reads that number: the dead zone, endpoint-reached, the
 * pass-speed choice, the snap threshold. Fed an uncorrected value they all agree
 * that a meaningless swing is a large turn and command it accordingly — fast,
 * because the metric said it was far. {@link #screenAngle} measures what the
 * viewer actually sees, so those decisions score a steep-pitch swing as the small
 * motion it is.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes, and deliberately
 * standalone: it duplicates the four-line degree wrap rather than depend on
 * {@code SweepAimController}, so nothing in the aim pipeline can create a cycle
 * through it.
 */
public final class AimConditioningPolicy {

    private AimConditioningPolicy() {}

    /**
     * The mean pitch is clamped to this magnitude before the cosine is taken, so
     * the yaw term is scaled by at least {@code cos(89.5&deg;) ~= 0.0087} instead
     * of collapsing to exactly zero at the poles. Without it a straight-down look
     * would report a 180&deg; yaw swing as a zero-degree screen motion, and every
     * "have we arrived?" test would pass while the head was still moving.
     */
    public static final double MAX_MEAN_PITCH = 89.5;

    /**
     * How far the vertical offset must outweigh the horizontal one before an aim
     * counts as vertical enough to throw its bearing away: {@code |dy| >= 2 * horiz},
     * i.e. a look steeper than about 63 degrees.
     *
     * <p>Sized off the two aim points that matter, and there is room either side of
     * both. The dig-down point — the top face of the block underfoot — sits ~1.67
     * below the eye and at most 0.71 out (the player in the far corner of its own
     * cell), a ratio of 2.4 at worst, so the descent keeps its exemption. The block
     * two levels up in the same column is aimed at through its BOTTOM FACE, 0.43
     * above the eye and ~0.3 out, a ratio of 1.4 — nowhere near vertical, and the
     * one this bound exists to exclude.
     */
    public static final double VERTICAL_DOMINANCE = 2.0;

    /**
     * Whether an aim is steep enough that its bearing carries no information — the
     * crosshair is going essentially straight up or down, so any yaw puts it on the
     * same cell and the pitch alone specifies the look.
     *
     * @param horizDist horizontal eye-to-aim-point distance
     * @param vertDist  signed vertical eye-to-aim-point offset
     */
    public static boolean nearVertical(double horizDist, double vertDist) {
        return Math.abs(vertDist) >= VERTICAL_DOMINANCE * horizDist;
    }

    /**
     * Whether the bearing to an aim point may be thrown away: the block is in the
     * player's own column <em>and</em> the look at it is near-vertical.
     *
     * <p><b>Both halves are load-bearing, and the second one was missing.</b> The
     * column test says the bearing can INVERT — only a point the player is able to
     * cross does that. It does not say the bearing is USELESS, and for a block in the
     * own column that is not underfoot it plainly is not: {@code findVisibleAimPoint}
     * offers a block two levels up its BOTTOM FACE CENTRE, which is 0.43 above the eye
     * and a few tenths out, a ~55 degree look whose bearing is exactly what lands the
     * crosshair on it.
     *
     * <p>Dropping it there parks the head. Observed 2026-08-04, {@code blk wl 20
     * {stripped_jungle_wood 20} <… @ +2,+3,+0>} at 0.0 BPS with {@code head 16 deg/s}
     * — the humaniser wobble alone, so the commanded aim was not moving at all. The
     * sweep locked onto an own-column block overhead, the yaw was handed back
     * unchanged, the aim point's real pitch was commanded on its own, and the
     * crosshair rose at whatever bearing the head happened to hold — onto the mine's
     * un-whitelisted jungle rim two blocks away. The break gate then held the attack
     * key up, {@code wallInFront} found no wanted block along that same frozen
     * heading so the creep stood down too, and with the body still the aim point
     * never changed: {@code SweepPassPolicy.reAim} takes the SMALLEST screen angle in
     * the pool, and the block the head is parked on is at zero, so it re-picked
     * itself every tick, for ever. Nothing in that loop can end it — the whole cycle
     * is visible in the log as 25 mining ticks, a wedge escape, 20 walking ticks that
     * move nothing, repeat.
     *
     * @param horizDist horizontal eye-to-aim-point distance
     * @param vertDist  signed vertical eye-to-aim-point offset
     * @see #degenerate(int, int, int, int)
     * @see #nearVertical(double, double)
     */
    public static boolean degenerate(int blockX, int blockZ, int feetX, int feetZ,
                                     double horizDist, double vertDist) {
        return degenerate(blockX, blockZ, feetX, feetZ) && nearVertical(horizDist, vertDist);
    }

    /**
     * The COLUMN half of the degeneracy question — true exactly when the block is in
     * the player's OWN column. Necessary but not sufficient on its own; callers want
     * {@link #degenerate(int, int, int, int, double, double)}, which adds the
     * near-vertical half.
     *
     * <p>This used to be a distance threshold ({@code horizDist < 0.8}), and that
     * cost a session. The question a threshold answers is "is the target close?",
     * which is not the question: what makes a bearing unusable is that it can
     * <em>invert</em>, and it can only invert if the player is able to cross the aim
     * point's horizontal position. A solid block's face keeps the body 0.3 out, so
     * the player is always on one side of a wall's aim point and its bearing is
     * stable however close it is. The one aim point the player can stand over is the
     * column it stands in — which is also the only place the reported 180&deg; flip
     * was ever observed. Same column is therefore not an approximation of the old
     * threshold: it is the precise characterisation, and it needs no tuning.
     *
     * <p>The failure the threshold caused (2026-08-03, {@code blk wl 20 <… @
     * -1,-1,+0>} at 0.0 BPS): creeping into a two-high wall, the block at feet level
     * is aimed at through its NEAR FACE, because the block above it occludes both
     * the raised top-face point and the block centre. That face point sits 0.35
     * blocks out horizontally — inside the old gate — so the yaw was frozen while
     * the point's true ~72&deg; pitch was commanded on its own. The head tipped down
     * at whatever bearing it happened to hold, the crosshair landed on the floor
     * ring instead of the wall, the whitelist gate released the attack key, and the
     * same gate suppressed the creep that would have moved the body — so the eye
     * never moved, the memoized aim point never refreshed, and the head stayed
     * parked looking at the ground. That is "постоянно переводит голову вниз".
     *
     * @param blockX target block X
     * @param blockZ target block Z
     * @param feetX  the player's feet block X
     * @param feetZ  the player's feet block Z
     */
    public static boolean degenerate(int blockX, int blockZ, int feetX, int feetZ) {
        return blockX == feetX && blockZ == feetZ;
    }

    /**
     * The yaw to COMMAND for an aim point: the raw bearing when it is well
     * conditioned, otherwise {@code currentYaw} unchanged — a near-vertical aim in
     * the player's own column needs pitch only, so the head does not turn at all. A
     * non-finite {@code rawYaw} also yields {@code currentYaw}.
     *
     * @param currentYaw the yaw the head is at now (and will keep, if degenerate)
     * @param rawYaw     the bearing {@code getYaw(aimPoint)} computed
     * @param degenerate whether the target block is in the player's own column
     *                   ({@link #degenerate})
     */
    public static float conditionYaw(float currentYaw, float rawYaw, boolean degenerate) {
        if (degenerate) return currentYaw;
        if (!Float.isFinite(rawYaw)) return currentYaw;
        return rawYaw;
    }

    /**
     * How far the crosshair actually travels on screen between two look angles,
     * in degrees: the yaw term scaled by the cosine of the mean pitch, combined
     * with the pitch term. Yaw is taken the short way round, so the &plusmn;180
     * seam costs what it looks like and not a full circle. The mean pitch is
     * clamped to {@link #MAX_MEAN_PITCH} so the scale never reaches exactly zero.
     *
     * <p>A pure pitch change is untouched by the scaling — pitch degrees are
     * screen degrees at any latitude.
     */
    public static float screenAngle(float yaw1, float pitch1, float yaw2, float pitch2) {
        double meanPitch = (pitch1 + pitch2) / 2.0;
        if (meanPitch > MAX_MEAN_PITCH) meanPitch = MAX_MEAN_PITCH;
        if (meanPitch < -MAX_MEAN_PITCH) meanPitch = -MAX_MEAN_PITCH;
        double scale = Math.cos(Math.toRadians(meanPitch));
        return (float) Math.hypot(wrapDegrees(yaw2 - yaw1) * scale, pitch2 - pitch1);
    }

    /**
     * Wraps a degree difference into {@code [-180, 180)}. Behaviourally identical
     * to {@code SweepAimController.wrapDegrees}, duplicated here to keep this
     * class dependency-free.
     */
    private static float wrapDegrees(float degrees) {
        float wrapped = degrees % 360f;
        if (wrapped >= 180f) wrapped -= 360f;
        if (wrapped < -180f) wrapped += 360f;
        return wrapped;
    }
}
