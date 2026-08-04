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
    void the_shipped_band_decides_the_load_bearing_cases_at_both_ends() {
        // The two numbers the design is sold on, pinned against the numbers actually
        // shipped. Everything in between is deliberately probabilistic (that is what the
        // jitter is for), but these two must not be: a dense pass is always flown or the
        // ~20 BPS lawnmower is gone, and a lone straggler across the face is always left
        // or the module is back to the behaviour that was reported. Retuning
        // MIN_TURN_VALUE or JITTER without noticing that is what this guards.
        float lowest  = TurnWorthPolicy.floor(
            SweepPassPolicy.MIN_TURN_VALUE, TurnWorthPolicy.JITTER, 0.0);   // 0.0285
        float highest = TurnWorthPolicy.floor(
            SweepPassPolicy.MIN_TURN_VALUE, TurnWorthPolicy.JITTER, 1.0);   // 0.0475

        float densePass = SweepPassPolicy.turnWorth(4f, 45f);               // 0.072
        assertTrue(densePass >= highest,
            "four blocks out to 45 degrees must be mined even on the harshest draw");
        assertTrue(densePass >= lowest);

        float loneStraggler = SweepPassPolicy.turnWorth(1f, 60f);           // 0.0115
        assertTrue(loneStraggler < lowest,
            "one block 60 degrees away must be refused even on the softest draw");
        assertTrue(loneStraggler < highest);
    }

    @Test
    void the_floor_is_never_negative() {
        // A jitter over 1 would otherwise flip the floor's sign, and a negative floor
        // silently disables the veto instead of loosening it — the failure would look
        // like the feature simply not working.
        assertTrue(TurnWorthPolicy.floor(0.04f, 3f, 0.0) >= 0f);
    }
}
