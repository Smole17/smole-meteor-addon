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
 * <p>Pure and unit-testable: no Minecraft types. The caller supplies the yaw
 * offset from the frozen forward heading (already wrap-normalized), the block's Y,
 * the feet Y, pitches, and squared distances; the caller does the nearest-by-eye
 * tie-break across the entry candidates.
 */
public final class FrontDrillPolicy {

    private FrontDrillPolicy() {}

    /**
     * True when {@code candidatePitch} / geometry qualify this block as a fresh
     * front-drill pick: dead ahead of the frozen face, body level (feet or head),
     * inside the near band, AND strictly below the current aim.
     */
    public static boolean isEntry(double yawOffsetFromFaceDeg, int blockY, int feetY,
                                  float candidatePitch, float serverPitch,
                                  double distSq, double nearBandSq,
                                  float yawWindowDeg, float minDropDeg) {
        if (!inFront(yawOffsetFromFaceDeg, blockY, feetY, distSq, nearBandSq, yawWindowDeg)) return false;
        return candidatePitch > serverPitch + minDropDeg; // strictly below the current aim
    }

    /**
     * True when a latched front-drill target should keep being held. Same as
     * {@link #isEntry} without the strictly-below test — the latch commits to one
     * block until it breaks.
     */
    public static boolean holds(double yawOffsetFromFaceDeg, int blockY, int feetY,
                                double distSq, double nearBandSq, float yawWindowDeg) {
        return inFront(yawOffsetFromFaceDeg, blockY, feetY, distSq, nearBandSq, yawWindowDeg);
    }

    private static boolean inFront(double yawOffsetFromFaceDeg, int blockY, int feetY,
                                   double distSq, double nearBandSq, float yawWindowDeg) {
        if (Math.abs(yawOffsetFromFaceDeg) > yawWindowDeg) return false; // dead ahead only
        if (blockY != feetY && blockY != feetY + 1) return false;       // body level, no below-feet dig
        return distSq <= nearBandSq;                                    // immediate front only
    }
}
