package ru.smole.addon.feature.superminer;

import java.util.Random;

/**
 * Pure organic head-turn wander. During a mining glide the crosshair otherwise
 * follows a perfectly clean bezier, which looks robotic; this adds a small,
 * live-looking wander — a sum of two incommensurate sines per axis with per-glide
 * random phases — shaped by the same bell {@code SuperMiner.frameJitter} uses so
 * it fades in over the turn, dies at both endpoints, and is silent in the block's
 * dead zone (so vanilla break progress is undisturbed). No Minecraft types.
 */
public final class TurnWander {

    // Angular frequencies (rad/ms): two incommensurate sines per axis for an
    // organic, non-repeating wobble at a few-hundred-ms period.
    private static final double WY1 = 2.0 * Math.PI / 450.0;
    private static final double WY2 = 2.0 * Math.PI / 270.0;
    private static final double WP1 = 2.0 * Math.PI / 520.0;
    private static final double WP2 = 2.0 * Math.PI / 330.0;

    private final Random random;

    private double phaseMs = 0.0;
    private long lastMs = Long.MIN_VALUE;
    private float pYaw1, pYaw2, pPitch1, pPitch2;

    public TurnWander(Random random) {
        this.random = random;
        newGlide();
    }

    /** Fresh per-glide random phase offsets so every turn wanders differently;
     *  resets the phase clock and the frame-dt seed. Call when a new glide starts. */
    public void newGlide() {
        pYaw1 = (float) (random.nextDouble() * 2.0 * Math.PI);
        pYaw2 = (float) (random.nextDouble() * 2.0 * Math.PI);
        pPitch1 = (float) (random.nextDouble() * 2.0 * Math.PI);
        pPitch2 = (float) (random.nextDouble() * 2.0 * Math.PI);
        phaseMs = 0.0;
        lastMs = Long.MIN_VALUE;
    }

    /**
     * Wander offset for this render frame, in degrees.
     *
     * @param nowMs        monotonic milliseconds (advances the wander phase)
     * @param t            glide progress 0..1 (drives the sin(pi*t) bell)
     * @param remainingDeg schedule-remaining distance in degrees (near-block attenuation)
     * @param amplitudeDeg max wander amplitude in degrees; <= 0 disables it
     * @return {dYaw, dPitch}, each with |value| <= amplitudeDeg
     */
    public float[] offset(long nowMs, float t, float remainingDeg, float amplitudeDeg) {
        float dt = lastMs == Long.MIN_VALUE ? 16f : Math.min(100f, Math.max(0f, nowMs - lastMs));
        lastMs = nowMs;
        phaseMs += dt;

        float bell = (float) Math.sin(Math.PI * t)
            * Math.min(1f, Math.max(0f, (remainingDeg - 2.5f) / 15f));
        if (amplitudeDeg <= 0f || bell <= 0f) {
            return new float[]{0f, 0f};
        }

        // Weights sum to 1 so |sine sum| <= 1, hence |offset| <= amplitudeDeg.
        float wYaw = amplitudeDeg * (0.6f * (float) Math.sin(WY1 * phaseMs + pYaw1)
            + 0.4f * (float) Math.sin(WY2 * phaseMs + pYaw2));
        float wPitch = amplitudeDeg * (0.6f * (float) Math.sin(WP1 * phaseMs + pPitch1)
            + 0.4f * (float) Math.sin(WP2 * phaseMs + pPitch2));
        return new float[]{wYaw * bell, wPitch * bell};
    }
}
