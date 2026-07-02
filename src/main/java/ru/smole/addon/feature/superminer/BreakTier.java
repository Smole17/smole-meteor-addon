package ru.smole.addon.feature.superminer;

/** How a block breaks for the player, per vanilla mining physics. */
public enum BreakTier {
    /** deltaGround ≥ 5 — one tick even while airborne. */
    INSTANT,
    /** 1 ≤ deltaGround < 5 — one tick on the ground, several ticks airborne. */
    INSTANT_GROUND_ONLY,
    /** deltaGround < 1 — never instant. */
    MULTI_TICK
}
