package ru.smole.addon.feature.superminer.pattern;

/**
 * Ellipse pattern - creates elliptical head movement like the reference PowderMacro
 */
public class EllipsePattern implements RotationPattern {
    @Override
    public float[] calculate(double angle, double halfWidth, double halfHeight) {
        double radians = Math.toRadians(angle);
        float yawOffset = (float) (Math.cos(radians) * halfWidth);
        float pitchOffset = (float) (Math.sin(radians) * halfHeight);
        return new float[]{yawOffset, pitchOffset};
    }
}

