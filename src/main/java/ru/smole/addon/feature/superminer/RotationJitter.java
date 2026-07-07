package ru.smole.addon.feature.superminer;

import java.util.Random;

/**
 * Aperiodic head jitter — a bounded, mean-reverting random walk (a discrete
 * Ornstein–Uhlenbeck process) overlaid on the mining head so the crosshair path
 * is organically noisy instead of a clean periodic curve. The sweep glide and
 * the sinusoidal "oval" wobble are both perfectly regular, and a perfectly
 * regular head is a bot tell; this term never repeats.
 *
 * <p>Two independent axes (yaw, pitch). The walk mean-reverts to zero (so it
 * never drifts the crosshair off the mined face) and is hard-clamped to the
 * amplitude passed by the caller, so a legitimate mining aim is only ever
 * perturbed by a fraction of a degree. Deterministic given the injected
 * {@link Random}, hence unit-testable; zero amplitude yields a zero offset.
 *
 * <p>The state is kept <em>normalized</em> to {@code [-1, 1]} and scaled by the
 * live amplitude at read time, so changing the amplitude setting never discards
 * the accumulated walk (no visible jump).
 */
public final class RotationJitter {

    /** Correlation time (seconds): the offset wanders over roughly this long — a
     *  hand-tremor timescale. Smaller = twitchier, larger = slower drift. */
    private static final double TAU = 0.30;
    /** Noise gain giving a steady-state std of ~0.5 of the normalized range, so
     *  the walk roams the middle and only occasionally approaches the clamp. */
    private static final double NOISE = Math.sqrt(0.5 / TAU);
    /** Clamp a single frame gap so one render hitch cannot fling the walk. */
    private static final double MAX_DT = 0.25;

    private final Random random;
    private double nYaw;   // normalized to [-1, 1]
    private double nPitch;

    public RotationJitter(Random random) {
        this.random = random;
    }

    /** Advance both axes by {@code dtSec} of the random walk. */
    public void advance(double dtSec) {
        if (dtSec <= 0) return;
        if (dtSec > MAX_DT) dtSec = MAX_DT;
        nYaw = step(nYaw, dtSec);
        nPitch = step(nPitch, dtSec);
    }

    private double step(double n, double dt) {
        n += -(dt / TAU) * n + NOISE * Math.sqrt(dt) * random.nextGaussian();
        if (n > 1.0) return 1.0;
        if (n < -1.0) return -1.0;
        return n;
    }

    /** Current yaw offset in degrees for amplitude {@code amp}. */
    public double yawOffset(double amp) {
        return nYaw * amp;
    }

    /** Current pitch offset in degrees for amplitude {@code amp}. */
    public double pitchOffset(double amp) {
        return nPitch * amp;
    }

    /** Reset the walk to centre (called when the miner re-activates). */
    public void reset() {
        nYaw = 0.0;
        nPitch = 0.0;
    }
}
