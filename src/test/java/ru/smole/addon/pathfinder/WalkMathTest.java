package ru.smole.addon.pathfinder;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WalkMathTest {

    @Test
    void reached_when_feet_on_target_regardless_of_distances() {
        assertTrue(WalkMath.isWaypointReached(true, 99.0, 99.0, 0.8));
    }

    @Test
    void reached_when_close_horizontally_and_within_one_block_vertically() {
        assertTrue(WalkMath.isWaypointReached(false, 0.5, 0.5, 0.8));
        assertTrue(WalkMath.isWaypointReached(false, 0.79, 1.1, 0.8));
    }

    @Test
    void not_reached_from_a_block_below_an_ascend_waypoint() {
        // Standing one block below: vertical center distance is 1.5 — the old
        // "< 2.0" rule wrongly accepted this and desynced the path.
        assertFalse(WalkMath.isWaypointReached(false, 0.5, 1.5, 0.8));
    }

    @Test
    void not_reached_when_horizontally_far() {
        assertFalse(WalkMath.isWaypointReached(false, 0.9, 0.5, 0.8));
    }

    @Test
    void walk_pitch_is_mildly_down_on_flat_ground() {
        // Eye at 65.62 (feet y=64), flat waypoint top at 65.0, 3 blocks away.
        float pitch = WalkMath.computeWalkPitch(65.62, 65.0, 3.0);
        assertEquals(8.81f, pitch, 0.05f);
    }

    @Test
    void walk_pitch_is_slightly_up_on_ascents() {
        // Ascend waypoint (one block up): top at 66.0.
        float pitch = WalkMath.computeWalkPitch(65.62, 66.0, 3.0);
        assertEquals(-5.43f, pitch, 0.05f);
    }

    @Test
    void walk_pitch_is_clamped_to_45_degrees() {
        assertEquals(-45f, WalkMath.computeWalkPitch(65.62, 200.0, 1.0), 1e-4);
        assertEquals(45f, WalkMath.computeWalkPitch(200.0, 65.0, 1.0), 1e-4);
    }

    @Test
    void lookahead_picks_the_first_node_far_enough_ahead() {
        // Path runs east (+x) then turns north (+z). Player at origin. With a
        // 2.5-block look-ahead the heading should aim past the near nodes at the
        // node ~3 east, i.e. yaw for +x direction = atan2(0, +) - 90 = -90.
        double[] xs = {1, 2, 3, 3, 3};
        double[] zs = {0, 0, 0, 1, 2};
        float yaw = WalkMath.lookaheadYaw(0, 0, xs, zs, 0, 2.5);
        assertEquals(-90f, yaw, 1e-3);
    }

    @Test
    void lookahead_uses_last_node_when_none_far_enough() {
        // All nodes within 2.5 blocks: aim at the last one (north, +z) -> yaw 0.
        double[] xs = {0, 0, 0};
        double[] zs = {0.5, 1.0, 1.5};
        float yaw = WalkMath.lookaheadYaw(0, 0, xs, zs, 0, 2.5);
        assertEquals(0f, yaw, 1e-3);
    }

    @Test
    void lookahead_respects_the_from_index() {
        // Already consumed the eastward leg: from index 3 the heading is north.
        double[] xs = {1, 2, 3, 3, 3};
        double[] zs = {0, 0, 0, 4, 5};
        float yaw = WalkMath.lookaheadYaw(3, 0, xs, zs, 3, 2.5);
        assertEquals(0f, yaw, 1e-3); // direction from (3,0) toward (3,4) is +z -> yaw 0
    }

    @Test
    void facing_heading_is_true_within_the_alignment_window() {
        assertTrue(WalkMath.facingHeading(0f, 20f, 30f));
        assertTrue(WalkMath.facingHeading(0f, -20f, 30f));
        assertFalse(WalkMath.facingHeading(0f, 50f, 30f));
    }

    @Test
    void facing_heading_wraps_across_180() {
        assertTrue(WalkMath.facingHeading(170f, -175f, 30f));   // 15 deg apart across the seam
        assertFalse(WalkMath.facingHeading(170f, -100f, 30f));
    }

    @Test
    void lookahead_is_nan_for_an_empty_path() {
        assertTrue(Float.isNaN(WalkMath.lookaheadYaw(0, 0, new double[0], new double[0], 0, 2.5)));
    }

    @Test
    void lookahead_is_nan_when_from_index_is_past_the_end() {
        double[] xs = {1, 2};
        double[] zs = {0, 0};
        assertTrue(Float.isNaN(WalkMath.lookaheadYaw(0, 0, xs, zs, 5, 2.5)));
    }

    @Test
    void lookahead_is_nan_when_the_only_node_is_the_player_position() {
        // Degenerate: the picked node coincides with the player -> no heading.
        double[] xs = {3.0};
        double[] zs = {7.0};
        assertTrue(Float.isNaN(WalkMath.lookaheadYaw(3.0, 7.0, xs, zs, 0, 2.5)));
    }
}
