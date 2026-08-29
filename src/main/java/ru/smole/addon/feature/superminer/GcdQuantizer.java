package ru.smole.addon.feature.superminer;

public final class GcdQuantizer {

    private GcdQuantizer() {}

    private static final double SENSITIVITY_SCALE = 0.6;
    private static final double SENSITIVITY_BASE = 0.2;
    private static final double MOUSE_SCALE = 8.0;
    private static final float TURN_SCALE = 0.15f;

    public static float quantum(double sensitivity) {
        double d0 = sensitivity * SENSITIVITY_SCALE + SENSITIVITY_BASE;
        return (float) (d0 * d0 * d0 * MOUSE_SCALE * TURN_SCALE);
    }

    public static float quantise(float live, float want, float gcd) {
        if (!(gcd > 0f)) return want;
        float delta = want - live;
        if (!Float.isFinite(delta)) return want;
        return live + (float) (Math.rint(delta / gcd) * gcd);
    }
}
