package ru.smole.addon.feature.superminer.failsafe;

import ru.smole.addon.feature.superminer.SweepAimController;

/**
 * Detects a rotation the server imposed on us, and — crucially — distinguishes one
 * that <em>stuck</em> from one that did not.
 *
 * <p>The naive check ("a look packet moved my head a lot, react") is a bait
 * detector. Servers legitimately rotate players (warp pads, region entry, a
 * resync), and a staff member testing a suspected macro will rotate a player and
 * rotate them straight back specifically to see whether anything reacts. Both
 * reference macros therefore do the same two-phase thing, and FarmHelper logs the
 * reverted case verbatim as "DO NOT REACT TO THIS OR YOU WILL GET BANNED":
 *
 * <ol>
 *   <li>On the packet, snapshot where the head was <em>before</em> the server
 *       touched it and arm a confirmation window.</li>
 *   <li>When the window elapses, compare the head against that snapshot. Still
 *       displaced ⇒ {@link Verdict#PERSISTED}. Back where it started ⇒
 *       {@link Verdict#REVERTED}, and nothing happens.</li>
 * </ol>
 *
 * <p>The snapshot must be the angle <em>we</em> last applied, not the player's live
 * rotation read at confirmation time: the packet is applied to the player on the
 * main thread before the next tick, so by then the live rotation already <em>is</em>
 * the forced one and the comparison would always read zero. The caller supplies it.
 *
 * <p>For the verdict to mean anything the caller must also stop driving the head for
 * the duration of the window. Otherwise the rotation tracker simply pulls the head
 * back to the commanded aim and every intervention reads as REVERTED — and fighting
 * a server rotation is itself what Grim's {@code BadPacketsB} looks for.
 *
 * <p>Pure; no Minecraft types, time passed in as {@code nowMs}.
 */
public final class RotationProbe {

    public enum Verdict {
        /** Nothing armed. */
        NONE,
        /** Armed, still inside the confirmation window. */
        PENDING,
        /** The displacement outlived the window — a real intervention. */
        PERSISTED,
        /** The head came back on its own — a resync, or a deliberate bait. */
        REVERTED
    }

    private boolean armed;
    private long dueMs;
    private float snapYaw;
    private float snapPitch;

    /**
     * Feed a server-imposed rotation.
     *
     * @param forcedYaw   the absolute yaw the server asked for (the caller resolves
     *                    relative-rotation flags first)
     * @param forcedPitch likewise for pitch
     * @param ownYaw      the yaw <em>we</em> last applied — the "before" snapshot
     * @param ownPitch    likewise for pitch
     * @return true when the packet was suspicious enough to arm the window
     */
    public boolean onServerRotation(float forcedYaw, float forcedPitch,
                                    float ownYaw, float ownPitch,
                                    long nowMs, float thresholdDeg, long confirmMs) {
        if (!suspicious(forcedYaw, forcedPitch, ownYaw, ownPitch, thresholdDeg)) return false;

        if (!armed) {                 // keep the ORIGINAL "before" across a burst
            snapYaw = ownYaw;
            snapPitch = ownPitch;
        }
        armed = true;
        dueMs = nowMs + Math.max(0L, confirmMs);
        return true;
    }

    /** Verdict for this instant, given where the head actually is now. A terminal
     *  verdict disarms, so it is delivered exactly once. */
    public Verdict poll(long nowMs, float curYaw, float curPitch, float thresholdDeg) {
        if (!armed) return Verdict.NONE;
        if (nowMs < dueMs) return Verdict.PENDING;
        armed = false;
        return deviates(snapYaw, snapPitch, curYaw, curPitch, thresholdDeg)
            ? Verdict.PERSISTED : Verdict.REVERTED;
    }

    public boolean armed() {
        return armed;
    }

    public void reset() {
        armed = false;
    }

    /**
     * Whether a server-imposed look is worth paying attention to at all — the same
     * predicate {@link #onServerRotation} gates on, exposed so a caller can react to
     * the rotation (by letting go of the camera) without necessarily arming the
     * failsafe for it.
     */
    public static boolean suspicious(float forcedYaw, float forcedPitch,
                                     float ownYaw, float ownPitch, float thresholdDeg) {
        if (!Float.isFinite(forcedYaw) || !Float.isFinite(forcedPitch)) return false;
        // The benign whole-turn artefact: some servers echo a yaw exactly 360 away
        // with the pitch untouched. Both reference macros special-case it by name.
        if (Math.abs(forcedYaw - ownYaw) == 360f && forcedPitch == ownPitch) return false;
        return deviates(forcedYaw, forcedPitch, ownYaw, ownPitch, thresholdDeg);
    }

    /**
     * Whether two look angles differ by at least {@code thresholdDeg} on either
     * axis, yaw taken the short way round.
     *
     * <p>Both reference implementations write {@code abs(a - b) % 360} here, which
     * is wrong across the seam — 179 and -179 are two degrees apart and it reports
     * 358 — and wrong again for an accumulated yaw, which vanilla never reduces. A
     * miner whose head has wound past a full turn would otherwise trip its own
     * failsafe on the next server correction.
     */
    static boolean deviates(float yaw1, float pitch1, float yaw2, float pitch2, float thresholdDeg) {
        return Math.abs(SweepAimController.wrapDegrees(yaw1 - yaw2)) >= thresholdDeg
            || Math.abs(pitch1 - pitch2) >= thresholdDeg;
    }
}
