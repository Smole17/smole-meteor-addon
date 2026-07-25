package ru.smole.addon.feature.superminer;

/**
 * The single choke point every applied head rotation passes through, so that no
 * source can move the head discontinuously.
 *
 * <p>Each rotation driver hands the frame a POSITION. That is where the jerks
 * come from, and there are two distinct kinds:
 *
 * <ul>
 *   <li><b>Position steps.</b> A driver hand-off (mining ease to walk follow),
 *       a {@link RotationController} REST tracker snapping onto its target, the
 *       Sweep wobble/jitter switching on at a state edge — each moves the
 *       commanded position by degrees in a single frame, i.e. the head
 *       teleports.</li>
 *   <li><b>Velocity steps.</b> The Sweep glide runs at a constant speed with no
 *       ramp, so it starts, stops and reverses instantly: at the sweep endpoint
 *       the commanded velocity swings from +sweep-speed to -sweep-speed in one
 *       frame. The position is continuous, but infinite acceleration still reads
 *       as a yank — and no hand on a mouse can do it.</li>
 * </ul>
 *
 * <p>Both disappear if the head TRACKS the command instead of being assigned it.
 * This is a critically damped second-order tracker with velocity feed-forward:
 *
 * <pre>  a = w^2 (cmd - head) + 2w (vCmd - v)  </pre>
 *
 * <p>The error then obeys {@code e'' + 2w e' + w^2 e = 0} — critically damped,
 * so it decays without ringing — and because the output's velocity {@code v} is
 * state rather than something recomputed per frame, it is continuous by
 * construction: acceleration is finite, hence there is no jerk, ever. The
 * feed-forward term is what makes the smoothing free: against a command moving
 * at a constant speed (the Sweep glide) the steady-state lag is ZERO, so the
 * head sits exactly on the glide and throughput is untouched. Only the
 * transients — the starts, stops, reversals and teleports — get rounded off.
 *
 * <p>{@code tauSec} is the one knob: the time constant of that rounding.
 * Ceilings on speed and acceleration bound what a wildly teleporting command can
 * ask for.
 *
 * <p>The result is built as {@code liveHead + step}, never as an absolute
 * assignment. Two consequences: the raw yaw delta on the wire is bounded by
 * {@code maxSpeed * dt} (which is also what keeps Grim's AimModulo360 quiet —
 * see {@link SweepAimController#continuousYaw}), and a rotation applied
 * underneath us (a server look-at, another module) is absorbed and corrected
 * smoothly instead of being snapped back on the next frame.
 *
 * <p>Pure; no Minecraft types, time passed in as {@code dtSec}.
 */
public final class RotationSlew {

    /** An absolute look angle. Yaw is continuous (never reduced mod 360). */
    public record Aim(float yaw, float pitch) {}

    /** Seconds the head takes to go from a standstill to the speed ceiling; the
     *  acceleration ceiling is {@code maxSpeed} divided by this. Sized off
     *  measured human flicks — a ~60 degree flick peaks near 600 deg/s inside
     *  ~75 ms, so ~15000 deg/s^2 — because this is the term that decides how a
     *  TELEPORTING command reads. Without it, a command that jumps 60 degrees in
     *  one frame is served by the damped law asking for tens of thousands of
     *  deg/s^2, i.e. top speed within a single frame: still a snap, just a
     *  position-continuous one. */
    private static final float ACCEL_RAMP_SECONDS = 0.06f;

    /** Longest gap still treated as elapsed motion rather than a stall. Sized just
     *  under a 10 fps frame, so no real frame rate is affected; see
     *  {@link #advance} for why the ceiling exists at all. */
    public static final float MAX_FRAME_SEC = 0.1f;

    /** Ceiling on the sub-steps one frame is integrated in — see {@link #advance}.
     *  Only ever reached by a smoothing setting far finer than a frame. */
    private static final int MAX_SUBSTEPS = 8;

    private boolean primed;
    private float cmdYaw, cmdPitch;  // previous command, for the feed-forward
    private float velYaw, velPitch;  // the head's angular velocity, deg/s

    /** The acceleration ceiling implied by a speed ceiling. */
    public static float maxAccel(float maxSpeed) {
        return maxSpeed / ACCEL_RAMP_SECONDS;
    }

    /** Forget the command history and the carried velocity. Call whenever the
     *  module stops driving the head, so resuming re-anchors on the live look
     *  and eases from a standstill instead of flinging it with a stale
     *  frame-gap velocity. */
    public void reset() {
        primed = false;
        velYaw = 0f;
        velPitch = 0f;
    }

    /** The head's current angular speed in deg/s (diagnostics). */
    public float speed() {
        return (float) Math.hypot(velYaw, velPitch);
    }

