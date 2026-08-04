package ru.smole.addon.feature.superminer;

/**
 * Front-drill gate for the Sweep miner: decides whether a candidate block is the
 * near, low, dead-ahead block that the wide farthest-by-angle sweep glides OVER
 * and leaves behind ("mined the far blocks, left the one right in front"). The
 * sweep connects wide-yaw / moderate-pitch endpoints with straight (yaw,pitch)
 * glide lines; a block directly ahead and below the eye has a steep aim pitch and
 * sits BELOW the hull those lines span, so no glide ever crosses it. Front-drill
 * preempts the sweep to clear it, then hands control back.
 *
 * <p><b>"Dead ahead" means ahead of the LIVE head, and the reference is part of
 * this class's contract for a reason.</b> The window used to be measured from
 * {@code sweepFaceYaw} — the forward heading frozen once per MINING episode from
 * the candidate centroid — while the head roams the whole {@code sweep-arc}
 * sector (45&deg; by default) around it. But the creep pushes the body along the
 * LIVE head yaw, and {@code frontObstacle()} / {@code wallInFront()} probe along
 * that same heading, so the block the body actually walks into is by construction
 * dead ahead of the LIVE head, not of the frozen face. Any time the head sat more
 * than the 18&deg; window off that face — most of the sector, and a MINING episode
 * runs for minutes without re-seeding it — front-drill was structurally blind to
 * the block in front. Field diagnostics showed exactly that: {@code front 0%} in
 * window after window, with a recurring {@code pin 1 <… @ +0,+0,+1>} on a WANTED
 * block, i.e. the body-pin watchdog having to rescue after 30 ticks what this
 * gate exists to catch in one.
 *
 * <p>Anchoring to the live head is also the tighter bound on sideways pull, which
 * is what the frozen face was reaching for: a block may now be at most
 * {@code yawWindowDeg} off where the head ALREADY points, where the frozen-face
 * form allowed a block 18&deg; the far side of a face the head sat 45&deg; from —
 * a 63&deg; yank, the very thing it was meant to prevent.
 *
 * <p>Two decisions, deliberately asymmetric:
 * <ul>
 *   <li>{@link #isEntry} — may this block be picked as a FRESH front-drill target?
 *       Requires it to be strictly BELOW the current aim (a block the head is
 *       reaching over), so front-drill only fires for a genuinely skipped block.</li>
 *   <li>{@link #holds} — should an already-latched target keep being held? Same
 *       geometry MINUS the strictly-below test: once the head has dipped onto the
 *       block it is no longer below the aim, but releasing it there would drop the
 *       block mid-break and let the head oscillate back to the far sweep (a bot
 *       tell + 0 BPS). So the latch holds until the block actually breaks (leaves
 *       the candidate list) or leaves the front window.</li>
 * </ul>
 *
 * <p>Pure and unit-testable: no Minecraft types. The caller supplies the raw
 * candidate and aim yaws (this class takes the difference the short way round —
 * the head is continuous and may sit outside {@code [-180,180)}), the block's Y,
 * the feet Y, pitches, and squared distances; the caller does the nearest-by-eye
 * tie-break across the entry candidates.
 */
public final class FrontDrillPolicy {

    private FrontDrillPolicy() {}

    /**
     * True when {@code candidatePitch} / geometry qualify this block as a fresh
     * front-drill pick: dead ahead of the LIVE aim heading, body level (feet or
     * head), inside the near band, AND strictly below the current aim.
     *
     * @param candidateYawDeg the candidate's aim yaw
     * @param aimYawDeg       the LIVE head yaw the body is being pushed along —
     *                        never the frozen sweep face (see the class doc)
     */
    public static boolean isEntry(float candidateYawDeg, float aimYawDeg, int blockY, int feetY,
                                  float candidatePitch, float serverPitch,
                                  double distSq, double nearBandSq,
                                  float yawWindowDeg, float minDropDeg) {
        if (!inFront(candidateYawDeg, aimYawDeg, blockY, feetY, distSq, nearBandSq, yawWindowDeg)) return false;
        return candidatePitch > serverPitch + minDropDeg; // strictly below the current aim
    }

    /**
     * True when a latched front-drill target should keep being held. Same as
     * {@link #isEntry} without the strictly-below test — the latch commits to one
     * block until it breaks.
     */
    public static boolean holds(float candidateYawDeg, float aimYawDeg, int blockY, int feetY,
                                double distSq, double nearBandSq, float yawWindowDeg) {
        return inFront(candidateYawDeg, aimYawDeg, blockY, feetY, distSq, nearBandSq, yawWindowDeg);
    }

    private static boolean inFront(float candidateYawDeg, float aimYawDeg, int blockY, int feetY,
                                   double distSq, double nearBandSq, float yawWindowDeg) {
        if (Math.abs(wrapDegrees(candidateYawDeg - aimYawDeg)) > yawWindowDeg) return false; // dead ahead only
        if (blockY != feetY && blockY != feetY + 1) return false;       // body level, no below-feet dig
        return distSq <= nearBandSq;                                    // immediate front only
    }

    /**
     * Wraps a degree difference into {@code [-180, 180)}. Behaviourally identical
     * to {@code SweepAimController.wrapDegrees}, duplicated here to keep this class
     * dependency-free — the same reason {@link AimConditioningPolicy} carries its
     * own copy.
     */
    private static float wrapDegrees(float degrees) {
        float wrapped = degrees % 360f;
        if (wrapped >= 180f) wrapped -= 360f;
        if (wrapped < -180f) wrapped += 360f;
        return wrapped;
    }
}
