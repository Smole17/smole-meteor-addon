package ru.smole.addon.feature.superminer;

public final class BreakSettlePolicy {

    private BreakSettlePolicy() {}

    public static boolean outrunsHead(double offAxisDeg, double degPerTick, double budgetTicks) {
        if (budgetTicks <= 0) return false;
        if (degPerTick <= 0) return false;
        return offAxisDeg > budgetTicks * degPerTick;
    }
}
