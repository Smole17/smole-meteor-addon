package ru.smole.addon.feature.superminer.notify;

public enum Severity {

    INFO(0x3498DB),

    WARN(0xE67E22),

    CRITICAL(0xE74C3C);

    private final int color;

    Severity(int color) {
        this.color = color;
    }

    public int color() {
        return color;
    }

    public boolean atLeast(Severity other) {
        return ordinal() >= other.ordinal();
    }
}
