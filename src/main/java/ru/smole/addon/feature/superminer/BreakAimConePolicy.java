package ru.smole.addon.feature.superminer;

/**
 * How far off the crosshair the named break is allowed to reach.
 *
 * <p><b>The complaint this answers.</b> {@code packet-break} breaks the block the PASS
 * chose, not the block the crosshair rests on, and {@code multi-break} lets it do so in the
 * same tick vanilla takes one. That is what makes the aperture the strongest throughput term
 * there is ({@code corr = +0.63}) and it is also, reported from the seat, "копает блоки, на
 * которые даже не смотрит" — blocks coming off to the side of where the head is pointing.
 * Both statements are true, and only one of them is a bug.
 *
 * <p><b>Why a cone and not a rotation.</b> The obvious alternative is to turn the head onto
 * each named block. It was tried and removed: {@code Rotations.rotate} writes the yaw into
 * the movement packet at {@code SendMovementPacketsEvent.Pre} and restores it at
 * {@code Post}, but the tick's velocity was already computed in {@code aiStep} from the REAL
 * yaw — so the wire carried a heading the movement did not match and Grim's
 * {@code Simulation} accumulated (.0013 to .0077 over one window). Correcting the movement
 * to match would mean re-deriving the tick's velocity from the spoofed yaw, which is a
 * movement fix this module does not have. And even with one, snapping the head twenty times
 * a second is not what a human looks like; it is what an aim check is built to find.
 *
 * <p>So the head keeps gliding exactly as it does now, and the BREAK is what waits. Blocks
 * on the chain the head is sweeping sit a few degrees off the crosshair and still go
 * through; a block off to the side does not, and the throughput given up is measured rather
 * than guessed at ({@code cone} in the {@code pb} census).
 *
 * <p>Nothing here is an anticheat concern. {@code PositionBreakA} — the only position check
 * armed in a stock install — reads whether the eye is on the outer side of the named face's
 * plane and never the look vector, and {@code RotationBreak} and {@code FarBreak} both carry
 * {@code experimental = true}. This is about what the mine looks like to the person playing
 * it.
 *
 * <p>Pure so it can be unit-tested without Minecraft on the classpath.
 */
public final class BreakAimConePolicy {

    private BreakAimConePolicy() {}

    /** No bearing to measure — treated as outside every cone rather than as zero. */
    private static final double NO_BEARING_DEG = 180.0;

    /**
     * The angle between where the head points and where the block is, in degrees.
     *
     * <p>Neither vector need be normalised; the caller passes {@code Entity.getViewVector}
     * and a raw eye-to-aim-point delta and this does the arithmetic. A zero-length input
     * has no direction at all and answers {@value #NO_BEARING_DEG}, so a degenerate case
     * refuses instead of producing a NaN that compares false against every threshold.
     */
    public static double offAxisDeg(double viewX, double viewY, double viewZ,
                                    double dx, double dy, double dz) {
        double vLen = Math.sqrt(viewX * viewX + viewY * viewY + viewZ * viewZ);
        double dLen = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (vLen <= 0 || dLen <= 0) return NO_BEARING_DEG;

        double cos = (viewX * dx + viewY * dy + viewZ * dz) / (vLen * dLen);
        return Math.toDegrees(Math.acos(Math.clamp(cos, -1.0, 1.0)));
    }

    /**
     * Whether a block that far off the crosshair may be named.
     *
     * @param coneDeg the half-angle, in degrees; {@code <= 0} turns the gate off entirely
     *                and restores the behaviour that reaches anywhere in range
     */
    public static boolean withinCone(double offAxisDeg, double coneDeg) {
        if (coneDeg <= 0) return true;
        return offAxisDeg <= coneDeg;
    }
}
