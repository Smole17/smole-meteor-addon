package ru.smole.addon.feature.superminer.failsafe;

import ru.smole.addon.feature.superminer.SweepAimController;

/**
 * A short ring buffer of the look angles we recently held, used to tell a server
 * <em>echoing our own rotation back</em> apart from a server <em>turning our head</em>.
 *
 * <h2>Why this exists</h2>
 * The obvious test for a forced rotation — "the angle in the packet differs from my
 * angle by more than the threshold" — is wrong for a fast-turning bot, and both
 * reference macros get away with it only because they aim slowly. The server's copy
 * of our rotation is always stale by at least one round trip, and it is that stale
 * copy the server sends back in the ordinary cases:
 *
 * <ul>
 *   <li>an anti-cheat <b>setback</b>, which restores a tracked state several ticks old;</li>
 *   <li>a <b>resync</b> or a plugin teleport built from {@code player.getLocation()},
 *       whose yaw and pitch are whatever the server last received from us;</li>
 *   <li>any position-and-look packet at all, since every one of them carries a rotation.</li>
 * </ul>
 *
 * Sweep glides at 450-550 deg/s and the turn ceiling is 750, so one tick of lag is
 * already 22-37 degrees of head movement — three times the default 10 degree
 * threshold. Comparing against the live head therefore reports "the server turned my
 * head 30 degrees" every time the server so much as nudges us, and with a Pause
 * reaction that is a 30 second stop for a packet that changed nothing.
 *
 * <p>A rotation we <em>recently held</em> is one the server could be echoing. A
 * rotation we have never held in the window is one somebody chose.
 *
 * <h2>Why segments and not points</h2>
 * The history is sampled once per tick, which is the rate at which vanilla sends
 * movement packets, so the server has seen exactly these values — but it may have
 * seen one between two of our samples, and consecutive samples are up to 37 degrees
 * apart at full speed. Matching sample points alone would miss the middle of every
 * gap. {@link #held} therefore tests the query against the <em>path</em> through the
 * samples: the interval spanned by each consecutive pair, widened by the tolerance.
 *
 * <p>Pure; no Minecraft types, time passed in as {@code nowMs}.
 */
public final class RotationHistory {

    /** Samples kept. At 20 Hz this is a little over three seconds, comfortably more
     *  than any sane echo window, so the window is bounded by time and not by size. */
    public static final int CAPACITY = 64;

    private final float[] yaw = new float[CAPACITY];
    private final float[] pitch = new float[CAPACITY];
    private final long[] at = new long[CAPACITY];

    private int size;
    /** Next slot to write; the newest sample is at {@code head - 1}. */
    private int head;

    /** Record where the head is now. Call once per tick, and only while the angle is
     *  ours — a forced angle must never enter the history that judges it. */
    public void record(float yawDeg, float pitchDeg, long nowMs) {
        if (!Float.isFinite(yawDeg) || !Float.isFinite(pitchDeg)) return;
        yaw[head] = yawDeg;
        pitch[head] = pitchDeg;
        at[head] = nowMs;
        head = (head + 1) % CAPACITY;
        if (size < CAPACITY) size++;
    }

    /**
     * Whether the given angle lies on the path our head took over the last
     * {@code withinMs}, to within {@code toleranceDeg} on each axis.
     *
     * @param withinMs how far back to look; 0 or less disables the test entirely
     *                 (nothing is ever an echo), which is how the setting turns off
     * @return true when the server could be handing us back a rotation of our own
     */
    public boolean held(float yawDeg, float pitchDeg, long nowMs, long withinMs, float toleranceDeg) {
        if (withinMs <= 0L || size == 0) return false;
        if (!Float.isFinite(yawDeg) || !Float.isFinite(pitchDeg)) return false;

        long cutoff = nowMs - withinMs;
        for (int i = 0; i < size; i++) {
            int a = index(i);
            if (at[a] < cutoff) break;

            // Pair the sample with the one before it so the segment between them is
            // covered too, including the segment that straddles the cutoff.
            int b = i + 1 < size ? index(i + 1) : a;
            if (onSegment(yawDeg, pitchDeg, a, b, toleranceDeg)) return true;
        }
        return false;
    }

    /** Newest-first: {@code index(0)} is the last sample recorded. */
    private int index(int newestFirst) {
        return Math.floorMod(head - 1 - newestFirst, CAPACITY);
    }

    private boolean onSegment(float qYaw, float qPitch, int a, int b, float tol) {
        // Unwrap both the other endpoint and the query onto the same continuous line
        // as endpoint a. Consecutive ticks are always less than half a turn apart, so
        // the short way round is the way the head actually went.
        float aYaw = yaw[a];
        float bYaw = aYaw + SweepAimController.wrapDegrees(yaw[b] - aYaw);
        float q = aYaw + SweepAimController.wrapDegrees(qYaw - aYaw);

        if (q < Math.min(aYaw, bYaw) - tol || q > Math.max(aYaw, bYaw) + tol) return false;

        float loPitch = Math.min(pitch[a], pitch[b]);
        float hiPitch = Math.max(pitch[a], pitch[b]);
        return qPitch >= loPitch - tol && qPitch <= hiPitch + tol;
    }

    public int size() {
        return size;
    }

    public void reset() {
        size = 0;
        head = 0;
    }
}
