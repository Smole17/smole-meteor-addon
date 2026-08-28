package ru.smole.addon.feature.superminer;

public final class LayerDwellPolicy {

    private LayerDwellPolicy() {}

    public static final int BURST_GAP_TICKS = 12;

    public static boolean held(int ticksSinceLayerChange, int dwellTicks,
                               boolean upperWorkInReach) {
        if (dwellTicks <= 0) return false;
        if (ticksSinceLayerChange < Math.min(BURST_GAP_TICKS, dwellTicks)) return true;
        if (!upperWorkInReach) return false;
        return ticksSinceLayerChange < dwellTicks;
    }

    public static int track(int feetY, int lastFeetY, int ticks) {
        if (feetY != lastFeetY) return 0;
        return ticks >= Integer.MAX_VALUE ? ticks : ticks + 1;
    }
}
