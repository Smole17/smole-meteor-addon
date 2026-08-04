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
        // The reported case: a block dead ahead (yaw ~0 off the LIVE aim heading), at
        // feet level, close (~1.5 blocks), with a steep aim pitch (48°) well below
        // the current near-horizontal sweep aim (~2°). Front-drill must claim it.
        assertTrue(FrontDrillPolicy.isEntry(2f, 0f, FEET, FEET, 48f, 2f, 1.5 * 1.5, BAND_SQ, YAW, DROP));
    }

    @Test
    void entry_is_measured_from_the_live_head_not_a_frozen_face() {
        // The 2026-08-03 report: "заходит в шахту, копает дальние блоки, а блоки
        // перед ним не вскапывает", with `front 0%` and a recurring
        // `pin 1 <… @ +0,+0,+1>` on a WANTED block in every diagnostics window.
        //
        // The creep pushes the body along the LIVE head yaw, and frontObstacle() /
        // wallInFront() probe along that same heading — so the block the body walks
        // into is by construction dead ahead of the LIVE head. Front-drill used to
        // measure its window from sweepFaceYaw, the heading frozen once per MINING
        // episode from the candidate centroid, while the head roams the whole
        // ±sweep-arc (45°) sector around it. Any time the head sat more than the
        // 18° window off that frozen face — most of the sector — front-drill was
        // structurally blind to the block in front, and the only thing left that
        // could mine it was the body-pin watchdog, 30 ticks later.
        //
        // Head 40° off the frozen face, block dead ahead OF THE HEAD. This is an
        // entry: it is exactly the block the body is about to walk into.
        float headYaw = 40f;
        float candidateYaw = 41f;
        assertTrue(FrontDrillPolicy.isEntry(candidateYaw, headYaw, FEET, FEET,
            48f, 2f, 1.4 * 1.4, BAND_SQ, YAW, DROP));
        // ...and it must keep holding, for the same reason.
        assertTrue(FrontDrillPolicy.holds(candidateYaw, headYaw, FEET, FEET, 1.4 * 1.4, BAND_SQ, YAW));
    }

    @Test
    void yaw_window_wraps_across_the_seam() {
        // The head is continuous and may sit outside [-180,180) (it is never wrapped
        // — see the AimModulo360 no-wrap invariant), so the offset has to be taken
        // the short way round. A head at 179° and a block at -179° are 2° apart.
        assertTrue(FrontDrillPolicy.isEntry(-179f, 179f, FEET, FEET, 48f, 2f, 1.4 * 1.4, BAND_SQ, YAW, DROP));
        assertTrue(FrontDrillPolicy.isEntry(-359f, 1f, FEET, FEET, 48f, 2f, 1.4 * 1.4, BAND_SQ, YAW, DROP));
    }

    @Test
    void beside_block_is_never_an_entry() {
        // A near, low block but OFF to the side (yaw 70° off the head): it would win
        // farthest-by-angle and pull the head sideways. The yaw window excludes it,
        // so the wide sweep — not front-drill — handles it.
        assertFalse(FrontDrillPolicy.isEntry(70f, 0f, FEET, FEET, 30f, 2f, 2.4 * 2.4, BAND_SQ, YAW, DROP));
    }

    @Test
    void far_block_is_never_an_entry() {
        // Dead ahead and low, but beyond the near band — that is the far mass the
        // lawnmower must keep (restricting it there is what collapses BPS).
        assertFalse(FrontDrillPolicy.isEntry(3f, 0f, FEET, FEET, 40f, 2f, 4.0 * 4.0, BAND_SQ, YAW, DROP));
    }

    @Test
    void below_feet_block_is_never_an_entry() {
        // A block under the feet is the floor: front-drill must never dig it (fall
        // risk) — that is the descent/dig-down logic's job, gated separately.
        assertFalse(FrontDrillPolicy.isEntry(0f, 0f, FEET - 1, FEET, 60f, 2f, 1.2 * 1.2, BAND_SQ, YAW, DROP));
    }

    @Test
    void block_not_below_current_aim_is_not_an_entry_but_still_holds() {
        // The metronome fix. A dead-ahead near body-level block the head has ALREADY
        // dipped onto (its pitch ~= the current aim, not strictly below): it is no
        // longer a fresh ENTRY (nothing to reach over)...
        float candYaw = 3f;
        int by = FEET;
        double distSq = 1.4 * 1.4;
        assertFalse(FrontDrillPolicy.isEntry(candYaw, 0f, by, FEET, 47f, 46f, distSq, BAND_SQ, YAW, DROP));
        // ...but it MUST still hold, so the latch commits to it until it breaks
        // instead of releasing mid-break and oscillating back to the far sweep.
        assertTrue(FrontDrillPolicy.holds(candYaw, 0f, by, FEET, distSq, BAND_SQ, YAW));
    }

    @Test
    void head_level_block_qualifies_as_body_level() {
        // Body level is the 1x2 slot: feet Y AND feet+1 (head). Both are valid.
        assertTrue(FrontDrillPolicy.isEntry(0f, 0f, FEET + 1, FEET, 20f, 2f, 1.6 * 1.6, BAND_SQ, YAW, DROP));
        assertFalse(FrontDrillPolicy.isEntry(0f, 0f, FEET + 2, FEET, 20f, 2f, 1.6 * 1.6, BAND_SQ, YAW, DROP));
    }

    @Test
    void hold_releases_when_block_leaves_the_front_window() {
        // Latched block that is no longer dead ahead (the head turned away past the
        // window), or has left the near band, must release so the sweep can resume.
        assertFalse(FrontDrillPolicy.holds(25f, 0f, FEET, FEET, 1.4 * 1.4, BAND_SQ, YAW)); // out of yaw window
        assertFalse(FrontDrillPolicy.holds(3f, 0f, FEET, FEET, 3.5 * 3.5, BAND_SQ, YAW));  // out of near band
    }

    @Test
    void hold_does_not_require_strictly_below() {
        // holds() must be strictly weaker than isEntry(): anything that is a valid
        // entry (given some current aim) is also holdable.
        float candYaw = 5f;
        assertTrue(FrontDrillPolicy.isEntry(candYaw, 0f, FEET, FEET, 48f, 2f, 1.5 * 1.5, BAND_SQ, YAW, DROP));
        assertTrue(FrontDrillPolicy.holds(candYaw, 0f, FEET, FEET, 1.5 * 1.5, BAND_SQ, YAW));
    }
}
