package ru.smole.addon.feature.superminer;

/** The direction a Sweep chain travels. See {@link SweepChainPolicy}. */
public enum SweepPattern {
    /** Along the cardinal the head faces — away from the player, into the mass. */
    Linear,
    /** Across it, along the row at the same level. */
    Horizontal
}
