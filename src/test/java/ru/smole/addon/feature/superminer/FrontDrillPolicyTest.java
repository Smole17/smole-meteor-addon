package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FrontDrillPolicyTest {

    // Same thresholds the miner uses (SuperMiner.FRONT_DRILL_YAW_DEG / _MIN_DROP_DEG).
    private static final float YAW = 18f;
    private static final float DROP = 8f;
    private static final int FEET = 64;
    private static final double BAND_SQ = 2.7 * 2.7; // nearMassGate() at default range

    @Test
    void screenshot_block_is_an_entry() {
        // The reported case: a block dead ahead (yaw ~0 off the frozen face), at
        // feet level, close (~1.5 blocks), with a steep aim pitch (48°) well below
        // the current near-horizontal sweep aim (~2°). Front-drill must claim it.
        assertTrue(FrontDrillPolicy.isEntry(2.0, FEET, FEET, 48f, 2f, 1.5 * 1.5, BAND_SQ, YAW, DROP));
    }

    @Test
    void beside_block_is_never_an_entry() {
        // A near, low block but OFF to the side (yaw 70° off the face): it would win
        // farthest-by-angle and pull the head sideways. The yaw window excludes it,
        // so the wide sweep — not front-drill — handles it.
        assertFalse(FrontDrillPolicy.isEntry(70.0, FEET, FEET, 30f, 2f, 2.4 * 2.4, BAND_SQ, YAW, DROP));
    }

    @Test
    void far_block_is_never_an_entry() {
        // Dead ahead and low, but beyond the near band — that is the far mass the
        // lawnmower must keep (restricting it there is what collapses BPS).
        assertFalse(FrontDrillPolicy.isEntry(3.0, FEET, FEET, 40f, 2f, 4.0 * 4.0, BAND_SQ, YAW, DROP));
    }

    @Test
    void below_feet_block_is_never_an_entry() {
        // A block under the feet is the floor: front-drill must never dig it (fall
        // risk) — that is the descent/dig-down logic's job, gated separately.
        assertFalse(FrontDrillPolicy.isEntry(0.0, FEET - 1, FEET, 60f, 2f, 1.2 * 1.2, BAND_SQ, YAW, DROP));
    }

    @Test
    void block_not_below_current_aim_is_not_an_entry_but_still_holds() {
        // The metronome fix. A dead-ahead near body-level block the head has ALREADY
        // dipped onto (its pitch ~= the current aim, not strictly below): it is no
        // longer a fresh ENTRY (nothing to reach over)...
        double yawOff = 3.0;
        int by = FEET;
        double distSq = 1.4 * 1.4;
        assertFalse(FrontDrillPolicy.isEntry(yawOff, by, FEET, 47f, 46f, distSq, BAND_SQ, YAW, DROP));
        // ...but it MUST still hold, so the latch commits to it until it breaks
        // instead of releasing mid-break and oscillating back to the far sweep.
        assertTrue(FrontDrillPolicy.holds(yawOff, by, FEET, distSq, BAND_SQ, YAW));
    }

    @Test
    void head_level_block_qualifies_as_body_level() {
        // Body level is the 1x2 slot: feet Y AND feet+1 (head). Both are valid.
        assertTrue(FrontDrillPolicy.isEntry(0.0, FEET + 1, FEET, 20f, 2f, 1.6 * 1.6, BAND_SQ, YAW, DROP));
        assertFalse(FrontDrillPolicy.isEntry(0.0, FEET + 2, FEET, 20f, 2f, 1.6 * 1.6, BAND_SQ, YAW, DROP));
    }

    @Test
    void hold_releases_when_block_leaves_the_front_window() {
        // Latched block that is no longer dead ahead (yaw drifted past the window),
        // or has left the near band, must release so the sweep can resume.
        assertFalse(FrontDrillPolicy.holds(25.0, FEET, FEET, 1.4 * 1.4, BAND_SQ, YAW)); // out of yaw window
        assertFalse(FrontDrillPolicy.holds(3.0, FEET, FEET, 3.5 * 3.5, BAND_SQ, YAW));  // out of near band
    }

    @Test
    void hold_does_not_require_strictly_below() {
        // holds() must be strictly weaker than isEntry(): anything that is a valid
        // entry (given some current aim) is also holdable.
        double yawOff = 5.0;
        assertTrue(FrontDrillPolicy.isEntry(yawOff, FEET, FEET, 48f, 2f, 1.5 * 1.5, BAND_SQ, YAW, DROP));
        assertTrue(FrontDrillPolicy.holds(yawOff, FEET, FEET, 1.5 * 1.5, BAND_SQ, YAW));
    }
}
