package ru.smole.addon.feature.superminer;

import java.util.Random;

public final class RotationJitter {

    private static final double TAU = 0.30;
    private static final double NOISE = Math.sqrt(0.5 / TAU);
    private static final double MAX_DT = 0.25;

    private final Random random;
    private double nYaw;
    private double nPitch;

    public RotationJitter(Random random) {
        this.random = random;
    }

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

    public double yawOffset(double amp) {
        return nYaw * amp;
    }

    public double pitchOffset(double amp) {
        return nPitch * amp;
    }

    public void reset() {
        nYaw = 0.0;
        nPitch = 0.0;
    }
}