    /**
     * Advance one frame.
     *
     * @param curYaw    the live head yaw — where the crosshair ACTUALLY is
     * @param curPitch  the live head pitch
     * @param wantYaw   the commanded yaw for this frame (driver + wobble + jitter)
     * @param wantPitch the commanded pitch for this frame
     * @param dtSec     seconds since the previous frame; {@code <= 0} holds
     * @param tauSec    smoothing time constant; {@code <= 0} disables (pass-through)
     * @param maxSpeed  angular speed ceiling in deg/s
     * @return the rotation to apply this frame
     */
    public Aim advance(float curYaw, float curPitch,
                       float wantYaw, float wantPitch,
                       float dtSec, float tauSec, float maxSpeed) {
        if (tauSec <= 0f) {                  // smoothing off: the old direct assignment
            cmdYaw = wantYaw;
            cmdPitch = wantPitch;
            velYaw = 0f;
            velPitch = 0f;
            primed = true;
            return new Aim(wantYaw, wantPitch);
        }
        if (!primed || dtSec <= 0f) {        // first frame / no elapsed time: just anchor
            cmdYaw = wantYaw;
            cmdPitch = wantPitch;
            if (!primed) {
                velYaw = 0f;
                velPitch = 0f;
                primed = true;
            }
            return new Aim(curYaw, curPitch);
        }

        // A gap far larger than a frame is a STALL — alt-tab, a GC pause, a chunk
        // hitch, a resource reload — not elapsed motion. The caller cannot tell the
        // difference: lastRotFrameMs is only forgotten when the module stops driving,
        // so a stall mid-drive hands this method the whole wall-clock gap. Integrating
        // it saturates the velocity at the ceiling and emits `maxSpeed * gap` degrees
        // in ONE packet — 1800 degrees after two seconds at the 900 deg/s floor. That
        // is both a visible whip and precisely the raw single-tick delta Grim's
        // AimModulo360 keys on. So: drop the carried velocity (it describes an instant
        // that is long past) and advance by at most one clamped frame. The remaining
        // error is walked off over the following frames under the normal law, which is
        // exactly what the tracker is for.
        if (dtSec > MAX_FRAME_SEC) {
            velYaw = 0f;
            velPitch = 0f;
            dtSec = MAX_FRAME_SEC;
        }

        // Explicit integration of a critically damped law is only stable while
        // w*h < 2, i.e. while the step is shorter than twice the time constant. At
        // the default 40 ms tau that is 80 ms — inside the frame budget of a client
        // running below ~12 fps, and inside the clamped stall step above. Past it
        // the tracker does not converge, it OSCILLATES, and the clamps turn that
        // into a full-speed shudder rather than a smooth approach. So integrate the
        // frame in sub-steps no longer than the time constant. At any normal frame
        // rate this is a single step and the arithmetic below is unchanged.
        int steps = Math.min(MAX_SUBSTEPS, Math.max(1, (int) Math.ceil(dtSec / tauSec)));
        float h = dtSec / steps;
        // ...and never ask for a time constant finer than one sub-step can resolve,
        // so w*h <= 1 holds even for an absurdly small smoothing setting.
        float w = 1f / Math.max(tauSec, h);
        float aCeil = maxAccel(maxSpeed);

        // Feed-forward: how fast the command itself is moving. Yaw the short way
        // round, so a command that crosses the +-180 seam reads as a small delta
        // rather than a full circle.
        float ffYaw = SweepAimController.wrapDegrees(wantYaw - cmdYaw) / dtSec;
        float ffPitch = (wantPitch - cmdPitch) / dtSec;

        // Error against the LIVE head, so whatever moved it underneath us is
        // corrected by the same smooth law rather than snapped away. Measured
        // against the PREVIOUS command, because that is the instant the live head
        // is from — this frame's step is what closes the gap to this frame's
        // command. Comparing across the frame boundary instead would leave the
        // head permanently one frame's travel AHEAD of the command (~8 deg at a
        // 500 deg/s sweep on a 60 Hz client), which is half a block of aim.
        float eYaw = SweepAimController.wrapDegrees(cmdYaw - curYaw);
        float ePitch = cmdPitch - curPitch;
        cmdYaw = wantYaw;
        cmdPitch = wantPitch;

        // A command that "moves" faster than the ceiling is a teleport, not a
        // velocity; clamping keeps it from being fed forward as one.
        float ffMag = (float) Math.hypot(ffYaw, ffPitch);
        if (maxSpeed > 0f && ffMag > maxSpeed) {
            float k = maxSpeed / ffMag;
            ffYaw *= k;
            ffPitch *= k;
        }

        float outYaw = curYaw;
        float outPitch = curPitch;
        for (int i = 0; i < steps; i++) {
            float aYaw = w * w * eYaw + 2f * w * (ffYaw - velYaw);
            float aPitch = w * w * ePitch + 2f * w * (ffPitch - velPitch);
            // Limit yaw and pitch JOINTLY: scaling the vector keeps the crosshair on
            // the straight line to the target, where per-axis clamping would bend it.
            float aMag = (float) Math.hypot(aYaw, aPitch);
            if (aMag > aCeil) {
                float k = aCeil / aMag;
                aYaw *= k;
                aPitch *= k;
            }

            velYaw += aYaw * h;
            velPitch += aPitch * h;
            float vMag = (float) Math.hypot(velYaw, velPitch);
            if (maxSpeed > 0f && vMag > maxSpeed) {
                float k = maxSpeed / vMag;
                velYaw *= k;
                velPitch *= k;
            }

            float dYaw = velYaw * h;
            float dPitch = velPitch * h;
            outYaw += dYaw;
            outPitch += dPitch;
            // Carry the error forward: over the sub-step the command advanced by
            // its own velocity (the feed-forward) and the head advanced by dYaw.
            // With a single step this term is never read, so the single-step case
            // is bit-identical to what it was.
            eYaw += ffYaw * h - dYaw;
            ePitch += ffPitch * h - dPitch;
        }

        return new Aim(outYaw, outPitch);
    }
}
