package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LatchCostPolicyTest {

    /** The default sweep-speed the miner ships with (MinerSettings). */
    private static final double DEFAULT_SWEEP_SPEED = 500.0;
    /** ...and the charge it implies. */
    private static final float LATCH = 25f;

    @Test
    void a_tick_is_worth_the_travel_the_head_would_have_made_in_it() {
        // The denominator of pick() is degrees of equivalent travel and the head travels
        // at sweep-speed, so the conversion is arithmetic, not a tuning choice.
        assertEquals(LATCH, LatchCostPolicy.degPerTick(DEFAULT_SWEEP_SPEED), 1e-5f);
        assertEquals(12.5f, LatchCostPolicy.degPerTick(250.0), 1e-5f,
            "and it tracks the setting: a slower head makes a grinding tick cheaper");
    }

    @Test
    void a_block_the_pass_takes_in_passing_is_free() {
        // One tick is what a crossing gives a block anyway, so a one-shot block adds
        // nothing to the cost of the pass that ends on it.
        assertEquals(0f, LatchCostPolicy.extraDeg(AimCommitPolicy.ONE_SHOT_TICKS, LATCH), 1e-5f);
    }

    @Test
    void a_block_the_tool_cannot_touch_is_charged_nothing() {
        // breakTicks is 0 when BlockScanner writes breakDelta <= 0 — the held tool makes no
        // progress at all, not "no estimate". Charging that nothing is safe only because
        // TargetSelector drops breakDelta <= 0 from the aim pool before this is ever asked;
        // this class and AimCommitPolicy must still agree on the predicate, or a block is
        // counted in the corridor and charged for at the endpoint.
        assertTrue(AimCommitPolicy.crossable(0));
        assertEquals(0f, LatchCostPolicy.extraDeg(0, LATCH), 1e-5f);
    }

    @Test
    void only_the_ticks_beyond_the_first_are_charged() {
        // Gravel under an iron shovel Eff III is 2 ticks: one the crossing would have
        // given it, one the head has to stand there for.
        assertEquals(25f, LatchCostPolicy.extraDeg(2, LATCH), 1e-5f);
        assertEquals(875f, LatchCostPolicy.extraDeg(36, LATCH), 1e-5f);
    }

    @Test
    void everything_charged_is_something_the_pass_cannot_cross() {
        // The property that keeps this class and AimCommitPolicy from drifting apart:
        // charged exactly when not crossable, free exactly when crossable.
        for (int ticks = 0; ticks <= 5; ticks++) {
            boolean free = LatchCostPolicy.extraDeg(ticks, LATCH) == 0f;
            assertEquals(AimCommitPolicy.crossable(ticks), free,
                "breakTicks " + ticks + ": charge and crossability disagree");
        }
    }
}
