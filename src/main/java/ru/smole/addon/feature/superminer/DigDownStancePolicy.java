package ru.smole.addon.feature.superminer;

public final class DigDownStancePolicy {

    private DigDownStancePolicy() {}

    public static final double HALF_WIDTH = 0.3;

    public static final double MARGIN = 0.08;

    public static final double LOW = HALF_WIDTH + MARGIN;

    public static final double HIGH = 1.0 - LOW;

    public static boolean centred(double fracX, double fracZ) {
        return fracX >= LOW && fracX <= HIGH
            && fracZ >= LOW && fracZ <= HIGH;
    }

    public record Nudge(double dx, double dz) {}

    public static Nudge nudge(double fracX, double fracZ) {
        return new Nudge(axisNudge(fracX), axisNudge(fracZ));
    }

    private static double axisNudge(double f) {
        if (f < LOW) return LOW - f;
        if (f > HIGH) return HIGH - f;
        return 0.0;
    }

    public static double frac(double worldCoord) {
        return worldCoord - Math.floor(worldCoord);
    }
}
