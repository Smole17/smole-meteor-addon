package ru.smole.addon.feature.superminer;

/** What to do with the attack key this tick. */
public enum BreakAction {
    /** Keep the attack key down (a multi-tick break is in progress). */
    HOLD,
    /** Register exactly one click (an instant break), then settle. */
    TAP,
    /** Attack key up — reaction delay, inter-block pause, or waiting to land. */
    WAIT
}
