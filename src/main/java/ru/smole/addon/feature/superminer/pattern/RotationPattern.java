package ru.smole.addon.feature.superminer.pattern;

/**
 * Interface for rotation patterns that create realistic human-like head movement
 */
public interface RotationPattern {
    /**
     * Calculate yaw and pitch offsets for the rotation pattern
     *
     * @param angle Current angle in the pattern (0-360)
     * @param halfWidth Half of the pattern width
     * @param halfHeight Half of the pattern height
     * @return Array of [yawOffset, pitchOffset]
     */
    float[] calculate(double angle, double halfWidth, double halfHeight);
}

