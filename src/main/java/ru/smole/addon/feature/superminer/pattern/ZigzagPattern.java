package ru.smole.addon.feature.superminer.pattern;

/**
 * Zigzag pattern - creates a zigzag/sawtooth rotation pattern
 */
public class ZigzagPattern implements RotationPattern {
    @Override
    public float[] calculate(double angle, double halfWidth, double halfHeight) {
        // Sawtooth wave for zigzag motion
        double normalized = (angle % 180) / 180.0; // 0 to 1
        double zigzag = angle < 180 ? normalized * 2 - 1 : 1 - (normalized * 2); // -1 to 1

        float yawOffset = (float) (zigzag * halfWidth);
        float pitchOffset = (float) (Math.sin(Math.toRadians(angle * 2)) * halfHeight);
        return new float[]{yawOffset, pitchOffset};
    }
}

