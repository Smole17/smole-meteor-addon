package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Default FOV is 70 VERTICAL degrees, so at 16:9 the screen is about 35 degrees of vertical
 * half-width and about 51 of horizontal. A circular cone cannot describe that: any single
 * radius is either off the screen sideways or short of it vertically.
 */
class ScreenAimPolicyTest {

    private static final double FOV = 70, ASPECT = 16.0 / 9.0, FULL = 1.0;

    @Test
    void straight_ahead_is_on_screen() {
        assertTrue(ScreenAimPolicy.onScreen(0, 0, 0, 0, 1, FOV, ASPECT, FULL));
    }

    @Test
    void behind_the_head_is_never_on_screen() {
        assertFalse(ScreenAimPolicy.onScreen(0, 0, 0, 0, -1, FOV, ASPECT, FULL));
        assertFalse(ScreenAimPolicy.onScreen(0, 0, 1, 0, -0.1, FOV, ASPECT, FULL));
    }

    @Test
    void the_screen_is_wider_than_it_is_tall_and_the_gate_must_know_it() {
        // 45 degrees to the SIDE is on screen at 16:9; 45 degrees UP is not. A circle of any
        // radius gets one of these two wrong, which is why break-aim-cone at 60 was passing
        // blocks that were nowhere near the screen and 35 was refusing ones plainly on it.
        double t = Math.tan(Math.toRadians(45));
        assertTrue(ScreenAimPolicy.onScreen(0, 0, t, 0, 1, FOV, ASPECT, FULL), "45 sideways");
        assertFalse(ScreenAimPolicy.onScreen(0, 0, 0, t, 1, FOV, ASPECT, FULL), "45 up");
    }

    @Test
    void the_vertical_edge_is_half_the_fov() {
        double justInside = Math.tan(Math.toRadians(34));
        double justOutside = Math.tan(Math.toRadians(36));
        assertTrue(ScreenAimPolicy.onScreen(0, 0, 0, justInside, 1, FOV, ASPECT, FULL));
        assertFalse(ScreenAimPolicy.onScreen(0, 0, 0, justOutside, 1, FOV, ASPECT, FULL));
    }

    @Test
    void the_margin_scales_the_rectangle_and_zero_switches_it_off() {
        double up45 = Math.tan(Math.toRadians(45));
        assertFalse(ScreenAimPolicy.onScreen(0, 0, 0, up45, 1, FOV, ASPECT, 1.0));
        assertTrue(ScreenAimPolicy.onScreen(0, 0, 0, up45, 1, FOV, ASPECT, 1.5));
        // Off: everything passes, including straight behind -- the gate is not consulted.
        assertTrue(ScreenAimPolicy.onScreen(0, 0, 0, 0, -1, FOV, ASPECT, 0.0));
    }

    @Test
    void the_head_yaw_moves_the_rectangle_with_it() {
        // Facing +X (yaw -90 in Minecraft's convention): a block on +X is dead ahead.
        assertTrue(ScreenAimPolicy.onScreen(-90, 0, 1, 0, 0, FOV, ASPECT, FULL));
        // ...and the block that was ahead before is now off to the side and behind the edge.
        assertFalse(ScreenAimPolicy.onScreen(-90, 0, 0, 0, 1, FOV, ASPECT, FULL));
    }

    @Test
    void the_head_pitch_moves_it_too() {
        // Looking 45 up, a block 45 up is dead ahead.
        double up = Math.tan(Math.toRadians(45));
        assertTrue(ScreenAimPolicy.onScreen(0, -45, 0, up, 1, FOV, ASPECT, FULL));
    }
}
