package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AimConditioningPolicyTest {

    private static final float EPS = 1e-3f;

    // --- degenerate ---

    @Test
    void a_block_across_the_room_has_a_well_conditioned_bearing() {
        assertFalse(AimConditioningPolicy.degenerate(104, 200, 100, 200));
    }

    @Test
    void a_block_in_the_players_own_column_has_a_degenerate_bearing() {
        // The block underfoot, and the block overhead: same column, so the bearing
        // is the sub-block noise this exists to suppress whichever way it points.
        assertTrue(AimConditioningPolicy.degenerate(100, 200, 100, 200));
    }

    @Test
    void the_column_immediately_next_door_is_well_conditioned() {
        // The whole point of the 2026-08-03 fix. A wall block one step away is as
        // close as a target ever gets without being underfoot, and its bearing is
        // both meaningful and required — the old distance threshold called this
        // degenerate and pitched the head at the floor instead.
        assertFalse(AimConditioningPolicy.degenerate(101, 200, 100, 200));
        assertFalse(AimConditioningPolicy.degenerate(100, 201, 100, 200));
        assertFalse(AimConditioningPolicy.degenerate(99, 199, 100, 200));
    }

    @Test
    void negative_coordinates_compare_the_same_way() {
        assertTrue(AimConditioningPolicy.degenerate(-100, -200, -100, -200));
        assertFalse(AimConditioningPolicy.degenerate(-101, -200, -100, -200));
    }

    // --- conditionYaw ---

    @Test
    void a_well_conditioned_bearing_is_commanded_as_computed() {
        assertEquals(137.5f, AimConditioningPolicy.conditionYaw(-20f, 137.5f, false), EPS);
    }

    @Test
    void a_degenerate_bearing_holds_the_current_yaw_instead() {
        assertEquals(-20f, AimConditioningPolicy.conditionYaw(-20f, 137.5f, true), EPS);
    }

    @Test
    void the_quarter_block_creep_underfoot_no_longer_flips_the_head() {
        // The original bug: the same aim point one walk tick apart reads +63.4 then
        // -116.6, a 180 degree swing at pitch 85 that moves nothing on screen. Both
        // readings come from the block underfoot, so both are degenerate.
        boolean underfoot = AimConditioningPolicy.degenerate(100, 200, 100, 200);
        float first = AimConditioningPolicy.conditionYaw(0f, 63.4f, underfoot);
        float second = AimConditioningPolicy.conditionYaw(first, -116.6f, underfoot);
        assertEquals(first, second, EPS);
    }

    @Test
    void the_near_face_of_a_wall_the_body_is_pressed_against_keeps_its_bearing() {
        // Reported 2026-08-03: "постоянно переводит голову вниз", diag
        // `blk wl 20 <minecraft:cyan_terracotta @ -1,-1,+0>` at 0.0 BPS.
        //
        // Creeping into a 2-high wall face, the block at FEET level is aimed at
        // through its near face: the upper block of the wall occludes both the
        // raised top-face point and the block centre, so findVisibleAimPoint falls
        // through to blockCenter + normal*0.45 — 0.35 blocks out horizontally,
        // while the BLOCK centre is 0.8 away. Judged on the POINT that read
        // degenerate, the yaw was frozen, and the aim's true ~72 degree pitch was
        // commanded on its own: the head tipped down at whatever bearing it held
        // and the crosshair landed on the floor ring instead of the wall.
        //
        // Judged on the BLOCK — one column over — it is well conditioned, and the
        // head turns to face the wall it is mining.
        boolean wallNextDoor = AimConditioningPolicy.degenerate(101, 200, 100, 200);
        assertEquals(137.5f, AimConditioningPolicy.conditionYaw(-20f, 137.5f, wallNextDoor), EPS);
    }

    // --- nearVertical: the other half of the degeneracy question ---

    @Test
    void the_block_underfoot_is_aimed_at_near_vertically() {
        // The dig-down aim point is the top face centre of the block below: ~1.67
        // under the eye, and at most 0.71 out horizontally (the player standing in
        // the far corner of its own cell). Vertical dominates, so the bearing may
        // still be dropped and the pitch left to do the work.
        assertTrue(AimConditioningPolicy.nearVertical(0.0, -1.67));
        assertTrue(AimConditioningPolicy.nearVertical(0.30, -1.67));
        assertTrue(AimConditioningPolicy.nearVertical(0.71, -1.67));
    }

    @Test
    void a_block_two_levels_up_in_the_same_column_is_not_a_vertical_aim() {
        // findVisibleAimPoint offers the BOTTOM FACE CENTRE for a block above within
        // 1.5 horizontally, so the block at feet+2 is aimed at 0.43 above the eye
        // and ~0.3 out — a 55 degree look, not a vertical one.
        assertFalse(AimConditioningPolicy.nearVertical(0.30, 0.43));
    }

    @Test
    void the_downward_boundary_is_twice_the_horizontal_reach() {
        // The ratio governs the DOWNWARD case only, as of 2026-08-07 — the dig-down
        // aim point is the face of a block the player stands on, and its bearing is
        // unstable at any offset.
        assertTrue(AimConditioningPolicy.nearVertical(1.0, -2.0));
        assertFalse(AimConditioningPolicy.nearVertical(1.0, -1.99));
    }

    @Test
    void the_upward_boundary_is_an_absolute_horizontal_offset() {
        // Upward it is a distance, not a ratio: raising the target changes the ratio
        // without changing the bearing by one degree, which is how the top of the
        // scan band came to be called noise from every position in the cell.
        assertTrue(AimConditioningPolicy.nearVertical(0.25, 2.0));
        assertFalse(AimConditioningPolicy.nearVertical(0.26, 2.0));
        // ...and the height genuinely does not move it.
        assertFalse(AimConditioningPolicy.nearVertical(0.26, 0.43));
        assertFalse(AimConditioningPolicy.nearVertical(0.26, 1.43));
        assertFalse(AimConditioningPolicy.nearVertical(0.26, 12.0));
    }

    @Test
    void a_column_aim_that_is_not_vertical_keeps_its_bearing() {
        // 2026-08-04, `blk wl 20 {stripped_jungle_wood ...} <… @ +2,+3,+0>` at 0.0
        // BPS with the head parked and only the humaniser wobble moving it.
        //
        // The sweep locks onto a block in the player's OWN column two levels up.
        // Same column, so the old test called the bearing degenerate and
        // conditionYaw handed back the yaw the head already held — while the aim
        // point's real -55 degree pitch was commanded on its own. The crosshair
        // therefore rose at whatever bearing the head happened to be facing and
        // landed on the mine's un-whitelisted jungle rim two blocks away, the break
        // gate held the attack key up, the creep stood down with it, the body never
        // moved, so the aim point never changed and reAim re-picked the same block
        // every tick. Nothing in the loop could end it.
        //
        // A 55 degree look is not a vertical one: its bearing is exactly what puts
        // the crosshair on the block, and dropping it is what parks the head.
        assertFalse(AimConditioningPolicy.degenerate(100, 200, 100, 200, 0.30, 0.43));
        assertEquals(137.5f,
                AimConditioningPolicy.conditionYaw(-20f, 137.5f,
                        AimConditioningPolicy.degenerate(100, 200, 100, 200, 0.30, 0.43)),
                EPS);
    }

    @Test
    void the_top_of_the_band_in_the_own_column_keeps_its_bearing() {
        // 2026-08-07, `0.0 BPS | dead 20/24 | blk xtgt 20 | aim <minecraft:tnt @
        // +0,+3,+0> col off2 | yaw 7 pitch -70..-68 | head 16 deg/s | roof 0% under
        // | fwd 0%` — the 2026-08-04 park exactly, one layer higher. The crosshair
        // rose into the shaft the miner had just carved rather than onto a wall, so
        // the gate read `xtgt` (nothing under the crosshair at all) where the first
        // report read `wl`.
        //
        // The bound above was derived from the feet+2 aim point ALONE — 0.43 above
        // the eye, "a ratio of 1.4". BlockScanner.BAND_ABOVE keeps one layer more:
        // feet+3, whose bottom-face point is 1.43 above the eye. The ratio then
        // holds for every horiz <= 0.715, and a player cannot stand further than
        // hypot(0.5, 0.5) = 0.707 from its own column's centre — so EVERY position
        // in the cell is degenerate and the top of the band can never be aimed at.
        // Walk the whole cell, not one sample.
        for (double horiz : new double[] {0.25001, 0.30, 0.45, 0.549, 0.707}) {
            assertFalse(AimConditioningPolicy.degenerate(100, 200, 100, 200, horiz, 1.43),
                "feet+3 bottom face at horiz " + horiz + " must keep its bearing");
        }
    }

    @Test
    void an_aim_point_squarely_overhead_still_drops_its_bearing() {
        // The narrowing must not run so far that the genuine upward noise case gets
        // commanded. Standing all but exactly under the column centre the bearing is
        // atan2 over a couple of centimetres, and any yaw puts the crosshair on the
        // same cell — the 180 degree flip this class exists to suppress, at feet+2
        // and feet+3 alike.
        assertTrue(AimConditioningPolicy.degenerate(100, 200, 100, 200, 0.05, 0.43));
        assertTrue(AimConditioningPolicy.degenerate(100, 200, 100, 200, 0.05, 1.43));
    }

    @Test
    void the_dig_down_underfoot_aim_is_still_degenerate() {
        // The case the guard exists for must survive narrowing it.
        assertTrue(AimConditioningPolicy.degenerate(100, 200, 100, 200, 0.30, -1.67));
    }

    @Test
    void a_vertical_aim_in_another_column_is_still_well_conditioned() {
        // Both halves are required: straight down the NEXT column over is a bearing
        // the head genuinely has to turn to.
        assertFalse(AimConditioningPolicy.degenerate(101, 200, 100, 200, 0.30, -1.67));
    }

    @Test
    void a_nan_bearing_holds_the_current_yaw() {
        // atan2 over a broken offset: never command NaN at the head.
        assertEquals(45f, AimConditioningPolicy.conditionYaw(45f, Float.NaN, false), EPS);
    }

    @Test
    void an_infinite_bearing_holds_the_current_yaw() {
        assertEquals(45f, AimConditioningPolicy.conditionYaw(45f, Float.POSITIVE_INFINITY, false), EPS);
        assertEquals(45f, AimConditioningPolicy.conditionYaw(45f, Float.NEGATIVE_INFINITY, false), EPS);
    }

    // --- screenAngle ---

    @Test
    void at_the_horizon_a_yaw_turn_costs_its_face_value() {
        assertEquals(30f, AimConditioningPolicy.screenAngle(0f, 0f, 30f, 0f), EPS);
    }

    @Test
    void a_mean_pitch_of_zero_reproduces_the_plain_angular_distance() {
        // scale == 1, so this is exactly hypot(dYaw, dPitch) == hypot(40, 40).
        assertEquals((float) Math.hypot(40.0, 40.0),
                AimConditioningPolicy.screenAngle(0f, -20f, 40f, 20f), EPS);
    }

    @Test
    void a_half_turn_at_pitch_85_barely_moves_the_crosshair() {
        // cos(85) ~= 0.087, so 180 degrees of yaw is worth ~16 on screen. The
        // uncorrected metric scored this 180 and had the module rip through it.
        float screen = AimConditioningPolicy.screenAngle(0f, 85f, 180f, 85f);
        assertTrue(screen < 30f, "expected far below 30 degrees, got " + screen);
        assertTrue(screen > 0f, "must not collapse to zero, got " + screen);
    }

    @Test
    void the_same_swing_at_the_horizon_still_scores_full_size() {
        // Guards the comparison above: the shrink comes from the pitch, not from
        // the yaw term being broken.
        assertEquals(180f, AimConditioningPolicy.screenAngle(0f, 0f, 180f, 0f), EPS);
    }

    @Test
    void the_metric_is_symmetric_in_its_two_look_angles() {
        assertEquals(AimConditioningPolicy.screenAngle(10f, 20f, 50f, -30f),
                AimConditioningPolicy.screenAngle(50f, -30f, 10f, 20f), EPS);
    }

    @Test
    void the_yaw_seam_is_measured_the_short_way_round() {
        // 179 to -179 is two degrees of head motion, not 358.
        assertEquals(2f, AimConditioningPolicy.screenAngle(179f, 0f, -179f, 0f), EPS);
    }

    @Test
    void a_pure_pitch_change_is_untouched_by_the_cosine_scaling() {
        // Pitch degrees are screen degrees at any latitude.
        assertEquals(40f, AimConditioningPolicy.screenAngle(90f, 10f, 90f, 50f), EPS);
        assertEquals(40f, AimConditioningPolicy.screenAngle(90f, 45f, 90f, 85f), EPS);
    }

    @Test
    void staying_still_scores_zero() {
        assertEquals(0f, AimConditioningPolicy.screenAngle(37f, -12f, 37f, -12f), EPS);
    }

    @Test
    void straight_down_still_scores_a_yaw_swing_above_zero() {
        // The mean pitch clamp: at an unclamped 90 the scale would be exactly 0
        // and every "have we arrived?" test would pass mid-turn.
        assertTrue(AimConditioningPolicy.screenAngle(0f, 90f, 180f, 90f) > 0f);
        assertTrue(AimConditioningPolicy.screenAngle(0f, -90f, 180f, -90f) > 0f);
    }

    @Test
    void the_scale_grows_monotonically_as_the_aim_lifts_toward_the_horizon() {
        float steep = AimConditioningPolicy.screenAngle(0f, 85f, 60f, 85f);
        float mid = AimConditioningPolicy.screenAngle(0f, 45f, 60f, 45f);
        float flat = AimConditioningPolicy.screenAngle(0f, 0f, 60f, 0f);
        assertTrue(steep < mid && mid < flat,
                "expected steep < mid < flat, got " + steep + " " + mid + " " + flat);
    }
}
