package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LadderAscentPolicyTest {

    // Same thresholds the miner uses (SuperMiner.ASCENT_STARVE_TICKS / _COOLDOWN_TICKS).
    private static final int STARVE = 50;
    private static final int DECAY = 2; // SuperMiner.ASCENT_MINE_DECAY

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

    @Test
    void starve_counter_resets_when_area_is_rich() {
        // A rich area (not starved) wipes any accrued starvation immediately,
        // whether the last tick was mining or not — so the trigger can never
        // fire once real work reappears.
        assertEquals(0, LadderAscentPolicy.nextStarvedTicks(40, false, false, DECAY, STARVE));
        assertEquals(0, LadderAscentPolicy.nextStarvedTicks(40, false, true, DECAY, STARVE));
        assertEquals(0, LadderAscentPolicy.nextStarvedTicks(STARVE, false, false, DECAY, STARVE));
    }

    @Test
    void starve_counter_rises_by_one_while_walking_starved() {
        // The worked-out bottom is WALKING-dominant (diag: long M0 W20 windows);
        // each starved non-mining tick nudges the counter toward the threshold.
        assertEquals(1, LadderAscentPolicy.nextStarvedTicks(0, true, false, DECAY, STARVE));
        assertEquals(11, LadderAscentPolicy.nextStarvedTicks(10, true, false, DECAY, STARVE));
    }

    @Test
    void starve_counter_leaks_on_mining_ticks_instead_of_hard_resetting() {
        // The bug: brief darts to scattered pockets (MINING bursts) used to hard-
        // reset the counter to 0, so it never reached the threshold. Now a mining
        // tick only LEAKS it by DECAY, so a burst nibbles rather than wipes.
        assertEquals(8, LadderAscentPolicy.nextStarvedTicks(10, true, true, DECAY, STARVE));
        assertEquals(0, LadderAscentPolicy.nextStarvedTicks(1, true, true, DECAY, STARVE)); // floored at 0
        assertEquals(0, LadderAscentPolicy.nextStarvedTicks(0, true, true, DECAY, STARVE));
    }

    @Test
    void starve_counter_clamps_to_cap() {
        assertEquals(STARVE, LadderAscentPolicy.nextStarvedTicks(STARVE, true, false, DECAY, STARVE));
        assertEquals(STARVE, LadderAscentPolicy.nextStarvedTicks(STARVE - 1, true, false, DECAY, STARVE));
    }

    @Test
    void sustained_productive_vein_drains_counter_and_is_never_abandoned() {
        // A genuine vein produces many consecutive MINING ticks: even starting
        // from the cap the leak drains the counter to 0 well before shouldAscend
        // could fire, so the miner never climbs away mid-dig.
        int c = STARVE;
        for (int i = 0; i < STARVE; i++) {
            c = LadderAscentPolicy.nextStarvedTicks(c, true, true, DECAY, STARVE);
        }
        assertEquals(0, c);
    }

    @Test
    void walking_dominant_bottom_reaches_threshold() {
        // The diag's tell-tale dead stretch: several consecutive seconds of pure
        // walking-starved ticks (the repeated "M0 W20" windows). The trigger is
        // checked every non-mining tick, so even right after a pocket burst
        // drained the counter, a sustained walking stretch climbs it back to the
        // threshold and shouldAscend fires — the old hard-reset never got here.
        int c = 20;
        for (int i = 0; i < 12; i++) c = LadderAscentPolicy.nextStarvedTicks(c, true, true, DECAY, STARVE); // pocket burst drains it
        boolean fired = false;
        for (int i = 0; i < 60 && !fired; i++) { // ~3s pure-walking dead stretch
            c = LadderAscentPolicy.nextStarvedTicks(c, true, false, DECAY, STARVE);
            if (c >= STARVE) fired = true; // shouldAscend fires on this non-mining tick
        }
        assertTrue(fired, "walking-dominant bottom must reach the starve threshold, was " + c);
    }
}
