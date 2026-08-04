package ru.smole.addon.feature.superminer;

/** The four states {@code MinerStateMachine} cycles SuperMiner through. */
public enum MinerState {
    IDLE,       // No blocks to mine
    MINING,     // Actively breaking a target block
    WALKING,    // Moving to a block via pathfinder or simple movement
    RETURNING   // Walking back to mining area
}
