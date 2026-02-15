package ru.smole.addon.feature.superminer.pattern;

import java.util.Random;

/**
 * Random pattern - creates random but smooth rotation movements
 */
public class RandomPattern implements RotationPattern {
    private final Random random = new Random();
    private float lastYaw = 0;
    private float lastPitch = 0;
    private float targetYaw = 0;
    private float targetPitch = 0;
    private int ticksUntilNewTarget = 0;

    @Override
    public float[] calculate(double angle, double halfWidth, double halfHeight) {
        if (ticksUntilNewTarget <= 0) {
            targetYaw = (float) ((random.nextDouble() * 2 - 1) * halfWidth);
            targetPitch = (float) ((random.nextDouble() * 2 - 1) * halfHeight);
            ticksUntilNewTarget = 10 + random.nextInt(20);
        }
        ticksUntilNewTarget--;

        // Smooth interpolation towards target
        lastYaw += (targetYaw - lastYaw) * 0.1f;
        lastPitch += (targetPitch - lastPitch) * 0.1f;

        return new float[]{lastYaw, lastPitch};
    }
}

