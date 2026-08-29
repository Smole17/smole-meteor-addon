package ru.smole.addon.feature.superminer;

public final class TurnWorthPolicy {

    private TurnWorthPolicy() {}

    public static final float JITTER = 0.25f;

    public static float floor(float base, float jitter, double random01) {
        double r = (random01 * 2.0 - 1.0) * jitter;
        return (float) Math.max(0.0, base * (1.0 + r));
    }
}
