package ru.smole.addon.feature.superminer;

public final class ToolSwapPolicy {

    private ToolSwapPolicy() {}

    public static final int STAY = -1;

    public static int bestSlot(float[] speeds, int currentSlot, boolean breakInProgress) {
        if (breakInProgress) return STAY;

        float held = currentSlot >= 0 && currentSlot < speeds.length
            ? speeds[currentSlot] : Float.NEGATIVE_INFINITY;

        int best = STAY;
        float bestSpeed = held;
        for (int i = 0; i < speeds.length; i++) {
            if (speeds[i] > bestSpeed) {
                bestSpeed = speeds[i];
                best = i;
            }
        }
        return best;
    }
}
