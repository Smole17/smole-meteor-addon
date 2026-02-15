package ru.smole.addon.feature.superminer.pattern;

/**
 * Sine pattern - simple sine wave rotation
 */
public class SinePattern implements RotationPattern {
    @Override
    public float[] calculate(double angle, double halfWidth, double halfHeight) {
        double radians = Math.toRadians(angle);
        float yawOffset = (float) (Math.sin(radians) * halfWidth);
        float pitchOffset = (float) (Math.sin(radians * 2) * halfHeight * 0.5);
        return new float[]{yawOffset, pitchOffset};
    }
}

