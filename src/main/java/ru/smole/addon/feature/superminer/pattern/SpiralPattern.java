package ru.smole.addon.feature.superminer.pattern;

/**
 * Spiral pattern - creates an expanding/contracting spiral rotation
 */
public class SpiralPattern implements RotationPattern {
    @Override
    public float[] calculate(double angle, double halfWidth, double halfHeight) {
        double radians = Math.toRadians(angle);
        // Spiral with oscillating radius
        double radiusFactor = 0.5 + 0.5 * Math.sin(radians * 0.1);
        float yawOffset = (float) (Math.cos(radians) * halfWidth * radiusFactor);
        float pitchOffset = (float) (Math.sin(radians) * halfHeight * radiusFactor);
        return new float[]{yawOffset, pitchOffset};
    }
}

