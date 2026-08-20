package ru.smole.addon.feature.superminer;

/**
 * The sweep glide, walking the whole chain instead of stopping at its first point.
 *
 * <h2>What this replaces, and why</h2>
 *
 * <p>{@link SweepAimController#glide} advances toward ONE target and lands exactly on it:
 *
 * <pre>
 *   if (remaining &lt;= 1e-4f || stepDeg &gt;= remaining) return new Aim(curYaw + remYaw, targetPitch);
 * </pre>
 *
 * <p>Every later frame in the same tick then returns that identical point, i.e. the
 * commanded velocity is zero for the rest of the tick. That would cost nothing if the target
 * were refreshed as often as the glide runs — but it is written once per tick by
 * {@code MinerStateMachine}, while {@code HeadDriver} integrates the glide once per rendered
 * FRAME. A 20 Hz supply feeding a 60-144 Hz integrator.
 *
 * <p>Measured over 1327 mining windows: the head reads <b>245 deg/s against a 500 deg/s
 * setting</b>, with a mean 12 degrees to the target against a 25 deg/tick budget. It arrives
 * in ~24 ms and idles ~26 ms — <b>duty cycle 0.49</b>. Nothing in the rotation stack is
 * throttling it; every cap in {@code HeadDriver} and {@code RotationSlew} sits far above 500,
 * the accel ramp is 0.67 of a tick and the GCD quantum is 0.6% of a tick's travel. Raising
 * {@code sweep-speed} makes the head arrive EARLIER and idle LONGER; it cannot help.
 *
 * <p>The same 1327 windows put the prize in view: the top decile breaks 14.7 blocks a second
 * at 272 deg/s and <b>18.5 degrees per block</b>, the bottom decile 2.1 at 235 deg/s and 111
 * degrees per block. Head SPEED barely separates them. Degrees spent per block harvested is
 * the whole story, and half of the mean is being spent standing still.
 *
 * <p>The chain is already computed and already in glide order — {@code sweepChain}, built by
 * {@code MinerStateMachine#chainEndpoint} from {@link SweepChainPolicy}. It was simply never
 * handed to the head, which got only its last point. Walking it is the entire change.
 *
 * <h2>Contract</h2>
 *
 * <p>Yaw is CONTINUOUS — never reduced mod 360 — for the reason
 * {@link SweepAimController#continuousYaw} sets out: a wrapped absolute assigned across the
 * seam emits a ~340 degree raw delta on the wire for a crosshair that moved 20, which is
 * exactly what Grim's {@code AimModulo360} keys on. Every waypoint is therefore reached by
 * ADDING a wrapped delta, never by assignment.
 *
 * <p>{@code index} is the waypoint the head is travelling toward. It only ever moves forward,
 * so a caller that keeps it across frames walks the chain once; a caller that rebuilds the
 * chain resets it. A waypoint the head is already standing on is consumed even on a
 * zero-length step — leaving it behind would make the next frame re-aim at where it already
 * is and burn that frame too, which is the bug in miniature.
 *
 * <p>Pure; no Minecraft types, no state.
 */
public final class SweepPathGlide {

    private SweepPathGlide() {}

    /** Distance below which a waypoint counts as reached. */
    private static final float REACHED_DEG = 1e-4f;

    /**
     * Where the head ends up, and which waypoint it is now travelling toward.
     *
     * @param index the next waypoint to reach; equal to the path length once the chain is
     *              walked out
     */
    public record Landing(float yaw, float pitch, int index) {

        /** Whether the whole path has been consumed and the head needs a new one. */
        public boolean exhausted(int pathLength) {
            return index >= pathLength;
        }
    }

    /**
     * Advance along the chain by at most {@code stepDeg} degrees of arc.
     *
     * @param curYaw   current commanded yaw, continuous
     * @param curPitch current commanded pitch
     * @param yaws     waypoint yaws in glide order; null or empty holds position
     * @param pitches  waypoint pitches, parallel to {@code yaws}
     * @param from     the waypoint to travel toward first
     * @param stepDeg  degrees of travel available this frame; non-positive holds position
     */
    public static Landing advance(float curYaw, float curPitch,
                                  float[] yaws, float[] pitches, int from, float stepDeg) {
        if (yaws == null || pitches == null) return new Landing(curYaw, curPitch, from);

        int n = Math.min(yaws.length, pitches.length);
        int i = Math.max(0, from);
        float yaw = curYaw;
        float pitch = curPitch;
        float budget = stepDeg > 0f ? stepDeg : 0f;

        while (i < n) {
            float remYaw = SweepAimController.wrapDegrees(yaws[i] - yaw);
            float remPitch = pitches[i] - pitch;
            float leg = (float) Math.hypot(remYaw, remPitch);

            // Reached, or close enough that travelling it is not worth a frame. Consume it
            // even with no budget left: see the class doc.
            if (leg <= REACHED_DEG || budget >= leg) {
                yaw += remYaw;
                pitch = pitches[i];
                budget -= Math.min(budget, leg);
                i++;
                continue;
            }

            float k = budget / leg;
            yaw += remYaw * k;
            pitch += remPitch * k;
            break;
        }

        return new Landing(yaw, pitch, i);
    }
}
