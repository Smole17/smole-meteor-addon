package ru.smole.addon.feature.superminer.webhook;

/**
 * How loud an event is. Ordered, because the only question anyone asks of it is
 * "does this clear the mention threshold" — a phone that buzzes for a heartbeat
 * trains its owner to ignore it, which is exactly the failure this ordering exists
 * to prevent.
 *
 * <p>The colour is the Discord embed stripe, so severity is legible at a glance
 * without reading the title.
 */
public enum Severity {

    /** Routine. Arrives silently. */
    INFO(0x3498DB),

    /** Something wants a look when convenient. */
    WARN(0xE67E22),

    /** The session is over or about to be. */
    CRITICAL(0xE74C3C);

    private final int color;

    Severity(int color) {
        this.color = color;
    }

    public int color() {
        return color;
    }

    /** @return true when this severity is at least as loud as {@code other}. */
    public boolean atLeast(Severity other) {
        return ordinal() >= other.ordinal();
    }
}
