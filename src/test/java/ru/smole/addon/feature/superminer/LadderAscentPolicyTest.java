package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LadderAscentPolicyTest {

    // Same thresholds the miner uses (SuperMiner.ASCENT_STARVE_TICKS / _COOLDOWN_TICKS).
    private static final int STARVE = 50;

    @Test
    void fires_only_after_sustained_starvation() {
        // The mine-bottom bug: 0 BPS + cand~0 must persist ~2.5s before the
        // miner commits to a ladder — a one-scan blip must not send it climbing.
        assertFalse(LadderAscentPolicy.shouldAscend(0, STARVE, 0));
        assertFalse(LadderAscentPolicy.shouldAscend(STARVE - 1, STARVE, 0));
        assertTrue(LadderAscentPolicy.shouldAscend(STARVE, STARVE, 0));
        assertTrue(LadderAscentPolicy.shouldAscend(STARVE + 100, STARVE, 0));
    }

    @Test
    void cooldown_blocks_retrigger() {
        // After a dismount the miner must commit to the new layer (15s), not
        // bounce straight back onto the ladder.
        assertFalse(LadderAscentPolicy.shouldAscend(STARVE, STARVE, 1));
        assertFalse(LadderAscentPolicy.shouldAscend(STARVE * 4, STARVE, 300));
        assertTrue(LadderAscentPolicy.shouldAscend(STARVE, STARVE, 0));
        assertTrue(LadderAscentPolicy.shouldAscend(STARVE, STARVE, -5));
    }

    @Test
    void poor_area_counts_as_starved_even_with_small_pockets() {
        // The in-game failure (2026-07-08): tiny 3-block pockets at the mine
        // bottom kept walkTargetViable=true, so strict starvation never held
        // and the bot ground pockets instead of climbing to the big mass.
        // A scan cube holding fewer than the threshold is "poor" regardless.
        assertTrue(LadderAscentPolicy.areaPoor(0, 48));
        assertTrue(LadderAscentPolicy.areaPoor(20, 48));
        assertTrue(LadderAscentPolicy.areaPoor(47, 48));
        assertFalse(LadderAscentPolicy.areaPoor(48, 48));
        assertFalse(LadderAscentPolicy.areaPoor(500, 48));
    }

    @Test
    void poor_area_check_disabled_at_zero_threshold() {
        assertFalse(LadderAscentPolicy.areaPoor(0, 0));
        assertFalse(LadderAscentPolicy.areaPoor(5, 0));
    }
}
