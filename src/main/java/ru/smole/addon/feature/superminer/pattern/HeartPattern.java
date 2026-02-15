package ru.smole.addon.feature.superminer.pattern;

/**
 * Heart pattern - creates a heart-shaped rotation pattern
 */
public class HeartPattern implements RotationPattern {
    @Override
    public float[] calculate(double angle, double halfWidth, double halfHeight) {
        double radians = Math.toRadians(angle);
        // Heart curve parametric equations
        double t = radians;
        float yawOffset = (float) (16 * Math.pow(Math.sin(t), 3) * halfWidth / 16);
        float pitchOffset = (float) ((13 * Math.cos(t) - 5 * Math.cos(2*t) - 2 * Math.cos(3*t) - Math.cos(4*t)) * halfHeight / 16);
        return new float[]{yawOffset, -pitchOffset}; // Negative to flip orientation
    }
}

