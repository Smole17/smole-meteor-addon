package ru.smole.addon.feature.superminer;

public enum BreakBlocker {

    NONE("ok"),

    PAUSED("pause"),

    WHITELIST("wl"),

    FLOOR("flr"),

    STEP("step"),

    LATCH("latch"),

    CURSOR("cur"),

    USING_ITEM("use"),

    PIERCING("prc"),

    NO_BLOCK_TARGET("xtgt"),

    DELAY("dly");

    private final String label;

    BreakBlocker(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    public boolean blocked() {
        return this != NONE;
    }
}
