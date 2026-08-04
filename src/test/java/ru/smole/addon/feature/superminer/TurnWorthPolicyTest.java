package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TurnWorthPolicyTest {

    @Test
    void the_middle_of_the_draw_is_the_base_value() {
        assertEquals(0.04f, TurnWorthPolicy.floor(0.04f, 0.25f, 0.5), 1e-6f);
    }

    @Test
    void the_bottom_of_the_draw_is_the_base_less_the_jitter() {
        assertEquals(0.03f, TurnWorthPolicy.floor(0.04f, 0.25f, 0.0), 1e-6f);
    }

    @Test
    void the_top_of_the_draw_is_the_base_plus_the_jitter() {
        assertEquals(0.05f, TurnWorthPolicy.floor(0.04f, 0.25f, 1.0), 1e-6f);
    }

    @Test
    void zero_jitter_is_the_base_whatever_the_draw() {
        assertEquals(0.04f, TurnWorthPolicy.floor(0.04f, 0f, 0.0), 1e-6f);
        assertEquals(0.04f, TurnWorthPolicy.floor(0.04f, 0f, 1.0), 1e-6f);
    }

    @Test
    void the_floor_is_never_negative() {
        // A jitter over 1 would otherwise flip the floor's sign, and a negative floor
        // silently disables the veto instead of loosening it — the failure would look
        // like the feature simply not working.
        assertTrue(TurnWorthPolicy.floor(0.04f, 3f, 0.0) >= 0f);
    }
}
