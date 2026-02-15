package ru.smole.addon.feature.superminer.pattern;

/**
 * Limacon pattern - creates a limaçon curve for natural-looking rotation
 * Based on the reference PowderMacro's updateInLimacon method
 */
public class LimaconPattern implements RotationPattern {
    @Override
    public float[] calculate(double angle, double halfWidth, double halfHeight) {
        double radians = Math.toRadians(angle);
        // Limacon: r = a + b*cos(θ)
        double a = halfWidth * 0.5;
        double b = halfWidth * 0.5;
        double r = a + b * Math.cos(radians);

        float yawOffset = (float) (r * Math.cos(radians));
        float pitchOffset = (float) (r * Math.sin(radians) * (halfHeight / halfWidth));
        return new float[]{yawOffset, pitchOffset};
    }
}

