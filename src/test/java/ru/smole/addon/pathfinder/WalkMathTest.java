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
}
