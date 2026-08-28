package ru.smole.addon.feature.superminer.failsafe;

public final class TeleportScopePolicy {

    public record Decision(boolean arm, double thresholdBlocks) { }

    private static final Decision STAND_DOWN = new Decision(false, 0);

    private TeleportScopePolicy() { }

    public static Decision decide(boolean sameWorldEnabled, boolean insideArea,
                                  double normalBlocks, double escapeBlocks) {
        if (!sameWorldEnabled) return STAND_DOWN;
        return new Decision(true, insideArea ? normalBlocks : escapeBlocks);
    }
}
