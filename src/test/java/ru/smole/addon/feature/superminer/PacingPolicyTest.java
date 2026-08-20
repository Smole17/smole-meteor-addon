package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PacingPolicyTest {

    @Test
    void walking_in_circles_is_pacing() {
        // The measured shape, 2026-08-20: `spd 5.6 b/s` with `depth 16/16` unmoved and 0.0 BPS
        // for window after window -- eleven blocks of path in two seconds and nowhere to show
        // for it. Reported from the seat as "безумно ходит на одном месте и прыгает вокруг
        // блока".
        assertTrue(PacingPolicy.pacing(11.0, 0.8));
    }

    @Test
    void a_walk_that_is_actually_going_somewhere_is_left_alone() {
        assertFalse(PacingPolicy.pacing(11.0, 9.0));
    }

    @Test
    void standing_still_is_not_pacing() {
        // No path travelled means the body is already still; there is nothing to stop.
        assertFalse(PacingPolicy.pacing(0.0, 0.0));
        assertFalse(PacingPolicy.pacing(PacingPolicy.MIN_PATH - 0.01, 0.0));
    }

    @Test
    void a_short_shuffle_is_not_worth_freezing_for() {
        // Creeping into a wall and stepping back is ordinary and brief. The gate needs enough
        // path behind it that only a real circuit trips it.
        assertFalse(PacingPolicy.pacing(2.0, 0.3));
    }

    @Test
    void the_hold_runs_out_on_its_own() {
        assertTrue(PacingPolicy.holding(1));
        assertTrue(PacingPolicy.holding(PacingPolicy.STILL_TICKS));
        assertFalse(PacingPolicy.holding(0));
        assertFalse(PacingPolicy.holding(-1));
    }

    @Test
    void the_hold_is_seconds_not_a_flicker_and_not_a_nap() {
        // Long enough to read as a person stopping to look around, short enough that a mine
        // reset or a neighbour breaking a wall is picked up promptly.
        assertTrue(PacingPolicy.STILL_TICKS >= 60);
        assertTrue(PacingPolicy.STILL_TICKS <= 200);
    }
}
