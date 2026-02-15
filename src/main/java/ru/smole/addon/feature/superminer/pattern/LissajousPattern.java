package ru.smole.addon.feature.superminer.pattern;

/**
 * Lissajous pattern - creates a Lissajous curve for complex, organic-looking rotation
 */
public class LissajousPattern implements RotationPattern {
    @Override
    public float[] calculate(double angle, double halfWidth, double halfHeight) {
        double radians = Math.toRadians(angle);
        // Lissajous curve: x = A*sin(a*t + δ), y = B*sin(b*t)
        float yawOffset = (float) (Math.sin(3 * radians) * halfWidth);
        float pitchOffset = (float) (Math.sin(2 * radians) * halfHeight);
        return new float[]{yawOffset, pitchOffset};
    }
}

