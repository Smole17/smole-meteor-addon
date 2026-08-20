package ru.smole.addon.feature.superminer;

/** How hard the Sweep head holds a target. See {@code MinerStateMachine#tickSweepMining}. */
public enum AimCorrection {
    /** Never latch: follow the chain and break whatever the crosshair crosses. */
    Free,
    /** Latch a target the glide cannot take in passing until it breaks — what ships. */
    Focused,
    /** Latch as {@link #Focused}, and still the humaniser whenever progress is held. */
    Targeted
}
