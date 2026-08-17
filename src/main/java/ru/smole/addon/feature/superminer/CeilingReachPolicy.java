package ru.smole.addon.feature.superminer;

/**
 * Whether an aim point belongs to the ceiling the player is standing under, and so
 * may be looked at however steeply {@code min-pitch} would otherwise allow.
 *
 * <p><b>Why an exemption exists at all.</b> {@code BlockScanner.pitchWithinLimits}
 * has always exempted digging straight down: the block underfoot needs a pitch of
 * ~88-90 degrees, which any sane {@code max-pitch} cuts off, so without
 * {@code ownColumnDig} the miner would wedge on the block it is standing on for
 * ever. Mining straight UP is the same geometry mirrored — a block two levels up is
 * aimed at through its bottom face, 0.43 above the eye and a few tenths out, a look
 * of 55 degrees or steeper — and it had no exemption at all. With the reporter's
 * {@code min-pitch = -25} nothing overhead within about two blocks could be aimed
 * at, so the ceiling was never worked even though the scan band reaches
 * {@code feet + 3} and {@code TargetSelector} ranks at-or-above-feet blocks above
 * the floor. That is «не ломает блоки прямо над ним».
 *
 * <p><b>Why this is safe to grant.</b> {@code min-pitch} and {@code max-pitch} are
 * mining-only limits: {@code HeadDriver} applies them while sweep-mining and uses
 * {@link AimSafety#PITCH_LIMIT} for the travel gaze, so relaxing one for a mining
 * target cannot leak into how the head looks while walking.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class CeilingReachPolicy {

    private CeilingReachPolicy() {}

    /**
     * How far out an aim point may sit and still count as ceiling overhead.
     *
     * <p>Sized off the columns a player actually stands under: its own, plus the ring
     * of eight neighbours. The aim point of an overhead block sits at that column's
     * horizontal CENTRE, and the player's 0.6-wide hitbox keeps its centre at least
     * 0.3 inside its own cell, so the farthest of those nine — a diagonal neighbour —
     * is at most {@code hypot(1.2, 1.2) = 1.70} away. Two blocks covers the 3x3 with
     * margin while excluding the 5x5, whose corners reach 3.11.
     *
     * <p>The bound is the whole difference between "the ceiling above me" and "any
     * wall I feel like craning at". Without it the exemption would swallow
     * {@code min-pitch} entirely for upward mining, which is not what was asked for:
     * the ceiling is meant to be an ORDINARY candidate, priced by the same turn
     * economy as everything else, not a new licence.
     */
    public static final double OVERHEAD_HORIZ_MAX = 2.0;

    /**
     * Whether the aim point is part of the ceiling overhead.
     *
     * <p>Note that "above the eye" rather than "above the feet" is what makes this
     * start at {@code feet + 2} on its own, with no height term to keep in sync: a
     * block at {@code feet + 1} beside the player has its aim points at or below eye
     * height (centre {@code feet + 1.5} against an eye at {@code feet + 1.62}), so it
     * is not overhead and does not need to be — the head reaches it comfortably
     * inside any {@code min-pitch}.
     *
     * @param horizDist horizontal eye-to-aim-point distance
     * @param vertDist  signed vertical eye-to-aim-point offset; positive is above
     */
    public static boolean overhead(double horizDist, double vertDist) {
        return vertDist > 0 && horizDist <= OVERHEAD_HORIZ_MAX;
    }
}
